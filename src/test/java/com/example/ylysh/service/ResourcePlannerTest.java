package com.example.ylysh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 资源配置测算：口径、取大规则、调配边界。
 * <p>
 * 这里断言的是"人怎么算出来的"，不是数字好看不好看：
 * 工时口径、对口上限、折算窗口、出人不能把人抽空，四条任一改动都会让管理员据此申请错编制。
 */
class ResourcePlannerTest {

    private static final int MONTH = ResourcePlanner.MINUTES_PER_STAFF_MONTH;

    private static ResourcePlanner.Demand demand(String community, int elders,
                                                 int critical, int high, int medium, int low,
                                                 int orders, int open, int overdue, int staff) {
        return new ResourcePlanner.Demand(community, elders, critical, high, medium, low,
                orders, open, overdue, staff, false);
    }

    /** 档案里没填社区的那一堆：不是片区，不能参与借调，也不能计进社区数 */
    private static ResourcePlanner.Demand unassigned(int elders, int orders, int open, int overdue) {
        return new ResourcePlanner.Demand("未分配社区", elders, 0, 0, 0, elders,
                orders, open, overdue, 0, true);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> plan) {
        return (List<Map<String, Object>>) plan.get("communities");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOf(Map<String, Object> plan, String key) {
        return (List<Map<String, Object>>) plan.get(key);
    }

    private static Map<String, Object> row(Map<String, Object> plan, String community) {
        return rows(plan).stream()
                .filter(item -> community.equals(item.get("community")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("没有该社区：" + community));
    }

    private static double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0;
    }

    @Test
    @DisplayName("走访需求按风险档加权：极高 4 / 高 2 / 中 1 / 低 0.5 次每月")
    void countsVisitsByRiskBand() {
        // 10*4 + 20*2 + 40*1 + 30*0.5 = 135 次/月
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 100, 10, 20, 40, 30, 0, 0, 0, 3)), 30);
        Map<String, Object> row = row(plan, "朝阳社区");

        assertEquals(135.0, number(row.get("visitsPerMonth")), 0.01);
        assertEquals(135 * ResourcePlanner.MINUTES_PER_VISIT, number(row.get("visitMinutes")), 0.01);
        assertEquals(0.0, number(row.get("orderMinutes")), 0.01);
    }

    @Test
    @DisplayName("走访与工单的工时相加后再除以人均月工时，不是各算一半")
    void addsVisitAndOrderMinutes() {
        // 走访 405 次 = 16200 分钟；工单 200 单 = 4000 分钟；合计 20200 → 20200/6336 → 4 人
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 300, 30, 60, 120, 90, 200, 30, 2, 2)), 30);
        Map<String, Object> row = row(plan, "朝阳社区");

        assertEquals(16200, number(row.get("visitMinutes")), 0.01);
        assertEquals(4000, number(row.get("orderMinutes")), 0.01);
        assertEquals(20200, number(row.get("needMinutes")), 0.01);
        assertEquals(4, number(row.get("requiredStaff")), 0.01);
        assertEquals(2, number(row.get("gap")), 0.01);
        assertEquals("缺编 2 人", row.get("verdict"));
        assertEquals("high", row.get("tone"));
        // 现有 2 人只能提供 12672 分钟，需求 20200 分钟 → 负荷率 159.4%
        assertEquals(159.4, number(row.get("loadRate")), 0.1);
    }

    @Test
    @DisplayName("工时够但人均对口超上限时，按对口口径算缺编")
    void elderCapOverridesTimeBudget() {
        // 400 位低风险：走访 200 次 = 8000 分钟 → 2 人；但 400/120 = 4 人
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 400, 0, 0, 0, 400, 0, 0, 0, 2)), 30);
        Map<String, Object> row = row(plan, "朝阳社区");

        assertEquals(4, number(row.get("requiredStaff")), 0.01);
        assertTrue(String.valueOf(row.get("reason")).contains("对口上限"));
    }

    @Test
    @DisplayName("工单量按统计窗口折算成月：14 天的 100 单约等于月 214 单")
    void normalizesOrdersToMonth() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 10, 0, 0, 10, 0, 100, 5, 0, 3)), 14);
        Map<String, Object> row = row(plan, "朝阳社区");

        // 100 * 30 / 14 = 214.28 → 214 单 * 20 分钟
        assertEquals(4280, number(row.get("orderMinutes")), 0.01);
        assertEquals(14, number(plan.get("windowDays")), 0.01);
    }

    @Test
    @DisplayName("有老人但算不出工时，也至少按 1 人算，不出现 0 人社区")
    void neverPlansZeroStaffForPopulatedCommunity() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 3, 0, 0, 0, 0, 0, 0, 0, 0)), 30);
        Map<String, Object> row = row(plan, "朝阳社区");

        assertEquals(1, number(row.get("requiredStaff")), 0.01);
        assertEquals("无人值守", row.get("verdict"));
        assertEquals("high", row.get("tone"));
    }

    @Test
    @DisplayName("没有在岗人员时不给负荷率，避免除零变成 Infinity")
    void loadRateIsNullWithoutStaff() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 50, 5, 10, 20, 15, 40, 4, 1, 0)), 30);
        Map<String, Object> row = row(plan, "朝阳社区");

        assertNull(row.get("loadRate"));
        assertTrue(number(row.get("loadRateAfterOne")) > 0);
        assertNull(row.get("eldersPerStaff"));
    }

    @Test
    @DisplayName("负荷率＝所需工时占现有编制的比例，加 1 人后负荷率减半")
    void loadRateComparesNeedToCapacity() {
        // 120 位中风险 = 120 次走访 = 4800 分钟，占一个人月工时（6336）的 75.8%
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 120, 0, 0, 120, 0, 0, 0, 0, 1)), 30);
        Map<String, Object> row = row(plan, "朝阳社区");

        assertEquals(4800, number(row.get("needMinutes")), 0.01);
        assertEquals(75.8, number(row.get("loadRate")), 0.1);
        assertEquals(37.9, number(row.get("loadRateAfterOne")), 0.1);
        assertEquals("人岗匹配", row.get("verdict"));
    }

    @Test
    @DisplayName("缺的社区排最前，富余的排最后")
    void sortsByGapThenElders() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("富余社区", 10, 0, 0, 5, 5, 0, 0, 0, 4),
                demand("匹配社区", 20, 0, 0, 20, 0, 0, 0, 0, 1),
                demand("缺编社区", 300, 30, 60, 120, 90, 200, 30, 2, 1)), 30);

        assertEquals("缺编社区", rows(plan).get(0).get("community"));
        assertEquals("富余社区", rows(plan).get(rows(plan).size() - 1).get("community"));
    }

    @Test
    @DisplayName("跨社区借调只对消到刚好匹配，且不把富余社区抽空")
    void transferLeavesAtLeastOneStaff() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("缺编社区", 300, 30, 60, 120, 90, 200, 30, 2, 1),
                demand("富余社区", 20, 0, 0, 10, 10, 0, 0, 0, 5)), 30);

        List<Map<String, Object>> transfers = listOf(plan, "transfers");
        assertEquals(1, transfers.size());
        Map<String, Object> transfer = transfers.get(0);
        assertEquals("富余社区", transfer.get("from"));
        assertEquals("缺编社区", transfer.get("to"));
        // 富余 4 人，但必须留 1 人，最多出 4；缺口 3 人，所以只调 3
        assertEquals(3, number(transfer.get("count")), 0.01);
    }

    @Test
    @DisplayName("只有 1 人的社区即使算出富余也不出人")
    void singleStaffCommunityNeverDonates() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("缺编社区", 300, 30, 60, 120, 90, 200, 30, 2, 1),
                demand("独苗社区", 2, 0, 0, 0, 2, 0, 0, 0, 1)), 30);

        assertTrue(listOf(plan, "transfers").isEmpty());
    }

    @Test
    @DisplayName("算出富余但在办单大面积超时的社区不当支援方：账面对得上，实况对不上")
    void backloggedCommunityIsNotDonor() {
        // 20 位老人、5 人：工时口径富余 4 人；但 4 单在办里 2 单超时
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("缺编社区", 300, 30, 60, 120, 90, 200, 30, 2, 1),
                demand("积压社区", 20, 0, 0, 10, 10, 8, 4, 2, 5)), 30);

        assertTrue(listOf(plan, "transfers").isEmpty(), "有积压的社区不应出现在调配方案里");
        Map<String, Object> row = row(plan, "积压社区");
        assertEquals(-4, number(row.get("gap")), 0.01);
        assertFalse((Boolean) row.get("donatable"));
        // 富余但有积压要标黄提醒人工复核，不能标成可以外调
        assertEquals("medium", row.get("tone"));
        assertEquals("富余但积压", row.get("verdict"));
        assertTrue(String.valueOf(row.get("advice")).contains("不建议现在外调"));

        boolean transferAdvice = listOf(plan, "advices").stream()
                .anyMatch(item -> String.valueOf(item.get("title")).contains("可外调"));
        assertFalse(transferAdvice, "不应给出可外调建议：" + listOf(plan, "advices"));
    }

    @Test
    @DisplayName("积压判定要有最小单量：一单超时不算积压，超过两成才算")
    void backloggedNeedsEnoughOrders() {
        assertFalse(ResourcePlanner.isBacklogged(1, 1));
        assertFalse(ResourcePlanner.isBacklogged(2, 2));
        assertFalse(ResourcePlanner.isBacklogged(10, 1));
        assertTrue(ResourcePlanner.isBacklogged(10, 2));
    }

    @Test
    @DisplayName("人手不缺但超时高时，提示先查派单而不是加人")
    void flagsDispatchProblemInsteadOfHeadcount() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 20, 0, 0, 20, 0, 30, 10, 4, 3)), 30);

        boolean found = listOf(plan, "advices").stream()
                .anyMatch(item -> String.valueOf(item.get("title")).contains("人手不缺但超时偏高"));
        assertTrue(found, "应当给出'先查派单'的建议：" + listOf(plan, "advices"));
    }

    @Test
    @DisplayName("全区汇总的缺口合计等于各社区缺口之和，人数也对得上")
    void summaryMatchesRows() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("缺编社区", 300, 30, 60, 120, 90, 200, 30, 2, 1),
                demand("富余社区", 20, 0, 0, 10, 10, 0, 0, 0, 5)), 30);

        List<Map<String, Object>> rows = rows(plan);
        int gapSum = rows.stream().mapToInt(item -> (int) number(item.get("gap"))).sum();
        int staffSum = rows.stream().mapToInt(item -> (int) number(item.get("staff"))).sum();
        int requiredSum = rows.stream().mapToInt(item -> (int) number(item.get("requiredStaff"))).sum();

        var summary = (Map<?, ?>) plan.get("summary");
        assertEquals(gapSum, (int) number(summary.get("gap")));
        assertEquals(staffSum, (int) number(summary.get("staff")));
        assertEquals(requiredSum, (int) number(summary.get("requiredStaff")));
        assertEquals(rows.size(), (int) number(summary.get("communities")));
    }

    @Test
    @DisplayName("工时全为 0 的社区不报负荷率，也不会因为除零崩掉")
    void emptyCommunityIsSafe() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("空社区", 0, 0, 0, 0, 0, 0, 0, 0, 0)), 30);
        Map<String, Object> row = row(plan, "空社区");

        assertEquals(0, number(row.get("requiredStaff")), 0.01);
        assertEquals(0, number(row.get("loadRate")), 0.01);
        assertNotNull(plan.get("notes"));
        assertFalse(listOf(plan, "communities").isEmpty());
    }

    @Test
    @DisplayName("建议里承诺的负荷率按实际增配人数算，不能拿加 1 人的效果冒充")
    void adviceQuotesLoadRateAfterFillingTheWholeGap() {
        // 需 20200 分钟、现有 2 人（12672 分钟）→ 负荷 159.4%，缺 2 人
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("朝阳社区", 300, 30, 60, 120, 90, 200, 30, 2, 2)), 30);
        Map<String, Object> row = row(plan, "朝阳社区");

        assertEquals(2, number(row.get("gap")), 0.01);
        // 补足 2 人后 20200 / (4*6336) = 79.7%
        assertEquals(79.7, number(row.get("loadRateAfterFill")), 0.1);
        // 只加 1 人时是 106.3%，那是"还差一点"的画面，不能写进"建议增配 2 人"的结论里
        assertEquals(106.3, number(row.get("loadRateAfterOne")), 0.1);
        String advice = String.valueOf(row.get("advice"));
        assertTrue(advice.contains("编配到位"), advice);
        assertTrue(advice.contains("80%"), advice);
        assertFalse(advice.contains("106"), advice);
    }

    @Test
    @DisplayName("老人档案缺社区时单独提示补录：不占社区名额、不被借调、排最后")
    void unassignedEldersAreReportedSeparately() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("缺编社区", 300, 30, 60, 120, 90, 200, 30, 2, 1),
                demand("富余社区", 20, 0, 0, 10, 10, 0, 0, 0, 5),
                unassigned(10, 0, 0, 0)), 30);

        List<Map<String, Object>> rows = rows(plan);
        Map<?, ?> summary = (Map<?, ?>) plan.get("summary");
        assertEquals(2, number(summary.get("communities")), 0.01);
        assertEquals(10, number(summary.get("unassignedElders")), 0.01);
        // 缺编与富余仍按真实片区算，未分配社区不参与
        assertEquals(3, number(summary.get("shortage")), 0.01);

        Map<String, Object> target = rows.get(rows.size() - 1);
        assertEquals("未分配社区", target.get("community"));
        assertEquals("待补社区归属", target.get("verdict"));
        assertTrue(String.valueOf(target.get("advice")).contains("补齐社区归属"));

        // 借调只发生在两个真实片区之间
        List<Map<String, Object>> transfers = listOf(plan, "transfers");
        assertEquals(1, transfers.size());
        assertEquals("缺编社区", transfers.get(0).get("to"));
        assertTrue(transfers.stream().noneMatch(item -> "未分配社区".equals(item.get("to"))));

        assertTrue(listOf(plan, "advices").stream()
                .anyMatch(item -> String.valueOf(item.get("title")).contains("未标注所属社区")));
    }

    @Test
    @DisplayName("全区缺口与富余分开报：净值会互相抵消，净 0 不代表各区都够人")
    void summaryReportsShortageAndSpareSeparately() {
        Map<String, Object> plan = ResourcePlanner.plan(List.of(
                demand("缺编一区", 300, 30, 60, 120, 90, 200, 30, 2, 0),
                demand("富余一区", 20, 0, 0, 10, 10, 0, 0, 0, 6),
                demand("积压社区", 20, 0, 0, 10, 10, 8, 4, 2, 5)), 30);

        Map<?, ?> summary = (Map<?, ?>) plan.get("summary");
        // 缺编一区需 4 人、0 人在岗 → 缺口 4
        assertEquals(4, number(summary.get("shortage")), 0.01);
        // 富余一区富余 5 人但必须留 1 人 → 最多出 5
        // 积压社区账面富余 4 人，却压着一堆超时单，不能算作可调剂
        assertEquals(5, number(summary.get("spare")), 0.01);
        assertEquals(1, number(summary.get("understaffed")), 0.01);
        assertEquals(2, number(summary.get("surplus")), 0.01);
    }
}
