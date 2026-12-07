package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;

/**
 * 语音指令请求体：与 /api/agent/chat 对齐，额外接受页面上下文。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record VoiceCommandRequest(
        String text,
        Long elderId,
        Boolean confirm,
        String sessionId,
        String page,
        String pageTitle,
        String role,
        Map<String, Object> pageContext) {
}
