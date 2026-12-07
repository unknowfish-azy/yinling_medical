package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 绑定设备请求体：设备序列号 + 目标老人。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record IotBindDeviceRequest(
        @NotBlank(message = "请提供设备序列号") String deviceSn,
        @NotNull(message = "请指定要绑定的老人") Long elderId) {
}
