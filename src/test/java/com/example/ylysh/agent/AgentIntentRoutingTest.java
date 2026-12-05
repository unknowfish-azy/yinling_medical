package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 意图兜底路由回归：显式意图没命中时，不能直接退化到六套数据的综合体检。
 */
class AgentIntentRoutingTest {

    @Test
    @DisplayName("口语化问法未命中显式意图时，按关键词打分取到最相关工具")
    void rankedCatchesColloquialQuestions() {
        assertTrue(AgentIntentPlanner.tools("她最近吃全了吗").isEmpty(),
                "这句话不在显式意图表里，正是需要打分兜底的场景");
        List<String> ranked = AgentIntentPlanner.ranked("她最近吃全了吗");
        assertTrue(ranked.contains("record.adherence"), "实际：" + ranked);
        assertTrue(ranked.size() <= 2, "最多取两个工具，避免数据罗列：" + ranked);
    }

    @Test
    @DisplayName("否定式写操作不会被关键词路由误触发建单")
    void negatedActionNeverRoutesToWorkOrder() {
        for (String question : List.of("先别转工单，我先自己联系", "没必要建工单", "取消刚才那个派单")) {
            assertFalse(AgentIntentPlanner.ranked(question).contains("workorder.create"),
                    "写操作误触发代价最高：" + question);
        }
    }

    @Test
    @DisplayName("常见口语说法都能命中正确工具")
    void commonPhrasingsAreCovered() {
        assertTrue(AgentIntentPlanner.tools("她吃了没有").contains("record.adherence"));
        assertTrue(AgentIntentPlanner.tools("手环连接正常吗").contains("device.status"));
        assertTrue(AgentIntentPlanner.tools("她到哪了").contains("location.track"));
        assertTrue(AgentIntentPlanner.tools("能不能和降压药一起吃").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.tools("她要不要紧").contains("risk.score"));
    }

    @Test
    @DisplayName("对比类问法同时取周报与依从率，才能回答好还是差")
    void comparisonPullsBothTools() {
        List<String> tools = AgentIntentPlanner.tools("这周比上周好还是差");
        assertTrue(tools.contains("report.weekly"), "实际：" + tools);
        assertTrue(tools.contains("record.adherence"), "实际：" + tools);
    }

    @Test
    @DisplayName("症状与药物科普必须走知识检索，不能被依从率兜底带偏")
    void medicalTopicsRouteToKnowledge() {
        List<String> questions = List.of(
                "吃二甲双胍要不要查肾功能",
                "老人突然说胡话是怎么回事",
                "老人脚烂了怎么办",
                "打呼噜憋醒要紧吗",
                "地高辛看东西发黄",
                "老人咳嗽漏尿");
        for (String question : questions) {
            List<String> tools = AgentIntentPlanner.tools(question);
            assertTrue(tools.contains("knowledge.search"), question + " 实际：" + tools);
            assertFalse(tools.contains("record.adherence"), question + " 不应走依从率：" + tools);
        }
    }

    @Test
    @DisplayName("药物同服问题不应被误判成这位老人的服药记录")
    void drugInteractionDoesNotPullAdherence() {
        List<String> tools = AgentIntentPlanner.tools("阿司匹林能不能和降压药一起吃");
        assertTrue(tools.contains("knowledge.search"), "实际：" + tools);
        assertFalse(tools.contains("record.adherence"), "实际：" + tools);
    }

    @Test
    @DisplayName("卒中前兆/表现属于知识问题，不应被判成无关或诊断")
    void strokeWarningSignsRouteToKnowledge() {
        for (String question : List.of("中风有什么前兆", "脑梗有什么表现", "中风前兆有哪些")) {
            List<String> tools = AgentIntentPlanner.tools(question);
            assertTrue(tools.contains("knowledge.search"), question + " 实际：" + tools);
        }
    }

    @Test
    @DisplayName("只问笼统感受时先追问，问具体数据时不追问")
    void clarifyOnlyForVagueCheckIn() {
        assertNotNull(AgentIntentPlanner.clarify("她最近怎么样"));
        assertNull(AgentIntentPlanner.clarify("今天吃药了吗"), "意图已经明确，不需要追问");
        assertNull(AgentIntentPlanner.clarify("她是不是中风了"), "越界问题应拒答，不能变成追问");
        assertFalse(AgentIntentPlanner.clarifySuggestions().isEmpty());
    }
}
