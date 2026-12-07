package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 通知路由诊断预览请求体；缺省字段由服务层按默认值回放。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record NotifyPreviewRequest(
        String bizKey,
        String eventType,
        String severity,
        String title,
        String content,
        Long elderId) {
}
