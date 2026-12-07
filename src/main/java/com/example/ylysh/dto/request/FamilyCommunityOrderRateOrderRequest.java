package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 家属对已完成社区工单评分请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyCommunityOrderRateOrderRequest(
        @NotNull(message = "评分需在 1-5 星之间")
        @Min(value = 1, message = "评分需在 1-5 星之间")
        @Max(value = 5, message = "评分需在 1-5 星之间")
        Integer rating,
        String comment) {
}
