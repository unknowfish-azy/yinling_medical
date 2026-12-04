package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 可配置告警规则：把设备阈值从代码搬到管理端，命中后决定级别与联动动作。
 */
@Data
@TableName("alert_rule")
public class AlertRule {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** IoT 事件类型，如 heart_rate / temp */
    private String eventType;

    /** SpEL 条件表达式，变量为 #value 等 */
    private String expression;

    /** 命中后的级别：info / warning / danger / normal */
    private String level;

    /** emergency-触发紧急呼救，alert-仅告警，ignore-忽略 */
    private String action;

    /** 紧急事件标题 */
    private String title;

    /** 事件说明，支持 {value}、{display} 占位 */
    private String content;

    private Integer enabled;

    private Integer priority;

    private String description;

    private Long hitCount;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastHitAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
