package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminCreateStaffRequest(
        @Size(min = 3, message = "账号至少 3 个字符") String username,
        String password,
        @NotBlank(message = "请填写姓名") String realName,
        String role,
        @NotBlank(message = "请填写所属社区") String community,
        String phone) {
}
