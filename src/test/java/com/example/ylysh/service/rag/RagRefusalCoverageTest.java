package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 证据覆盖率与安全拒答：问题关键实体未被命中内容覆盖时判证据不足，走安全拒答（不调生成模型）；
 * 覆盖充分时正常生成。覆盖率不足的请求必须在 retrieval 里标记 refused 与 coverage 供复盘。
 */
class RagRefusalCoverageTest {

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private RagQueryPlanner planner;
    private RagRetrievalValidator validator;
    private RagTraceStore traceStore;

    @BeforeEach
    void setUp() {
        knowledge = mock(CareKnowledgeService.class);
        llmClient = mock(LlmClientService.class);
        planner = mock(RagQueryPlanner.class);
        traceStore = mock(RagTraceStore.class);
        validator = new RagRetrievalValidator(llmClient, false);
        when(planner.plan(anyString())).thenReturn(new RagQueryPlanner.Plan(true, "rule",
                List.of("华法林出血怎么办"), List.of("华法林"), "rule"));
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult(
                        "华法林与阿司匹林同服会增加出血风险，出现牙龈出血要观察出血量。",
                        List.of(), 0, 0, 60, "stop", null));
    }

    private RagAnswerService service() {
        return new RagAnswerService(knowledge, llmClient, mock(KnowledgeVectorStore.class),
                mock(AgentReasoningVerifier.class), new RagMetrics(),
                mock(GraphRetriever.class), planner, validator, traceStore, null, null);
    }

    private static Map<String, Object> hit(String title, String content) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", content);
        hit.put("score", 50);
        hit.put("semantic", 0.8);
        hit.put("category", "用药安全");
        hit.put("source", "《抗凝指南》");
        hit.put("issuer", "医学会");
        hit.put("reviewedAt", "2026-01-01");
        hit.put("evidenceLevel", "B");
        hit.put("tags", List.of());
        hit.put("stale", false);
        hit.put("exact", false);
        hit.put("chunkKey", title);
        return hit;
    }

    private void stubSearch(Map<String, Object> hit) {
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(), anyBoolean()))
                .thenReturn(List.of(hit));
    }

    @Test
    @DisplayName("低覆盖拒答：关键实体未被命中内容覆盖时安全拒答，不调生成模型")
    void lowCoverageRefusesWithoutGeneration() {
        stubSearch(hit("鼻胃管固定", "翻身前确认鼻胃管固定、无牵拉，避免管路滑脱，翻身前再次确认。"));

        RagAnswerService.RagAnswer answer = service().answer("华法林出血怎么办", null, null);

        assertEquals("unknown", answer.tier());
        assertTrue(answer.answer().contains("知识库未收录"));
        assertEquals(Boolean.TRUE, answer.retrieval().get("refused"));
        assertEquals(0.0, ((Number) answer.retrieval().get("coverage")).doubleValue(), 0.0001);
        org.mockito.Mockito.verify(llmClient, org.mockito.Mockito.never())
                .chat(anyList(), anyList(), anyDouble());
    }

    @Test
    @DisplayName("高覆盖正常生成：关键实体被命中内容覆盖时按资料作答")
    void highCoverageGeneratesNormally() {
        stubSearch(hit("华法林出血处理",
                "华法林与阿司匹林同服会增加出血风险，出现牙龈出血要观察出血量。"));

        RagAnswerService.RagAnswer answer = service().answer("华法林出血怎么办", null, null);

        assertNotEquals("unknown", answer.tier());
        assertEquals(Boolean.FALSE, answer.retrieval().get("refused"));
        assertEquals(1.0, ((Number) answer.retrieval().get("coverage")).doubleValue(), 0.0001);
        assertTrue(answer.answer().contains("出血风险"), answer.answer());
        assertFalse(answer.citations().isEmpty());
    }
}
