package com.example.ylysh.ml.reminder;

import com.example.ylysh.entity.ElderReminder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 提醒历史统计测试：正常聚合、窗口/老人隔离、连续未响应、异常输入。
 */
class ReminderHistoryCalculatorTest {

    private static final Long ELDER = 101L;
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-12-08T12:00:00");

    private ElderReminder reminder(long id, Long elderId, String createdAt, String ackAt, int status) {
        ElderReminder item = new ElderReminder();
        item.setId(id);
        item.setElderId(elderId);
        item.setCreatedAt(createdAt == null ? null : LocalDateTime.parse(createdAt));
        item.setAckAt(ackAt == null ? null : LocalDateTime.parse(ackAt));
        item.setStatus(status);
        return item;
    }

    @Test
    @DisplayName("正常聚合：响应率、延迟均值/中位数/标准差、待确认不计入")
    void shouldAggregateMixedStatuses() {
        List<ElderReminder> reminders = List.of(
                reminder(1, ELDER, "2026-11-25T08:00:00", "2026-11-25T08:10:00", ElderReminder.STATUS_ACKED),
                reminder(2, ELDER, "2026-11-26T08:00:00", "2026-11-26T08:30:00", ElderReminder.STATUS_ACKED),
                reminder(3, ELDER, "2026-11-27T08:00:00", "2026-11-27T08:20:00", ElderReminder.STATUS_ACKED),
                reminder(4, ELDER, "2026-11-28T08:00:00", null, ElderReminder.STATUS_EXPIRED),
                reminder(5, ELDER, "2026-11-29T08:00:00", null, ElderReminder.STATUS_EXPIRED),
                reminder(6, ELDER, "2026-11-30T08:00:00", null, ElderReminder.STATUS_PENDING),
                reminder(7, 102L, "2026-11-25T08:00:00", null, ElderReminder.STATUS_EXPIRED),
                reminder(8, ELDER, "2026-11-20T08:00:00", null, ElderReminder.STATUS_EXPIRED));

        ReminderHistoryStats stats = ReminderHistoryCalculator.compute(reminders, ELDER, NOW, 14);
        assertEquals(6, stats.total(), "窗口内 6 条（排除其他老人与窗口外）");
        assertEquals(3, stats.responded());
        assertEquals(2, stats.missed());
        assertEquals(1, stats.pending(), "待确认单独计数");
        assertEquals(0.6, stats.responseRate(), 0.0001, "响应率 = 3/(3+2)");
        assertEquals(20.0, stats.delayMean(), 0.0001);
        assertEquals(20.0, stats.delayMedian(), 0.0001);
        assertEquals(10.0, stats.delayStd(), 0.0001);
        assertTrue(stats.enoughHistory(), "窗口 14 天达到历史门槛，与规则基线口径一致");
    }

    @Test
    @DisplayName("连续未响应从最近一条往前数")
    void shouldCountConsecutiveMissedFromLatest() {
        List<ElderReminder> reminders = List.of(
                reminder(1, ELDER, "2026-12-05T08:00:00", "2026-12-05T08:10:00", ElderReminder.STATUS_ACKED),
                reminder(2, ELDER, "2026-12-06T08:00:00", null, ElderReminder.STATUS_EXPIRED),
                reminder(3, ELDER, "2026-12-07T08:00:00", null, ElderReminder.STATUS_EXPIRED));
        ReminderHistoryStats stats = ReminderHistoryCalculator.compute(reminders, ELDER, NOW, 14);
        assertEquals(2, stats.consecutiveMissed());
    }

    @Test
    @DisplayName("边界：空列表返回空统计，不抛异常、不误判")
    void shouldReturnEmptyStats() {
        ReminderHistoryStats stats = ReminderHistoryCalculator.compute(List.of(), ELDER, NOW, 14);
        assertEquals(0, stats.total());
        assertEquals(0, stats.responseRate(), 0.0001);
        assertFalse(stats.enoughHistory());
        assertFalse(ReminderHistoryCalculator.compute(null, ELDER, NOW, 14).enoughHistory());
    }

    @Test
    @DisplayName("异常：非法入参抛出 IllegalArgumentException")
    void shouldRejectInvalidInput() {
        assertThrows(IllegalArgumentException.class,
                () -> ReminderHistoryCalculator.compute(List.of(), null, NOW, 14));
        assertThrows(IllegalArgumentException.class,
                () -> ReminderHistoryCalculator.compute(List.of(), ELDER, null, 14));
        assertThrows(IllegalArgumentException.class,
                () -> ReminderHistoryCalculator.compute(List.of(), ELDER, NOW, 0));
        assertThrows(IllegalArgumentException.class,
                () -> ReminderHistoryStats.empty(0));
    }
}
