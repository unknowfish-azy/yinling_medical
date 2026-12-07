package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 工单升级上报请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityEscalateRequest(
        String level,
        String reason,
        Boolean visitRequired
) {
}
