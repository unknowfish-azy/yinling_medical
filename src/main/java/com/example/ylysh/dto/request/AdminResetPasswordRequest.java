package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 管理员重置社区人员密码请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminResetPasswordRequest(
        @NotBlank(message = "请输入新密码")
        @Size(min = 8, message = "密码至少 8 位")
        String password) {
}
