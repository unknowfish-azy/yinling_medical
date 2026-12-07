package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AdminUpdateStaffRequest(
        @NotBlank(message = "请填写姓名") String realName,
        String role,
        @NotBlank(message = "请填写所属社区") String community,
        String phone) {
}
