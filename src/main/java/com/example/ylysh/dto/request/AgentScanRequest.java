package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 立即巡检请求体：可选 elderId 限定扫描范围，为空则扫当前家属绑定的全部老人。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentScanRequest(
        Long elderId) {
}
