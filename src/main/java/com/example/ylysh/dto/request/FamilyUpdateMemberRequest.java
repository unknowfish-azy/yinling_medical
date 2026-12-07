package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 主联系人调整成员角色、优先级与值班状态请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyUpdateMemberRequest(String role, Integer priority, Boolean onDuty) {
}
