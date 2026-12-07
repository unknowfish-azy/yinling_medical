package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminBatchStatusRequest(
        @NotEmpty(message = "请选择要操作的人员") List<Long> ids,
        @Min(value = 0, message = "状态只能是 0（停用）或 1（启用）")
        @Max(value = 1, message = "状态只能是 0（停用）或 1（启用）") Integer status) {
}
