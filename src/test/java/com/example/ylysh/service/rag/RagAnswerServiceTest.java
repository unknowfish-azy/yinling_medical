package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * RAG 链路回归：召回到的内容必须体现在答案里，来源必须标注在末尾，
 * 没有命中时不调用模型（不编造），模型不可用时退回资料原文。
 */
class RagAnswerServiceTest {

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private KnowledgeVectorStore vectorStore;
    private AgentReasoningVerifier verifier;
    private RagMetrics metrics;
    private RagAnswerService service;

    @BeforeEach
    void setUp() {
        knowledge = mock(CareKnowledgeService.class);
        llmClient = mock(LlmClientService.class);
        vectorStore = mock(KnowledgeVectorStore.class);
        verifier = mock(AgentReasoningVerifier.class);
        metrics = new RagMetrics();
        service = new RagAnswerService(knowledge, llmClient, vectorStore, verifier, metrics);
    }

    private static Map<String, Object> hit(String title, String content, boolean exact) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", content);
        hit.put("score", exact ? 90 : 50);
        hit.put("semantic", 80);
        hit.put("category", "管路护理");
        hit.put("source", "《鼻胃管居家护理技术操作共识》");
        hit.put("issuer", "省护理学会");
        hit.put("reviewedAt", "2026-11-05");
        hit.put("evidenceLevel", "A");
        hit.put("tags", List.of("鼻饲"));
        hit.put("stale", false);
        hit.put("exact", exact);
        return hit;
    }

    private static LlmClientService.ChatResult reply(String content) {
        return new LlmClientService.ChatResult(content, List.of(), 0, 0, 120, "stop", null);
    }

    @Test
    @DisplayName("知识库未收录时不调用大模型，直接承认未收录")
    void unknownQuestionDoesNotCallModel() {
        when(knowledge.search(anyString(), org.mockito.ArgumentMatchers.anyInt(), anyString(),
                isNull(), isNull(), isNull(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(List.of());
        when(llmClient.embeddingAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("什么是量子针灸", null, null);

        assertTrue(answer.answer().contains("知识库未收录"), answer.answer());
        assertEquals("unknown", answer.tier());
        assertFalse(answer.fromLlm());
        assertTrue(answer.citations().isEmpty());
        verifyNoInteractions(verifier);
        org.mockito.Mockito.verify(llmClient, org.mockito.Mockito.never())
                .chat(anyList(), anyList(), org.mockito.ArgumentMatchers.anyDouble());
    }

    @Test
    @DisplayName("有命中时依据资料作答，并在末尾标注参考来源")
    void groundedAnswerCarriesCitations() {
        when(knowledge.search(anyString(), org.mockito.ArgumentMatchers.anyInt(), anyString(),
                isNull(), isNull(), isNull(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(List.of(
                hit("鼻胃管固定与更换", "翻身前确认鼻胃管固定、无牵拉。", true)));
        when(llmClient.embeddingAvailable()).thenReturn(false);
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), org.mockito.ArgumentMatchers.anyDouble()))
                .thenReturn(reply("翻身前先确认鼻胃管固定、无牵拉。"));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(true, List.of(), null));

        RagAnswerService.RagAnswer answer = service.answer("鼻胃管要怎么固定", null, null);

        assertTrue(answer.fromLlm());
        assertTrue(answer.grounded());
        assertEquals("precise", answer.tier());
        assertTrue(answer.answer().contains("参考来源"), answer.answer());
        assertTrue(answer.answer().contains("《鼻胃管固定与更换》"), answer.answer());
        assertEquals(1, answer.citations().size());
        assertEquals(1L, metrics.snapshot().get("answers"));
    }

    @Test
    @DisplayName("复核未通过但给出合规改写时采纳改写稿，仍计为有依据")
    void revisedDraftIsAdopted() {
        when(knowledge.search(anyString(), org.mockito.ArgumentMatchers.anyInt(), anyString(),
                isNull(), isNull(), isNull(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(List.of(
                hit("鼻胃管固定与更换", "翻身前确认鼻胃管固定、无牵拉。", false)));
        when(llmClient.embeddingAvailable()).thenReturn(false);
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), org.mockito.ArgumentMatchers.anyDouble()))
                .thenReturn(reply("可以给病人多打点营养液，翻身没关系。"));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(false,
                        List.of("新增了资料里没有的处理建议"), "翻身前确认鼻胃管固定、无牵拉。"));

        RagAnswerService.RagAnswer answer = service.answer("鼻胃管要怎么固定", null, null);

        assertTrue(answer.answer().startsWith("翻身前确认鼻胃管固定"), answer.answer());
        assertTrue(answer.grounded());
        assertTrue(answer.answer().contains("参考来源"), answer.answer());
    }

    @Test
    @DisplayName("大模型不可用时退回知识库原文要点，并保留溯源")
    void fallsBackToSourceTextWithoutModel() {
        when(knowledge.search(anyString(), org.mockito.ArgumentMatchers.anyInt(), anyString(),
                isNull(), isNull(), isNull(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(List.of(
                hit("鼻胃管固定与更换", "翻身前确认鼻胃管固定、无牵拉。", false)));
        when(llmClient.embeddingAvailable()).thenReturn(false);
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("鼻胃管要怎么固定", null, null);

        assertFalse(answer.fromLlm());
        assertTrue(answer.answer().contains("知识库条目《鼻胃管固定与更换》"), answer.answer());
        assertTrue(answer.answer().contains("翻身前确认鼻胃管固定"), answer.answer());
        assertTrue(answer.answer().contains("参考来源"), answer.answer());
        assertTrue(answer.grounded());
    }
}
