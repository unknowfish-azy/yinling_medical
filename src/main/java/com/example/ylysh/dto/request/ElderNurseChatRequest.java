package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

/**
 * 老人端数字护士对话请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElderNurseChatRequest(
        @NotNull(message = "请说一句话，我再帮您") String message,
        String sessionId) {
}
