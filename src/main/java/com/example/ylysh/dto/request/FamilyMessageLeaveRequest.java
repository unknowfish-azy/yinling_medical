package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 家属亲情留言请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyMessageLeaveRequest(
        @NotNull(message = "请选择要留言的老人") Long elderId,
        @NotBlank(message = "留言内容不能为空") String content) {
}
