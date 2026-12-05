package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 证据链：把本轮「查了什么、引用了哪条知识、数字校验过没过」整理成可展示、可审计的结构。
 * <p>
 * 与 {@link AgentEvidence} 的分工：
 * <ul>
 *   <li>{@code AgentEvidence} 挂在单个工具结果上，回答"这条数据从哪来"；</li>
 *   <li>本类汇总整轮问答，回答"这版答复凭什么"。</li>
 * </ul>
 * 只输出工具步骤、知识引用和校验结论，不输出模型原始思维链。
 */
public final class AgentEvidenceChain {

    /** 单轮最多展示的知识引用条数，避免证据面板被长列表淹没 */
    public static final int MAX_CITATIONS = 5;

    private static final String KNOWLEDGE_TOOL = "knowledge.search";
    private static final String NOTE = "仅展示可核验依据，不含模型原始思维链";

    private AgentEvidenceChain() {
    }

    /** 汇总本轮证据链；任何入参为空都返回结构完整的空证据，不抛异常 */
    public static Map<String, Object> build(List<Map<String, Object>> steps,
                                            List<Map<String, Object>> results,
                                            GroundingGuard.Check check) {
        return build(steps, results, check, AnswerRelevanceGuard.skip());
    }

    /** 带相关性校验的证据链：数字校验 + 答复是否答到点上 */
    public static Map<String, Object> build(List<Map<String, Object>> steps,
                                            List<Map<String, Object>> results,
                                            GroundingGuard.Check check,
                                            AnswerRelevanceGuard.Verdict relevance) {
        return build(steps, results, check, relevance, AnswerSafetyGuard.skip());
    }

    /** 带相关性 + 用药安全校验的证据链 */
    public static Map<String, Object> build(List<Map<String, Object>> steps,
                                            List<Map<String, Object>> results,
                                            GroundingGuard.Check check,
                                            AnswerRelevanceGuard.Verdict relevance,
                                            AnswerSafetyGuard.Verdict safety) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tools", tools(steps));
        data.put("citations", citations(results));
        data.put("sources", AgentEvidence.summarize(results));
        data.put("verification", verification(check, relevance, safety, results));
        data.put("note", NOTE);
        return data;
    }

    /**
     * 缓存命中时的证据链：优先复用写入缓存时的完整证据；旧缓存没有证据时，
     * 至少把本轮计划工具标成 cached 上报，避免前端证据面板完全空白。
     */
    public static Map<String, Object> forCached(List<String> tools,
                                                Map<String, Object> cachedEvidence) {
        if (cachedEvidence != null && !cachedEvidence.isEmpty()) {
            return cachedEvidence;
        }
        List<Map<String, Object>> steps = new ArrayList<>();
        if (tools != null) {
            for (String tool : tools) {
                if (tool == null || tool.isBlank()) {
                    continue;
                }
                Map<String, Object> step = new LinkedHashMap<>();
                step.put("tool", tool);
                step.put("title", "");
                step.put("status", "cached");
                steps.add(step);
            }
        }
        return build(steps, List.of(), null);
    }

    private static List<Map<String, Object>> tools(List<Map<String, Object>> steps) {
        if (steps == null || steps.isEmpty()) {
            return List.of();
        }
        Map<String, Map<String, Object>> byTool = new LinkedHashMap<>();
        for (Map<String, Object> step : steps) {
            if (step == null) {
                continue;
            }
            String tool = string(step.get("tool"));
            if (tool.isBlank()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", tool);
            row.put("title", string(step.get("title")));
            row.put("status", string(step.get("status")));
            byTool.put(tool, row);
        }
        return new ArrayList<>(byTool.values());
    }

    private static List<Map<String, Object>> citations(List<Map<String, Object>> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        Map<String, Map<String, Object>> byTitle = new LinkedHashMap<>();
        for (Map<String, Object> result : results) {
            if (result == null || !KNOWLEDGE_TOOL.equals(string(result.get("tool")))) {
                continue;
            }
            if (!(result.get("data") instanceof Map<?, ?> data)) {
                continue;
            }
            if (!(data.get("citations") instanceof List<?> rows)) {
                continue;
            }
            for (Object item : rows) {
                if (!(item instanceof Map<?, ?> citation)) {
                    continue;
                }
                String title = string(citation.get("title"));
                if (title.isBlank() || byTitle.containsKey(title)) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("title", title);
                row.put("source", string(citation.get("source")));
                row.put("issuer", string(citation.get("issuer")));
                row.put("reviewedAt", string(citation.get("reviewedAt")));
                row.put("stale", Boolean.TRUE.equals(citation.get("stale")));
                row.put("evidenceLevel", string(citation.get("evidenceLevel")));
                byTitle.put(title, row);
                if (byTitle.size() >= MAX_CITATIONS) {
                    return new ArrayList<>(byTitle.values());
                }
            }
        }
        return new ArrayList<>(byTitle.values());
    }

    private static Map<String, Object> verification(GroundingGuard.Check check,
                                                    AnswerRelevanceGuard.Verdict relevance,
                                                    AnswerSafetyGuard.Verdict safety,
                                                    List<Map<String, Object>> results) {
        Map<String, Object> data = new LinkedHashMap<>();
        boolean grounded = check == null || check.grounded();
        boolean onTopic = relevance == null || relevance.onTopic();
        boolean safe = safety == null || safety.safe();
        data.put("passed", grounded && onTopic && safe);
        List<String> checks = new ArrayList<>();
        checks.add("grounding");
        if (check != null && check.attributed() > 0) {
            checks.add("fact-attribution");
        }
        checks.add("answer-relevance");
        checks.add("answer-safety");
        data.put("checks", checks);
        data.put("groundedRate", check == null ? 100.0 : check.groundedRate());
        data.put("checked", check == null ? 0 : check.checked());
        data.put("misattributed", check == null ? 0 : check.misattributed().size());
        data.put("ungrounded", check == null ? 0 : check.ungrounded().size());
        data.put("onTopic", onTopic);
        data.put("relevanceReasons", relevance == null ? List.of() : relevance.reasons());
        data.put("safe", safe);
        data.put("safetyReasons", safety == null ? List.of() : safety.reasons());
        data.put("evidenceLevel", highestEvidenceLevel(results));
        data.put("evidenceLevels", evidenceLevelCounts(results));
        return data;
    }

    /** A > B > C；没有任何知识引用时返回空串，前端按“无证据”展示 */
    private static String highestEvidenceLevel(List<Map<String, Object>> results) {
        String highest = "";
        for (Map<String, Object> row : citations(results)) {
            String level = string(row.get("evidenceLevel"));
            if (rank(level) > rank(highest)) {
                highest = level;
            }
        }
        return highest;
    }

    private static Map<String, Integer> evidenceLevelCounts(List<Map<String, Object>> results) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("A", 0);
        counts.put("B", 0);
        counts.put("C", 0);
        for (Map<String, Object> row : citations(results)) {
            String level = string(row.get("evidenceLevel"));
            if (counts.containsKey(level)) {
                counts.put(level, counts.get(level) + 1);
            }
        }
        return counts;
    }

    private static int rank(String level) {
        return switch (level) {
            case "A" -> 3;
            case "B" -> 2;
            case "C" -> 1;
            default -> 0;
        };
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}