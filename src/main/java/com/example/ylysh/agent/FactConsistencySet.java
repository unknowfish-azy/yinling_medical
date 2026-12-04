package com.example.ylysh.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 答案事实一致性标注集与离线评测。
 * <p>
 * 用同一份 {@code evaluation/fact-consistency-set.json} 同时服务两处：
 * 单元测试锁门槛、评测接口出指标。这样"文档里写的指标"和"回归里跑的东西"永远是同一套，
 * 不会出现两套口径各说各话。
 * <p>
 * 标注集里刻意放了 6 条错答（{@code expected=fail}）：错答判通过是本评测唯一的红线，
 * 所以漏判率必须为 0；错答之外还放了 5 条"数字没有指标归属"的答复，
 * 期望是 {@code review}——宁可多让一个人看一眼，也不要假装它是事实一致。
 */
public final class FactConsistencySet {

    /** 标注集版本：增删用例或修改期望时递增 */
    public static final String VERSION = "1.0";

    private static final String RESOURCE = "evaluation/fact-consistency-set.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private FactConsistencySet() {
    }

    /** 一条标注用例 */
    public static class Case {
        public String id;
        public String category;
        public Map<String, Object> facts = new LinkedHashMap<>();
        public String answer;
        public String expected;
        public String note;
    }

    public static List<Case> load() {
        try (InputStream in = FactConsistencySet.class.getClassLoader().getResourceAsStream(RESOURCE)) {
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
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Case one : cases) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", one.id);
            row.put("answer", one.answer);
            row.put("facts", one.facts);
            row.put("expected", one.expected);
            rows.add(row);
        }
        Map<String, Object> data = new LinkedHashMap<>(FactConsistencyScorer.evaluate(rows));
        data.put("version", VERSION);
        data.put("scope", "规则级事实一致性：只核对数字与结构化事实是否对得上，不理解语义，"
                + "不判断医学正确性；漏判率是红线，复核率（review）是人工成本");
        data.put("thresholds", Map.of(
                "missRate", "必须为 0：错答不能被判通过",
                "falseAlarmRate", "≤ 0.10：正确答复被误判为失败的比例",
                "avgTraceRate", "≥ 0.90：数字平均能落回事实的比例"));
        return data;
    }
}
