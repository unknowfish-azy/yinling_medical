package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 老人档案编辑请求：只更新出现的字段。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyUpdateProfileRequest(
        String phone,
        @Size(max = 200, message = "家庭住址不能超过 200 字") String homeAddress,
        @DecimalMin(value = "-180", message = "经度应在 -180~180 之间")
        @DecimalMax(value = "180", message = "经度应在 -180~180 之间") BigDecimal homeLng,
        @DecimalMin(value = "-90", message = "纬度应在 -90~90 之间")
        @DecimalMax(value = "90", message = "纬度应在 -90~90 之间") BigDecimal homeLat) {
}
