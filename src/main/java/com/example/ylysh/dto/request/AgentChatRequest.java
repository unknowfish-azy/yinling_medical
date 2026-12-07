package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 一次照护问答请求体：消息、可选老人、二次确认标记、会话与页面上下文。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentChatRequest(
        String message,
        Long elderId,
        Boolean confirmAction,
        String sessionId,
        String page,
        String pageTitle,
        String role,
        Object pageContext) {
}
