package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 家属回访确认社区工单请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyCommunityOrderConfirmRequest(
        Integer confirmStatus,
        String remark) {
}
