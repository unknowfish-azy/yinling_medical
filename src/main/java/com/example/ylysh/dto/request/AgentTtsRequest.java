package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 浏览器端短文本 TTS 请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentTtsRequest(
        String text) {
}
