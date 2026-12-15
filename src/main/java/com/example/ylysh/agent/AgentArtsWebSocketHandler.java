package com.example.ylysh.agent;

import com.example.ylysh.service.AgentArtsInvocationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AgentArts 运行时的 WebSocket 通道 {@code WS /ws}。
 * <p>
 * 与 HTTP {@code /invocations} 共用 {@link AgentArtsInvocationService}，
 * 保证两条通道的鉴权、老人归属与写操作确认完全一致。
 * <p>
 * 帧格式与常见托管运行时约定一致：
 * <ul>
 *   <li>客户端：{@code {"message":"...","sessionId":"...","elderId":1}}</li>
 *   <li>服务端：{@code {"event":"message","content":"..."}} 后跟 {@code {"event":"done","sessionId":"..."}}</li>
 *   <li>失败：{@code {"event":"error","message":"..."}}</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentArtsWebSocketHandler extends TextWebSocketHandler {

    private final AgentArtsInvocationService invocationService;
    private final ObjectMapper objectMapper;

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String text = message.getPayload();
        if (text == null || text.isBlank()) {
            send(session, frame("error", "消息不能为空"));
            return;
        }
        if ("ping".equalsIgnoreCase(text.trim())) {
            send(session, Map.of("event", "pong"));
            return;
        }
        Map<String, Object> payload;
        try {
            payload = cast(objectMapper.readValue(text, Map.class));
        } catch (Exception e) {
            send(session, frame("error", "请求体不是合法 JSON"));
            return;
        }
        Object headerSession = session.getAttributes().get(AgentArtsHandshakeInterceptor.SESSION_ID_ATTR);
        AgentArtsInvocationService.Outcome outcome = invocationService.invoke(payload,
                headerSession == null ? null : String.valueOf(headerSession));
        if (!outcome.ok()) {
            send(session, frame("error", outcome.message()));
            return;
        }
        send(session, Map.of("event", "message", "content", outcome.reply()));
        send(session, Map.of("event", "done", "sessionId", outcome.sessionId()));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        log.debug("AgentArts WS 连接关闭，id={}，状态={}", session.getId(), status);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("AgentArts WS 传输异常，id={}，原因：{}", session.getId(), exception.getMessage());
    }

    /** 同一连接可能被并发写（心跳 + 回复），发送侧串行化，避免 IllegalStateException */
    private void send(WebSocketSession session, Map<String, Object> body) {
        if (!session.isOpen()) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(body);
            synchronized (session) {
                session.sendMessage(new TextMessage(json));
            }
        } catch (Exception e) {
            log.warn("AgentArts WS 发送失败，id={}，原因：{}", session.getId(), e.getMessage());
        }
    }

    private static Map<String, Object> frame(String event, String content) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("event", event);
        body.put("message", content);
        return body;
    }

    private static Map<String, Object> cast(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((key, value) -> copy.put(String.valueOf(key), value));
        return copy;
    }
}
