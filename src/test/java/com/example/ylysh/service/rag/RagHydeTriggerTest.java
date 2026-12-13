package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HyDE 触发口径：只在低召回（命中不足 topN 或最高语义分低于阈值）且命中灰度时补一路；
 * 高召回不触发，灰度 0 不触发。避免对已经答得好的请求多付模型调用。
 */
class RagHydeTriggerTest {

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private KnowledgeVectorStore vectorStore;
    private RagQueryPlanner planner;
    private RagRetrievalValidator validator;
    private RagTraceStore traceStore;
    private RagMetrics metrics;
    private GraphRetriever graph;

    @BeforeEach
    void setUp() {
        knowledge = mock(CareKnowledgeService.class);
        llmClient = mock(LlmClientService.class);
        vectorStore = mock(KnowledgeVectorStore.class);
        planner = mock(RagQueryPlanner.class);
        validator = mock(RagRetrievalValidator.class);
        traceStore = mock(RagTraceStore.class);
        metrics = new RagMetrics();
        graph = mock(GraphRetriever.class);
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "需要检索",
                List.of("管子松了怎么办"), List.of(), "rule"));
        when(validator.evaluate(anyString(), anyList(), any(), any())).thenReturn(
                new RagRetrievalValidator.Verdict(RagRetrievalValidator.Action.ACCEPT,
                        new RagRetrievalValidator.Metrics(0.9, 0.8, 1.0), List.of(), "", "rule"));
        when(graph.search(anyString(), anyInt(), (Long) any())).thenReturn(GraphRetriever.Result.EMPTY);
        when(vectorStore.ready()).thenReturn(false);
    }

    private RagAnswerService service(RagHydeGenerator hyde) {
        return new RagAnswerService(knowledge, llmClient, vectorStore,
                mock(AgentReasoningVerifier.class), metrics, graph,
                planner, validator, traceStore, null, hyde);
    }

    private static Map<String, Object> hit(String title, String content, double semantic) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", content);
        hit.put("score", semantic * 100);
        hit.put("semantic", semantic);
        hit.put("category", "管路护理");
        hit.put("source", "《护理规范》");
        hit.put("issuer", "护理学会");
        hit.put("reviewedAt", "2026-01-01");
        hit.put("evidenceLevel", "B");
        hit.put("tags", List.of());
        hit.put("stale", false);
        hit.put("exact", false);
        hit.put("chunkKey", title);
        return hit;
    }

    private static KnowledgeChunk chunk(String title) {
        return new KnowledgeChunk(title, title, "每日检查胶布固定情况，松动时及时更换。",
                "管路护理", "《护理规范》", "护理学会", "2026-01-01", List.of(), "B");
    }

    private static KnowledgeVectorStore.RetrievedChunk retrieved(String title, double score) {
        KnowledgeChunk parent = chunk(title);
        KnowledgeChunk child = new KnowledgeChunk(parent.key() + "#body", title,
                parent.content(), parent.category(), parent.source(), parent.issuer(),
                parent.reviewedAt(), parent.tags(), parent.evidenceLevel());
        return new KnowledgeVectorStore.RetrievedChunk(parent, child, score, parent.key(), "body");
    }

    private void stubHydeModel() {
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble(), anyBoolean()))
                .thenReturn(new LlmClientService.ChatResult(
                        "鼻胃管应每日检查固定情况，胶布出现松动或渗液时及时更换。",
                        List.of(), 0, 0, 40, "stop", null));
        when(knowledge.embedQuery(anyString()))
                .thenReturn(new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}));
        when(vectorStore.ready()).thenReturn(true);
        when(vectorStore.searchDetailed(any(), anyInt()))
                .thenReturn(List.of(retrieved("鼻胃管固定", 0.82)));
    }

    @Test
    @DisplayName("高召回不触发：命中足够且语义分达标时不调用 HyDE 模型")
    void highRecallDoesNotTriggerHyde() {
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(
                        hit("鼻胃管固定", "每天检查胶布固定情况。", 0.8),
                        hit("管路维护", "定期检查管路固定。", 0.7),
                        hit("胶布更换", "胶布松动及时更换。", 0.6),
                        hit("固定要点", "固定要点的说明文字。", 0.5)));

        RagAnswerService.RagAnswer answer = service(new RagHydeGenerator(llmClient, true))
                .answer("管子松了怎么办", null, null);

        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble(), anyBoolean());
        assertEquals(0.0, ((Number) metrics.snapshot().get("hydeRate")).doubleValue());
        assertTrue(answer.citations().size() >= 1);
    }

    @Test
    @DisplayName("低召回触发：无命中且灰度放开时补一路语义召回")
    void lowRecallTriggersHydeWhenGrayAllowed() {
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of());
        stubHydeModel();
        RagAnswerService answerService = service(new RagHydeGenerator(llmClient, true));
        org.springframework.test.util.ReflectionTestUtils.setField(answerService, "hydeGrayPercent", 100);

        RagAnswerService.RagAnswer answer = answerService.answer("管子松了怎么办", null, null);

        verify(llmClient).chat(anyList(), anyList(), anyDouble(), anyBoolean());
        assertEquals(1, answer.citations().size(), "HyDE 补的这一路应进入结果");
        assertEquals("鼻胃管固定", answer.citations().get(0).get("title"));
        assertTrue(((Number) metrics.snapshot().get("hydeRate")).doubleValue() > 0);
    }

    @Test
    @DisplayName("灰度 0 不触发：低召回但灰度关闭时直接答未收录，不多付模型调用")
    void grayZeroDoesNotTriggerHyde() {
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of());
        stubHydeModel();
        // 主路向量也不命中：否则「未触发 HyDE」仍会因主路有命中而答出，测不到灰度拦截
        when(vectorStore.ready()).thenReturn(false);
        RagAnswerService answerService = service(new RagHydeGenerator(llmClient, true));
        org.springframework.test.util.ReflectionTestUtils.setField(answerService, "hydeGrayPercent", 0);

        RagAnswerService.RagAnswer answer = answerService.answer("管子松了怎么办", null, null);

        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble(), anyBoolean());
        assertEquals("unknown", answer.tier());
        assertEquals(0.0, ((Number) metrics.snapshot().get("hydeRate")).doubleValue());
    }
}
