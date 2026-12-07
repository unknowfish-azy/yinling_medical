package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Size;

/**
 * 凭绑定码申请绑定老人请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyBindByCodeRequest(
        @Size(max = 8, message = "绑定码格式不正确") String bindCode,
        String relation) {
}
