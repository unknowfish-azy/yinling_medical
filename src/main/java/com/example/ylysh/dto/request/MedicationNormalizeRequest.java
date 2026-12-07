package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

/**
 * 药品名称标准化请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MedicationNormalizeRequest(
        @NotBlank(message = "药品名称不能为空") String name) {
}
