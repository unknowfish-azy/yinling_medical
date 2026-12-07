package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 文本层唤醒词检测请求体：ASR 识别结果。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentWakeRequest(
        String text) {
}
