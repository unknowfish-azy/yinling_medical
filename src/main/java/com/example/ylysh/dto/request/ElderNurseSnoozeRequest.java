package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 数字护士延后提醒请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElderNurseSnoozeRequest(
        Long recordId,
        Integer minutes
) {
}
