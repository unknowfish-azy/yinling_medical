package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 流式问答（SSE）请求体：字段与 /chat 一致，额外支持 resume 断线回放。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentStreamChatRequest(
        String message,
        Long elderId,
        Boolean confirmAction,
        String sessionId,
        String page,
        String pageTitle,
        String role,
        Object pageContext,
        Boolean resume) {
}
