package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 安全审计日志：记录敏感数据访问与关键操作，用于越权追溯与合规检查。
 */
@Data
@TableName("audit_log")
public class AuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 操作人ID：家属为 family_user.id，老人为 elder.id，社区人员为 community_user.id */
    private Long userId;

    /** 操作人账号 */
    private String username;

    /** 操作人角色：family/elder/community */
    private String role;

    /** 操作动作，如 record.photo.view / iot.device.secret / risk.work_order.create */
    private String action;

    /** 操作对象类型，如 voice_record/iot_device/community_work_order */
    private String targetType;

    /** 操作对象ID */
    private String targetId;

    /** 关联老人ID：家属端仅能查看本人及绑定老人的审计记录 */
    private Long elderId;

    /** 操作详情 */
    private String detail;

    /** 请求来源 IP */
    private String ip;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;
}
