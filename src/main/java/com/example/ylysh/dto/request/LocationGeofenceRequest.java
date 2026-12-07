package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 新增或更新电子围栏请求体；字段缺失时由服务层按既有默认值处理。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LocationGeofenceRequest(
        Long id,
        String name,
        Integer radius,
        Double centerLng,
        Double centerLat,
        Boolean enabled) {
}
