package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 第三方 API 凭证：密钥密文存储，禁止任何明文落库。
 * <p>
 * 密文与被包裹的 DEK 均不对外输出，接口响应只暴露掩码与元数据。
 */
@Data
@TableName("sys_api_credential")
public class ApiCredential {

    /** 官方模型 */
    public static final String PROVIDER_OFFICIAL = "official";
    /** 私有模型 */
    public static final String PROVIDER_CUSTOM = "custom";

    /** 启用 */
    public static final String STATUS_ACTIVE = "ACTIVE";
    /** 禁用 */
    public static final String STATUS_DISABLED = "DISABLED";
    /** 已删除 */
    public static final String STATUS_DELETED = "DELETED";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 凭证名称（管理员可读） */
    private String name;

    /** official / custom */
    private String provider;

    /** 渠道：llm / feishu / huawei ... */
    private String channel;

    /** 第三方接口地址 */
    private String endpoint;

    /** 模型标识 */
    private String model;

    /** AES-256-GCM 密文（Base64，含 IV），绝不外泄 */
    @JsonIgnore
    private String secretCipher;

    /** 被 KEK 包裹的 DEK（Base64，含 IV），绝不外泄 */
    @JsonIgnore
    private String dekCipher;

    /** 密钥掩码，如 sk-28a7****37 */
    private String secretMask;

    /** 允许调用中转的调用方标识（逗号分隔），为空表示不限制调用方 */
    private String allowedCallers;

    /** 密钥版本 */
    private Integer keyVersion;

    /** 健康探测连续失败次数，成功即清零；达阈值自动禁用 */
    private Integer consecutiveFailures;

    /** ACTIVE / DISABLED / DELETED */
    private String status;

    /** 最近一次中转调用时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastUsedAt;

    /** 备注 */
    private String remark;

    /** 创建人 */
    private String createdBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
