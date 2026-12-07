package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 隐私协议同意请求体：version 为空时后端使用当前协议版本。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AuthConsentPrivacyRequest(
        String version) {
}
