package com.example.ylysh.agent;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 重复调用识别与观察截断的回归：签名必须稳定，截断不能伤到短结果 */
class AgentToolCallGuardTest {

    @Test
    void signatureShouldIgnoreArgumentOrder() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("days", 7);
        first.put("query", "今天吃药了吗");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("query", "今天吃药了吗");
        second.put("days", 7);

        assertEquals(AgentToolCallGuard.signature("record.adherence", first),
                AgentToolCallGuard.signature("record.adherence", second));
    }

    @Test
    void signatureShouldDifferByToolOrArguments() {
        Map<String, Object> args = Map.of("query", "今天吃药了吗");
        assertNotEquals(AgentToolCallGuard.signature("record.adherence", args),
                AgentToolCallGuard.signature("record.alerts", args));
        assertNotEquals(AgentToolCallGuard.signature("record.adherence", args),
                AgentToolCallGuard.signature("record.adherence", Map.of("query", "昨天吃药了吗")));
    }

    @Test
    void shortObservationShouldNotBeTouched() {
        String content = "{\"summary\":\"已确认 2 剂\"}";
        assertEquals(content, AgentToolCallGuard.truncate(content));
    }

    @Test
    void longObservationShouldBeTruncatedWithHint() {
        String content = "药".repeat(AgentToolCallGuard.MAX_OBSERVATION_CHARS + 100);
        String truncated = AgentToolCallGuard.truncate(content);

        assertTrue(truncated.startsWith("药".repeat(100)));
        assertTrue(truncated.length() < content.length());
        assertTrue(truncated.endsWith("已截断）"));
    }

    @Test
    void nullObservationShouldBecomeEmpty() {
        assertEquals("", AgentToolCallGuard.truncate(null));
        assertFalse(AgentToolCallGuard.signature(null, Map.of()).contains("|"));
    }
}
