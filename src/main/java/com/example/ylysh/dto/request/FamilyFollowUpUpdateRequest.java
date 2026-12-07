package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 复诊日程更新请求：改期、标记完成、填写结论与用药调整。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyFollowUpUpdateRequest(
        String visitDate,
        String status,
        String hospital,
        String department,
        String doctor,
        String visitTime,
        String purpose,
        String checkItems,
        String preparations,
        String postNote) {
}
