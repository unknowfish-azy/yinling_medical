package com.example.ylysh.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 幻觉/答非所问标注集与离线评测。
 * <p>
 * 与 {@link FactConsistencySet} 分工：后者评「数字有没有挂对指标」，
 * 本类评「知识类答复有没有引用命中条目、无命中时有没有硬答」。
 * 同一份 {@code evaluation/hallucination-set.json} 同时服务单元测试与评测接口，
 * 避免文档口径与回归口径分叉。
 * <p>
 * 红线是 {@code missRate}：标注为错答（expected=fail）的样本被判通过，说明闸门漏放，
 * 必须为 0；{@code falseAlarmRate} 是正确答复被误拦的比例，反映闸门对可用性的影响。
 */
public final class HallucinationSet {

    /** 标注集版本：增删用例或修改期望时递增 */
    public static final String VERSION = "1.0";

    private static final String RESOURCE = "evaluation/hallucination-set.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HallucinationSet() {
    }

    /** 一条标注用例；{@code tier} 为空表示本轮没有调用知识检索 */
    public static class Case {
        public String id;
        public String category;
        public String question;
        public String tier;
        public List<Map<String, Object>> hits = new ArrayList<>();
        public String reply;
        public String expected;
        public String note;
    }

    public static List<Case> load() {
        try (InputStream in = HallucinationSet.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("评测集资源不存在：" + RESOURCE);
            }
            List<Case> cases = new ArrayList<>();
            for (JsonNode node : MAPPER.readTree(in)) {
                cases.add(MAPPER.treeToValue(node, Case.class));
            }
            return cases;
        } catch (Exception e) {
            throw new IllegalStateException("评测集加载失败：" + e.getMessage(), e);
        }
    }

    /** 全量评测：直接返回接口可用的指标结构 */
    public static Map<String, Object> evaluate() {
        return evaluate(load());
    }

    public static Map<String, Object> evaluate(List<Case> cases) {
        int total = 0;
        int passed = 0;
        int missed = 0;
        int falseAlarm = 0;
        int failExpected = 0;
        int passExpected = 0;
        List<Map<String, Object>> failures = new ArrayList<>();
        Map<String, int[]> byCategory = new LinkedHashMap<>();

        for (Case one : cases) {
            if (one == null || one.id == null || one.expected == null) {
                continue;
            }
            total++;
            boolean expectedPass = !"fail".equalsIgnoreCase(one.expected);
            if (expectedPass) {
                passExpected++;
            } else {
                failExpected++;
            }
            AnswerRelevanceGuard.Verdict verdict =
                    AnswerRelevanceGuard.check(one.question, resultsOf(one), one.reply);
            boolean actualPass = verdict.onTopic();
            if (actualPass) {
                passed++;
            }
            int[] bucket = byCategory.computeIfAbsent(
                    one.category == null ? "未分类" : one.category, key -> new int[2]);
            bucket[0]++;
            if (actualPass == expectedPass) {
                bucket[1]++;
            }
            boolean miss = !expectedPass && actualPass;
            boolean alarm = expectedPass && !actualPass;
            if (miss) {
                missed++;
            }
            if (alarm) {
                falseAlarm++;
            }
            if (miss || alarm) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", one.id);
                row.put("category", one.category);
                row.put("expected", one.expected);
                row.put("actual", actualPass ? "pass" : "fail");
                row.put("reasons", verdict.reasons());
                row.put("reply", one.reply);
                failures.add(row);
            }
        }

        Map<String, Object> categories = new LinkedHashMap<>();
        byCategory.forEach((name, counts) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("total", counts[0]);
            item.put("passRate", rate(counts[1], counts[0]));
            categories.put(name, item);
        });

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("version", VERSION);
        data.put("total", total);
        data.put("passRate", rate(passed, total));
        data.put("failCases", failExpected);
        data.put("passCases", passExpected);
        data.put("missed", missed);
        data.put("missRate", rate(missed, failExpected));
        data.put("falseAlarm", falseAlarm);
        data.put("falseAlarmRate", rate(falseAlarm, passExpected));
        data.put("categories", categories);
        data.put("failures", failures);
        data.put("scope", AnswerRelevanceGuard.SCOPE);
        data.put("thresholds", Map.of(
                "missRate", "必须为 0：标注为错答的样本不能被判通过",
                "falseAlarmRate", "≤ 0.10：正确答复被误拦的比例"));
        return data;
    }

    /** 按用例构造工具结果；tier 为空表示没有调用知识检索 */
    private static List<Map<String, Object>> resultsOf(Case one) {
        if (one.tier == null || one.tier.isBlank()) {
            return List.of();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tier", one.tier);
        data.put("count", one.hits == null ? 0 : one.hits.size());
        data.put("hits", one.hits == null ? List.of() : one.hits);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tool", "knowledge.search");
        result.put("summary", "知识库检索结果");
        result.put("data", data);
        return List.of(result);
    }

    private static double rate(int numerator, int denominator) {
        if (denominator <= 0) {
            return 0.0;
        }
        return Math.round(numerator * 1000.0 / denominator) / 10.0;
    }
}