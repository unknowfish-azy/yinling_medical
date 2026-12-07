package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminAuthChangePasswordRequest(
        String oldPassword,
        @Size(min = 8, message = "新密码至少 8 位") String newPassword) {
}
