package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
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
 * 边界与异常场景验证：极端输入、极端数据、依赖故障、临界值。
 * <p>
 * 每个用例都对应一条必须成立的系统行为，例如「向量库挂了要降级而不是报错」
 * 「相似度刚好等于阈值要召回、差一点要放弃」「没有命中就不能调用模型」。
 */
class RagBoundaryTest {

    private static final int DEFAULT_TOP_N = 4;

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private KnowledgeVectorStore vectorStore;
    private AgentReasoningVerifier verifier;
    private RagAnswerService service;

    @BeforeEach
    void setUp() {
        knowledge = mock(CareKnowledgeService.class);
        llmClient = mock(LlmClientService.class);
        vectorStore = mock(KnowledgeVectorStore.class);
        verifier = mock(AgentReasoningVerifier.class);
        service = new RagAnswerService(knowledge, llmClient, vectorStore, verifier, new RagMetrics());
    }

    private static Map<String, Object> hit(String title, String content, boolean exact) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", content);
        hit.put("score", exact ? 90 : 50);
        hit.put("semantic", 80);
        hit.put("category", "用药安全");
        hit.put("source", "《来源》");
        hit.put("issuer", "机构");
        hit.put("reviewedAt", "2026-10-20");
        hit.put("evidenceLevel", "B");
        hit.put("tags", List.of());
        hit.put("stale", false);
        hit.put("exact", exact);
        return hit;
    }

    private static KnowledgeChunk chunk(String title) {
        return new KnowledgeChunk(title, title, title + "的正文", "", "《来源》", "机构",
                "2026-10-20", List.of(), "B");
    }

    /** 向量召回的一条命中：父条目回填全文，子块字段默认按正文计 */
    private static KnowledgeVectorStore.RetrievedChunk retrieved(String title, double score) {
        return retrieved(title, score, RagChildChunk.FIELD_BODY);
    }

    private static KnowledgeVectorStore.RetrievedChunk retrieved(String title, double score, String field) {
        KnowledgeChunk parent = chunk(title);
        KnowledgeChunk child = new KnowledgeChunk(parent.key() + "#" + field, title,
                parent.content(), "", parent.source(), parent.issuer(), parent.reviewedAt(),
                parent.tags(), parent.evidenceLevel());
        return new KnowledgeVectorStore.RetrievedChunk(parent, child, score, parent.key(), field);
    }

    private void stubKeyword(String question, List<Map<String, Object>> hits) {
        when(knowledge.search(org.mockito.ArgumentMatchers.eq(question), anyInt(), anyString(),
                isNull(), isNull(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(hits);
    }

    /** 检索层已把“原话 + 归一化文本”合并成一次向量化，这里桩住那一次的结果 */
    private void stubQueryVectors() {
        when(knowledge.embedQuery(anyString())).thenReturn(
                new CareKnowledgeService.QueryVectors(new double[]{1.0, 0.0}, new double[]{1.0, 0.0}));
    }

    private void enableVectorSearch() {
        when(llmClient.embeddingAvailable()).thenReturn(true);
        when(llmClient.embed(anyList())).thenReturn(List.of(List.of(1.0, 0.0)));
        stubQueryVectors();
        when(vectorStore.ready()).thenReturn(true);
    }

    // ---------- 极端输入 ----------

    @Test
    @DisplayName("空输入：null、空串、纯空白都直接返回未收录，不检索也不调用模型")
    void emptyQueriesShortCircuit() {
        for (String query : java.util.Arrays.asList(null, "", "   ", "\t\n")) {
            RagAnswerService.RagAnswer answer = service.answer(query, null, null);
            assertEquals("unknown", answer.tier());
            assertTrue(answer.answer().contains("知识库未收录"), answer.answer());
        }
        verify(knowledge, never()).search(anyString(), anyInt(), anyString(), any(), any(),
                any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble());
    }

    @Test
    @DisplayName("超长查询：1 万字符不抛异常，无命中时仍给出未收录")
    void extremelyLongQueryIsTolerated() {
        String longQuery = "二甲双胍".repeat(2500);
        stubKeyword(longQuery, List.of());

        RagAnswerService.RagAnswer answer = service.answer(longQuery, null, null);

        assertNotNull(answer.answer());
        assertEquals("unknown", answer.tier());
        assertTrue(answer.latencyMs() >= 0);
    }

    @Test
    @DisplayName("纯标点查询：归一化后为空，不检索也不调用模型")
    void punctuationOnlyQueryIsUnknown() {
        stubKeyword("！！！？？？", List.of());

        RagAnswerService.RagAnswer answer = service.answer("！！！？？？", null, null);

        // 规划器的规则分支把“归一化后不足 4 字且未命中词表”判为无检索价值，直接回引导语
        assertEquals("chat", answer.tier());
        assertFalse(answer.fromLlm());
        verify(knowledge, never()).search(anyString(), anyInt(), anyString(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    @DisplayName("歧义查询：只有弱相关命中时标记 related，并保留溯源供人工核对")
    void ambiguousQueryIsMarkedRelated() {
        stubKeyword("老人不舒服怎么办", List.of(hit("噎食与海姆立克急救", "立即施救。", false)));
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult("存在多种可能，请结合症状判断。",
                        List.of(), 0, 0, 80, "stop", null));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(true, List.of(), null));

        RagAnswerService.RagAnswer answer = service.answer("老人不舒服怎么办", null, null);

        assertEquals("related", answer.tier());
        assertTrue(answer.grounded());
        assertEquals(1, answer.citations().size());
        assertTrue(answer.answer().contains("参考来源"), answer.answer());
    }

    // ---------- 极端数据 ----------

    @Test
    @DisplayName("重复文档：同一标题在向量与关键词两路都命中，只标注一次来源")
    void duplicateHitsAreDeduplicated() {
        enableVectorSearch();
        when(vectorStore.searchDetailed(any(), anyInt())).thenReturn(List.of(
                retrieved("漏服了怎么办", 0.92)));
        stubKeyword("漏服了怎么办", List.of(hit("漏服了怎么办", "按医嘱补服。", true)));
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        assertEquals(1, answer.chunks(), "同一标题只能占一个上下文槽位");
        assertEquals(1, answer.citations().size());
        String footer = answer.answer().substring(answer.answer().indexOf("参考来源："));
        assertEquals(1, countOccurrences(footer, "《漏服了怎么办》"),
                "参考来源重复标注会让家属以为有多份依据：" + answer.answer());
    }

    @Test
    @DisplayName("矛盾文档：两条资料结论不一致时，两条都保留并各自标注来源")
    void contradictoryDocsAreBothCited() {
        stubKeyword("华法林出血怎么办", List.of(
                hit("抗凝药出血时怎么办", "少量牙龈出血可观察。", true),
                hit("华法林等抗凝药注意", "任何出血都需立即就医。", false)));
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("华法林出血怎么办", null, null);

        assertEquals(2, answer.citations().size(), "矛盾资料不能被悄悄合并成一条");
        assertTrue(answer.answer().contains("抗凝药出血时怎么办"));
        assertTrue(answer.answer().contains("华法林等抗凝药注意"));
    }

    @Test
    @DisplayName("零匹配：知识库无任何相关条目时拒答，幻觉率不升")
    void zeroMatchRefuses() {
        stubKeyword("怎么给猫剪指甲", List.of());

        RagAnswerService.RagAnswer answer = service.answer("怎么给猫剪指甲", null, null);

        assertEquals("unknown", answer.tier());
        assertTrue(answer.answer().contains("知识库未收录"));
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble());
    }

    // ---------- 异常场景 ----------

    @Test
    @DisplayName("向量库连接中断（ready 抛错）：降级关键词召回，问答不失败")
    void vectorStoreReadyFailureDegradesToKeyword() {
        when(llmClient.embeddingAvailable()).thenReturn(true);
        when(llmClient.embed(anyList())).thenReturn(List.of(List.of(1.0, 0.0)));
        stubQueryVectors();
        when(vectorStore.ready()).thenThrow(new IllegalStateException("connection reset"));
        stubKeyword("漏服了怎么办", List.of(hit("漏服了怎么办", "按医嘱补服。", true)));
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        assertEquals("precise", answer.tier());
        assertTrue(answer.answer().contains("参考来源"), answer.answer());
    }

    @Test
    @DisplayName("向量检索中途失败（search 抛错）：同样降级，不把异常抛给用户")
    void vectorSearchFailureDegradesToKeyword() {
        enableVectorSearch();
        when(vectorStore.searchDetailed(any(), anyInt())).thenThrow(new IllegalStateException("index corrupt"));
        stubKeyword("漏服了怎么办", List.of(hit("漏服了怎么办", "按医嘱补服。", true)));
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        assertTrue(answer.answer().contains("按医嘱补服"), answer.answer());
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble());
    }

    @Test
    @DisplayName("嵌入服务失败：本次查询退回关键词召回")
    void embeddingFailureDegradesToKeyword() {
        // 向量化失败在 CareKnowledgeService.embedQuery 内部被吞成 null，编排层应直接降级为关键词
        when(knowledge.embedQuery(anyString())).thenReturn(null);
        stubKeyword("漏服了怎么办", List.of(hit("漏服了怎么办", "按医嘱补服。", true)));
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        assertTrue(answer.answer().contains("按医嘱补服"), answer.answer());
        verify(vectorStore, never()).searchDetailed(any(), anyInt());
    }

    @Test
    @DisplayName("大模型超时：退回知识库原文要点，答复仍有依据、有来源")
    void llmTimeoutFallsBackToTemplate() {
        stubKeyword("漏服了怎么办", List.of(hit("漏服了怎么办", "按医嘱补服，不要自行加量。", true)));
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenThrow(new RuntimeException("Read timed out"));

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        assertFalse(answer.fromLlm());
        assertTrue(answer.grounded());
        assertTrue(answer.answer().startsWith("知识库条目《漏服了怎么办》"), answer.answer());
        assertTrue(answer.answer().contains("参考来源"), answer.answer());
    }

    // ---------- 临界值 ----------

    @Test
    @DisplayName("TopK 临界：命中数少于 TopN 时全部返回，不做空位填充")
    void fewerHitsThanTopN() {
        stubKeyword("漏服了怎么办", List.of(
                hit("漏服了怎么办", "按医嘱补服。", true),
                hit("漏服后不要自行加量", "不要加倍。", false)));
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        assertEquals(2, answer.chunks());
        assertEquals(2, answer.citations().size());
    }

    @Test
    @DisplayName("TopK 临界：命中数超过 TopN 时只取前 TopN 条")
    void moreHitsThanTopNAreCapped() {
        List<Map<String, Object>> hits = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            hits.add(hit("条目" + i, "正文" + i, i == 0));
        }
        stubKeyword("漏服了怎么办", hits);
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        assertEquals(DEFAULT_TOP_N, answer.chunks(), "上下文最多 " + DEFAULT_TOP_N + " 条");
        assertEquals(DEFAULT_TOP_N, answer.citations().size());
    }

    @Test
    @DisplayName("相似度临界：恰好 0.25 召回，0.2499 丢弃（阈值含边界的口径要固定）")
    void similarityThresholdBoundary() {
        enableVectorSearch();
        when(vectorStore.searchDetailed(any(), anyInt())).thenReturn(List.of(
                retrieved("边界内条目", 0.25),
                retrieved("边界外条目", 0.2499)));
        stubKeyword("边界测试", List.of());
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("边界测试", null, null);

        assertEquals(1, answer.chunks());
        assertEquals("边界内条目", answer.citations().get(0).get("title"));
    }

    @Test
    @DisplayName("临界：向量命中数与 TopN 完全相等时全部保留，无重复无丢失")
    void exactlyTopNVectors() {
        enableVectorSearch();
        List<KnowledgeVectorStore.RetrievedChunk> scored = new ArrayList<>();
        for (int i = 0; i < DEFAULT_TOP_N; i++) {
            scored.add(retrieved("向量条目" + i, 0.9 - i * 0.1));
        }
        when(vectorStore.searchDetailed(any(), anyInt())).thenReturn(scored);
        stubKeyword("向量测试", List.of());
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("向量测试", null, null);

        assertEquals(DEFAULT_TOP_N, answer.chunks());
        assertEquals(DEFAULT_TOP_N, answer.citations().size());
    }

    @Test
    @DisplayName("低相似度：向量命中全部低于阈值时按无命中处理，绝不调用模型")
    void allBelowThresholdIsUnknown() {
        enableVectorSearch();
        when(vectorStore.searchDetailed(any(), anyInt())).thenReturn(List.of(
                retrieved("弱相关一", 0.24),
                retrieved("弱相关二", 0.20),
                retrieved("弱相关三", 0.10)));
        stubKeyword("完全无关的问题", List.of());

        RagAnswerService.RagAnswer answer = service.answer("完全无关的问题", null, null);

        assertEquals("unknown", answer.tier());
        assertEquals(0, answer.chunks());
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble());
    }

    @Test
    @DisplayName("依赖缺失：向量索引未就绪时只走关键词召回，不访问向量库")
    void vectorNotReadyFallsBackToKeyword() {
        when(llmClient.embeddingAvailable()).thenReturn(true);
        when(llmClient.embed(anyList())).thenReturn(List.of(List.of(1.0, 0.0)));
        stubQueryVectors();
        when(vectorStore.ready()).thenReturn(false);
        stubKeyword("漏服了怎么办", List.of(hit("漏服了怎么办", "按医嘱补服。", true)));
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        assertEquals("precise", answer.tier());
        verify(vectorStore, never()).searchDetailed(any(), anyInt());
    }

    @Test
    @DisplayName("超长文本：单条资料超过上下文预算时被截断，不会撑爆提示词")
    void oversizedContextIsTruncated() {
        String longContent = "固定说明。".repeat(600);
        stubKeyword("超长资料", List.of(hit("超长条目", longContent, true)));
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult("按资料执行。", List.of(), 0, 0, 60,
                        "stop", null));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(true, List.of(), null));

        service.answer("超长资料", null, null);

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClient).chat(captor.capture(), anyList(), anyDouble());
        String user = String.valueOf(captor.getValue().get(1).get("content"));

        assertTrue(user.length() < 2700, "上下文超出字符预算：" + user.length());
        assertTrue(user.contains("…"), "截断处应有省略标记，避免模型把半句当完整结论");
    }

    @Test
    @DisplayName("超长答案：模型输出超过 400 字时按句截断，不把长文直接下发")
    void oversizedAnswerIsClamped() {
        stubKeyword("漏服了怎么办", List.of(hit("漏服了怎么办", "按医嘱补服。", true)));
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult("第一句说明。".repeat(200),
                        List.of(), 0, 0, 60, "stop", null));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(true, List.of(), null));

        RagAnswerService.RagAnswer answer = service.answer("漏服了怎么办", null, null);

        String body = answer.answer().substring(0, answer.answer().indexOf("\n\n参考来源"));
        assertTrue(body.length() <= 401, "答案正文超过 400 字：" + body.length());
        assertTrue(body.endsWith("。"), "应在句末截断，而不是切在半句：" + body.substring(body.length() - 10));
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        int index = text.indexOf(token);
        while (index >= 0) {
            count++;
            index = text.indexOf(token, index + token.length());
        }
        return count;
    }
}