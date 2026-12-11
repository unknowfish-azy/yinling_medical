package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraph;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphExtractor;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 真实语料评测：用内置的 202 条知识条目抽图，量化计划第九节的核心指标。
 * <p>
 * 金标问题（gold 为真实条目标题）覆盖多概念交叉与两跳关联；负样本用于口径核对，
 * 正样本必须命中、负样本必须返回空，否则视为无效检索。
 * 指标只做断言与打印，不落库，避免评测污染线上聚合。
 */
class GraphRagQualityTest {

    /** 金标标注集：问题 → 期望出现在 Top3 的条目标题（均取自现有知识库） */
    private static final Map<String, String> GOLD = new LinkedHashMap<>();

    /** 负样本：与知识库无关的问题，图谱应返回空而不是硬凑关联 */
    private static final List<String> NEGATIVES = List.of(
            "今天天气怎么样", "怎么给猫剪指甲", "帮我写一首关于春天的诗");

    static {
        GOLD.put("吃华法林牙龈出血怎么办", "抗凝药出血时怎么办");
        GOLD.put("华法林和阿司匹林一起吃会出血吗", "抗凝药出血时怎么办");
        GOLD.put("二甲双胍要不要查肾功能", "二甲双胍与肾功能和造影剂");
        GOLD.put("胃管堵了还能喂药吗", "胃管与鼻饲护理");
        GOLD.put("尿管脱出来怎么办", "尿管与尿袋护理");
        GOLD.put("心衰病人腿肿要吃利尿剂吗", "心衰与利尿剂");
        GOLD.put("地高辛看东西发黄", "地高辛中毒要早识别");
        GOLD.put("卒中后吞咽困难怎么喂饭", "卒中后吞咽与语言康复");
        GOLD.put("吃阿司匹林黑便怎么办", "抗血小板药与胃出血");
        GOLD.put("老人跌倒后头痛要紧吗", "跌倒后先看什么");
    }

    private CareKnowledgeService knowledge;
    private KnowledgeGraph graph;
    private GraphRetriever retriever;
    private List<KnowledgeChunk> chunks;
    private long buildMillis;

    @BeforeEach
    void setUp() {
        knowledge = new CareKnowledgeService(mock(LlmClientService.class), null, null);
        chunks = knowledge.library();
        KnowledgeLexicon lexicon = knowledge.lexiconSnapshot();

        long start = System.nanoTime();
        KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(chunks, lexicon);
        graph = new KnowledgeGraph(extraction.nodes(), extraction.edges());
        buildMillis = (System.nanoTime() - start) / 1_000_000;

        KnowledgeGraphStore store = mock(KnowledgeGraphStore.class);
        when(store.ready()).thenReturn(true);
        when(store.graph()).thenReturn(graph);
        retriever = new GraphRetriever(store);
    }

    @Test
    @DisplayName("语料与图：202 条切片全部入图，每条切片节点都能按标题回查")
    void libraryIsFullyIndexed() {
        assertTrue(chunks.size() >= 190, "内置知识条目应不少于 190 条，实际 " + chunks.size());
        assertEquals(chunks.size(), graph.stats().get("chunks"), "每个切片都应有对应节点");
        for (KnowledgeChunk chunk : chunks) {
            assertTrue(graph.chunk(chunk.key()) != null, "切片节点缺失：" + chunk.title());
        }
    }

    @Test
    @DisplayName("复杂问题命中率@3：多概念/多跳标注问题 Top3 命中 ≥ 0.8")
    void complexQuestionHitRate() {
        List<String> misses = new ArrayList<>();
        for (Map.Entry<String, String> entry : GOLD.entrySet()) {
            GraphRetriever.Result result = retriever.search(entry.getKey(), 3);
            List<String> titles = new ArrayList<>();
            for (GraphRetriever.ScoredChunk scored : result.chunks()) {
                titles.add(scored.chunk().title());
            }
            if (!titles.contains(entry.getValue())) {
                misses.add(entry.getKey() + " → 期望《" + entry.getValue() + "》，实际 " + titles);
                // 未命中明细必须常驻输出：断言通过时也要看得到排序依据，否则调优只能靠猜
                System.out.println("[MISS] " + entry.getKey() + " → 期望《" + entry.getValue() + "》");
                System.out.println("       种子：" + result.seedNames());
                GraphRetriever.Result wide = retriever.search(entry.getKey(), 8);
                for (GraphRetriever.ScoredChunk scored : wide.chunks()) {
                    System.out.printf("       %-24s score=%.3f seedCount=%d entities=%s%n",
                            scored.chunk().title(), scored.score(), scored.seedCount(),
                            scored.matchedEntities());
                }
            }
        }
        double hitRate = (GOLD.size() - misses.size()) / (double) GOLD.size();
        System.out.printf("复杂问题命中率@3 = %.2f（%d/%d）%n", hitRate,
                GOLD.size() - misses.size(), GOLD.size());
        assertTrue(hitRate >= 0.8, "复杂问题命中率应不低于 0.8，未命中：" + misses);
    }

    @Test
    @DisplayName("链路完整性 = 1.0：每条路径都以切片结尾，且每步证据可在原文定位")
    void everyPathIsTraceable() {
        int checkedPaths = 0;
        for (String question : GOLD.keySet()) {
            GraphRetriever.Result result = retriever.search(question, 4);
            for (GraphRetriever.ScoredChunk scored : result.chunks()) {
                assertFalse(scored.paths().isEmpty(), "命中条目必须带至少一条路径：" + scored.chunk().title());
                for (GraphRetriever.Path path : scored.paths()) {
                    checkedPaths++;
                    assertTrue(path.complete(), "路径应标记为完整：" + path);
                    assertFalse(path.steps().isEmpty(), "路径必须有步骤：" + path);
                    GraphRetriever.Step last = path.steps().get(path.steps().size() - 1);
                    assertTrue(last.to().startsWith("chunk:"), "路径必须以切片节点结尾：" + last.to());
                    for (GraphRetriever.Step step : path.steps()) {
                        assertTrue(graph.locateEvidence(step.evidence().chunkKey(),
                                        step.evidence().snippet()),
                                "证据片段必须能在原文定位：" + step.evidence().chunkKey()
                                        + " / " + step.evidence().snippet());
                    }
                }
            }
            assertEquals(1.0, result.pathCompleteness(), 0.0001, "链路完整性应为 1.0");
        }
        assertTrue(checkedPaths > 0, "评测集应至少产生一条路径");
        System.out.println("已核对完整路径数 = " + checkedPaths);
    }

    @Test
    @DisplayName("无效检索率：正样本不空、负样本为空，口径内 ≤ 0.2")
    void invalidRetrievalRate() {
        int attempts = 0;
        int invalid = 0;
        for (String question : GOLD.keySet()) {
            attempts++;
            if (retriever.search(question, 3).empty()) {
                invalid++;
            }
        }
        for (String question : NEGATIVES) {
            attempts++;
            GraphRetriever.Result result = retriever.search(question, 3);
            if (!result.empty()) {
                invalid++;
            }
        }
        double rate = invalid / (double) attempts;
        System.out.printf("无效检索率 = %.2f（%d/%d）%n", rate, invalid, attempts);
        assertTrue(rate <= 0.2, "无效检索率应不高于 0.2，实际 " + rate);
    }

    @Test
    @DisplayName("答案可溯源率 = 1.0：有答案的请求，引用全部带 chunkKey")
    void answersCarryTraceableCitations() {
        LlmClientService llm = mock(LlmClientService.class);
        when(llm.isAvailable()).thenReturn(false);
        KnowledgeVectorStore vectorStore = mock(KnowledgeVectorStore.class);
        when(vectorStore.ready()).thenReturn(false);
        AgentReasoningVerifier verifier = mock(AgentReasoningVerifier.class);
        RagAnswerService service = new RagAnswerService(knowledge, llm, vectorStore, verifier,
                new RagMetrics(), retriever, RagQueryPlanner.disabled(),
                RagRetrievalValidator.disabled(), RagTraceStore.noop(), null);

        int answered = 0;
        int sourced = 0;
        List<String> missing = new ArrayList<>();
        for (String question : GOLD.keySet()) {
            RagAnswerService.RagAnswer answer = service.answer(question, null, null);
            if (answer.chunks() <= 0 || answer.citations().isEmpty()) {
                continue;
            }
            answered++;
            boolean traceable = answer.citations().stream().allMatch(citation ->
                    citation.get("chunkKey") != null
                            && !String.valueOf(citation.get("chunkKey")).isBlank());
            if (traceable) {
                sourced++;
            } else {
                missing.add(question);
            }
        }
        double rate = answered == 0 ? 0 : sourced / (double) answered;
        System.out.printf("答案可溯源率 = %.2f（%d/%d）%n", rate, sourced, answered);
        assertTrue(answered >= 8, "金标集应至少有 8 个问题有答案，实际 " + answered);
        assertEquals(1.0, rate, 0.0001, "引用必须带 chunkKey，缺失：" + missing);
    }

    @Test
    @DisplayName("性能：202 条全量抽取 < 2s，单次多跳检索 P95 < 50ms")
    void buildAndSearchLatency() {
        assertTrue(buildMillis < 2000, "全量抽取耗时应低于 2s，实际 " + buildMillis + "ms");

        // 预热一次，避免 JIT 冷启动被计入分位
        retriever.search(GOLD.keySet().iterator().next(), 4);
        List<Long> samples = new ArrayList<>();
        for (int round = 0; round < 3; round++) {
            for (String question : GOLD.keySet()) {
                long start = System.nanoTime();
                retriever.search(question, 4);
                samples.add((System.nanoTime() - start) / 1_000_000);
            }
        }
        samples.sort(Long::compareTo);
        int index = Math.max(0, (int) Math.ceil(0.95 * samples.size()) - 1);
        long p95 = samples.get(Math.min(index, samples.size() - 1));
        System.out.println("图构建耗时 = " + buildMillis + "ms，检索 P95 = " + p95
                + "ms，节点 " + graph.stats().get("nodes") + " / 边 " + graph.stats().get("edges"));
        assertTrue(p95 < 50, "图检索 P95 应低于 50ms，实际 " + p95 + "ms");
    }
}
