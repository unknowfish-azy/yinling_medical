package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本地答复合成回归：问什么就要先答什么，而不是把工具摘要拼成一段。
 */
class AgentAnswerComposerTest {

    private static Map<String, Object> result(String tool, String summary, Map<String, Object> data) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tool", tool);
        result.put("summary", summary);
        result.put("data", data);
        return result;
    }

    private static Map<String, Object> adherenceData(Integer days, int due, int confirmed,
                                                     int suspected, int severe, int pending, Double rate) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("due", due);
        data.put("confirmed", confirmed);
        data.put("suspected", suspected);
        data.put("severe", severe);
        data.put("pending", pending);
        data.put("rate", rate);
        return data;
    }

    @Test
    @DisplayName("没有收到确认时不报 0%，直接说还没收到记录")
    void noRecordIsNotZeroPercent() {
        String reply = AgentAnswerComposer.compose("她今天吃药了吗",
                List.of(result("record.adherence", "近 1 天应服 3 剂，目前还没有任何确认或漏服记录",
                        adherenceData(1, 3, 0, 0, 0, 0, null))),
                "王秀兰", false);
        assertTrue(reply.contains("还没有收到服药确认记录"), reply);
        assertFalse(reply.contains("0%"), "没确认不等于没吃药，不能报 0%：" + reply);
    }

    @Test
    @DisplayName("有结果时先给结论：已确认几剂、依从率多少")
    void adherenceAnswersDirectly() {
        String reply = AgentAnswerComposer.compose("她最近吃药怎么样",
                List.of(result("record.adherence", "摘要不应出现",
                        adherenceData(7, 6, 4, 1, 0, 1, 66.7))),
                "王秀兰", false);
        assertTrue(reply.startsWith("近 7 天应服 6 剂，已确认 4 剂，依从率 66.7%"), reply);
        assertTrue(reply.contains("待确认"), reply);
    }

    @Test
    @DisplayName("用药计划给出药名与时间，而不是只报条数")
    void plansListNames() {
        Map<String, Object> planA = new LinkedHashMap<>();
        planA.put("time", "08:00");
        planA.put("medicineName", "阿司匹林");
        planA.put("dosage", "1 片");
        planA.put("criticality", "L1");
        Map<String, Object> planB = new LinkedHashMap<>();
        planB.put("time", "20:00");
        planB.put("medicineName", "氨氯地平");
        planB.put("dosage", "1 片");
        planB.put("criticality", "L2");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", 2);
        data.put("plans", List.of(planA, planB));

        String reply = AgentAnswerComposer.compose("她吃什么药",
                List.of(result("plan.list", "当前启用 2 条用药计划", data)), "王秀兰", false);
        assertTrue(reply.contains("目前在服 2 种药"), reply);
        assertTrue(reply.contains("阿司匹林"), reply);
        assertTrue(reply.contains("1 种是关键药"), reply);
    }

    @Test
    @DisplayName("异常记录引用最近一次原话，方便家属判断")
    void alertsQuoteLatest() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("time", "09:12");
        item.put("text", "今天有点头晕");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", 2);
        data.put("days", 7);
        data.put("items", List.of(item));

        String reply = AgentAnswerComposer.compose("她最近有没有异常",
                List.of(result("record.alerts", "近 7 天有 2 条需关注记录", data)), "王秀兰", false);
        assertTrue(reply.contains("近 7 天有 2 条需关注记录"), reply);
        assertTrue(reply.contains("今天有点头晕"), reply);
    }

    @Test
    @DisplayName("风险分先给分值，再给原因与建议")
    void riskLeadsWithScore() {
        Map<String, Object> forecast = new LinkedHashMap<>();
        forecast.put("expectedMissed", 3);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("score", 82);
        data.put("level", "高风险");
        data.put("factors", List.of("近 7 天漏服 4 次", "夜间血压偏高"));
        data.put("forecast", forecast);

        String reply = AgentAnswerComposer.compose("她风险高吗",
                List.of(result("risk.score", "AI 风险分 82（高风险）", data)), "王秀兰", false);
        assertTrue(reply.startsWith("AI 风险分 82（高风险）"), reply);
        assertTrue(reply.contains("预计漏服 3 次"), reply);
        assertTrue(reply.contains("转社区工单"), reply);
    }

    @Test
    @DisplayName("多工具结果只补一条相关状态，不倾倒全部摘要")
    void supplementIsOneSentence() {
        Map<String, Object> alerts = new LinkedHashMap<>();
        alerts.put("count", 2);
        alerts.put("days", 7);
        alerts.put("items", List.of());

        String reply = AgentAnswerComposer.compose("她今天吃药了吗",
                List.of(result("record.adherence", "摘要不应出现",
                                adherenceData(1, 2, 1, 0, 0, 1, 50.0)),
                        result("record.alerts", "近 7 天有 2 条需关注记录", alerts)),
                "王秀兰", false);
        assertTrue(reply.contains("另外，近 7 天有 2 条需关注记录"), reply);
        assertEquals(1, count(reply, "另外，"), "补充信息只留一条：" + reply);
    }

    @Test
    @DisplayName("多个工具自带的声明只保留一次")
    void disclaimersDeduplicated() {
        String withClaim = "她有过高血压病史" + AgentDisclaimer.RECORD;
        String reply = AgentAnswerComposer.compose("她有什么病",
                List.of(result("medical.record", withClaim, Map.of()),
                        result("elder.profile", "王秀兰，78 岁" + AgentDisclaimer.RECORD, Map.of())),
                "王秀兰", false);
        assertEquals(1, count(reply, AgentDisclaimer.RECORD), "声明不能重复：" + reply);
    }

    @Test
    @DisplayName("简报类问题把多项结论压成一句，不丢段也不倾倒数据")
    void briefKeepsEverySection() {
        Map<String, Object> planData = new LinkedHashMap<>();
        planData.put("count", 2);
        planData.put("plans", List.of(Map.of("time", "08:00", "medicineName", "阿司匹林")));
        Map<String, Object> alertsData = new LinkedHashMap<>();
        alertsData.put("count", 0);
        alertsData.put("days", 7);
        alertsData.put("items", List.of());

        String reply = AgentAnswerComposer.compose("今天的照护简报",
                List.of(result("plan.list", "当前启用 2 条用药计划", planData),
                        result("record.adherence", "摘要不应出现",
                                adherenceData(7, 4, 2, 0, 0, 0, 50.0)),
                        result("record.alerts", "近 7 天没有需关注的语音异常", alertsData)),
                "王秀兰", false);
        assertTrue(reply.startsWith("今天的照护情况："), reply);
        assertTrue(reply.contains("在服 2 种药"), reply);
        assertTrue(reply.contains("依从率 50%"), reply);
        assertTrue(reply.contains("近 7 天无异常"), reply);
    }

    @Test
    @DisplayName("周报把依从率、漏服与风险分说成一句")
    void weeklyCombinesMetrics() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", 7);
        data.put("due", 6);
        data.put("confirmed", 4);
        data.put("suspected", 1);
        data.put("severe", 0);
        data.put("adherence", 66.7);
        data.put("riskScore", 62);
        data.put("riskLevel", "中风险");

        String reply = AgentAnswerComposer.compose("这周情况怎么样",
                List.of(result("report.weekly", "摘要不应出现", data)), "王秀兰", false);
        assertTrue(reply.contains("依从率 66.7%"), reply);
        assertTrue(reply.contains("漏服 1 次"), reply);
        assertTrue(reply.contains("风险分 62（中风险）"), reply);
    }

    @Test
    @DisplayName("设备状态逐台说在线与电量，并给出处置建议")
    void deviceExplainsEachUnit() {
        Map<String, Object> online = new LinkedHashMap<>();
        online.put("name", "手环");
        online.put("online", true);
        online.put("battery", 76);
        Map<String, Object> offline = new LinkedHashMap<>();
        offline.put("name", "智能药盒");
        offline.put("online", false);
        offline.put("battery", 12);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", 2);
        data.put("devices", List.of(online, offline));

        String reply = AgentAnswerComposer.compose("设备状态正常吗",
                List.of(result("device.status", "摘要不应出现", data)), "王秀兰", false);
        assertTrue(reply.contains("智能药盒离线、电量 12%"), reply);
        assertTrue(reply.contains("检查网络"), reply);
    }

    @Test
    @DisplayName("位置问题先说在哪，再说外出与围栏")
    void locationLeadsWithPlace() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("currentAddress", "小区花园");
        data.put("outMinutes", 45);
        data.put("distanceKm", 1.2);
        data.put("geofenceAlert", false);

        String reply = AgentAnswerComposer.compose("她现在在哪",
                List.of(result("location.track", "摘要不应出现", data)), "王秀兰", false);
        assertTrue(reply.startsWith("现在在 小区花园"), reply);
        assertTrue(reply.contains("外出约 45 分钟"), reply);
        assertTrue(reply.contains("在活动范围内"), reply);
    }

    @Test
    @DisplayName("知识库只讲最相关的一条，并提示遵医嘱")
    void knowledgeSummarizesFirstHit() {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", "阿司匹林服药注意");
        hit.put("content", "建议饭后服用，避免空腹刺激胃黏膜。");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", 1);
        data.put("hits", List.of(hit));

        String reply = AgentAnswerComposer.compose("阿司匹林怎么吃",
                List.of(result("knowledge.search", "摘要不应出现", data)), "王秀兰", false);
        assertTrue(reply.contains("《阿司匹林服药注意》"), reply);
        assertTrue(reply.contains("遵医嘱"), reply);
    }

    @Test
    @DisplayName("知识答复带来源与复核日期，弱命中先提示不完全匹配")
    void knowledgeKeepsProvenanceAndTier() {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", "皮肤压疮早发现");
        hit.put("content", "受压部位发红要尽早评估，避免继续受压和摩擦。");
        hit.put("source", "社区护理手册");
        hit.put("reviewedAt", "2026-11-20");
        hit.put("stale", true);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", 1);
        data.put("tier", "related");
        data.put("hits", List.of(hit));

        String reply = AgentAnswerComposer.compose("压疮发红还能翻身吗",
                List.of(result("knowledge.search", "摘要不应出现", data)), "王秀兰", false);
        assertTrue(reply.contains("没有完全匹配"), reply);
        assertTrue(reply.contains("来源：社区护理手册"), reply);
        assertTrue(reply.contains("复核：2026-11-20"), reply);
        assertTrue(reply.contains("内容较早"), "过期条目必须提示核对最新指南：" + reply);
    }

    @Test
    @DisplayName("没有任何数据时给出可操作的换问法建议")
    void emptyResultsSuggest() {
        String reply = AgentAnswerComposer.compose("她怎么样", List.of(), "王秀兰", false);
        assertTrue(reply.contains("王秀兰最近的用药情况"), reply);
    }

    private static int count(String text, String part) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(part, index)) >= 0) {
            count++;
            index += part.length();
        }
        return count;
    }
}
