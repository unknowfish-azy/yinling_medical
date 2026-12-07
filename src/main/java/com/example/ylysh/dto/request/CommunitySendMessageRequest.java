package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 社区人员给家属留言请求体。
 * <p>
 * 空内容由 Service 抛 IllegalArgumentException、Controller 转成「200 + code=1」，
 * 沿用既有契约，不在此处加 @NotBlank 提前改成 400。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunitySendMessageRequest(
        String content,
        Long orderId
) {
}
