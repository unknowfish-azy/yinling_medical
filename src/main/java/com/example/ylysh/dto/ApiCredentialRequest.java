package com.example.ylysh.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

/**
 * 凭证新增/更新入参。
 * <p>
 * secret 为明文密钥，仅作为入参用于加密，绝不落库、绝不回传。
 */
@Data
public class ApiCredentialRequest {

    /** 凭证名称 */
    private String name;

    /** official / custom，缺省 custom */
    private String provider;

    /** 渠道：llm / feishu / huawei ...，缺省 llm */
    private String channel;

    /** 第三方接口地址 */
    private String endpoint;

    /** 模型标识 */
    private String model;

    /** 允许调用中转的调用方标识（逗号分隔），为空表示不限制 */
    private String allowedCallers;

    /** 明文密钥；更新时留空表示不更换密钥 */
    @JsonIgnore
    private String secret;

    /** 备注 */
    private String remark;
}
