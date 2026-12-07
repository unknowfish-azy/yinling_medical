package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminUpdateStatusRequest(
        @Min(value = 0, message = "状态只能是 0（停用）或 1（启用）")
        @Max(value = 1, message = "状态只能是 0（停用）或 1（启用）") Integer status) {
}
