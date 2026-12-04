package com.example.ylysh.agent;

import com.example.ylysh.service.MedicationMetrics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 依从率的对话措辞：没记录不等于没做到。
 * <p>
 * 这里守的是照护场景最容易说错的一句话——"应服 6 剂、还没人确认"被讲成"依从率 0%"。
 */
@DisplayName("依从率措辞：没结果不报 0%")
class AdherenceNarrativeTest {

    /** total, confirmed, suspected, severe, pending, inProgress, failed, alert, due */
    private MedicationMetrics.Snapshot snapshot(int confirmed, int suspected, int severe,
                                                int pending, int alert, int due) {
        return new MedicationMetrics.Snapshot(confirmed + suspected + severe + pending,
                confirmed, suspected, severe, pending, 0, 0, alert, due);
    }

    @Test
    @DisplayName("应服了但一条结果都没有：说「还没有记录」，不说 0%")
    void dueButNoResultDoesNotReportZero() {
        MedicationMetrics.Snapshot s = snapshot(0, 0, 0, 0, 0, 6);

        assertFalse(AdherenceNarrative.rateReliable(s));
        assertNull(AdherenceNarrative.rateOrNull(s), "没有结果时依从率必须是 null，不能是 0");

        String text = AdherenceNarrative.summary(s, 1);
        assertTrue(text.contains("还没有任何确认或漏服记录"), text);
        assertTrue(text.contains("不是 0%"), "要明说这不是 0%，否则模型会自己补一个 0%：" + text);
        assertFalse(text.contains("依从率 0"), "不能出现「依从率 0%」：" + text);
    }

    @Test
    @DisplayName("有待补确认时一并说明，避免被当成全部漏服")
    void pendingIsMentioned() {
        MedicationMetrics.Snapshot s = snapshot(0, 0, 0, 3, 0, 6);
        String text = AdherenceNarrative.summary(s, 1);
        assertTrue(text.contains("3 条待补确认"), text);
        assertNull(AdherenceNarrative.rateOrNull(s));
    }

    @Test
    @DisplayName("有结果才报百分比，并给出分子分母")
    void reportsRateWithBasis() {
        MedicationMetrics.Snapshot s = snapshot(4, 1, 0, 0, 0, 6);

        assertTrue(AdherenceNarrative.rateReliable(s));
        assertEquals(66.7, AdherenceNarrative.rateOrNull(s));

        String text = AdherenceNarrative.summary(s, 7);
        assertTrue(text.contains("已确认 4 剂"), text);
        assertTrue(text.contains("依从率 66.7%"), text);
        assertTrue(text.contains("（4÷6）"), "要带分子分母，避免百分比被单独引用：" + text);
        assertTrue(text.contains("疑似漏服 1 次"), text);
    }

    @Test
    @DisplayName("全部漏服时仍然是真实数据：报 0% 不算错")
    void allMissedIsRealData() {
        MedicationMetrics.Snapshot s = snapshot(0, 3, 0, 0, 0, 3);
        assertTrue(AdherenceNarrative.rateReliable(s), "有漏服记录就算有结果，此时 0% 是真实的");
        assertEquals(0.0, AdherenceNarrative.rateOrNull(s));
        assertTrue(AdherenceNarrative.summary(s, 7).contains("依从率 0.0%"));
    }

    @Test
    @DisplayName("连应服剂次都没有：说没有可判定的结果")
    void nothingAtAll() {
        MedicationMetrics.Snapshot s = snapshot(0, 0, 0, 0, 0, 0);
        assertFalse(AdherenceNarrative.rateReliable(s));
        assertNull(AdherenceNarrative.rateOrNull(s));
        assertTrue(AdherenceNarrative.summary(s, 14).contains("没有可判定的服药结果"));
    }
}
