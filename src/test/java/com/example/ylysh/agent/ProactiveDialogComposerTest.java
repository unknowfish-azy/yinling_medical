package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 主动开场白措辞测试。
 * <p>
 * 这段话是在家属没提问时主动出现的，所以重点不是「好听」，而是「每个数字都真有出处、
 * 数据缺的时候不硬编」。逐条盯着这两点断言。
 */
class ProactiveDialogComposerTest {

    @Test
    @DisplayName("高风险老人：点名分数、依从率、漏服与最可能漏的那一顿")
    void shouldComposeCriticalDialog() {
        ProactiveDialogComposer.Composed composed =
                ProactiveDialogComposer.compose("王秀兰", risk(68, "高", 75, 48, 64.0, "20:00", "苯磺酸氨氯地平片", 42), 5);

        assertTrue(composed.title().contains("王秀兰"), "标题要点名是谁");
        assertTrue(composed.title().startsWith("今天先看这一位"), "高风险时标题应明确优先级");
        assertTrue(composed.content().contains("68"), "风险分要出现");
        assertTrue(composed.content().contains("64.0%"), "依从率保留一位小数");
        assertTrue(composed.content().contains("漏服 5 次"));
        assertTrue(composed.content().contains("20:00"));
        assertTrue(composed.content().contains("42%"));
        assertTrue(composed.suggestions().contains("帮我转社区护士上门"), "高风险必须给出转单入口");
        assertTrue(composed.facts().contains("风险分=68"), "依据要能对上开场白里的数字");
        assertTrue(composed.facts().contains("依从率=64.0%"));
        assertTrue(composed.facts().contains("漏服=5"));
    }

    @Test
    @DisplayName("中风险：不给转单入口，避免每次巡检都推人上门")
    void shouldNotPushWorkOrderForMediumRisk() {
        ProactiveDialogComposer.Composed composed =
                ProactiveDialogComposer.compose("李建国", risk(45, "中", 60, 50, 83.3, null, null, 0), 2);

        assertTrue(composed.content().contains("45"));
        assertFalse(composed.suggestions().contains("帮我转社区护士上门"));
        assertTrue(composed.suggestions().stream().anyMatch(item -> item.contains("记录")),
                "中风险先看记录，不直接派人");
    }

    @Test
    @DisplayName("没有启用计划时明说，不拿 0 剂算出一个 0% 依从率")
    void shouldNotInventAdherenceWithoutPlans() {
        ProactiveDialogComposer.Composed composed =
                ProactiveDialogComposer.compose("张桂英", risk(52, "中", 0, 0, -1, null, null, 0), 0);

        assertTrue(composed.content().contains("没有启用中的用药计划"));
        assertFalse(composed.content().contains("0.0%"), "没有分母就不要给百分比");
        assertTrue(composed.facts().contains("应服=0"));
    }

    @Test
    @DisplayName("有应服剂次但还没有可用记录时不写依从率")
    void shouldSkipAdherenceWhenNoEvidence() {
        ProactiveDialogComposer.Composed composed =
                ProactiveDialogComposer.compose("王秀兰", risk(50, "中", 14, 0, -1, null, null, 0), 0);

        assertTrue(composed.content().contains("应服 14 剂"));
        assertFalse(composed.content().contains("依从率"), "没有已确认记录时不能算依从率");
    }

    @Test
    @DisplayName("没有峰值预测就不提「最容易漏」，不编一个时间点")
    void shouldSkipPeakWithoutForecast() {
        ProactiveDialogComposer.Composed composed =
                ProactiveDialogComposer.compose("王秀兰", risk(30, "低风险", 14, 14, 100.0, "—", "—", 0), 0);

        assertFalse(composed.content().contains("最容易漏"));
        assertFalse(composed.facts().contains("峰值"));
        assertTrue(composed.suggestions().size() >= 2);
    }

    @Test
    @DisplayName("峰值概率太低时不点名那一顿，避免「最容易漏…概率 2%」这种自相矛盾")
    void shouldSkipPeakWhenProbabilityTooLow() {
        ProactiveDialogComposer.Composed composed =
                ProactiveDialogComposer.compose("李建国", risk(50, "高风险", 27, 18, 60.0, "20:00", "碳酸钙D3片", 2), 12);

        assertFalse(composed.content().contains("最容易漏"), "低概率不该说成容易漏");
        assertFalse(composed.facts().contains("峰值"));
        assertTrue(composed.content().contains("漏服 12 次"), "其他事实照常给");
    }

    @Test
    @DisplayName("姓名缺失或风险结构为空也能给出一句完整的话")
    void shouldSurviveEmptyInput() {
        ProactiveDialogComposer.Composed composed = ProactiveDialogComposer.compose(null, null, 0);

        assertTrue(composed.content().contains("这位老人"), "没名字就用通用称呼");
        assertTrue(composed.content().contains("风险分 0"));
        assertFalse(composed.suggestions().isEmpty());
        assertFalse(composed.title().isBlank());
    }

    private static Map<String, Object> risk(int score, String level, int due, int taken,
                                            double adherence, String peakAt, String peakMedicine,
                                            int peakProbability) {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("due", due);
        stats.put("confirmed", taken);
        stats.put("adherence", adherence);

        Map<String, Object> forecast = new LinkedHashMap<>();
        forecast.put("peakAt", peakAt);
        forecast.put("peakMedicine", peakMedicine);
        forecast.put("peakProbability", peakProbability);

        Map<String, Object> risk = new LinkedHashMap<>();
        risk.put("score", score);
        risk.put("level", level);
        risk.put("stats", stats);
        risk.put("forecast", forecast);
        return risk;
    }
}
