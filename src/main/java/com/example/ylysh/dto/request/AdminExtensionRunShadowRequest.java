package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminExtensionRunShadowRequest(
        @NotBlank(message = "请选择候选模型版本") String candidateVersion) {
}
