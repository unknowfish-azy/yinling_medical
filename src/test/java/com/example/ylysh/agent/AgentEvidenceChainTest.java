package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 证据链：工具步骤、知识引用与校验结论的汇总契约。
 * 该结构会随 SSE {@code evidence} 事件下发，字段缺失会让前端证据面板空白。
 */
class AgentEvidenceChainTest {

    @Test
    @DisplayName("汇总工具步骤、知识引用与数字校验结论")
    void shouldSummarizeToolsCitationsAndVerification() {
        List<Map<String, Object>> steps = List.of(
                step("knowledge.search", "用药护理知识库", "success"),
                step("record.adherence", "依从率", "success"),
                step("knowledge.search", "用药护理知识库", "success"));

        Map<String, Object> knowledgeResult = new LinkedHashMap<>();
        knowledgeResult.put("tool", "knowledge.search");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("citations", List.of(
                citation("卒中后康复什么时候开始", "《中国脑卒中康复治疗指南》", "中华医学会神经病学分会", "2026-12-03"),
                citation("卒中后肢体功能训练怎么做", "《中国脑卒中康复治疗指南》", "中华医学会神经病学分会", "2026-12-03"),
                citation("卒中后康复什么时候开始", "重复条目应去重", "机构", "2026-12-03")));
        knowledgeResult.put("data", data);
        knowledgeResult.put(AgentEvidence.KEY, new AgentEvidence.Evidence(
                "KNOWLEDGE", "2026-12-03 10:00:00", 12, "medium", false));

        GroundingGuard.Check check = new GroundingGuard.Check(
                true, 3, List.of(), List.of(), 2, 180);

        Map<String, Object> chain = AgentEvidenceChain.build(steps, List.of(knowledgeResult), check);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) chain.get("tools");
        assertEquals(2, tools.size(), "同一工具多次调用只保留一条");
        assertEquals("knowledge.search", tools.get(0).get("name"));
        assertEquals("success", tools.get(0).get("status"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> citations = (List<Map<String, Object>>) chain.get("citations");
        assertEquals(2, citations.size(), "引用应按标题去重");
        assertEquals("卒中后康复什么时候开始", citations.get(0).get("title"));

        @SuppressWarnings("unchecked")
        Map<String, Object> verification = (Map<String, Object>) chain.get("verification");
        assertEquals(true, verification.get("passed"));
        assertTrue(((List<?>) verification.get("checks")).contains("grounding"));
        assertTrue(((List<?>) verification.get("checks")).contains("fact-attribution"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sources = (List<Map<String, Object>>) chain.get("sources");
        assertEquals(1, sources.size());
        assertEquals("KNOWLEDGE", sources.get(0).get("source"));

        assertTrue(String.valueOf(chain.get("note")).contains("不含模型原始思维链"));
    }

    @Test
    @DisplayName("空输入返回结构完整的空证据，不抛异常")
    void shouldHandleEmptyInput() {
        Map<String, Object> chain = AgentEvidenceChain.build(null, null, null);

        assertEquals(List.of(), chain.get("tools"));
        assertEquals(List.of(), chain.get("citations"));
        assertEquals(List.of(), chain.get("sources"));
        @SuppressWarnings("unchecked")
        Map<String, Object> verification = (Map<String, Object>) chain.get("verification");
        assertEquals(true, verification.get("passed"));
        assertEquals(100.0, verification.get("groundedRate"));
    }

    @Test
    @DisplayName("缓存命中：优先复用缓存中的完整证据链")
    void shouldPreferCachedEvidence() {
        Map<String, Object> cached = Map.of(
                "tools", List.of(Map.of("name", "knowledge.search", "status", "success")),
                "citations", List.of(Map.of("title", "夜间按了呼救怎么办")),
                "verification", Map.of("passed", true));

        Map<String, Object> chain = AgentEvidenceChain.forCached(
                List.of("record.adherence"), cached);

        assertEquals(cached, chain);
    }

    @Test
    @DisplayName("旧缓存无证据：把本轮计划工具标成 cached 后补发 evidence")
    void shouldFallbackToCachedTools() {
        Map<String, Object> chain = AgentEvidenceChain.forCached(
                List.of("knowledge.search", "record.adherence"), Map.of());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) chain.get("tools");
        assertEquals(2, tools.size());
        assertEquals("knowledge.search", tools.get(0).get("name"));
        assertEquals("cached", tools.get(0).get("status"));
        assertEquals(List.of(), chain.get("citations"));
        @SuppressWarnings("unchecked")
        Map<String, Object> verification = (Map<String, Object>) chain.get("verification");
        assertEquals(true, verification.get("passed"));
    }

    @Test
    @DisplayName("证据链汇总最高证据等级与各等级数量")
    void shouldSummarizeEvidenceLevels() {
        Map<String, Object> knowledgeResult = new LinkedHashMap<>();
        knowledgeResult.put("tool", "knowledge.search");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("citations", List.of(
                citation("官方指南条目", "《A指南》", "中华医学会", "2026-12-03", "A"),
                citation("已复核科普条目", "公开教材", "社区", "2026-12-03", "B"),
                citation("待复核条目", "未知", "未知", "", "C")));
        knowledgeResult.put("data", data);

        Map<String, Object> chain = AgentEvidenceChain.build(
                List.of(step("knowledge.search", "知识库", "success")),
                List.of(knowledgeResult),
                new GroundingGuard.Check(true, 2, List.of(), List.of(), 0, 100));

        @SuppressWarnings("unchecked")
        Map<String, Object> verification = (Map<String, Object>) chain.get("verification");
        assertEquals("A", verification.get("evidenceLevel"));
        @SuppressWarnings("unchecked")
        Map<String, Integer> levels = (Map<String, Integer>) verification.get("evidenceLevels");
        assertEquals(1, levels.get("A"));
        assertEquals(1, levels.get("B"));
        assertEquals(1, levels.get("C"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> citations = (List<Map<String, Object>>) chain.get("citations");
        assertEquals("A", citations.get(0).get("evidenceLevel"));
    }

    @Test
    @DisplayName("知识引用最多保留 5 条，且不把失败工具标成成功")
    void shouldCapCitations() {
        Map<String, Object> knowledgeResult = new LinkedHashMap<>();
        knowledgeResult.put("tool", "knowledge.search");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("citations", List.of(
                citation("t1", "s", "i", "2026-12-03"),
                citation("t2", "s", "i", "2026-12-03"),
                citation("t3", "s", "i", "2026-12-03"),
                citation("t4", "s", "i", "2026-12-03"),
                citation("t5", "s", "i", "2026-12-03"),
                citation("t6", "s", "i", "2026-12-03")));
        knowledgeResult.put("data", data);

        Map<String, Object> chain = AgentEvidenceChain.build(
                List.of(step("knowledge.search", "知识库", "failed")),
                List.of(knowledgeResult),
                new GroundingGuard.Check(false, 2, List.of("95"), List.of(), 0, 100));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> citations = (List<Map<String, Object>>) chain.get("citations");
        assertEquals(AgentEvidenceChain.MAX_CITATIONS, citations.size());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) chain.get("tools");
        assertEquals("failed", tools.get(0).get("status"));

        @SuppressWarnings("unchecked")
        Map<String, Object> verification = (Map<String, Object>) chain.get("verification");
        assertFalse((Boolean) verification.get("passed"));
        assertEquals(1, verification.get("ungrounded"));
    }

    private Map<String, Object> step(String tool, String title, String status) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("tool", tool);
        step.put("title", title);
        step.put("status", status);
        return step;
    }

    private Map<String, Object> citation(String title, String source, String issuer, String reviewedAt) {
        Map<String, Object> citation = new LinkedHashMap<>();
        citation.put("title", title);
        citation.put("source", source);
        citation.put("issuer", issuer);
        citation.put("reviewedAt", reviewedAt);
        citation.put("stale", false);
        return citation;
    }

    private Map<String, Object> citation(String title, String source, String issuer,
                                         String reviewedAt, String evidenceLevel) {
        Map<String, Object> citation = citation(title, source, issuer, reviewedAt);
        citation.put("evidenceLevel", evidenceLevel);
        return citation;
    }
}