package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 社区管理员启用/停用账号请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityUpdateUserStatusRequest(
        String status
) {
}
