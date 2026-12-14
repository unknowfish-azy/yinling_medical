package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.knowledge.KnowledgeChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 图谱检索口径：单跳命中、多跳到达、多概念交叉加分、无种子返回空，
 * 以及最关键的「每条路径都有可在原文定位的证据」。
 */
class GraphRetrieverTest {

    private static final String CHUNK_A = "抗凝药出血时怎么办";
    private static final String CHUNK_B = "阿司匹林与胃出血";

    private KnowledgeGraph graph;
    private GraphRetriever retriever;

    @BeforeEach
    void setUp() {
        KnowledgeChunk chunkA = new KnowledgeChunk(CHUNK_A, CHUNK_A,
                "华法林与阿司匹林同服会增加出血风险。", "用药安全", "《抗凝指南》", "中华医学会",
                "2026-01-01", List.of("出血"), "B");
        KnowledgeChunk chunkB = new KnowledgeChunk(CHUNK_B, CHUNK_B,
                "阿司匹林可能引起黑便，出现黑便要停药就医。", "用药安全", "《消化指南》", "中华医学会",
                "2026-02-01", List.of("出血"), "B");

        KnowledgeGraphNode walFarin = KnowledgeGraphNode.entity("华法林", "抗凝药",
                List.of("华法林"), Map.of("weight", 18));
        KnowledgeGraphNode aspirin = KnowledgeGraphNode.entity("阿司匹林", "抗血小板药",
                List.of("阿司匹林"), Map.of("weight", 18));
        KnowledgeGraphNode nodeA = chunkNode(chunkA);
        KnowledgeGraphNode nodeB = chunkNode(chunkB);

        String sentenceA = "华法林与阿司匹林同服会增加出血风险。";
        List<KnowledgeGraphEdge> edges = new ArrayList<>();
        edges.add(new KnowledgeGraphEdge(walFarin.key(), nodeA.key(), KnowledgeGraphEdge.MENTIONS,
                1.0, CHUNK_A, sentenceA, 0, 3, "", Map.of()));
        edges.add(new KnowledgeGraphEdge(aspirin.key(), nodeA.key(), KnowledgeGraphEdge.MENTIONS,
                1.0, CHUNK_A, sentenceA, 4, 8, "", Map.of()));
        edges.add(new KnowledgeGraphEdge(walFarin.key(), aspirin.key(),
                KnowledgeGraphEdge.INTERACTS_WITH, 0.8, CHUNK_A, sentenceA, 0, 8, "", Map.of()));
        // chunkB 只能经由同主题边到达：用来验证两跳确实需要 hops=2
        edges.add(new KnowledgeGraphEdge(nodeA.key(), nodeB.key(), KnowledgeGraphEdge.SAME_TOPIC,
                0.4, CHUNK_A, "出血", 0, 0, "", Map.of()));

        graph = new KnowledgeGraph(List.of(walFarin, aspirin, nodeA, nodeB), edges);
        KnowledgeGraphStore store = mock(KnowledgeGraphStore.class);
        when(store.ready()).thenReturn(true);
        when(store.graph()).thenReturn(graph);
        retriever = new GraphRetriever(store);
    }

    private static KnowledgeGraphNode chunkNode(KnowledgeChunk chunk) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("content", chunk.content());
        props.put("category", chunk.category());
        props.put("source", chunk.source());
        props.put("issuer", chunk.issuer());
        props.put("reviewedAt", chunk.reviewedAt());
        props.put("tags", chunk.tags());
        props.put("evidenceLevel", chunk.evidenceLevel());
        return new KnowledgeGraphNode(KnowledgeGraphNode.CHUNK_PREFIX + chunk.key(),
                KnowledgeGraphNode.TYPE_CHUNK, chunk.title(), chunk.category(),
                List.of(chunk.title()), props, "hash");
    }

    private static GraphRetriever.ScoredChunk chunkOf(GraphRetriever.Result result, String title) {
        for (GraphRetriever.ScoredChunk scored : result.chunks()) {
            if (scored.chunk().title().equals(title)) {
                return scored;
            }
        }
        return null;
    }

    @Test
    @DisplayName("单跳：实体名直接命中切片，返回带证据的路径")
    void singleHopLinksEntityToChunk() {
        GraphRetriever.Result result = retriever.search("华法林出血", 4, 1);

        assertFalse(result.empty());
        assertEquals(List.of("华法林"), result.seedNames());
        assertNotNull(chunkOf(result, CHUNK_A));
        for (GraphRetriever.Path path : result.paths()) {
            assertTrue(path.complete(), "返回的路径必须完整可溯源");
        }
    }

    @Test
    @DisplayName("多概念交叉：两个种子到达同一切片时 seedCount=2 并排到首位")
    void multiConceptSeedsBoostScore() {
        GraphRetriever.Result result = retriever.search("华法林和阿司匹林同服", 4, 1);

        GraphRetriever.ScoredChunk first = result.chunks().get(0);
        assertEquals(CHUNK_A, first.chunk().title(), "多概念交叉切片应排第一");
        assertEquals(2, first.seedCount());
        if (result.chunks().size() > 1) {
            assertTrue(first.score() > result.chunks().get(1).score(), "多概念命中分数应更高");
        }
    }

    @Test
    @DisplayName("多跳：hops=1 到不了的条目，hops=2 经同主题边可达")
    void twoHopsReachRelatedChunk() {
        GraphRetriever.Result oneHop = retriever.search("华法林出血", 4, 1);
        assertNotNull(chunkOf(oneHop, CHUNK_A));
        assertTrue(chunkOf(oneHop, CHUNK_B) == null, "一跳不应跨到同主题条目");

        GraphRetriever.Result twoHops = retriever.search("华法林出血", 4, 2);
        assertNotNull(chunkOf(twoHops, CHUNK_B), "两跳应能沿同主题边到达相关条目");
    }

    @Test
    @DisplayName("无种子：问题里没有任何词表实体时返回空，不产生噪声")
    void noSeedReturnsEmpty() {
        GraphRetriever.Result result = retriever.search("今天天气怎么样", 4, 2);

        assertTrue(result.empty());
        assertTrue(result.seeds().isEmpty());
        assertTrue(result.paths().isEmpty());
    }

    @Test
    @DisplayName("证据完整性：每条路径的每一步都能在原文定位，且路径完整性为 1.0")
    void everyPathEvidenceIsLocatable() {
        GraphRetriever.Result result = retriever.search("华法林和阿司匹林同服", 4, 2);

        assertFalse(result.paths().isEmpty());
        for (GraphRetriever.Path path : result.paths()) {
            for (GraphRetriever.Step step : path.steps()) {
                GraphRetriever.Evidence evidence = step.evidence();
                assertFalse(evidence.snippet().isBlank(), "每一步都必须带证据片段");
                assertTrue(graph.locateEvidence(evidence.chunkKey(), evidence.snippet()),
                        "证据片段必须能在原文定位：" + evidence.snippet());
                assertFalse(evidence.chunkTitle().isBlank(), "证据要能指回条目标题");
            }
        }
        assertEquals(1.0, result.pathCompleteness(), 0.0001);
    }

    @Test
    @DisplayName("查询扩展：种子名补进改写建议，原话已有的词不重复")
    void expandedQueryAddsSeedNames() {
        GraphRetriever.Result result = retriever.search("华法林怎么办", 4, 1);

        String expanded = result.expandedQuery("怎么办");

        assertTrue(expanded.contains("怎么办"));
        assertTrue(expanded.contains("华法林"));
        assertEquals("华法林怎么办", result.expandedQuery("华法林怎么办"),
                "原话里已有的词不应重复追加");
    }

    @Test
    @DisplayName("图未就绪：ready=false 时检索直接返回空，调用方无感降级")
    void notReadyReturnsEmpty() {
        KnowledgeGraphStore store = mock(KnowledgeGraphStore.class);
        when(store.ready()).thenReturn(false);
        GraphRetriever offline = new GraphRetriever(store);

        assertTrue(offline.search("华法林", 4, 2).empty());
        assertTrue(GraphRetriever.disabled().search("华法林", 4, 2).empty());
    }

    @Test
    @DisplayName("G5：0 档关闭图通道，管理端调试入口不受检索灰度限制")
    void retrievalGrayZeroClosesChannelButDebugUnaffected() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 0);

        assertFalse(retriever.inGrayScope(100L, "华法林出血"));
        assertTrue(retriever.search("华法林出血", 4, 100L).empty(), "0 档时生产入口必须返回空");
        assertFalse(retriever.search("华法林出血", 4, 1).empty(), "管理端调试入口不应被检索灰度拦住");
        assertEquals(1L, retriever.stats().get("retrievalRequests"), "只有生产入口计入观测");
        assertEquals(0L, retriever.stats().get("retrievalGrayHits"));
    }

    @Test
    @DisplayName("G5：100 档全量放行，任意用户都命中图通道")
    void retrievalGrayFullAllowsEveryUser() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 100);

        for (long userId = 0; userId < 10; userId++) {
            assertTrue(retriever.inGrayScope(userId, "华法林出血"));
            assertFalse(retriever.search("华法林出血", 4, userId).empty(), "全量档必须真正走图通道");
        }
    }

    @Test
    @DisplayName("G5：中档按 userId 稳定分桶，同一用户结果确定、命中率近似配置")
    void retrievalGrayBucketsByUser() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 50);

        assertTrue(retriever.inGrayScope(0L, "华法林出血"), "0 号桶应命中 50% 档");
        assertFalse(retriever.inGrayScope(50L, "华法林出血"), "50 号桶应落在 50% 档之外");
        int hits = 0;
        for (long userId = 0; userId < 100; userId++) {
            boolean first = retriever.inGrayScope(userId, "华法林出血");
            assertEquals(first, retriever.inGrayScope(userId, "华法林出血"), "同一 userId 分桶必须稳定");
            if (first) {
                hits++;
                assertFalse(retriever.search("华法林出血", 4, userId).empty(), "命中灰度应真正走图通道");
            } else {
                assertTrue(retriever.search("华法林出血", 4, userId).empty(), "未命中灰度应返回空");
            }
        }
        assertTrue(hits > 30 && hits < 70, "50% 档 100 个用户的命中率应接近 50%，实际 " + hits);
    }

    @Test
    @DisplayName("G5：无 userId 时按问题文本分桶，同一问题结果稳定")
    void retrievalGrayFallsBackToQuestion() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 50);
        String hit = null;
        String miss = null;
        for (int i = 0; i < 200 && (hit == null || miss == null); i++) {
            String question = "华法林出血" + i;
            if (retriever.inGrayScope(null, question)) {
                if (hit == null) {
                    hit = question;
                }
            } else if (miss == null) {
                miss = question;
            }
        }
        assertNotNull(hit, "应能找到命中分桶的问题");
        assertNotNull(miss, "应能找到未命中分桶的问题");
        assertFalse(retriever.search(hit, 4, null).empty(), "命中分桶的问题应走图通道");
        assertTrue(retriever.search(miss, 4, null).empty(), "未命中分桶的问题应返回空");
        assertTrue(retriever.inGrayScope(null, ""), "空问题按空串分桶，0 号桶应命中");
    }

    @Test
    @DisplayName("G5：stats 统计调用总数、命中数与命中率")
    void retrievalGrayStatsCountCalls() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 50);

        for (long userId = 0; userId < 100; userId++) {
            retriever.search("华法林出血", 4, userId);
        }

        Map<String, Object> stats = retriever.stats();
        assertEquals(50, stats.get("retrievalGrayPercent"));
        assertEquals(100L, stats.get("retrievalRequests"));
        assertEquals(50L, stats.get("retrievalGrayHits"));
        assertEquals(0.5, (Double) stats.get("retrievalGrayHitRate"), 0.0001);
    }

    @Test
    @DisplayName("G5：检索期灰度与构建期增强比例是两套独立开关")
    void retrievalGrayIndependentFromEnrichGray() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 100);

        assertFalse(retriever.search("华法林出血", 4, 1L).empty(),
                "检索灰度全开时不应受构建期增强比例影响");
        assertEquals(100, retriever.stats().get("retrievalGrayPercent"));
    }

    @Test
    @DisplayName("G5/D1：档位可运行时热更新并留痕，非法取值被拒绝")
    void retrievalGrayHotUpdate() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 0);
        assertTrue(retriever.search("华法林出血", 4, 1L).empty(), "初始 0 档应关闭图通道");

        retriever.updateRetrievalGray(100);

        assertFalse(retriever.search("华法林出血", 4, 1L).empty(), "热更新到 100 后应立即生效");
        Map<String, Object> stats = retriever.stats();
        assertEquals(100, stats.get("retrievalGrayPercent"));
        assertEquals("RUNTIME", stats.get("retrievalGraySource"), "运行中调整后来源应为 RUNTIME");
        assertThrows(IllegalArgumentException.class, () -> retriever.updateRetrievalGray(101));
        assertThrows(IllegalArgumentException.class, () -> retriever.updateRetrievalGray(-1));
    }

    @Test
    @DisplayName("G5/D4：白名单账号 100% 命中且单独计数，不混入普通命中率")
    void retrievalWhitelistAlwaysHits() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 0);
        retriever.updateRetrievalWhitelist("7,8, bad ,9");

        assertFalse(retriever.search("华法林出血", 4, 7L).empty(), "白名单账号在 0 档也必须命中");
        assertTrue(retriever.search("华法林出血", 4, 1L).empty(), "非白名单账号仍按分桶判定");

        Map<String, Object> stats = retriever.stats();
        assertEquals(1L, stats.get("retrievalRequests"), "白名单请求不计入对照样本");
        assertEquals(0L, stats.get("retrievalGrayHits"));
        assertEquals(1L, stats.get("retrievalWhitelistHits"));
        assertEquals(3, stats.get("retrievalWhitelistSize"), "非法条目应被跳过");
    }

    @Test
    @DisplayName("G5/D4：排除账号不参与对照，不计入任何观测")
    void retrievalExcludeSkipsObservation() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 100);
        retriever.updateRetrievalExclude("55");

        assertTrue(retriever.search("华法林出血", 4, 55L).empty(), "排除账号即使全量档也不走图通道");
        assertFalse(retriever.search("华法林出血", 4, 56L).empty());

        Map<String, Object> stats = retriever.stats();
        assertEquals(1L, stats.get("retrievalExcluded"));
        assertEquals(1L, stats.get("retrievalRequests"), "排除账号不计入请求总数");
        assertEquals(1L, stats.get("retrievalUsers"), "排除账号不计入去重用户数");
    }

    @Test
    @DisplayName("G5/D5：stats 给出请求/命中去重用户数与当日活跃")
    void retrievalStatsCountDistinctUsers() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 100);

        for (int i = 0; i < 5; i++) {
            retriever.search("华法林出血", 4, 10L);
            retriever.search("华法林出血", 4, 11L);
        }

        Map<String, Object> stats = retriever.stats();
        assertEquals(2L, stats.get("retrievalUsers"), "同一用户重复请求只计一次");
        assertEquals(2L, stats.get("retrievalHitUsers"));
        assertEquals(1.0, (Double) stats.get("retrievalHitUserRate"), 0.0001);
        assertEquals(2, stats.get("retrievalActiveUsersToday"));
    }

    @Test
    @DisplayName("G5/D5：清零观测后重新统计，不影响构建期数据")
    void resetRetrievalStats() {
        ReflectionTestUtils.setField(retriever, "retrievalGrayPercent", 100);
        retriever.search("华法林出血", 4, 10L);

        retriever.resetRetrievalStats();

        Map<String, Object> stats = retriever.stats();
        assertEquals(0L, stats.get("retrievalRequests"));
        assertEquals(0L, stats.get("retrievalGrayHits"));
        assertEquals(0L, stats.get("retrievalUsers"));
        assertEquals(100, stats.get("retrievalGrayPercent"), "清零不应改变当前档位");
    }
}
