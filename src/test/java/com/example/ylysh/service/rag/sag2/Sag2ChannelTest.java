package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import com.example.ylysh.service.rag.KnowledgeVectorStore;
import com.example.ylysh.service.rag.RagAnswerService;
import com.example.ylysh.service.rag.RagMetrics;
import com.example.ylysh.service.rag.RagQueryPlanner;
import com.example.ylysh.service.rag.RagRetrievalValidator;
import com.example.ylysh.service.rag.RagTraceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * SAG2 通道接入回归：channel=sag2 走多跳检索并回传通道标记，channel=vector 完全不触碰 SAG2。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Sag2ChannelTest {

    @Mock
    private CareKnowledgeService knowledge;
    @Mock
    private LlmClientService llmClient;
    @Mock
    private KnowledgeVectorStore vectorStore;
    @Mock
    private AgentReasoningVerifier verifier;
    @Mock
    private RagQueryPlanner planner;
    @Mock
    private RagRetrievalValidator validator;
    @Mock
    private Sag2Retrieval sag2Retrieval;
    @Mock
    private Sag2FactChecker sag2FactChecker;

    private RagMetrics metrics;
    private RagAnswerService service;

    @BeforeEach
    void setUp() {
        metrics = new RagMetrics();
        service = new RagAnswerService(knowledge, llmClient, vectorStore, verifier, metrics,
                GraphRetriever.disabled(), planner, validator, RagTraceStore.noop(), null, null,
                sag2Retrieval, sag2FactChecker);
        when(planner.plan(anyString())).thenReturn(
                new RagQueryPlanner.Plan(true, "测试", List.of("尿管固定"), List.of(), "test"));
        when(knowledge.library()).thenReturn(List.of(
                new KnowledgeChunk("尿管固定方法", "尿管固定方法", "尿管固定于大腿内侧。",
                        "管路护理", "共识", "学会", "2026-11-05", List.of(), "A")));
        when(validator.evaluate(anyString(), anyList(), any(), any())).thenReturn(
                new RagRetrievalValidator.Verdict(RagRetrievalValidator.Action.ACCEPT,
                        new RagRetrievalValidator.Metrics(1, 1, 1), List.of(), "", "rule"));
        when(llmClient.isAvailable()).thenReturn(false);
    }

    private void stubSag2() {
        Sag2IndexStore.Sag2Hit hit = new Sag2IndexStore.Sag2Hit("k1", "尿管固定方法",
                "尿管固定于大腿内侧。", "尿管固定方法", "care-knowledge", 1.0);
        when(sag2Retrieval.retrieve(anyString(), any())).thenReturn(new Sag2Retrieval.Sag2SearchResult(
                List.of(new Sag2Retrieval.Sag2Evidence(hit, 1.0, 0, 0.9)),
                List.of("尿管"), 1, true, 5, 1, "small", 10, 2));
        when(sag2FactChecker.report(anyString(), anyList(), anyString(), any())).thenReturn(
                new Sag2FactChecker.FactReport(true, true, 1.0, 0, null, List.of(), 1));
    }

    @Test
    @DisplayName("channel=sag2 走多跳检索，响应标记 channel 与 sag2 摘要")
    void sag2ChannelUsed() {
        stubSag2();

        RagAnswerService.RagAnswer answer = service.answer("尿管怎么固定", null, null, "sag2");

        assertEquals("sag2", answer.retrieval().get("channel"));
        assertNotNull(answer.retrieval().get("sag2"));
        assertEquals(1, ((Map<?, ?>) answer.retrieval().get("sag2")).get("rounds"));
        assertTrue(answer.grounded());
        assertFalse(answer.fromLlm());
        assertTrue(answer.answer().contains("尿管固定方法"), answer.answer());
    }

    @Test
    @DisplayName("channel=vector 不触碰 SAG2 检索器")
    void vectorChannelUntouched() {
        RagAnswerService.RagAnswer answer = service.answer("尿管怎么固定", null, null, "vector");

        assertEquals("vector", answer.retrieval().get("channel"));
        verifyNoInteractions(sag2Retrieval);
    }

    @Test
    @DisplayName("channel 为空按默认配置（vector）执行")
    void nullChannelUsesConfiguredDefault() {
        RagAnswerService.RagAnswer answer = service.answer("尿管怎么固定", null, null, null);

        assertEquals("vector", answer.retrieval().get("channel"));
        verifyNoInteractions(sag2Retrieval);
    }

    @Test
    @DisplayName("SAG2 事实核对不通过时退回模板答案，避免幻觉外泄")
    void factCheckFailureFallsBackToTemplate() {
        stubSag2();
        when(sag2FactChecker.report(anyString(), anyList(), anyString(), any())).thenReturn(
                new Sag2FactChecker.FactReport(false, false, 0.0, 1, null, List.of("数字不符"), 1));
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), org.mockito.ArgumentMatchers.anyDouble()))
                .thenReturn(new LlmClientService.ChatResult("每 3 小时翻身一次。",
                        List.of(), 0, 0, 10, "stop", null));
        when(verifier.verify(anyString(), anyList(), anyString(), any(), any())).thenReturn(
                new AgentReasoningVerifier.Verdict(true, List.of(), null));

        RagAnswerService.RagAnswer answer = service.answer("尿管怎么固定", null, null, "sag2");

        assertFalse(answer.fromLlm(), "事实不符应丢弃模型稿");
        assertTrue(answer.answer().contains("尿管固定方法"));
    }
}
