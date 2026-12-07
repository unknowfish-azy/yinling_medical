package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 上门走访到场签到请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityExtensionCheckinRequest(
        Double latitude,
        Double longitude,
        String address
) {
}
