package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 能力覆盖回归：项目已有的基础功能，用户换个口语说法也必须能选到对应工具。
 * <p>
 * 起因是实测反馈「看一下药都还剩下多少」被答成「系统无库存数据支持」、
 * 「取消明天早上 9 点的感冒冲剂」被答成「请到系统中操作」——不是没有数据，
 * 是本地意图词表只认固定说法，换个说法就整条链路不触发。
 * 这里按「能力 → 多种说法 → 期望工具」锁住覆盖，新增功能时同步补一行。
 */
class AgentCapabilityCoverageTest {

    private static void assertRoutes(String expected, String... questions) {
        for (String question : questions) {
            List<String> tools = AgentIntentPlanner.tools(question);
            assertTrue(tools.contains(expected),
                    "「" + question + "」应命中 " + expected + "，实际命中 " + tools);
        }
    }

    @Test
    @DisplayName("问药品余量的多种说法都应查库存总览")
    void stockOverviewPhrasings() {
        assertRoutes("stock.query",
                "看一下药都还剩下多少",
                "这些药还剩多少",
                "药还有多少",
                "每种药够吃几天",
                "算算药品余量",
                "库存还有多少");
    }

    @Test
    @DisplayName("问快没药/要不要补药仍走低库存告警")
    void lowStockPhrasings() {
        assertRoutes("stock.alerts",
                "有没有药快没了",
                "要不要补药",
                "哪些药快吃完了",
                "药不够吃了");
    }

    @Test
    @DisplayName("取消某一顿用药的多种说法都应命中单剂取消")
    void doseCancelPhrasings() {
        assertRoutes("dose.cancel",
                "取消一包感冒冲剂在明天早上9点的用药",
                "明天早上那顿感冒冲剂不吃了",
                "把今晚8点的降压药取消掉",
                "这顿二甲双胍先不吃了");
    }

    @Test
    @DisplayName("取消单剂不能被误判成停用整条用药计划")
    void doseCancelShouldNotDisablePlan() {
        List<String> tools = AgentIntentPlanner.tools("取消一包感冒冲剂在明天早上9点的用药");
        assertTrue(tools.contains("dose.cancel"), "单剂取消未命中：" + tools);
        assertFalse(tools.contains("plan.update"), "单剂取消被误判成停用计划：" + tools);
    }

    @Test
    @DisplayName("改剂量仍走计划修改，不被单剂取消抢走")
    void planDoseChangeStillUsesPlanUpdate() {
        List<String> tools = AgentIntentPlanner.tools("把二甲双胍改成每次两片");
        assertTrue(tools.contains("plan.update"), "计划修改未命中：" + tools);
        assertFalse(tools.contains("dose.cancel"), "计划修改被误判成取消单剂：" + tools);
    }

    @Test
    @DisplayName("取消复诊不能被当成取消用药")
    void followupCancelNotDoseCancel() {
        List<String> tools = AgentIntentPlanner.tools("取消明天上午的复诊");
        assertTrue(tools.contains("followup.cancel"), "取消复诊未命中：" + tools);
        assertFalse(tools.contains("dose.cancel"), "取消复诊被误判成取消单剂：" + tools);
    }

    @Test
    @DisplayName("问老人报平安/打卡应查打卡记录")
    void checkinPhrasings() {
        assertRoutes("checkin.list",
                "她今天报平安了吗",
                "最近打卡正常吗",
                "今天签到没有");
    }
}