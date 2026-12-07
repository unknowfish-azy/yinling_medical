package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * 老人手机浏览器上报一次定位请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElderLocationReportRequest(
        BigDecimal lng,
        BigDecimal lat,
        Integer accuracy,
        String address
) {
}
