package com.example.ylysh.agent;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自检回归：盯住最容易出错的解析与判定边界。
 * 这些函数不查库、纯规则，单测成本低，却能挡住「把 8 点当体重」这类线上低级错误。
 */
class AgentSelfCheckTest {

    @Test
    void vitalValueShouldFollowTypeKeywordNotLeadTime() {
        Map<String, Object> parsed = AgentToolRegistry.parseVital("今天早上8点体重60公斤");
        assertEquals("weight", parsed.get("type"));
        assertEquals("60", String.valueOf(parsed.get("value")));
    }

    @Test
    void bloodPressureShouldParseSystolicAndDiastolic() {
        Map<String, Object> parsed = AgentToolRegistry.parseVital("今天血压150/95");
        assertEquals(150, parsed.get("systolic"));
        assertEquals(95, parsed.get("diastolic"));
    }

    @Test
    void dueShouldRoundTripIsoDateTime() {
        LocalDateTime stored = LocalDate.now().plusDays(3).atTime(9, 0);
        LocalDateTime parsed = AgentToolRegistry.parseDue(stored.toString());
        assertNotNull(parsed);
        assertEquals(stored, parsed);
    }

    @Test
    void dueShouldUnderstandTomorrowMorning() {
        LocalDateTime parsed = AgentToolRegistry.parseDue("明天上午9点带她去复诊");
        assertNotNull(parsed);
        assertEquals(LocalDate.now().plusDays(1), parsed.toLocalDate());
        assertEquals(9, parsed.getHour());
    }

    @Test
    void pastDueShouldBeMovedToFuture() {
        LocalDateTime parsed = AgentToolRegistry.parseDue("2020-01-01T08:00");
        assertNotNull(parsed);
        assertTrue(parsed.isAfter(LocalDateTime.now()));
    }

    @Test
    void confirmationShouldNotTreatQuestionAsConfirm() {
        assertEquals(AgentConfirmation.Action.NONE, AgentConfirmation.detect("她好不好"));
        assertEquals(AgentConfirmation.Action.CONFIRM, AgentConfirmation.detect("确认"));
        assertEquals(AgentConfirmation.Action.CANCEL, AgentConfirmation.detect("先不要了"));
    }

    @Test
    void emergencyShouldIgnoreEducationalQuestions() {
        assertNull(AgentEmergencyDetector.detect("怎么预防摔倒"));
        assertNotNull(AgentEmergencyDetector.detect("她刚才摔倒了"));
    }

    @Test
    void addMedicationQuestionShouldPlanCreateTool() {
        assertTrue(AgentIntentPlanner.tools("给老人加上99感冒冲剂这个药每天9点吃")
                .contains("plan.create"));
    }

    @Test
    void newPlanShouldParseDrugTimeAndDosage() {
        Map<String, Object> parsed = AgentToolRegistry.parseNewPlan(
                "给老人加上99感冒冲剂这个药每天9点吃");
        assertEquals("99感冒冲剂", parsed.get("drug"));
        assertEquals(1, parsed.get("times"));
        assertEquals("09:00", parsed.get("time"));
        assertEquals("1袋", AgentToolRegistry.defaultDosage("99感冒冲剂"));

        Map<String, Object> threeTimes = AgentToolRegistry.parseNewPlan("加个阿司匹林，一天三次");
        assertEquals("阿司匹林", threeTimes.get("drug"));
        assertEquals(3, threeTimes.get("times"));
    }

    @Test
    void familyPageQuestionsShouldPlanMatchingTools() {
        assertTrue(AgentIntentPlanner.tools("今天还有哪顿没吃").contains("dose.board"));
        assertTrue(AgentIntentPlanner.tools("最近有哪些服药记录").contains("record.list"));
        assertTrue(AgentIntentPlanner.tools("最近血压怎么样").contains("vital.summary"));
        assertTrue(AgentIntentPlanner.tools("复诊安排在哪天").contains("followup.list"));
        assertTrue(AgentIntentPlanner.tools("我提醒过她吗").contains("reminder.list"));
        assertTrue(AgentIntentPlanner.tools("药还够吗").contains("stock.alerts"));
        assertTrue(AgentIntentPlanner.tools("有没有新通知").contains("notify.inbox"));
        assertTrue(AgentIntentPlanner.tools("还有谁在照护她").contains("family.members"));
        assertTrue(AgentIntentPlanner.tools("提醒她吃二甲双胍").contains("reminder.send"));
        assertTrue(AgentIntentPlanner.tools("把二甲双胍改成每次两片").contains("plan.update"));
        assertTrue(AgentIntentPlanner.tools("最近有哪些检查报告").contains("case.list"));
        assertTrue(AgentIntentPlanner.tools("我照护压力大吗").contains("caregiver.history"));
        assertTrue(AgentIntentPlanner.tools("去医院要带什么").contains("travel.pack"));
        assertTrue(AgentIntentPlanner.tools("活动范围设在哪").contains("geofence.list"));
        assertTrue(AgentIntentPlanner.tools("通知设置是什么").contains("notify.preference"));
        assertTrue(AgentIntentPlanner.tools("绑定码是多少").contains("family.bindcode"));
        assertTrue(AgentIntentPlanner.tools("把通知免打扰设成22点到7点").contains("notify.preference.update"));
        assertTrue(!AgentIntentPlanner.tools("通知设置是什么").contains("notify.inbox"));
        assertTrue(!AgentIntentPlanner.tools("活动范围设在哪").contains("location.track"));
    }

    @Test
    void everyFamilyWriteToolMustBeMutating() {
        List<String> writes = List.of("plan.create", "plan.update", "dose.mark", "reminder.send",
                "followup.create", "stock.refill", "sos.ack", "notify.ack", "case.delete",
                "caregiver.submit", "geofence.save", "geofence.delete",
                "notify.preference.update", "family.approve", "family.reject",
                "family.member.remove", "family.transferPrimary", "care.visitPrep",
                "followup.reschedule", "followup.complete", "followup.cancel",
                "followup.restore", "case.createTask", "alert.confirm", "alert.dismiss",
                "elder.profile.update", "device.bind", "device.unbind",
                "device.restart", "device.calibrate", "workflow.medicationSetup");
        assertTrue(AgentTool.MUTATING_TOOLS.containsAll(writes),
                "家庭端写工具必须全部登记在 MUTATING_TOOLS，否则会绕过二次确认：" + writes);
    }

    @Test
    void sensitiveWritesMustNotBeLowRisk() {
        // 会改账号关系、设备归属或多步批量写入的工具，必须显式定级为中等以上
        List<String> sensitive = List.of("family.unbind.request",
                "elder.profile.update", "device.bind", "device.unbind", "device.restart",
                "device.calibrate", "workflow.medicationSetup");
        List<String> unrated = sensitive.stream()
                .filter(name -> AgentRiskPolicy.of(name) == AgentRiskPolicy.Level.LOW)
                .sorted()
                .toList();
        assertTrue(unrated.isEmpty(),
                "敏感写工具必须在 AgentRiskPolicy 定级为中等以上，否则会以低风险直接执行：" + unrated);
    }

    @Test
    void taskSetShouldCompleteAllCases() {
        Map<String, Object> report = AgentTaskSet.evaluate();
        assertEquals(100.0, report.get("completionRate"),
                "任务级评测必须全部通过，未通过项：" + report.get("items"));
        assertTrue(((Number) report.get("total")).intValue() >= 20);
    }

    @Test
    void answerCacheShouldExpireAndInvalidate() {
        AgentAnswerCache cache = new AgentAnswerCache(8, 5_000);
        String key = cache.key(1L, 2L, "safety", "/dashboard", "今天吃药了吗");
        cache.put(key, "已确认 2 剂", "规则引擎");
        assertNotNull(cache.get(key));
        cache.invalidate();
        assertNull(cache.get(key));
    }
}
