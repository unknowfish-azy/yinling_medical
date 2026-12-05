package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 语音 → 意图 → 工具 的覆盖回归。
 * <p>
 * 语音入口最终把规范化后的文本交给 {@link CareAgentService}，因此必须保证：
 * 用户对着麦克风说的常用句子，经过 {@link VoiceCommandParser#normalize} 后
 * 仍能命中正确的工具。否则前端「听懂了」、后端却取错数或答非所问。
 */
@DisplayName("语音指令到功能工具的覆盖")
class VoiceCommandCoverageTest {

    private static final Map<String, String> CASES = new LinkedHashMap<>();

    static {
        // 用药：查询、计划、提醒、补记、库存
        CASES.put("她今天吃药了吗", "record.adherence");
        CASES.put("她今天吃什么药", "plan.list");
        CASES.put("帮我添加阿司匹林，早上八点，一次一片", "plan.create");
        CASES.put("把阿司匹林的提醒改到晚上八点", "plan.updateRemind");
        CASES.put("提醒她吃药", "reminder.send");
        CASES.put("帮我把早上的药补记成吃了", "dose.mark");
        CASES.put("她的药还够吃吗", "stock.alerts");
        // 风险与安全
        CASES.put("评估一下她未来一天的漏服风险", "risk.score");
        CASES.put("最近有没有异常或不舒服", "record.alerts");
        CASES.put("现在有哪些待处理预警", "alert.list");
        CASES.put("确认这条预警", "alert.confirm");
        CASES.put("现在有没有未处理的呼救", "sos.pending");
        CASES.put("她今天去哪了", "location.track");
        CASES.put("手环还有电吗", "device.status");
        CASES.put("把围栏半径设成五百米", "geofence.save");
        // 健康、复诊与知识
        CASES.put("她最近血压怎么样", "vital.summary");
        CASES.put("记录血压130 80", "vital.record");
        CASES.put("下次复诊是什么时候", "followup.list");
        CASES.put("安排下周三去市医院心内科复诊", "followup.create");
        CASES.put("阿司匹林有什么副作用", "knowledge.search");
        CASES.put("帮我生成就医随身包", "travel.pack");
        CASES.put("最近有哪些检查报告", "case.list");
        // 家庭协作与任务
        CASES.put("还有哪些照护任务没完成", "task.list");
        CASES.put("提醒我明天上午带她去复诊", "task.create");
        CASES.put("通知家属今天记得给她量血压", "family.notify");
        CASES.put("给她留言说我晚上回去", "family.message.leave");
        CASES.put("记个交班备注：今天胃口不错", "care.note.add");
        CASES.put("有没有新的通知消息", "notify.inbox");
        CASES.put("把她转给社区重点关注", "workorder.create");
    }

    @Test
    @DisplayName("常用语音说法规范化后都能命中预期工具")
    void voicePhrasesReachExpectedTools() {
        List<String> failures = new java.util.ArrayList<>();
        CASES.forEach((phrase, expected) -> {
            String normalized = VoiceCommandParser.normalize(phrase);
            List<String> tools = AgentIntentPlanner.tools(normalized);
            if (!tools.contains(expected)) {
                failures.add(phrase + " → " + normalized + "，期望 " + expected + "，实际 " + tools);
            }
        });
        assertTrue(failures.isEmpty(), "以下语音说法没有落到预期工具：\n" + String.join("\n", failures));
    }
}