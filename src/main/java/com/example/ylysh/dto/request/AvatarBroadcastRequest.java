package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 数字人播报请求体：type=remind/comfort/custom，custom 时用 text 作为文案。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AvatarBroadcastRequest(
        String type,
        String text) {
}
