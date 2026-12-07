package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

/**
 * 家属主动提醒请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyReminderCreateRequest(
        @NotNull(message = "请选择要提醒的老人") Long elderId,
        Long planId,
        String medicineName,
        String dosage,
        String message) {
}
