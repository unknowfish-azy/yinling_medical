package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 家属确认上门服务请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyCommunityOrderConfirmVisitRequest(
        Integer confirmStatus,
        Integer rating,
        String comment) {
}
