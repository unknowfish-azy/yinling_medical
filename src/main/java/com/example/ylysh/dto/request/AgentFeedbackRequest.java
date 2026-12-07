package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Pattern;

/**
 * 回答反馈请求体：rating 只能是 up/down，steps 为工具轨迹原始结构。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentFeedbackRequest(
        @Pattern(regexp = "up|down", message = "反馈类型不合法") String rating,
        Long elderId,
        String question,
        String answer,
        String sessionId,
        String provider,
        String traceId,
        Object steps) {
}
