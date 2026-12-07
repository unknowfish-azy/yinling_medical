package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 启用/停用邻里志愿者请求体，status 缺省时按 1 处理。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityExtensionToggleVolunteerRequest(
        Integer status
) {
}
