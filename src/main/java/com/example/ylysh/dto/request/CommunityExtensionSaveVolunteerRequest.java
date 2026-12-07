package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

/**
 * 新增/保存邻里志愿者请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityExtensionSaveVolunteerRequest(
        @NotBlank(message = "请填写志愿者姓名") String name,
        Long id,
        String phone,
        String address,
        Double lat,
        Double lng,
        String skill
) {
}
