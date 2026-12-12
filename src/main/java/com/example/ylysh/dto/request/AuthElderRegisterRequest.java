package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 老人端自助注册请求：账号、密码必填，姓名/手机号/社区可选。
 * 适老化：只保留最少字段，其余由后端补默认值。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AuthElderRegisterRequest(
        @NotBlank(message = "请输入账号")
        @Size(min = 3, max = 32, message = "账号需 3-32 个字符")
        String username,

        @NotBlank(message = "请输入密码")
        @Size(min = 6, max = 32, message = "密码需 6-32 位")
        String password,

        @Size(max = 50, message = "姓名不能超过 50 个字符")
        String name,

        @Size(max = 20, message = "手机号不能超过 20 位")
        String phone,

        @Size(max = 50, message = "社区名称不能超过 50 个字符")
        String community) {
}