package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

/**
 * 开启/关闭定位上报请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElderLocationUpdateSettingRequest(
        @NotNull(message = "缺少 enabled 参数") String enabled
) {
}
