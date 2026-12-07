package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 新建复诊日程请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyFollowUpCreateRequest(
        @NotNull(message = "请选择老人") Long elderId,
        @NotBlank(message = "请选择复诊日期") String visitDate,
        String hospital,
        String department,
        String doctor,
        String visitTime,
        String purpose,
        String checkItems,
        String preparations,
        String postNote) {
}
