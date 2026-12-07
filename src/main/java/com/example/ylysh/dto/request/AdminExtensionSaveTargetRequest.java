package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminExtensionSaveTargetRequest(
        @NotNull(message = "请填写社区") String community,
        @NotNull(message = "请填写指标") String metric,
        @NotNull(message = "请填写目标值") Double targetValue,
        String period) {
}
