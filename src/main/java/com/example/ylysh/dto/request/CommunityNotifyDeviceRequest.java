package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 设备异常提醒请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityNotifyDeviceRequest(
        String message
) {
}
