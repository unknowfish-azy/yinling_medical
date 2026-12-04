package com.example.ylysh.agent.stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 流式事件协议 v1 契约测试：事件名白名单、终态判定与版本字段。
 * 这些是前端渲染与工具回放的地基，写错会导致前端静默丢事件。
 */
class AgentStreamProtocolTest {

    @Test
    @DisplayName("协议登记七类事件，版本为 v1")
    void shouldExposeFrozenEvents() {
        assertEquals("v1", AgentStreamProtocol.VERSION);
        assertEquals(7, AgentStreamProtocol.EVENTS.size());
        assertTrue(AgentStreamProtocol.EVENTS.contains(AgentStreamProtocol.EVENT_META));
        assertTrue(AgentStreamProtocol.EVENTS.contains(AgentStreamProtocol.EVENT_DELTA));
        assertTrue(AgentStreamProtocol.EVENTS.contains(AgentStreamProtocol.EVENT_RESET));
        assertTrue(AgentStreamProtocol.EVENTS.contains(AgentStreamProtocol.EVENT_STEP));
        assertTrue(AgentStreamProtocol.EVENTS.contains(AgentStreamProtocol.EVENT_EVIDENCE));
        assertTrue(AgentStreamProtocol.EVENTS.contains(AgentStreamProtocol.EVENT_DONE));
        assertTrue(AgentStreamProtocol.EVENTS.contains(AgentStreamProtocol.EVENT_ERROR));
    }

    @Test
    @DisplayName("未登记的事件名一律拒绝，包括大小写不一致与空值")
    void shouldRejectUnknownEvents() {
        assertTrue(AgentStreamProtocol.isEvent("meta"));
        assertTrue(AgentStreamProtocol.isEvent("step"));
        assertFalse(AgentStreamProtocol.isEvent(null));
        assertFalse(AgentStreamProtocol.isEvent(""));
        assertFalse(AgentStreamProtocol.isEvent("Meta"));
        assertFalse(AgentStreamProtocol.isEvent("token"));
    }

    @Test
    @DisplayName("只有 done 与 error 是终态")
    void shouldRecognizeTerminalEvents() {
        assertTrue(AgentStreamProtocol.isTerminal(AgentStreamProtocol.EVENT_DONE));
        assertTrue(AgentStreamProtocol.isTerminal(AgentStreamProtocol.EVENT_ERROR));
        assertFalse(AgentStreamProtocol.isTerminal(AgentStreamProtocol.EVENT_META));
        assertFalse(AgentStreamProtocol.isTerminal(AgentStreamProtocol.EVENT_RESET));
        assertFalse(AgentStreamProtocol.isTerminal(AgentStreamProtocol.EVENT_DELTA));
        assertFalse(AgentStreamProtocol.isTerminal(AgentStreamProtocol.EVENT_STEP));
        assertFalse(AgentStreamProtocol.isTerminal(AgentStreamProtocol.EVENT_EVIDENCE));
    }

    @Test
    @DisplayName("meta 补协议版本，不覆盖已有字段，也不改动原 Map")
    void shouldDecorateMeta() {
        Map<String, Object> meta = Map.of("sessionId", "s1", "resumed", true);
        @SuppressWarnings("unchecked")
        Map<String, Object> payload =
                (Map<String, Object>) AgentStreamProtocol.decorate(AgentStreamProtocol.EVENT_META, meta);

        assertEquals("v1", payload.get(AgentStreamProtocol.FIELD_PROTOCOL));
        assertEquals("s1", payload.get("sessionId"));
        assertEquals(true, payload.get("resumed"));
        assertFalse(payload.containsKey(AgentStreamProtocol.FIELD_FINISH_REASON), "meta 不是终态，不带 finishReason");
        assertFalse(meta.containsKey(AgentStreamProtocol.FIELD_PROTOCOL), "原 Map 不能被就地修改");
    }

    @Test
    @DisplayName("done 补 completed，error 补 failed，显式原因不被覆盖")
    void shouldDecorateTerminalEvents() {
        @SuppressWarnings("unchecked")
        Map<String, Object> done = (Map<String, Object>) AgentStreamProtocol.decorate(
                AgentStreamProtocol.EVENT_DONE, Map.of("reply", "已生成"));
        assertEquals("v1", done.get(AgentStreamProtocol.FIELD_PROTOCOL));
        assertEquals("completed", done.get(AgentStreamProtocol.FIELD_FINISH_REASON));
        assertEquals("已生成", done.get("reply"));

        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) AgentStreamProtocol.decorate(
                AgentStreamProtocol.EVENT_ERROR, Map.of("message", "模型超时"));
        assertEquals("failed", error.get(AgentStreamProtocol.FIELD_FINISH_REASON));

        @SuppressWarnings("unchecked")
        Map<String, Object> cancelled = (Map<String, Object>) AgentStreamProtocol.decorate(
                AgentStreamProtocol.EVENT_DONE, Map.of("finishReason", AgentStreamProtocol.FINISH_CANCELLED));
        assertEquals("cancelled", cancelled.get(AgentStreamProtocol.FIELD_FINISH_REASON), "显式原因优先");
    }

    @Test
    @DisplayName("delta 等中间事件原样透传，不增加字段")
    void shouldKeepDeltaPayloadUntouched() {
        Map<String, Object> delta = Map.of("text", "你");
        assertSame(delta, AgentStreamProtocol.decorate(AgentStreamProtocol.EVENT_DELTA, delta));
        assertEquals(Map.of(), AgentStreamProtocol.decorate(AgentStreamProtocol.EVENT_DELTA, Map.of()));
    }
}