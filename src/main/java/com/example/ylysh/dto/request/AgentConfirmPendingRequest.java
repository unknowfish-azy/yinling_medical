package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 确认待办写操作请求体：高风险操作需 secondConfirm=true 再确认一次。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentConfirmPendingRequest(
        Boolean secondConfirm) {
}
