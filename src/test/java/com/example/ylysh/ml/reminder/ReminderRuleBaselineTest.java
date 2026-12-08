package com.example.ylysh.ml.reminder;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 提醒响应规则基线单元测试。
 * <p>
 * 覆盖正常场景、边界场景、异常场景，并守住三条硬约束：
 * 未送达不判定、历史不足不强行判定、设备离线不背锅。
 */
class ReminderRuleBaselineTest {

    private final ReminderRuleBaseline baseline = new ReminderRuleBaseline();

    /** 构造一个"典型高风险"上下文：低响应率 + 高延迟 + 连续未响应 */
    private ReminderContext highRisk() {
        return new ReminderContext(8, 2, false, "app", true,
                240, 230, 150, 0.15, 14, 2,
                0.95, 10, false, true, "app", true, -0.4);
    }

    /** 构造一个"典型低风险"上下文：高响应率 + 低延迟 */
    private ReminderContext lowRisk() {
        return new ReminderContext(9, 3, false, "app", true,
                15, 14, 8, 0.9, 30, 0,
                0.98, 0, false, true, "app", true, 0.1);
    }

    @Test
    @DisplayName("正常场景：高风险上下文判为未响应候选，且标记 candidate_only")
    void shouldFlagHighRiskAsCandidate() {
        RuleDecision decision = baseline.evaluate(highRisk());
        assertTrue(decision.candidateOnly(), "输出必须恒为待核实候选");
        assertTrue(decision.predictedUnresponsive(), "高风险应预测未响应");
        assertEquals(RuleDecision.LEVEL_HIGH, decision.level());
        assertTrue(decision.score() >= baseline.ruleSet().threshold());
        assertFalse(decision.matchedRules().isEmpty(), "应记录命中规则");
        assertTrue(decision.note().contains("待核实候选"), "说明必须明确候选属性");
        assertTrue(decision.dataAvailability().containsKey("history"));
        assertTrue(decision.dataAvailability().containsKey("device"));
    }

    @Test
    @DisplayName("正常场景：低风险上下文不预测未响应")
    void shouldNotFlagLowRisk() {
        RuleDecision decision = baseline.evaluate(lowRisk());
        assertFalse(decision.predictedUnresponsive());
        assertEquals(RuleDecision.LEVEL_NEUTRAL, decision.level());
        assertEquals(0, decision.score());
    }

    @Test
    @DisplayName("边界场景：提醒未送达直接 neutral，不得判为未响应")
    void shouldNotJudgeWhenNotDelivered() {
        ReminderContext context = new ReminderContext(8, 2, false, "app", false,
                240, 230, 150, 0.15, 14, 2,
                0.95, 10, false, true, "app", true, -0.4);
        RuleDecision decision = baseline.evaluate(context);
        assertEquals(RuleDecision.LEVEL_NEUTRAL, decision.level());
        assertFalse(decision.predictedUnresponsive());
        assertEquals(0, decision.score());
        assertFalse(decision.dataAvailability().get("delivery"));
    }

    @Test
    @DisplayName("边界场景：历史窗口不足时行为类规则不参与评分")
    void shouldNotUseBehaviorRulesWithoutEnoughHistory() {
        ReminderContext context = new ReminderContext(8, 2, false, "app", true,
                240, 230, 150, 0.15, 3, 2,
                0.95, 10, false, true, "app", true, -0.4);
        RuleDecision decision = baseline.evaluate(context);
        assertFalse(decision.dataAvailability().get("history"));
        // 只有时段等弱信号，行为类高权重规则不得出现
        assertTrue(decision.matchedRules().stream().noneMatch(h -> "R01".equals(h.ruleId())));
        assertTrue(decision.matchedRules().stream().noneMatch(h -> "R04".equals(h.ruleId())));
        assertEquals(0, decision.score(), "白天且渠道匹配时不应有分数");
    }

    @Test
    @DisplayName("边界场景：设备离线只作数据可用性提示，不单独定性")
    void shouldNotBlameDeviceAlone() {
        ReminderContext context = new ReminderContext(14, 6, false, "app", true,
                100, 95, 60, 0.4, 14, 1,
                0.5, 2880, true, false, "app", true, 0);
        RuleDecision decision = baseline.evaluate(context);
        assertFalse(decision.dataAvailability().get("device"));
        // 设备离线仅贡献 R08，不应达到判定阈值
        assertTrue(decision.score() < baseline.ruleSet().threshold(),
                "设备离线不应单独把用户判为未响应");
        assertTrue(decision.matchedRules().stream()
                .filter(h -> "R08".equals(h.ruleId()))
                .findFirst().orElseThrow().reason().contains("人工核实"));
    }

    @Test
    @DisplayName("边界场景：分数恰好等于阈值时判定为未响应（含边界）")
    void shouldPredictAtThresholdBoundary() {
        // 构造分数恰为 0.5：R01(0.40) + R05(0.10) = 0.50，夜间 21 点；
        // 延迟/波动/连续均不触发，避免额外权重
        ReminderContext context = new ReminderContext(21, 2, false, "app", true,
                100, 90, 50, 0.15, 14, 0,
                0.95, 10, false, true, "app", true, 0);
        RuleDecision decision = baseline.evaluate(context);
        assertEquals(0.5, decision.score(), 0.0001);
        assertEquals(0.5, baseline.ruleSet().threshold(), 0.0001);
        assertTrue(decision.predictedUnresponsive(), "等于阈值应判定为未响应");
    }

    @Test
    @DisplayName("异常场景：非法输入抛出 IllegalArgumentException，不静默降级")
    void shouldRejectInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> baseline.evaluate(null));
        assertThrows(IllegalArgumentException.class, () -> new ReminderContext(24, 1, false, "app", true,
                10, 10, 5, 0.5, 7, 0, 0.9, 0, false, true, "app", true, 0));
        assertThrows(IllegalArgumentException.class, () -> new ReminderContext(8, 1, false, "app", true,
                10, 10, 5, 1.5, 7, 0, 0.9, 0, false, true, "app", true, 0));
        assertThrows(IllegalArgumentException.class, () -> new ReminderContext(8, 1, false, "app", true,
                10, 10, 5, 0.5, -1, 0, 0.9, 0, false, true, "app", true, 0));
        assertThrows(IllegalArgumentException.class, () -> new ReminderContext(8, 1, false, "app", true,
                10, 10, 5, 0.5, 7, 0, 0.9, -1, false, true, "app", true, 0));
    }

    @Test
    @DisplayName("输出格式：命中规则带编号、名称、权重、原因，且不可变")
    void shouldExposeStructuredHits() {
        RuleDecision decision = baseline.evaluate(highRisk());
        List<RuleHit> hits = decision.matchedRules();
        assertTrue(hits.size() >= 3);
        for (RuleHit hit : hits) {
            assertFalse(hit.ruleId().isBlank());
            assertFalse(hit.name().isBlank());
            assertFalse(hit.reason().isBlank());
            assertTrue(hit.weight() >= 0);
        }
        assertThrows(UnsupportedOperationException.class, () -> hits.add(
                new RuleHit("X", "x", 0, "x")));
    }

    @Test
    @DisplayName("配置校验：非法规则集参数被拒绝")
    void shouldValidateRuleSet() {
        assertThrows(IllegalArgumentException.class, () -> new ReminderRuleBaseline.RuleSet(
                "v", List.of(), -0.1, 0.6, 0.35));
        assertThrows(IllegalArgumentException.class, () -> new ReminderRuleBaseline.RuleSet(
                "v", List.of(), 0.5, 0.3, 0.6));
        assertThrows(IllegalArgumentException.class, () -> new ReminderRuleBaseline(null));
    }

    @Test
    @DisplayName("可复现性：同一上下文重复运行结果完全一致")
    void shouldBeReproducible() {
        ReminderContext context = highRisk();
        RuleDecision first = baseline.evaluate(context);
        RuleDecision second = baseline.evaluate(context);
        assertEquals(first, second);
        assertEquals(ReminderRuleBaseline.VERSION, baseline.ruleSet().version());
    }

    @Test
    @DisplayName("安全边界：预测对象是未响应提醒，不是真实服药")
    void shouldStateCandidateSemantics() {
        RuleDecision decision = baseline.evaluate(highRisk());
        assertTrue(decision.note().contains("不代表用户真实未服药"));
        Map<String, Boolean> availability = decision.dataAvailability();
        assertEquals(3, availability.size(), "可用性应覆盖 history/device/delivery");
    }
}
