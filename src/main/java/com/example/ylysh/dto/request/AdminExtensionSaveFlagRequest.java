package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminExtensionSaveFlagRequest(
        @NotBlank(message = "请填写开关标识") String flagKey,
        @NotBlank(message = "请填写开关名称") String name,
        String description,
        String enabled,
        String communities,
        Integer rolloutPercent,
        Long id) {
}
