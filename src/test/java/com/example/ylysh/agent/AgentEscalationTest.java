package com.example.ylysh.agent;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 转人工出口：动作必须是「待发送的一句话」，不能是直接执行结果。
 */
class AgentEscalationTest {

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> actions(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("actions");
    }

    @Test
    void unknownQuestionOffersCommunityAndFamily() {
        Map<String, Object> data = AgentEscalation.of("今天天气如何", false);
        assertTrue(String.valueOf(data.get("reason")).contains("知识范围"));
        List<Map<String, Object>> actions = actions(data);
        assertEquals(2, actions.size());
        assertEquals("workorder.create", actions.get(0).get("tool"));
        assertEquals("转社区跟进", actions.get(0).get("label"));
        assertEquals("family.notify", actions.get(1).get("tool"));
        assertTrue(String.valueOf(actions.get(0).get("message")).contains("今天天气如何"));
    }

    @Test
    void urgentReasonSaysContactBoth() {
        Map<String, Object> data = AgentEscalation.of("老人摔倒了", true);
        assertTrue(String.valueOf(data.get("reason")).contains("紧急"));
    }

    @Test
    void blankQuestionFallsBackToGenericBrief() {
        assertEquals("老人近期情况需要人工跟进", AgentEscalation.brief("  "));
    }

    @Test
    void longQuestionIsTruncated() {
        String brief = AgentEscalation.brief("这是一个很长的问题".repeat(20));
        assertTrue(brief.endsWith("…"));
        assertTrue(brief.length() <= 61);
    }
}
