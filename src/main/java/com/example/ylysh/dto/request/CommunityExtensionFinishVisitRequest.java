package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 完成上门走访请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityExtensionFinishVisitRequest(
        String note,
        String serviceItems
) {
}
