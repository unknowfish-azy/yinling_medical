package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

/**
 * 社区管理员新增社区人员账号请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityCreateUserRequest(
        String username,
        @NotBlank(message = "请填写姓名") String realName,
        String role,
        String phone
) {
}
