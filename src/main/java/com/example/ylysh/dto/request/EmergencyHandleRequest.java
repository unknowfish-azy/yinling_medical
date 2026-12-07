package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 家属标记呼救事件已处理请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EmergencyHandleRequest(
        String remark) {
}
