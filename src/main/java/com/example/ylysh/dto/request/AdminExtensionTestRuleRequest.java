package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminExtensionTestRuleRequest(
        @NotNull(message = "请填写表达式") String expression,
        @NotNull(message = "请填写测试数值") Double value) {
}
