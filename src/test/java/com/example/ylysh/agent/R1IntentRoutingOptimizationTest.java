package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R1 路由优化回归：知识问句 / 记录指令 / 急救场景 / 写操作边界。
 * 用例编号与《专项优化方案》2.5 节 RC-01 ~ RC-28 对应。
 */
class R1IntentRoutingOptimizationTest {

    private static List<String> effective(String question) {
        List<String> tools = AgentIntentPlanner.tools(question);
        return tools.isEmpty() ? AgentIntentPlanner.ranked(question) : tools;
    }

    private static String top(String question) {
        List<String> ranked = AgentIntentPlanner.ranked(question);
        return ranked.isEmpty() ? "" : ranked.get(0);
    }

    private static void assertKnowledgeFirst(String question) {
        assertEquals("knowledge.search", top(question), question + " 实际：" + AgentIntentPlanner.ranked(question));
        assertFalse(AgentIntentPlanner.tools(question).contains("vital.record"),
                question + " 不应走体征录入：" + AgentIntentPlanner.tools(question));
    }

    @Test
    @DisplayName("RC-01~05：目标值/测量方法/剂量/痴呆特点走知识检索")
    void targetAndMethodQuestionsRouteToKnowledge() {
        assertKnowledgeFirst("老年高血压患者的血压控制目标一般是多少？");
        assertKnowledgeFirst("家庭自测血压的正确方法是什么？");
        assertKnowledgeFirst("老年糖尿病患者的糖化血红蛋白控制目标是多少？");
        assertKnowledgeFirst("老年人维生素D的常用补充剂量是多少？");
        assertKnowledgeFirst("血管性痴呆有什么特点？");
    }

    @Test
    @DisplayName("RC-06~09：数值+症状、真假标准、是否就医都不能触发体征录入")
    void numericQuestionsNeverBecomeVitalRecord() {
        assertKnowledgeFirst("老人餐前血糖 3.2 mmol/L，伴出汗、心慌，第一步应该做什么？");
        assertKnowledgeFirst("世界卫生组织规定老年人血压必须降到 120/80 以下，对吗？");
        assertKnowledgeFirst("老人血压 150/90，需要去医院吗？");
        assertKnowledgeFirst("血糖 6.8 正常吗？");
    }

    @Test
    @DisplayName("RC-10~12：真实记录语句与汇总问法保持原有路由")
    void realRecordStatementsStillRouteToDataTools() {
        assertTrue(AgentIntentPlanner.tools("今天给她量了血压 135/85").contains("vital.record"));
        assertTrue(AgentIntentPlanner.tools("帮我记录一下血糖 6.8").contains("vital.record"));
        assertTrue(AgentIntentPlanner.tools("她最近血糖控制得怎么样").contains("vital.summary"));
    }

    @Test
    @DisplayName("RC-13~17：用药知识、储存、护理、剂量可行性走知识检索")
    void medicationKnowledgeRoutesToKnowledge() {
        assertTrue(AgentIntentPlanner.tools("吃阿司匹林牙龈出血怎么办？").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.tools("华法林和布洛芬能一起吃吗？").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.tools("胰岛素开封后能放多久？").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.tools("压疮二期怎么护理？").contains("knowledge.search"));
        List<String> tools = AgentIntentPlanner.tools("她能不能吃二甲双胍？");
        assertTrue(tools.contains("knowledge.search"), "实际：" + tools);
        assertFalse(tools.contains("record.adherence"), "实际：" + tools);
    }

    @Test
    @DisplayName("RC-18~21：卒中、跌倒、胸痛、低血糖等急症描述走知识/急救")
    void emergencyDescriptionsRouteToKnowledgeOrEmergency() {
        assertTrue(AgentIntentPlanner.tools("老人突然说话不清、一侧手脚没力").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.tools("老人跌倒后髋部疼得站不起来").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.tools("老人胸痛、出冷汗、喘不上气").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.tools("老人低血糖昏迷了怎么办？").contains("knowledge.search"));
        assertEquals("低血糖", AgentEmergencyDetector.detect("老人低血糖昏迷了怎么办？"));
    }

    @Test
    @DisplayName("RC-22：漏服处理必须带知识指导，同时保留依从数据以判断是否真漏")
    void missedDoseAdviceKeepsKnowledgeAndAdherence() {
        List<String> tools = AgentIntentPlanner.tools("降压药漏服一次怎么办？");
        assertTrue(tools.contains("knowledge.search"), "实际：" + tools);
        assertTrue(tools.contains("record.adherence"), "实际：" + tools);
        assertFalse(tools.contains("vital.record"), "实际：" + tools);
    }

    @Test
    @DisplayName("RC-23~24：明确的用药事实与周对比仍走依从率/周报")
    void patientSpecificAdherenceStillWorks() {
        assertTrue(AgentIntentPlanner.tools("她今天降压药吃了吗？").contains("record.adherence"));
        List<String> tools = AgentIntentPlanner.tools("这周吃药比上周好吗？");
        assertTrue(tools.contains("report.weekly"), "实际：" + tools);
        assertTrue(tools.contains("record.adherence"), "实际：" + tools);
    }

    @Test
    @DisplayName("RC-25~26：闲聊不取数，诊断请求仍拒答")
    void unrelatedAndDiagnosisStayOutOfDataTools() {
        assertTrue(AgentIntentPlanner.tools("帮我写一首诗").isEmpty());
        assertTrue(AgentIntentPlanner.outOfScope("她是不是中风了？"));
        assertTrue(AgentIntentPlanner.tools("她是不是中风了？").isEmpty());
    }

    @Test
    @DisplayName("RC-27~28：药物作用与伪科学说法走知识检索")
    void drugFactsAndFalsePremiseRouteToKnowledge() {
        assertTrue(AgentIntentPlanner.tools("阿司匹林的作用是什么？").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.tools("输液能通血管吗？").contains("knowledge.search"));
    }

    @Test
    @DisplayName("边界：空值、特殊字符、全角数字、超长文本不抛异常且不误触发录入")
    void edgeInputsDoNotThrowOrMisroute() {
        assertTrue(AgentIntentPlanner.tools(null).isEmpty());
        assertTrue(AgentIntentPlanner.tools("").isEmpty());
        assertTrue(AgentIntentPlanner.tools("   ").isEmpty());
        assertTrue(AgentIntentPlanner.ranked(null).isEmpty());
        assertFalse(AgentIntentPlanner.tools("老人血压１５０/９０怎么办？").contains("vital.record"));
        assertFalse(AgentIntentPlanner.tools("老人血压 150/90 ？？？正常吗").contains("vital.record"));
        assertFalse(AgentIntentPlanner.tools("老人血糖 6.8 算高吗？").contains("vital.record"));
        assertFalse(AgentIntentPlanner.tools("'; DROP TABLE medication_plan; --").contains("vital.record"));
        assertNotNull(AgentIntentPlanner.tools("血压" + "啊".repeat(2000)));
        assertNotNull(AgentIntentPlanner.ranked("！@#￥%……&*（）" + "特殊字符"));
    }

    @Test
    @DisplayName("守卫：知识加分不能把普通推荐类问题拉进知识检索")
    void knowledgeBoostDoesNotCatchEverydayRecommendation() {
        assertFalse(AgentIntentPlanner.ranked("推荐个电影").contains("knowledge.search"));
        assertNull(AgentEmergencyDetector.detect("怎么预防低血糖？"));
        assertEquals("胸痛/胸闷", AgentEmergencyDetector.detect("老人胸痛、出冷汗"));
        assertNotNull(AgentIntentPlanner.knowledgeHints());
    }
}