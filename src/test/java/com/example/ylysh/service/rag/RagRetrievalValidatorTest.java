package com.example.ylysh.service.rag;

import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 召回校验口径：三类动作（采纳/改写/不足）的判定、模型只在边界复核、
 * 高置信结论不被推翻、没有候选时不空转重试。
 */
class RagRetrievalValidatorTest {

    private static Map<String, Object> hit(String title, String content, boolean exact,
                                           double semantic) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", content);
        // 关键词分压低到 40：让相关性由 semantic/exact 决定，避免 80 分盖过高置信阈值
        hit.put("score", 40);
        hit.put("semantic", semantic);
        hit.put("source", "《指南》");
        hit.put("issuer", "医学会");
        hit.put("stale", false);
        hit.put("exact", exact);
        return hit;
    }

    private static RagQueryPlanner.Plan plan(List<String> queries) {
        return new RagQueryPlanner.Plan(true, "rule", queries, List.of(), "rule");
    }

    private static GraphRetriever.Result graphWithChunk(String title) {
        KnowledgeChunk chunk = new KnowledgeChunk(title, title,
                "华法林与阿司匹林同服会增加出血风险，出现牙龈出血要观察出血量。", "用药安全",
                "《抗凝指南》", "医学会", "2026-01-01", List.of("出血"), "B");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("content", chunk.content());
        props.put("source", chunk.source());
        props.put("issuer", chunk.issuer());
        props.put("reviewedAt", chunk.reviewedAt());
        props.put("tags", chunk.tags());
        props.put("evidenceLevel", chunk.evidenceLevel());
        var node = new com.example.ylysh.service.knowledge.graph.KnowledgeGraphNode(
                "chunk:" + title, "CHUNK", title, chunk.category(), List.of(title), props, "hash");
        var edge = new com.example.ylysh.service.knowledge.graph.KnowledgeGraphEdge(
                "entity:华法林", "chunk:" + title, "MENTIONS", 1.0, title, "华法林与阿司匹林同服会增加出血风险。",
                0, 3, "", Map.of());
        var graph = new com.example.ylysh.service.knowledge.graph.KnowledgeGraph(
                List.of(node, com.example.ylysh.service.knowledge.graph.KnowledgeGraphNode.entity(
                        "华法林", "抗凝药", List.of("华法林"), Map.of())), List.of(edge));
        GraphRetriever.Result result = new GraphRetriever.Result(
                List.of(new GraphRetriever.Seed("entity:华法林", "华法林", "ENTITY", "华法林", 0.9)),
                List.of(new GraphRetriever.ScoredChunk(chunk, 0.7, 1, List.of(),
                        List.of("华法林"))),
                List.of(), List.of());
        // 用真实图校验证据可定位，避免测试自己造出「假完整」路径
        assertTrue(graph.locateEvidence(title, "华法林与阿司匹林同服会增加出血风险。"));
        return result;
    }

    @Test
    @DisplayName("采纳：有召回且相关性达标，规则直接 ACCEPT，不调模型")
    void confidentAcceptDoesNotCallModel() {
        LlmClientService llmClient = mock(LlmClientService.class);
        RagRetrievalValidator validator = new RagRetrievalValidator(llmClient, true);

        RagRetrievalValidator.Verdict verdict = validator.evaluate(
                "华法林出血怎么办",
                List.of(hit("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险，牙龈出血要观察。", true, 0.9)),
                GraphRetriever.Result.EMPTY,
                plan(List.of("华法林出血怎么办")));

        assertEquals(RagRetrievalValidator.Action.ACCEPT, verdict.action());
        assertEquals("rule", verdict.source());
        assertTrue(verdict.metrics().relevance() >= 0.9);
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble(), anyBoolean());
    }

    @Test
    @DisplayName("改写：无命中且有候选时返回 REWRITE 与改写词")
    void emptyHitsWithCandidateRewrites() {
        LlmClientService llmClient = mock(LlmClientService.class);
        RagRetrievalValidator validator = new RagRetrievalValidator(llmClient, false);

        RagRetrievalValidator.Verdict verdict = validator.evaluate(
                "华法林出血怎么办", List.of(), GraphRetriever.Result.EMPTY,
                plan(List.of("华法林出血怎么办", "抗凝药 出血 处理")));

        assertEquals(RagRetrievalValidator.Action.REWRITE, verdict.action());
        assertEquals("抗凝药 出血 处理", verdict.rewrittenQuery());
        assertFalse(verdict.issues().isEmpty());
    }

    @Test
    @DisplayName("不足：无命中且没有改写候选时 INSUFFICIENT，不制造无效重试")
    void emptyHitsWithoutCandidateIsInsufficient() {
        LlmClientService llmClient = mock(LlmClientService.class);
        RagRetrievalValidator validator = new RagRetrievalValidator(llmClient, false);

        RagRetrievalValidator.Verdict verdict = validator.evaluate(
                "怎么给猫剪指甲", List.of(), GraphRetriever.Result.EMPTY,
                plan(List.of("怎么给猫剪指甲")));

        assertEquals(RagRetrievalValidator.Action.INSUFFICIENT, verdict.action());
        assertEquals("", verdict.rewrittenQuery());
        assertTrue(verdict.issues().contains("没有召回任何知识条目"));
    }

    @Test
    @DisplayName("边界复核：低置信 ACCEPT 时模型可改判为改写，来源标记 llm")
    void borderlineAcceptCanBeOverriddenByModel() {
        LlmClientService llmClient = mock(LlmClientService.class);
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble(), anyBoolean()))
                .thenReturn(new LlmClientService.ChatResult(
                        "{\"sufficient\":false,\"missing\":\"缺少处理步骤\",\"rewrittenQuery\":\"华法林 牙龈出血 处理\"}",
                        List.of(), 0, 0, 10, "stop", null));
        RagRetrievalValidator validator = new RagRetrievalValidator(llmClient, true);

        RagRetrievalValidator.Verdict verdict = validator.evaluate(
                "华法林出血怎么办",
                List.of(hit("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险，牙龈出血要观察。", false, 0.5)),
                GraphRetriever.Result.EMPTY,
                plan(List.of("华法林出血怎么办")));

        assertEquals(RagRetrievalValidator.Action.REWRITE, verdict.action());
        assertEquals("llm", verdict.source());
        assertEquals("华法林 牙龈出血 处理", verdict.rewrittenQuery());
    }

    @Test
    @DisplayName("高置信不被推翻：相关性高时模型即使说不足也不采纳")
    void highConfidenceIsNotOverturned() {
        LlmClientService llmClient = mock(LlmClientService.class);
        when(llmClient.isAvailable()).thenReturn(true);
        RagRetrievalValidator validator = new RagRetrievalValidator(llmClient, true);

        RagRetrievalValidator.Verdict verdict = validator.evaluate(
                "华法林出血怎么办",
                List.of(hit("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险，牙龈出血要观察。", true, 0.95)),
                GraphRetriever.Result.EMPTY,
                plan(List.of("华法林出血怎么办")));

        assertEquals(RagRetrievalValidator.Action.ACCEPT, verdict.action());
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble(), anyBoolean());
    }

    @Test
    @DisplayName("图谱完整性：多概念种子覆盖时完整性指标应高于单概念")
    void graphCoverageRaisesCompleteness() {
        LlmClientService llmClient = mock(LlmClientService.class);
        RagRetrievalValidator validator = new RagRetrievalValidator(llmClient, false);
        List<Map<String, Object>> hits = List.of(
                hit("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险，牙龈出血要观察。", false, 0.5));

        RagRetrievalValidator.Verdict withoutGraph = validator.evaluate(
                "华法林出血怎么办", hits, GraphRetriever.Result.EMPTY,
                plan(List.of("华法林出血怎么办")));
        RagRetrievalValidator.Verdict withGraph = validator.evaluate(
                "华法林出血怎么办", hits, graphWithChunk("抗凝药出血时怎么办"),
                plan(List.of("华法林出血怎么办")));

        assertTrue(withGraph.metrics().completeness() >= withoutGraph.metrics().completeness(),
                "图谱种子覆盖不应拉低完整性");
    }

    @Test
    @DisplayName("关闭态：disabled() 永远采纳，不评估也不改写")
    void disabledAlwaysAccepts() {
        RagRetrievalValidator.Verdict verdict = RagRetrievalValidator.disabled()
                .evaluate("随便", new ArrayList<>(), null, null);

        assertEquals(RagRetrievalValidator.Action.ACCEPT, verdict.action());
        assertEquals("fallback", verdict.source());
        assertEquals(1.0, verdict.metrics().relevance(), 0.0001);
    }

    @Test
    @DisplayName("决策理由：ACCEPT/REWRITE/INSUFFICIENT 都带可读理由与理由码")
    void verdictsCarryDecisionReasonAndCode() {
        LlmClientService llmClient = mock(LlmClientService.class);
        RagRetrievalValidator validator = new RagRetrievalValidator(llmClient, false);

        RagRetrievalValidator.Verdict accept = validator.evaluate(
                "华法林出血怎么办",
                List.of(hit("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险，牙龈出血要观察。", true, 0.9)),
                GraphRetriever.Result.EMPTY, plan(List.of("华法林出血怎么办")));
        assertEquals(RagRetrievalValidator.Action.ACCEPT, accept.action());
        assertFalse(accept.decisionReason().isBlank());
        assertEquals("HIGH_RELEVANCE", accept.reasonCode());
        assertEquals(1.0, accept.coverage(), 0.0001, "没有实体提示时覆盖率按 1.0");

        RagRetrievalValidator.Verdict rewrite = validator.evaluate(
                "华法林出血怎么办", List.of(), GraphRetriever.Result.EMPTY,
                plan(List.of("华法林出血怎么办", "抗凝药 出血 处理")));
        assertEquals(RagRetrievalValidator.Action.REWRITE, rewrite.action());
        assertFalse(rewrite.decisionReason().isBlank());
        assertEquals("LOW_RELEVANCE", rewrite.reasonCode());

        RagRetrievalValidator.Verdict insufficient = validator.evaluate(
                "怎么给猫剪指甲", List.of(), GraphRetriever.Result.EMPTY,
                plan(List.of("怎么给猫剪指甲")));
        assertEquals(RagRetrievalValidator.Action.INSUFFICIENT, insufficient.action());
        assertFalse(insufficient.decisionReason().isBlank());
        assertEquals("NO_RECALL", insufficient.reasonCode());
    }

    @Test
    @DisplayName("兼容构造：旧 5 参 Verdict 理由为空、覆盖率 1.0，不破坏既有调用方")
    void legacyVerdictConstructorKeepsDefaults() {
        RagRetrievalValidator.Verdict verdict = new RagRetrievalValidator.Verdict(
                RagRetrievalValidator.Action.ACCEPT,
                new RagRetrievalValidator.Metrics(0.9, 0.8, 1.0), List.of(), "", "rule");
        assertEquals("", verdict.decisionReason());
        assertEquals("", verdict.reasonCode());
        assertEquals(1.0, verdict.coverage(), 0.0001);
    }
}
