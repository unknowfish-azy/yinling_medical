package com.example.ylysh.ml.reminder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 规则基线指标评估器测试：数据集加载、指标口径、PR/ROC-AUC、异常输入。
 */
class RuleBaselineEvaluatorTest {

    private final ReminderRuleBaseline baseline = new ReminderRuleBaseline();

    private ReminderContext lowRisk() {
        return new ReminderContext(9, 3, false, "app", true,
                15, 14, 8, 0.9, 30, 0,
                0.98, 0, false, true, "app", true, 0.1);
    }

    private ReminderContext highRisk() {
        return new ReminderContext(8, 2, false, "app", true,
                240, 230, 150, 0.15, 14, 2,
                0.95, 10, false, true, "app", true, -0.4);
    }

    private ReminderContext deviceOffline() {
        return new ReminderContext(14, 6, false, "app", true,
                100, 95, 60, 0.4, 14, 1,
                0.5, 2880, true, false, "app", true, 0);
    }

    private List<ReminderSample> loadDataset() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode root;
        try (InputStream in = getClass().getResourceAsStream(
                "/evaluation/reminder-response-baseline-set.json")) {
            assertTrue(in != null, "评测集应存在于 classpath");
            root = mapper.readTree(in);
        }
        assertEquals("resp-baseline-v1", root.get("version").asText(), "数据集版本必须固定");
        JsonNode samples = root.get("samples");
        List<ReminderSample> list = new ArrayList<>();
        for (JsonNode item : samples) {
            list.add(new ReminderSample(
                    item.get("id").asText(),
                    item.get("elderId").asLong(),
                    LocalDateTime.parse(item.get("time").asText()),
                    item.get("label").asInt(),
                    item.get("labelSource").asText(),
                    parseContext(item.get("context"))));
        }
        return list;
    }

    private ReminderContext parseContext(JsonNode node) {
        return new ReminderContext(
                node.get("planHour").asInt(),
                node.get("dayOfWeek").asInt(),
                node.get("holiday").asBoolean(),
                node.get("channel").asText(),
                node.get("delivered").asBoolean(),
                node.get("responseDelayMean").asDouble(),
                node.get("responseDelayMedian").asDouble(),
                node.get("responseDelayStd").asDouble(),
                node.get("recentResponseRate").asDouble(),
                node.get("historyWindowDays").asInt(),
                node.get("consecutiveMissed").asInt(),
                node.get("deviceOnlineRate").asDouble(),
                node.get("lastOfflineMinutes").asLong(),
                node.get("deviceOffline").asBoolean(),
                node.get("deviceDataAvailable").asBoolean(),
                node.get("preferredChannel").asText(),
                node.get("channelMatched").asBoolean(),
                node.get("interactionDelta").asDouble());
    }

    @Test
    @DisplayName("数据集加载：版本固定、24 例、标签来源四级合法、正负均衡")
    void shouldLoadFixedDataset() throws Exception {
        List<ReminderSample> samples = loadDataset();
        assertEquals(24, samples.size());
        int positives = (int) samples.stream().filter(ReminderSample::positive).count();
        assertEquals(12, positives);
        assertEquals(12, samples.size() - positives);
        for (ReminderSample sample : samples) {
            assertTrue(ReminderSample.SOURCES.contains(sample.labelSource()),
                    "非法标签来源：" + sample.labelSource());
        }
    }

    @Test
    @DisplayName("基线指标：默认阈值下精确率 1.0、召回 0.833、F1 0.909、误报率 0")
    void shouldMeetBaselineGates() throws Exception {
        List<ReminderSample> samples = loadDataset();
        RuleBaselineEvaluator.Report report = RuleBaselineEvaluator.evaluateAll(samples, baseline);
        System.out.println("[提醒响应规则基线] " + report.toMap());

        RuleBaselineEvaluator.Metrics metrics = report.atDefaultThreshold();
        assertEquals(1.0, metrics.precision(), 0.0001, "无假阳性");
        assertEquals(0.8333, metrics.recall(), 0.0001, "历史不足/设备离线样本不强行判定");
        assertEquals(0.9091, metrics.f1(), 0.0001);
        assertEquals(0.0, metrics.falseAlarmRate(), 0.0001, "误报率应为 0");
        assertTrue(metrics.recall() >= 0.75, "召回门槛 0.75");
        assertTrue(metrics.precision() >= 0.8, "精确率门槛 0.8");
        assertTrue(report.prAuc() >= 0.8, "PR-AUC 门槛 0.8");
        assertEquals("reminder-rule-v1", report.ruleSetVersion());
    }

    @Test
    @DisplayName("手工样本：混淆矩阵与派生指标计算正确")
    void shouldComputeHandCheckedMetrics() {
        List<ReminderSample> samples = List.of(
                new ReminderSample("p1", 1L, LocalDateTime.now(), 1, "system", highRisk()),
                new ReminderSample("p2", 1L, LocalDateTime.now(), 1, "family", deviceOffline()),
                new ReminderSample("n1", 2L, LocalDateTime.now(), 0, "user", lowRisk()));

        RuleBaselineEvaluator.Metrics metrics =
                RuleBaselineEvaluator.evaluate(samples, baseline, 0.5);
        assertEquals(1, metrics.tp());
        assertEquals(1, metrics.fn(), "设备离线样本不应被强行判定");
        assertEquals(1, metrics.tn());
        assertEquals(0, metrics.fp());
        assertEquals(1.0, metrics.precision(), 0.0001);
        assertEquals(0.5, metrics.recall(), 0.0001);
        assertEquals(0.6667, metrics.f1(), 0.0001);
        assertEquals(0.6667, metrics.accuracy(), 0.0001);
        assertEquals(1.0, metrics.specificity(), 0.0001);
        assertEquals(0.0, metrics.falseAlarmRate(), 0.0001);
    }

    @Test
    @DisplayName("PR-AUC：完美排序为 1.0，正例被负例压过时为 0.5")
    void shouldComputePrAuc() {
        ReminderContext ctx = lowRisk();
        List<ReminderSample> perfect = List.of(
                new ReminderSample("p", 1L, LocalDateTime.now(), 1, "system", ctx),
                new ReminderSample("n1", 2L, LocalDateTime.now(), 0, "system", ctx),
                new ReminderSample("n2", 3L, LocalDateTime.now(), 0, "system", ctx));
        assertEquals(1.0, RuleBaselineEvaluator.prAuc(List.of(0.9, 0.8, 0.7), perfect), 0.0001);

        List<ReminderSample> reversed = List.of(
                new ReminderSample("n1", 2L, LocalDateTime.now(), 0, "system", ctx),
                new ReminderSample("p", 1L, LocalDateTime.now(), 1, "system", ctx),
                new ReminderSample("n2", 3L, LocalDateTime.now(), 0, "system", ctx));
        assertEquals(0.5, RuleBaselineEvaluator.prAuc(List.of(0.9, 0.8, 0.7), reversed), 0.0001);
        assertEquals(0.5, RuleBaselineEvaluator.rocAuc(List.of(0.9, 0.8, 0.7), reversed), 0.0001);
    }

    @Test
    @DisplayName("异常场景：空集与单一类别必须报错，不得给出虚假指标")
    void shouldRejectInvalidEvaluation() {
        assertThrows(IllegalArgumentException.class,
                () -> RuleBaselineEvaluator.evaluate(List.of(), baseline, 0.5));
        assertThrows(IllegalArgumentException.class,
                () -> RuleBaselineEvaluator.evaluateAll(List.of(), baseline));
        List<ReminderSample> singleClass = List.of(
                new ReminderSample("p", 1L, LocalDateTime.now(), 1, "system", highRisk()));
        assertThrows(IllegalStateException.class,
                () -> RuleBaselineEvaluator.evaluateAll(singleClass, baseline));
    }

    @Test
    @DisplayName("报告完整性：阈值扫描与标签来源分布可输出")
    void shouldExposeFullReport() throws Exception {
        RuleBaselineEvaluator.Report report =
                RuleBaselineEvaluator.evaluateAll(loadDataset(), baseline);
        assertFalse(report.thresholdSweep().isEmpty(), "应包含阈值扫描");
        assertEquals(4, report.labelSourceDistribution().size(), "四级标签来源都要统计");
        assertTrue(report.labelSourceDistribution().values().stream()
                .allMatch(count -> ((Integer) count) > 0), "每级来源至少 1 例");
        assertTrue(report.rocAuc() >= 0 && report.rocAuc() <= 1);
    }
}
