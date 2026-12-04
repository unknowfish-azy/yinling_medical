package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事实一致性标注集回归。
 * <p>
 * 门槛按风险排：**漏判率为 0** 是红线（把错答放行比多让一个人复核危险得多），
 * 误判率允许 10% 以内，可溯源率要求 90% 以上。
 */
class FactConsistencyBenchmarkTest {

    @Test
    @DisplayName("标注集结构合法：编号唯一、期望值合法、事实键都在词典里")
    void shouldHaveValidCases() {
        List<FactConsistencySet.Case> cases = FactConsistencySet.load();
        assertTrue(cases.size() >= 20, "标注集至少 20 条，当前 " + cases.size());
        long distinct = cases.stream().map(item -> item.id).distinct().count();
        assertEquals(cases.size(), distinct, "用例编号不能重复");
        cases.forEach(item -> {
            assertTrue(List.of("pass", "review", "fail").contains(item.expected),
                    item.id + " 的 expected 非法：" + item.expected);
            assertTrue(item.answer != null && !item.answer.isBlank(), item.id + " 缺少 answer");
            item.facts.keySet().forEach(key ->
                    assertTrue(FactConsistencyScorer.metricKeys().contains(key),
                            item.id + " 使用了未知事实字段：" + key));
        });
    }

    @Test
    @DisplayName("离线评测：错答漏判必须为 0，误判 ≤ 10%，可溯源率 ≥ 90%")
    void shouldMeetThresholds() {
        Map<String, Object> result = FactConsistencySet.evaluate();
        System.out.println("[FACT-CASE] " + result);

        double missRate = ((Number) result.get("missRate")).doubleValue();
        double falseAlarm = ((Number) result.get("falseAlarmRate")).doubleValue();
        double traceRate = ((Number) result.get("avgTraceRate")).doubleValue();

        assertEquals(0.0, missRate, 1e-9,
                "错答被判通过：这是红线，失败明细 " + result.get("failures"));
        assertTrue(falseAlarm <= 0.10,
                "正确答复被误判的比例应 ≤10%，实际 " + falseAlarm + "，" + result.get("failures"));
        assertTrue(traceRate >= 0.90,
                "数字平均可溯源率应 ≥90%，实际 " + traceRate + "，" + result.get("failures"));
    }

    @Test
    @DisplayName("错答能被指出具体指标和数值，而不是只给一个失败标记")
    void shouldExplainContradiction() {
        FactConsistencyScorer.Report report = FactConsistencyScorer.score(
                "依从率 82%，整体还不错。", Map.of("adherence", 61.5));
        assertEquals(FactConsistencyScorer.FAIL, report.verdict());
        assertEquals(1, report.contradictions().size());
        FactConsistencyScorer.Contradiction item = report.contradictions().get(0);
        assertEquals("adherence", item.metric());
        assertEquals(61.5, item.expected(), 1e-9);
        assertEquals(82.0, item.actual(), 1e-9);
        assertTrue(report.reasons().get(0).contains("61.5"));
    }

    @Test
    @DisplayName("没有数字的答复不判失败；只是无从核对")
    void shouldNotFailAnswerWithoutNumbers() {
        FactConsistencyScorer.Report report = FactConsistencyScorer.score(
                "数据已同步，暂无需要处理的异常。", Map.of("adherence", 61.5));
        assertEquals(FactConsistencyScorer.PASS, report.verdict());
        assertEquals(0, report.numbers());
    }
}
