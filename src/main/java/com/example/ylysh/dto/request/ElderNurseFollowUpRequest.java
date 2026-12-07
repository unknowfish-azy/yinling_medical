package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 数字护士用药后随访请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElderNurseFollowUpRequest(
        Long recordId,
        Boolean uncomfortable,
        String feeling
) {
}
