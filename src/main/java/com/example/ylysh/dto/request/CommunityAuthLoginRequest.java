package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityAuthLoginRequest(
        @NotBlank(message = "请输入账号和密码") String username,
        @NotEmpty(message = "请输入账号和密码") String password) {
}
