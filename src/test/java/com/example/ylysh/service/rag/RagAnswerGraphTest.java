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

import java.util.ArrayList;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 编排链路验证：规划跳过不检索、图谱证据进入响应与上下文、改写只重试一次、
 * 决策轨迹落库。这里不测模型质量，只测「编排是否按约定执行」。
 */
class RagAnswerGraphTest {

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private KnowledgeVectorStore vectorStore;
    private AgentReasoningVerifier verifier;
    private GraphRetriever graphRetriever;
    private RagQueryPlanner planner;
    private RagRetrievalValidator validator;
    private RagTraceStore traceStore;
    private RagMetrics metrics;
    private RagAnswerService service;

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
        service = new RagAnswerService(knowledge, llmClient, vectorStore, verifier, metrics,
                graphRetriever, planner, validator, traceStore, null);
        when(vectorStore.ready()).thenReturn(false);
    }

    private void acceptPlan(String question) {
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "需要检索",
                List.of(question), List.of("华法林"), "rule"));
    }

    private void stubKeyword(List<Map<String, Object>> hits) {
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(),
                anyBoolean())).thenReturn(hits);
    }

    private void stubAccept() {
        when(validator.evaluate(anyString(), anyList(), any(), any())).thenReturn(
                new RagRetrievalValidator.Verdict(RagRetrievalValidator.Action.ACCEPT,
                        new RagRetrievalValidator.Metrics(0.9, 0.8, 1.0), List.of(), "", "rule"));
    }

    private static Map<String, Object> hit(String title, String content, boolean exact) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", content);
        hit.put("score", exact ? 90 : 50);
        hit.put("semantic", 80);
        hit.put("category", "用药安全");
        hit.put("source", "《抗凝指南》");
        hit.put("issuer", "医学会");
        hit.put("reviewedAt", "2026-01-01");
        hit.put("evidenceLevel", "B");
        hit.put("tags", List.of("出血"));
        hit.put("stale", false);
        hit.put("exact", exact);
        hit.put("chunkKey", title);
        return hit;
    }

    private static GraphRetriever.Result graphResult(String graphTitle) {
        KnowledgeChunk chunk = new KnowledgeChunk(graphTitle, graphTitle,
                "阿司匹林可能引起黑便，出现黑便要停药就医。", "用药安全", "《消化指南》", "医学会",
                "2026-02-01", List.of("出血"), "B");
        GraphRetriever.Evidence evidence = new GraphRetriever.Evidence(graphTitle, graphTitle,
                "阿司匹林可能引起黑便，出现黑便要停药就医。", "《消化指南》", "医学会", "2026-02-01",
                "B", 0, 12);
        GraphRetriever.Path path = new GraphRetriever.Path(List.of("华法林"),
                List.of(new GraphRetriever.Step("entity:华法林", "MENTIONS", "chunk:" + graphTitle,
                        evidence)), 0.8, true);
        return new GraphRetriever.Result(
                List.of(new GraphRetriever.Seed("entity:华法林", "华法林", "ENTITY", "华法林", 0.9)),
                List.of(new GraphRetriever.ScoredChunk(chunk, 0.8, 2, List.of(path),
                        List.of("华法林"))),
                List.of(new GraphRetriever.Relation("entity:华法林", "MENTIONS", "chunk:" + graphTitle,
                        1.0, evidence)),
                List.of(path));
    }

    @Test
    @DisplayName("规划跳过：寒暄不检索、不调生成模型，返回 chat 引导语")
    void skipDoesNotRetrieveOrGenerate() {
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(false,
                "寒暄/致谢，无需检索知识库", List.of(), List.of(), "rule"));

        RagAnswerService.RagAnswer answer = service.answer("你好", null, null);

        assertEquals("chat", answer.tier());
        assertFalse(answer.fromLlm());
        assertEquals(0, answer.chunks());
        assertEquals("SKIP", answer.retrieval().get("decision"));
        verify(knowledge, never()).search(anyString(), anyInt(), anyString(), any(), any(), any(),
                anyBoolean());
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble());
        verify(traceStore).record(any());
    }

    @Test
    @DisplayName("图谱证据：图谱独有条目进入命中，实体/关系/路径出现在响应与提示词里")
    void graphEvidenceEntersResponseAndPrompt() {
        acceptPlan("华法林牙龈出血怎么办");
        stubKeyword(List.of(hit("抗凝药出血时怎么办",
                "华法林牙龈出血要先观察出血量，必要时就医。", false)));
        when(graphRetriever.search(anyString(), anyInt(), (Long) any())).thenReturn(graphResult("阿司匹林与胃出血"));
        stubAccept();
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult("先观察出血量，必要时就医。",
                        List.of(), 0, 0, 40, "stop", null));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(true, List.of(), null));

        RagAnswerService.RagAnswer answer = service.answer("华法林牙龈出血怎么办", null, null);

        assertEquals("related", answer.tier(), "没有精确命中时应标记 related");
        assertTrue(answer.entities().contains("华法林"));
        assertEquals(1, answer.relations().size());
        assertEquals(1, answer.paths().size());
        assertEquals(Boolean.TRUE, answer.retrieval().get("graphUsed"));
        assertTrue(answer.citations().stream().anyMatch(c -> "阿司匹林与胃出血".equals(c.get("title"))),
                "图谱独有条目必须进入引用列表");

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClient).chat(captor.capture(), anyList(), anyDouble());
        String user = String.valueOf(captor.getValue().get(1).get("content"));
        assertTrue(user.contains("图谱关联"), "上下文应带图谱关联块：" + user);
        assertTrue(user.contains("阿司匹林与胃出血"), "图谱关联块要列出关联条目");
        assertTrue(user.contains("不得据此推断"), "图谱关联只能用于组织资料");
    }

    @Test
    @DisplayName("G5：生产入口把 userId 传给图谱分桶，未命中灰度时图谱不参与")
    void graphSearchPropagatesUserIdForGrayBucket() {
        acceptPlan("华法林出血怎么办");
        stubKeyword(List.of(hit("抗凝药出血时怎么办",
                "华法林牙龈出血要先观察出血量，必要时就医。", true)));
        when(graphRetriever.search(anyString(), anyInt(), eq(42L)))
                .thenReturn(GraphRetriever.Result.EMPTY);
        stubAccept();
        when(llmClient.isAvailable()).thenReturn(false);

        service.answer("华法林出血怎么办", 7L, 42L);

        verify(graphRetriever).search(eq("华法林出血怎么办"), anyInt(), eq(42L));
    }

    @Test
    @DisplayName("改写重试：改写词相同视为重复，只重试一次并标记 duplicateAvoided")
    void rewriteRetriesOnlyOnceAndAvoidsDuplicate() {
        acceptPlan("华法林出血怎么办");
        stubKeyword(List.of(hit("抗凝药出血时怎么办",
                "华法林牙龈出血要先观察出血量，必要时就医。", true)));
        when(graphRetriever.search(anyString(), anyInt(), (Long) any())).thenReturn(GraphRetriever.Result.EMPTY);
        RagRetrievalValidator.Verdict rewrite = new RagRetrievalValidator.Verdict(
                RagRetrievalValidator.Action.REWRITE,
                new RagRetrievalValidator.Metrics(0.2, 0.3, 0.8),
                List.of("召回内容与问题相关性不足"), "抗凝药 牙龈出血 处理", "rule");
        when(validator.evaluate(anyString(), anyList(), any(), any())).thenReturn(rewrite);
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("华法林出血怎么办", null, null);

        verify(knowledge, times(2)).search(anyString(), anyInt(), anyString(), isNull(), isNull(),
                any(), anyBoolean());
        assertEquals(Boolean.TRUE, answer.retrieval().get("duplicateAvoided"));
        assertEquals(2, answer.retrieval().get("attempts"));
        assertEquals("REWRITE", answer.retrieval().get("decision"));
        assertTrue(metrics.snapshot().containsKey("invalidRetrievalRate"));
    }

    @Test
    @DisplayName("无命中：返回未收录、记 INSUFFICIENT 轨迹，不调用生成模型")
    void insufficientRecordsTraceWithoutGeneration() {
        acceptPlan("怎么给猫剪指甲");
        stubKeyword(List.of());
        when(graphRetriever.search(anyString(), anyInt(), (Long) any())).thenReturn(GraphRetriever.Result.EMPTY);
        when(validator.evaluate(anyString(), anyList(), any(), any())).thenReturn(
                new RagRetrievalValidator.Verdict(RagRetrievalValidator.Action.INSUFFICIENT,
                        new RagRetrievalValidator.Metrics(0, 0, 0),
                        List.of("没有召回任何知识条目"), "", "rule"));

        RagAnswerService.RagAnswer answer = service.answer("怎么给猫剪指甲", null, null);

        assertEquals("unknown", answer.tier());
        assertTrue(answer.answer().contains("知识库未收录"));
        assertEquals("INSUFFICIENT", answer.retrieval().get("decision"));
        ArgumentCaptor<RagTraceStore.Trace> captor = ArgumentCaptor.forClass(RagTraceStore.Trace.class);
        verify(traceStore).record(captor.capture());
        assertEquals("INSUFFICIENT", captor.getValue().decision());
        assertFalse(captor.getValue().hitTitles().iterator().hasNext());
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble());
    }

    @Test
    @DisplayName("降级：规划器抛异常时按检索原问题继续，不把异常抛给用户")
    void plannerFailureFallsBackToRetrieval() {
        when(planner.plan(anyString())).thenThrow(new IllegalStateException("planner down"));
        stubKeyword(List.of(hit("抗凝药出血时怎么办",
                "华法林牙龈出血要先观察出血量，必要时就医。", true)));
        when(graphRetriever.search(anyString(), anyInt(), (Long) any())).thenReturn(GraphRetriever.Result.EMPTY);
        stubAccept();
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("华法林出血怎么办", null, null);

        assertTrue(answer.answer().contains("参考来源"), answer.answer());
        assertEquals("precise", answer.tier());
    }

    @Test
    @DisplayName("纯函数边界：空问题不规划、不检索、不落轨迹")
    void blankQuestionShortCircuits() {
        RagAnswerService.RagAnswer answer = service.answer("   ", null, null);

        assertEquals("unknown", answer.tier());
        assertEquals("SKIP", answer.retrieval().get("decision"));
        verify(planner, never()).plan(anyString());
        verify(traceStore, never()).record(any());
    }
}
