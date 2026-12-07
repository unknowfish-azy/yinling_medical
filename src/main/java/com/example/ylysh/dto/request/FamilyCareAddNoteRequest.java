package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 家属端交班备注新增请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyCareAddNoteRequest(
        @NotNull(message = "只能为已绑定的老人记录交班信息") Long elderId,
        @NotBlank(message = "请填写交班内容") String content,
        String type) {
}
