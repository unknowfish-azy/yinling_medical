package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 社区代登记家属回访结果请求体。
 * <p>
 * confirmStatus 的取值范围由 Controller 业务判断（只接受 1 已确认 / 2 有异议）处理，
 * 保留原有「200 + code=1」的返回契约，不在此处加注解提前改成 400。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityConfirmOrderRequest(
        Integer confirmStatus,
        String remark
) {
}
