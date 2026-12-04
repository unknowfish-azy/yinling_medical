package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间解析回归：这些参数错了，工具取的就是错数据。
 * 期望值按"今天"动态计算，避免用例在跨天/跨周时失效。
 */
class AgentTimeParserTest {

    private static LocalDate weekdayOfThisWeek(int isoWeekday) {
        LocalDate today = LocalDate.now();
        return today.minusDays(today.getDayOfWeek().getValue() - isoWeekday);
    }

    @Test
    @DisplayName("统计窗口：今天/昨天/前天/大前天 要覆盖到对应日期")
    void relativeDays() {
        assertEquals(1, AgentTimeParser.days("今天药吃了吗"));
        assertEquals(2, AgentTimeParser.days("昨天有没有漏服"));
        assertEquals(3, AgentTimeParser.days("前天吃药了吗"));
        assertEquals(4, AgentTimeParser.days("大前天呢"));
    }

    @Test
    @DisplayName("统计窗口：数字带空格、全角数字都要能解析")
    void numericDays() {
        assertEquals(7, AgentTimeParser.days("近 7 天服药记录"));
        assertEquals(7, AgentTimeParser.days("近７天服药记录"));
        assertEquals(30, AgentTimeParser.days("最近30天的依从率"));
        assertEquals(14, AgentTimeParser.days("最近两周漏了几次"));
        assertEquals(14, AgentTimeParser.days("半个月的情况"));
        assertEquals(30, AgentTimeParser.days("给我出个月报"));
        assertEquals(21, AgentTimeParser.days("最近三周的趋势"));
    }

    @Test
    @DisplayName("统计窗口：无法判断时返回 null，交给工具默认值，不能瞎猜")
    void unknownDays() {
        assertNull(AgentTimeParser.days("她最近怎么样"));
        assertNull(AgentTimeParser.days("帮我看看她"));
    }

    @Test
    @DisplayName("目标日期：相对日与绝对日")
    void absoluteAndRelativeDates() {
        LocalDate today = LocalDate.now();
        assertEquals(today.minusDays(1).toString(), AgentTimeParser.date("昨天去哪了"));
        assertEquals(today.minusDays(2).toString(), AgentTimeParser.date("前天去哪了"));
        assertEquals(today.minusDays(3).toString(), AgentTimeParser.date("大前天去哪了"));
        assertEquals("2026-03-05", AgentTimeParser.date("2026-03-05 的轨迹"));
    }

    @Test
    @DisplayName("目标日期：上周三不能退化成今天（这是最容易出错的一类问法）")
    void lastWeekday() {
        LocalDate expected = weekdayOfThisWeek(DayOfWeek.WEDNESDAY.getValue()).minusWeeks(1);
        assertEquals(expected.toString(), AgentTimeParser.date("她上周三去哪了"));
        assertEquals(expected.toString(), AgentTimeParser.date("上个星期三的定位"));
    }

    @Test
    @DisplayName("目标日期：裸周三取最近一个过去的周三；这周五就是本周五")
    void weekdayWithoutPrefix() {
        LocalDate today = LocalDate.now();
        LocalDate wed = weekdayOfThisWeek(DayOfWeek.WEDNESDAY.getValue());
        if (wed.isAfter(today)) {
            wed = wed.minusWeeks(1);
        }
        assertEquals(wed.toString(), AgentTimeParser.date("周三去哪了"));
        assertEquals(weekdayOfThisWeek(DayOfWeek.FRIDAY.getValue()).toString(),
                AgentTimeParser.date("这周五出门了吗"));
        assertEquals(weekdayOfThisWeek(DayOfWeek.MONDAY.getValue()).plusWeeks(1).toString(),
                AgentTimeParser.date("下周一再说"));
    }

    @Test
    @DisplayName("目标日期：月日表达跨年时按去年算，不能落在未来")
    void monthDayNotInFuture() {
        LocalDate today = LocalDate.now();
        int month = today.getMonthValue() == 12 ? 1 : 12;
        String result = AgentTimeParser.date(month + "月25日");
        assertTrue(LocalDate.parse(result).isBefore(today));
    }

    @Test
    @DisplayName("排期日期：明天与未来月日按未来理解，不会退回去年")
    void futureDateSemantics() {
        LocalDate today = LocalDate.now();
        assertEquals(today.plusDays(1).toString(),
                AgentTimeParser.futureDate("把这次复诊改到明天上午 10 点"));
        LocalDate future = today.plusDays(5);
        String monthDay = future.getMonthValue() + "月" + future.getDayOfMonth() + "日";
        assertEquals(future.toString(), AgentTimeParser.futureDate("改到" + monthDay));
        assertEquals(future.toString(), AgentTimeParser.futureDate(monthDay));
    }
}
