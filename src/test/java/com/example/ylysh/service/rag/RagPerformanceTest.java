package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 性能测试：并发处理、单请求延迟、大库检索。
 * <p>
 * 口径：模型与知识库用桩替代，只测本系统链路（召回合并、上下文拼接、溯源、指标聚合、余弦排序），
 * 因此这里的数字是「系统自身开销」，不包含大模型与嵌入服务的网络耗时；
 * 端到端延迟由运行期 {@link RagMetrics} 采集真实值。
 */
class RagPerformanceTest {

    private static final int CONCURRENCY = 16;
    private static final int CALLS_PER_THREAD = 20;

    @Test
    @DisplayName("并发：16 线程 × 20 次请求全部成功，指标计数不丢")
    @Timeout(60)
    void concurrentRequestsAreHandled() throws Exception {
        CareKnowledgeService knowledge = mock(CareKnowledgeService.class);
        LlmClientService llmClient = mock(LlmClientService.class);
        KnowledgeVectorStore vectorStore = mock(KnowledgeVectorStore.class);
        AgentReasoningVerifier verifier = mock(AgentReasoningVerifier.class);
        when(llmClient.embeddingAvailable()).thenReturn(false);
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult("按医嘱补服。", List.of(), 0, 0,
                        60, "stop", null));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(true, List.of(), null));
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), isNull(),
                org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(List.of(hit("漏服了怎么办")));

        RagMetrics metrics = new RagMetrics();
        RagAnswerService service = new RagAnswerService(knowledge, llmClient, vectorStore,
                verifier, metrics);

        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);
        CountDownLatch ready = new CountDownLatch(CONCURRENCY);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(CONCURRENCY);
        AtomicInteger failures = new AtomicInteger();
        List<Long> latencies = java.util.Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < CONCURRENCY; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int j = 0; j < CALLS_PER_THREAD; j++) {
                        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);
                        if (answer.answer() == null || answer.answer().isBlank()
                                || answer.citations().isEmpty()) {
                            failures.incrementAndGet();
                        }
                        latencies.add(answer.latencyMs());
                    }
                } catch (Exception e) {
                    failures.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        assertTrue(ready.await(10, TimeUnit.SECONDS));
        start.countDown();
        long wallStart = System.nanoTime();
        assertTrue(done.await(45, TimeUnit.SECONDS), "并发请求未在 45s 内完成");
        double wallSeconds = (System.nanoTime() - wallStart) / 1_000_000_000.0;
        pool.shutdownNow();

        int total = CONCURRENCY * CALLS_PER_THREAD;
        System.out.printf("[RAG-PERF] concurrency=%d calls=%d p95=%s ms qps=%.0f%n",
                CONCURRENCY, total, metrics.snapshot().get("p95LatencyMs"), total / wallSeconds);
        assertEquals(0, failures.get(), "并发下出现了空答复或异常");
        assertEquals((long) total, metrics.snapshot().get("answers"), "指标计数必须等于实际请求数");
        assertTrue((Double) metrics.snapshot().get("p95LatencyMs") < 2000,
                "系统侧 P95 延迟过高：" + metrics.snapshot());
    }

    @Test
    @DisplayName("单请求：答案组装 + 溯源标注的系统开销低于 50ms")
    void singleRequestOverheadIsLow() {
        CareKnowledgeService knowledge = mock(CareKnowledgeService.class);
        LlmClientService llmClient = mock(LlmClientService.class);
        AgentReasoningVerifier verifier = mock(AgentReasoningVerifier.class);
        when(llmClient.embeddingAvailable()).thenReturn(false);
        when(llmClient.isAvailable()).thenReturn(false);
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), isNull(),
                org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(List.of(hit("漏服了怎么办")));
        RagAnswerService service = new RagAnswerService(knowledge, llmClient,
                mock(KnowledgeVectorStore.class), verifier, new RagMetrics());

        // 预热，避免把 JIT 编译时间算进首请求
        for (int i = 0; i < 20; i++) {
            service.answer("漏服了怎么办", null, null);
        }
        long start = System.nanoTime();
        int rounds = 100;
        for (int i = 0; i < rounds; i++) {
            service.answer("漏服了怎么办", null, null);
        }
        double avgMs = (System.nanoTime() - start) / 1_000_000.0 / rounds;
        System.out.printf("[RAG-PERF] single-request avg=%.3f ms (rounds=%d)%n", avgMs, rounds);

        assertTrue(avgMs < 50, "单请求系统开销 " + avgMs + " ms，超出 50ms 预算");
    }

    @Test
    @DisplayName("大容量文档库：5000 条切片的内存余弦 Top4 检索低于 50ms")
    @Timeout(30)
    void largeLibrarySearchIsFast() {
        KnowledgeVectorStore store = seededStore(5000);
        double[] query = new double[64];
        java.util.Arrays.fill(query, 0.1);

        long start = System.nanoTime();
        List<KnowledgeVectorStore.ScoredChunk> hits = store.search(query, 4);
        double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;
        System.out.printf("[RAG-PERF] 5000-chunk top4 search=%.3f ms%n", elapsedMs);

        assertEquals(4, hits.size());
        assertTrue(elapsedMs < 50, "5000 条检索耗时 " + elapsedMs + " ms，超出 50ms 预算");
    }

    @Test
    @DisplayName("文档量级：100/500/1000/5000 条切片下 Top4 检索延迟与吞吐量")
    @Timeout(90)
    void searchScalesWithLibrarySize() {
        double[] query = new double[64];
        java.util.Arrays.fill(query, 0.1);

        for (int size : new int[]{100, 500, 1000, 5000}) {
            KnowledgeVectorStore store = seededStore(size);
            for (int i = 0; i < 20; i++) {
                store.search(query, 4);
            }
            int rounds = 200;
            long start = System.nanoTime();
            for (int i = 0; i < rounds; i++) {
                store.search(query, 4);
            }
            double seconds = (System.nanoTime() - start) / 1_000_000_000.0;
            double avgMs = seconds * 1000 / rounds;
            System.out.printf("[RAG-PERF] library=%d avg=%.3fms qps=%.0f%n",
                    size, avgMs, rounds / seconds);
            assertEquals(4, store.search(query, 4).size());
            assertTrue(avgMs < 50, size + " 条切片平均检索 " + avgMs + " ms，超出 50ms 预算");
        }
    }

    private static KnowledgeVectorStore seededStore(int size) {
        KnowledgeVectorStore store = new KnowledgeVectorStore(null, null,
                new com.fasterxml.jackson.databind.ObjectMapper(), null);
        Random random = new Random(size);
        List<KnowledgeChunk> chunks = new ArrayList<>();
        List<double[]> vectors = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            chunks.add(new KnowledgeChunk("条目" + i, "条目" + i, "正文" + i, "", "来源", "机构",
                    "", List.of(), "B"));
            double[] vector = new double[64];
            for (int d = 0; d < vector.length; d++) {
                vector[d] = random.nextDouble() - 0.5;
            }
            vectors.add(vector);
        }
        store.seed(chunks, vectors);
        return store;
    }

    private static Map<String, Object> hit(String title) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", "按医嘱补服，不要自行加量。");
        hit.put("score", 90);
        hit.put("semantic", 80);
        hit.put("category", "用药安全");
        hit.put("source", "《来源》");
        hit.put("issuer", "机构");
        hit.put("reviewedAt", "2026-10-20");
        hit.put("evidenceLevel", "B");
        hit.put("tags", List.of());
        hit.put("stale", false);
        hit.put("exact", true);
        return hit;
    }
}