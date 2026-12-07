package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * 家属录入体征请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyVitalCreateRequest(
        @NotNull(message = "请选择老人") Long elderId,
        String type,
        Integer systolic,
        Integer diastolic,
        BigDecimal value,
        String measuredAt,
        String note) {
}
