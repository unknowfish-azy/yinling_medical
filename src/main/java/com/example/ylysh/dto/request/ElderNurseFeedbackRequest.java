package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 数字护士满意度评分请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElderNurseFeedbackRequest(
        Long interactionId,
        Integer rating
) {
}
