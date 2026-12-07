package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AuthRegisterRequest(
        @Size(min = 3, message = "账号至少 3 个字符") String username,
        @Size(min = 6, message = "密码至少 6 位") String password,
        String nickname,
        String bindCode) {
}
