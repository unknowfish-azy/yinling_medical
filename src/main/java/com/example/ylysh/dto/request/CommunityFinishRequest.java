package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 完成工单请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityFinishRequest(
        String remark
) {
}
