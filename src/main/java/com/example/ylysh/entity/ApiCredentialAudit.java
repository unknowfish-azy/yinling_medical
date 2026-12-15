package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 凭证操作审计：记录创建、变更、启停、删除、连接测试与中转调用。
 * <p>
 * detail 只允许记录状态、耗时、模型等非敏感信息，禁止写入密钥明文。
 */
@Data
@TableName("sys_credential_audit")
public class ApiCredentialAudit {

    public static final String ACTION_CREATE = "CREATE";
    public static final String ACTION_UPDATE = "UPDATE";
    public static final String ACTION_ENABLE = "ENABLE";
    public static final String ACTION_DISABLE = "DISABLE";
    public static final String ACTION_DELETE = "DELETE";
    public static final String ACTION_TEST = "TEST";
    public static final String ACTION_RELAY = "RELAY";

    public static final String RESULT_SUCCESS = "SUCCESS";
    public static final String RESULT_FAIL = "FAIL";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 凭证ID */
    private Long credentialId;

    /** CREATE/UPDATE/ENABLE/DISABLE/DELETE/TEST/RELAY */
    private String action;

    /** 操作人 */
    private String operator;

    /** SUCCESS / FAIL */
    private String result;

    /** 明细（禁止明文） */
    private String detail;

    /** 来源 IP：中转调用溯源，其他操作可为空 */
    private String sourceIp;

    /** 中转目标路径：仅记录路径，禁止携带密钥 */
    private String requestPath;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
