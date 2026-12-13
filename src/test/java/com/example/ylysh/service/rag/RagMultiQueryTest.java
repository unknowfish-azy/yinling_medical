package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 多路召回编排回归：Multi-Query 的改写词各跑一路并按 RRF 融合、扩展路不写缺口日志；
 * HyDE 只在命中不足时补一路语义召回，且假设答案不进答复。
 */
class RagMultiQueryTest {

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private KnowledgeVectorStore vectorStore;
    private AgentReasoningVerifier verifier;
    private GraphRetriever graphRetriever;
    private RagQueryPlanner planner;
    private RagRetrievalValidator validator;
    private RagTraceStore traceStore;
    private RagMetrics metrics;

    @BeforeEach
    void setUp() {
        knowledge = mock(CareKnowledgeService.class);
        llmClient = mock(LlmClientService.class);
        vectorStore = mock(KnowledgeVectorStore.class);
        verifier = mock(AgentReasoningVerifier.class);
        graphRetriever = mock(GraphRetriever.class);
        planner = mock(RagQueryPlanner.class);
        validator = mock(RagRetrievalValidator.class);
        traceStore = mock(RagTraceStore.class);
        metrics = new RagMetrics();
        when(vectorStore.ready()).thenReturn(false);
        when(graphRetriever.search(anyString(), anyInt(), (Long) any())).thenReturn(GraphRetriever.Result.EMPTY);
        when(validator.evaluate(anyString(), anyList(), any(), any())).thenReturn(
                new RagRetrievalValidator.Verdict(RagRetrievalValidator.Action.ACCEPT,
                        new RagRetrievalValidator.Metrics(0.9, 0.8, 1.0), List.of(), "", "rule"));
        when(llmClient.isAvailable()).thenReturn(false);
    }

    private RagAnswerService service(RagHydeGenerator hyde) {
        return new RagAnswerService(knowledge, llmClient, vectorStore, verifier, metrics,
                graphRetriever, planner, validator, traceStore, null, hyde);
    }

    private static Map<String, Object> hit(String title, String content, boolean exact) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", content);
        hit.put("score", exact ? 90 : 50);
        hit.put("semantic", 80);
        hit.put("category", "管路护理");
        hit.put("source", "《护理规范》");
        hit.put("issuer", "护理学会");
        hit.put("reviewedAt", "2026-01-01");
        hit.put("evidenceLevel", "B");
        hit.put("tags", List.of());
        hit.put("stale", false);
        hit.put("exact", exact);
        hit.put("chunkKey", title);
        return hit;
    }

    private static KnowledgeChunk chunk(String title) {
        return new KnowledgeChunk(title, title, "每日检查胶布固定情况，松动时及时更换。",
                "管路护理", "《护理规范》", "护理学会", "2026-01-01", List.of(), "B");
    }

    /** 向量召回的一条命中：父条目回填全文，子块字段由调用方指定 */
    private static KnowledgeVectorStore.RetrievedChunk retrieved(String title, double score, String field) {
        KnowledgeChunk parent = chunk(title);
        KnowledgeChunk child = new KnowledgeChunk(parent.key() + "#" + field, title,
                parent.content(), parent.category(), parent.source(), parent.issuer(),
                parent.reviewedAt(), parent.tags(), parent.evidenceLevel());
        return new KnowledgeVectorStore.RetrievedChunk(parent, child, score, parent.key(), field);
    }

    @Test
    @DisplayName("Multi-Query：改写词各跑一路，融合后两路命中都在，扩展路不写缺口日志")
    void multiQueryFusesExpansionRoute() {
        String question = "管子松了怎么办";
        String expansion = "鼻胃管固定";
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "需要检索",
                List.of(question, expansion), List.of(), "rule", RagQueryPlanner.Intent.MULTI_HOP));
        when(knowledge.search(eq(question), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit("鼻胃管固定", "每天检查胶布固定情况。", false)));
        when(knowledge.search(eq(expansion), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit("管路脱出处理", "怀疑脱出时立即就医。", true)));

        RagAnswerService.RagAnswer answer = service(null).answer(question, null, null);

        assertEquals(2, answer.citations().size(), "两路命中都应进入结果");
        assertTrue(answer.citations().stream().anyMatch(item -> "管路脱出处理".equals(item.get("title"))));
        // 扩展路必须关掉缺口日志：否则同一个缺口一次问答被记两遍
        verify(knowledge).search(eq(expansion), anyInt(), anyString(), isNull(), isNull(), any(), eq(false));
        verify(knowledge).search(eq(question), anyInt(), anyString(), isNull(), isNull(), any(), eq(true));
        assertTrue(((Number) metrics.snapshot().get("expansionRate")).doubleValue() > 0);
    }

    @Test
    @DisplayName("规划只给一条检索词时不扩展：检索次数与升级前一致")
    void singleQueryPlanDoesNotExpand() {
        String question = "管子松了怎么办";
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "需要检索",
                List.of(question), List.of(), "rule"));
        when(knowledge.search(eq(question), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit("鼻胃管固定", "每天检查胶布固定情况。", true)));

        RagAnswerService.RagAnswer answer = service(null).answer(question, null, null);

        assertEquals(1, answer.citations().size());
        verify(knowledge).search(eq(question), anyInt(), anyString(), isNull(), isNull(), any(), eq(true));
        verify(knowledge, never()).embedQueries(anyList());
        assertEquals(0.0, ((Number) metrics.snapshot().get("expansionRate")).doubleValue());
    }

    @Test
    @DisplayName("HyDE：主路命中不足时补一路语义召回，假设答案不进出口与答复")
    void hydeSupplementsWhenHitsAreInsufficient() {
        String question = "管子松了怎么办";
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "需要检索",
                List.of(question), List.of(), "rule"));
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of());
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble(), anyBoolean()))
                .thenReturn(new LlmClientService.ChatResult(
                        "鼻胃管应每日检查固定情况，胶布出现松动或渗液时及时更换。",
                        List.of(), 0, 0, 40, "stop", null));
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult("请按护理规范检查固定情况。",
                        List.of(), 0, 0, 40, "stop", null));
        when(knowledge.embedQuery(anyString()))
                .thenReturn(new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}));
        when(vectorStore.ready()).thenReturn(true);
        when(vectorStore.searchDetailed(any(), anyInt()))
                .thenReturn(List.of(retrieved("鼻胃管固定", 0.82, RagChildChunk.FIELD_BODY)));

        RagAnswerService answerService = service(new RagHydeGenerator(llmClient, true));
        // 灰度默认 10%，本用例问题哈希未命中灰度窗口；显式放开到 100% 验证「低召回必触发」逻辑本身
        org.springframework.test.util.ReflectionTestUtils.setField(answerService, "hydeGrayPercent", 100);
        RagAnswerService.RagAnswer answer = answerService.answer(question, null, null);

        assertEquals(1, answer.citations().size(), "HyDE 补的这一路应进入结果");
        assertEquals("鼻胃管固定", answer.citations().get(0).get("title"));
        assertFalse(answer.answer().contains("胶布出现松动"), "假设答案只能做检索线索，不能进答复");
        assertTrue(((Number) metrics.snapshot().get("hydeRate")).doubleValue() > 0);
    }

    @Test
    @DisplayName("归因：命中明细随轨迹落库，标出每条是主路还是哪条改写词召回的")
    void hitDetailsCarryRoute() {
        String question = "管子松了怎么办";
        String expansion = "鼻胃管固定";
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "需要检索",
                List.of(question, expansion), List.of(), "rule", RagQueryPlanner.Intent.MULTI_HOP));
        when(knowledge.search(eq(question), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit("鼻胃管固定", "每天检查胶布固定情况。", false)));
        when(knowledge.search(eq(expansion), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit("管路脱出处理", "怀疑脱出时立即就医。", true)));

        service(null).answer(question, null, null);

        ArgumentCaptor<RagTraceStore.Trace> captor = ArgumentCaptor.forClass(RagTraceStore.Trace.class);
        verify(traceStore).record(captor.capture());
        List<Map<String, Object>> details = captor.getValue().hitDetails();
        assertEquals(2, details.size(), "两条命中都应带明细");
        Map<String, Object> byExpansion = details.stream()
                .filter(item -> "管路脱出处理".equals(item.get("title")))
                .findFirst().orElseThrow();
        assertEquals(List.of(expansion), byExpansion.get("routes"),
                "扩展路命中要标出是哪条改写词召回的，否则无法判断改写词是否真的有用");
        Map<String, Object> byPrimary = details.stream()
                .filter(item -> "鼻胃管固定".equals(item.get("title")))
                .findFirst().orElseThrow();
        assertEquals(List.of("primary"), byPrimary.get("routes"));
        assertEquals("", byPrimary.get("field"), "关键词命中没有子块字段概念");
    }

    @Test
    @DisplayName("归因：向量命中带子块字段，可复盘是靠标题、正文还是常见问法召回的")
    void vectorHitCarriesMatchedField() {
        String question = "管子松了怎么办";
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "需要检索",
                List.of(question), List.of(), "rule"));
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of());
        when(knowledge.embedQuery(anyString()))
                .thenReturn(new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}));
        when(vectorStore.ready()).thenReturn(true);
        when(vectorStore.searchDetailed(any(), anyInt()))
                .thenReturn(List.of(retrieved("鼻胃管固定", 0.82, RagChildChunk.FIELD_QUESTION)));

        service(null).answer(question, null, null);

        ArgumentCaptor<RagTraceStore.Trace> captor = ArgumentCaptor.forClass(RagTraceStore.Trace.class);
        verify(traceStore).record(captor.capture());
        List<Map<String, Object>> details = captor.getValue().hitDetails();
        assertEquals(1, details.size());
        assertEquals("question", details.get(0).get("field"),
                "靠常见问法召回的条目必须标得出来，否则父子索引没法调参");
        assertEquals(List.of("primary"), details.get(0).get("routes"));
    }

    @Test
    @DisplayName("HyDE 默认关闭：无命中时直接答未收录，不产生额外模型调用")
    void hydeDisabledByDefault() {
        String question = "怎么给猫剪指甲";
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "需要检索",
                List.of(question), List.of(), "rule"));
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of());

        RagAnswerService.RagAnswer answer = service(null).answer(question, null, null);

        assertEquals("unknown", answer.tier());
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble(), anyBoolean());
        assertEquals(0.0, ((Number) metrics.snapshot().get("hydeRate")).doubleValue());
    }
}
