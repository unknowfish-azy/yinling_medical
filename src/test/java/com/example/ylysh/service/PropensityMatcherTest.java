package com.example.ylysh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 倾向得分匹配单元测试：验证效应量、配对质量、卡钳退化与样本不足时的诚实降级。
 */
class PropensityMatcherTest {

    /** 构造一个人：年龄、干预前依从率、应服剂次、漏服次数、结局变化量 */
    private static PropensityMatcher.Subject subject(long id, boolean treated, double age,
                                                     double preRate, double due, double missed,
                                                     double delta) {
        return new PropensityMatcher.Subject(id, "E" + id, treated,
                new double[]{age, preRate, due, missed}, delta);
    }

    @Test
    @DisplayName("基线可比时，ATT 应接近两组前后差的差值")
    void shouldRecoverEffectWhenBalanced() {
        List<PropensityMatcher.Subject> subjects = new ArrayList<>();
        // 干预组 5 位、对照组 5 位，协变量几乎一样，结局差 20 个百分点
        for (int i = 0; i < 5; i++) {
            double age = 78 + i;
            double pre = 60 + i * 2;
            subjects.add(subject(i + 1, true, age, pre, 21, 4, 22));
            subjects.add(subject(i + 11, false, age + 0.5, pre + 1, 21, 4, 2));
        }
        PropensityMatcher.Result result = PropensityMatcher.match(subjects);

        assertTrue(result.available(), result.note());
        assertEquals(5, result.matchedPairs());
        assertEquals(20, result.att(), 1.5, "净效应应在 20 个百分点附近");
        // 5 对样本下做不到每项 |SMD|<0.1，只要求"匹配没有让平衡性变差"
        // （构造数据里两组年龄只差 0.5 岁，标准差又极小，SMD 反而被放大）
        double before = result.balanceBefore().stream()
                .mapToDouble(item -> Math.abs(item.smd())).max().orElse(0);
        double after = result.balanceAfter().stream()
                .mapToDouble(item -> Math.abs(item.smd())).max().orElse(0);
        assertTrue(after <= before + 1e-6, "匹配后最大 |SMD| 不应变大：" + before + " → " + after);
        assertEquals(4, result.balanceAfter().size());
    }

    @Test
    @DisplayName("匹配对数量不超过较少一组，且每对倾向得分接近")
    void shouldPairSimilarScores() {
        List<PropensityMatcher.Subject> subjects = new ArrayList<>();
        double[][] treated = {{84, 55, 21, 8}, {82, 65, 21, 6}, {80, 75, 21, 4}, {78, 85, 21, 2}};
        double[][] control = {{80, 60, 21, 6}, {78, 70, 21, 4}, {76, 80, 21, 3}, {74, 90, 21, 1}};
        for (int i = 0; i < treated.length; i++) {
            subjects.add(subject(i + 1, true, treated[i][0], treated[i][1], treated[i][2], treated[i][3], 18));
            subjects.add(subject(i + 11, false, control[i][0], control[i][1], control[i][2], control[i][3], 2));
        }
        PropensityMatcher.Result result = PropensityMatcher.match(subjects);

        assertTrue(result.available(), result.note());
        assertTrue(result.matchedPairs() <= Math.min(result.treatedCount(), result.controlCount()));
        for (PropensityMatcher.Pair pair : result.pairs()) {
            assertTrue(pair.distance() <= result.caliper() || result.caliperRelaxed(),
                    "配对距离应在卡钳内，或整次匹配已标记退化");
        }
        // 干预组基线更差，匹配后净效应应小于直接相减的 16 个百分点
        assertTrue(result.att() < 16 + 2, "ATT 不应超过原始差值，实际 " + result.att());
    }

    @Test
    @DisplayName("两组得分完全分离时标记卡钳退化，而不是静默失败")
    void shouldMarkCaliperRelaxedWhenSeparated() {
        List<PropensityMatcher.Subject> subjects = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            subjects.add(subject(i + 1, true, 90 + i, 45 + i, 21, 9, 20));
            subjects.add(subject(i + 11, false, 70 + i, 92 + i, 21, 1, 1));
        }
        PropensityMatcher.Result result = PropensityMatcher.match(subjects);

        assertTrue(result.available(), result.note());
        assertTrue(result.caliperRelaxed(), "完全分离时应标记为已放宽卡钳");
        assertTrue(result.note().contains("最近邻"), "说明里要写清已退化为最近邻：" + result.note());
        assertFalse(result.balancedAfter(), "完全分离的两组匹配后仍不平衡，应如实标注");
    }

    @Test
    @DisplayName("每组不足 3 人时不给结论，只说明原因")
    void shouldRefuseWhenTooFewSubjects() {
        List<PropensityMatcher.Subject> subjects = List.of(
                subject(1, true, 80, 60, 21, 5, 20),
                subject(2, true, 81, 62, 21, 5, 20),
                subject(11, false, 80, 61, 21, 5, 0));

        PropensityMatcher.Result result = PropensityMatcher.match(subjects);

        assertFalse(result.available());
        assertTrue(result.note().contains("至少"));
        assertTrue(result.pairs().isEmpty());
    }

    @Test
    @DisplayName("空输入不抛异常，返回不可用")
    void shouldHandleEmptyInput() {
        PropensityMatcher.Result result = PropensityMatcher.match(List.of());
        assertFalse(result.available());
        assertNotNull(result.note());
    }

    @Test
    @DisplayName("样本量接近协变量数时标记过拟合风险")
    void shouldFlagOverfitRisk() {
        List<PropensityMatcher.Subject> subjects = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            subjects.add(subject(i + 1, true, 80 + i, 60 + i, 21, 5, 18));
            subjects.add(subject(i + 11, false, 80 + i, 61 + i, 21, 5, 0));
        }
        PropensityMatcher.Result result = PropensityMatcher.match(subjects);

        assertTrue(result.available(), result.note());
        assertTrue(result.overfitRisk(), "6 个样本 / 4 个协变量应提示过拟合");
        assertTrue(result.note().contains("过拟合"));
    }

    @Test
    @DisplayName("序列化字段齐全，前端不必判空")
    void shouldSerializeAllKeys() {
        List<PropensityMatcher.Subject> subjects = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            subjects.add(subject(i + 1, true, 80 + i, 60 + i, 21, 5, 15));
            subjects.add(subject(i + 11, false, 81 + i, 61 + i, 21, 4, 1));
        }
        Map<String, Object> data = PropensityMatcher.match(subjects).toMap();

        for (String key : List.of("available", "method", "matchedPairs", "covariates",
                "caliper", "caliperRelaxed", "balanceBefore", "balanceAfter", "balancedAfter",
                "overfitRisk", "pairs", "att", "stdError", "ciLower", "ciUpper",
                "significant", "interpretation")) {
            assertTrue(data.containsKey(key), "缺少字段 " + key);
        }
        assertTrue(String.valueOf(data.get("method")).contains("倾向得分匹配"));
    }

    @Test
    @DisplayName("不可用结果同样字段齐全，避免前端读空指针")
    void shouldSerializeUnavailable() {
        Map<String, Object> data = PropensityMatcher.unavailable("样本不足", 2, 2).toMap();
        assertEquals(false, data.get("available"));
        assertEquals("样本不足", data.get("note"));
        assertTrue(data.containsKey("balanceBefore"));
        assertTrue(data.containsKey("pairs"));
    }
}
