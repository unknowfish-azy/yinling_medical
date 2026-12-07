package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 数字护士主动跳过请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElderNurseSkipRequest(
        Long recordId,
        String idempotencyKey,
        String reason
) {
}
