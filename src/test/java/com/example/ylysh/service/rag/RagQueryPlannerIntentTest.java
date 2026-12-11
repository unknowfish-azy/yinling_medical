package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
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
 * 意图分类与扩路数量：SINGLE_FACT 不扩路，COMPARE/MULTI_HOP 扩到 maxMultiQueries。
 * 规则分类必须稳定可解释，扩路数量必须与意图一致，避免单一事实问题被无谓扩路引入噪声。
 */
class RagQueryPlannerIntentTest {

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private KnowledgeVectorStore vectorStore;
    private RagRetrievalValidator validator;
    private RagTraceStore traceStore;

    @BeforeEach
    void setUp() throws Exception {
        knowledge = mock(CareKnowledgeService.class);
        llmClient = mock(LlmClientService.class);
        vectorStore = mock(KnowledgeVectorStore.class);
        traceStore = mock(RagTraceStore.class);
        when(llmClient.isAvailable()).thenReturn(false);
        String json = """
                {"version":"test-1","entities":[
                  {"name":"华法林","aliases":["华法令"],"category":"抗凝药","weight":18}
                ]}
                """;
        when(knowledge.lexiconSnapshot())
                .thenReturn(KnowledgeLexicon.parse(new ObjectMapper().readTree(json)));
        validator = mock(RagRetrievalValidator.class);
        when(validator.evaluate(anyString(), anyList(), any(), any())).thenReturn(
                new RagRetrievalValidator.Verdict(RagRetrievalValidator.Action.ACCEPT,
                        new RagRetrievalValidator.Metrics(0.9, 0.8, 1.0), List.of(), "", "rule"));
        when(vectorStore.ready()).thenReturn(false);
    }

    private RagAnswerService service(RagQueryPlanner planner) {
        return new RagAnswerService(knowledge, llmClient, vectorStore,
                mock(AgentReasoningVerifier.class), new RagMetrics(),
                mock(GraphRetriever.class), planner, validator, traceStore, null, null);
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

    @Test
    @DisplayName("意图分类：单一事实 / 对比 / 多跳三类可被规则稳定识别")
    void classifiesThreeIntents() {
        RagQueryPlanner planner = new RagQueryPlanner(llmClient, knowledge);

        assertEquals(RagQueryPlanner.Intent.SINGLE_FACT, planner.plan("管子松了怎么办").intent());
        assertEquals(RagQueryPlanner.Intent.COMPARE, planner.plan("华法林和二甲双胍区别").intent());
        assertEquals(RagQueryPlanner.Intent.MULTI_HOP, planner.plan("华法林为什么出血").intent());
        assertEquals(RagQueryPlanner.Intent.MULTI_HOP, planner.plan("华法林与阿司匹林相互作用怎么办").intent());
    }

    @Test
    @DisplayName("单一事实型不扩路：规划器给了改写词也不额外检索")
    void singleFactDoesNotExpand() {
        String question = "管子松了怎么办";
        RagQueryPlanner planner = mock(RagQueryPlanner.class);
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "rule",
                List.of(question, "改写一", "改写二", "改写三"), List.of(), "rule",
                RagQueryPlanner.Intent.SINGLE_FACT));
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit("鼻胃管固定", "每天检查胶布固定情况。", true)));
        when(knowledge.embedQuery(anyString()))
                .thenReturn(new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}));

        service(planner).answer(question, null, null);

        verify(knowledge, never()).embedQueries(anyList());
        verify(knowledge, never()).search(eq("改写一"), anyInt(), anyString(), isNull(), isNull(),
                any(), anyBoolean());
        verify(knowledge, never()).search(eq("改写二"), anyInt(), anyString(), isNull(), isNull(),
                any(), anyBoolean());
        verify(knowledge, never()).search(eq("改写三"), anyInt(), anyString(), isNull(), isNull(),
                any(), anyBoolean());
    }

    @Test
    @DisplayName("对比型扩到 maxMultiQueries：三条改写词各跑一路")
    void compareExpandsToMaxQueries() {
        String question = "华法林和二甲双胍区别";
        RagQueryPlanner planner = mock(RagQueryPlanner.class);
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "rule",
                List.of(question, "改写一", "改写二", "改写三"), List.of(), "rule",
                RagQueryPlanner.Intent.COMPARE));
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit("抗凝药对比", "华法林与二甲双胍机制不同。", true)));
        when(knowledge.embedQuery(anyString()))
                .thenReturn(new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}));
        when(knowledge.embedQueries(anyList())).thenReturn(List.of(
                new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}),
                new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}),
                new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0})));

        service(planner).answer(question, null, null);

        verify(knowledge).embedQueries(anyList());
        verify(knowledge).search(eq("改写一"), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean());
        verify(knowledge).search(eq("改写二"), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean());
        verify(knowledge).search(eq("改写三"), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean());
    }

    @Test
    @DisplayName("多跳型扩到 maxMultiQueries：三条改写词各跑一路")
    void multiHopExpandsToMaxQueries() {
        String question = "华法林为什么出血";
        RagQueryPlanner planner = mock(RagQueryPlanner.class);
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "rule",
                List.of(question, "改写一", "改写二", "改写三"), List.of(), "rule",
                RagQueryPlanner.Intent.MULTI_HOP));
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit("抗凝药出血", "华法林与阿司匹林同服增加出血风险。", true)));
        when(knowledge.embedQuery(anyString()))
                .thenReturn(new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}));
        when(knowledge.embedQueries(anyList())).thenReturn(List.of(
                new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}),
                new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}),
                new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0})));

        service(planner).answer(question, null, null);

        verify(knowledge).embedQueries(anyList());
        verify(knowledge).search(eq("改写一"), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean());
        verify(knowledge).search(eq("改写二"), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean());
        verify(knowledge).search(eq("改写三"), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean());
    }
}
