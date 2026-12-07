package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 家属回复社区留言请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyCareMessageSendRequest(
        String content,
        Long orderId) {
}
