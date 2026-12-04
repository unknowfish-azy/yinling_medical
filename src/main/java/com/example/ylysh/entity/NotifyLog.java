package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 通知发送日志：按 (业务键, 通道, 接收人) 去重，失败与免打扰待发也留痕。
 * <p>
 * status：0-失败待重试，1-已送达，2-模拟/跳过，3-免打扰待早间聚合。
 */
@Data
@TableName("notify_log")
public class NotifyLog {

    public static final int STATUS_FAILED = 0;
    public static final int STATUS_SENT = 1;
    public static final int STATUS_SKIPPED = 2;
    public static final int STATUS_QUIET_PENDING = 3;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** feishu / sms */
    private String channel;

    /** 业务唯一键，如 sos:12、missed:88、plan:5 */
    private String bizKey;

    /** 关联老人ID，用于家属视角过滤 */
    private Long elderId;

    /** 通知级别：info/warning/critical */
    private String severity;

    private String title;

    private String content;

    /** 见本类常量：0-失败待重试，1-已送达，2-模拟/跳过，3-免打扰待聚合 */
    private Integer status;

    private String reason;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime ackAt;

    private String ackBy;

    private Integer retryCount;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime nextRetryAt;

    /** 命中的通知路由ID，用于诊断页回答“为什么走这条通道” */
    private Long routeId;

    /** 命中的路由名称快照，路由改名后历史记录仍可读 */
    private String routeName;

    /** 命中的屏蔽规则ID，用于追溯“为什么没发” */
    private Long blockRuleId;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
