package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 创建交接班请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityExtensionCreateHandoverRequest(
        String shiftType,
        String summary
) {
}
