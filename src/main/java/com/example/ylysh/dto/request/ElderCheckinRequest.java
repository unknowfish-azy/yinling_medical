package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 老人一键报平安请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElderCheckinRequest(
        String mood,
        String note
) {
}
