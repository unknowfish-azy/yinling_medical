package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminExtensionSaveServicePriceRequest(
        @NotNull(message = "请填写结算项") String item,
        @NotNull(message = "请填写单价") Double price) {
}
