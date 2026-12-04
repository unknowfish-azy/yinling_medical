package com.example.ylysh.home;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("首页每日照护小结：窗口分开、-1 不算证据、数字只从 facts 出")
class DailyBriefComposerTest {

    private static Map<String, Object> baseFacts() {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("elderCount", 1);
        facts.put("elderName", "王秀兰");
        facts.put("yesterdayLabel", "11月17日");
        facts.put("windowDays", 14);
        return facts;
    }

    @Test
    @DisplayName("已确认与漏服都有时按昨天口径拼句子，风险分写明 14 天窗口")
    void normalFacts() {
        Map<String, Object> facts = baseFacts();
        facts.put("due", 6);
        facts.put("confirmed", 4);
        facts.put("known", 6);
        facts.put("missed", 2);
        facts.put("adherence", 67);
        facts.put("adherence14d", 90);
        facts.put("risk", 37);
        facts.put("riskLevel", "中");
        facts.put("expectedMissed", 1);
        facts.put("alerts", 2);
        facts.put("weakDrugs", List.of("华法林", "二甲双胍"));

        Map<String, Object> brief = DailyBriefComposer.compose(facts);
        String text = String.valueOf(brief.get("text"));
        // 漏服与已确认并列，不能写成「已确认 4 剂（其中 2 剂漏服）」
        assertTrue(text.contains("11月17日应服 6 剂，已确认 4 剂、漏服 2 剂"));
        assertFalse(text.contains("其中 2 剂漏服"));
        assertTrue(text.contains("当日依从率 67%"));
        assertTrue(text.contains("王秀兰近 14 天风险分 37（中）"));
        assertTrue(text.contains("未来 24 小时预计漏服 1 次"));
        assertTrue(text.contains("优先复习华法林、二甲双胍"));
        // 预警条数与「异常预警」页同范围（全部时间、所有绑定老人），不带 14 天窗口
        assertTrue(text.contains("有 2 条需关注的记录"));
        // 14 天依从率不能混进昨天的句子
        assertFalse(text.contains("依从率 90%"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) brief.get("facts")).get("rateAvailable"));
    }

    @Test
    @DisplayName("没有任何确认或漏服记录时不报 0%")
    void noEvidenceNeverSaysZeroPercent() {
        Map<String, Object> facts = baseFacts();
        facts.put("due", 6);
        facts.put("known", 0);
        facts.put("adherence", -1);

        Map<String, Object> brief = DailyBriefComposer.compose(facts);
        String text = String.valueOf(brief.get("text"));
        assertTrue(text.contains("没有收到确认或漏服记录"));
        // 澄清句里会出现「不是 0%」，但不能出现「依从率 0%」或「-1%」
        assertFalse(text.contains("依从率 0%"));
        assertFalse(text.contains("-1%"));
        assertTrue(text.contains("不是 0%"));
        assertEquals(Boolean.FALSE, ((Map<?, ?>) brief.get("facts")).get("rateAvailable"));
    }

    @Test
    @DisplayName("风险分缺失时明说没算出来，不写「无风险」")
    void missingRiskSaysUnknown() {
        Map<String, Object> brief = DailyBriefComposer.compose(baseFacts());
        String text = String.valueOf(brief.get("text"));
        assertTrue(text.contains("没有需要确认的服药安排"));
        assertTrue(text.contains("风险分还没有算出来"));
        assertFalse(text.contains("无风险"));
        assertEquals(Boolean.FALSE, ((Map<?, ?>) brief.get("facts")).get("riskAvailable"));
    }

    @Test
    @DisplayName("依从率保留一位小数；调用方误传 0% 时零已知结果仍判为不可用")
    void decimalRateAndZeroGuard() {
        Map<String, Object> facts = baseFacts();
        facts.put("due", 6);
        facts.put("confirmed", 4);
        facts.put("known", 6);
        facts.put("adherence", 66.7);
        Map<String, Object> brief = DailyBriefComposer.compose(facts);
        assertTrue(String.valueOf(brief.get("text")).contains("当日依从率 66.7%"));

        facts.put("known", 0);
        facts.put("adherence", 0);
        Map<String, Object> guarded = DailyBriefComposer.compose(facts);
        assertEquals(Boolean.FALSE, ((Map<?, ?>) guarded.get("facts")).get("rateAvailable"));
        assertFalse(String.valueOf(guarded.get("text")).contains("依从率 0%"));
    }

    @Test
    @DisplayName("未绑定老人时直说没绑定，不伪装成「昨天没有安排」")
    void noElderSaysNoBinding() {
        Map<String, Object> brief = DailyBriefComposer.compose(Map.of());
        String text = String.valueOf(brief.get("text"));
        assertTrue(text.contains("还没有绑定照看的老人"));
    }

    @Test
    @DisplayName("预测 0.7 次要四舍五入成 1 次，不能截断成「暂无漏服预测」")
    void forecastRoundsInsteadOfTruncating() {
        Map<String, Object> facts = baseFacts();
        facts.put("risk", 40);
        facts.put("expectedMissed", 0.7);
        Map<String, Object> brief = DailyBriefComposer.compose(facts);
        String text = String.valueOf(brief.get("text"));
        assertTrue(text.contains("预计漏服 1 次"));
        assertFalse(text.contains("暂无漏服预测"));
    }

    @Test
    @DisplayName("没绑定老人时今日重点说的是「绑定后才有」，不是「风险分还没算出来」")
    void noElderDoesNotPretendRiskIsPending() {
        Map<String, Object> brief = DailyBriefComposer.compose(Map.of());
        String text = String.valueOf(brief.get("text"));
        assertTrue(text.contains("绑定老人后"));
        assertFalse(text.contains("风险分还没有算出来"));
        assertFalse(text.contains("没有需要关注的异常记录"));
    }

    @Test
    @DisplayName("计划已删但仍有记录时说清来源，不写成「应服 0 剂、依从率 100%」")
    void recordsWithoutDueDoNotClaimZeroDue() {
        Map<String, Object> facts = baseFacts();
        facts.put("due", 0);
        facts.put("confirmed", 1);
        facts.put("known", 1);
        facts.put("adherence", 100);
        Map<String, Object> brief = DailyBriefComposer.compose(facts);
        String text = String.valueOf(brief.get("text"));
        assertTrue(text.contains("计划里没有需要服的药"));
        assertTrue(text.contains("收到 1 条服药记录"));
        assertFalse(text.contains("应服 0 剂"));
    }

    @Test
    @DisplayName("-1 的依从率只回显不出口，即使有已知结果也不编造百分比")
    void minusOneIsNotARate() {
        Map<String, Object> facts = baseFacts();
        facts.put("due", 6);
        facts.put("confirmed", 3);
        facts.put("known", 3);
        facts.put("adherence", -1);

        Map<String, Object> brief = DailyBriefComposer.compose(facts);
        String text = String.valueOf(brief.get("text"));
        assertTrue(text.contains("当日依从率暂不可用"));
        assertFalse(text.contains("依从率 -1%"));
        assertEquals(Integer.valueOf(-1), ((Map<?, ?>) brief.get("facts")).get("adherence"));
        assertEquals(Boolean.FALSE, ((Map<?, ?>) brief.get("facts")).get("rateAvailable"));
    }
}
