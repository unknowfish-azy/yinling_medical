package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 验收通知记录：待验收项的创建、状态变更与逾期提醒。
 * <p>
 * 触发规则：
 * 1. 新建待验收任务（status=PENDING）→ 创建通知；
 * 2. 验收状态变更（PENDING→APPROVED/REJECTED）→ 状态变更通知；
 * 3. 超过 dueAt 仍为 PENDING → 逾期通知（每 24 小时最多一次）。
 */
@Data
@TableName("acceptance_notify")
public class AcceptanceNotify {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";

    /** 通知事件类型 */
    public static final String EVENT_CREATED = "CREATED";
    public static final String EVENT_STATUS_CHANGED = "STATUS_CHANGED";
    public static final String EVENT_OVERDUE = "OVERDUE";

    /** 发送状态 */
    public static final int DELIVERY_PENDING = 0;
    public static final int DELIVERY_SENT = 1;
    public static final int DELIVERY_FAILED = 2;
    /** 渠道未启用，跳过发送 */
    public static final int DELIVERY_SKIPPED = 3;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 待验收项名称 */
    private String itemName;

    /** 提交人 */
    private String submitter;

    /** 提交人ID，来源 submitter，0 表示系统/未知 */
    private Long submitterId;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime submitTime;

    /** 验收入口链接 */
    private String entryUrl;

    /** 附件说明 */
    private String attachments;

    /** PENDING / APPROVED / REJECTED */
    private String status;

    /** 事件类型：CREATED / STATUS_CHANGED / OVERDUE */
    private String eventType;

    /** 截止验收时间，用于逾期判定 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime dueAt;

    /** 发送状态：0待发 1已发 2失败 3跳过 */
    private Integer deliveryStatus;

    /** 最近一次发送失败原因，便于排查 */
    private String lastError;

    /** 已重试次数 */
    private Integer retryCount;

    /** 最近一次逾期通知时间，避免重复打扰 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastOverdueNotifyAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    /** 创建人 */
    private String createBy;

    /** 更新人 */
    private String updateBy;

    /** 创建时间（标准审计字段） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    /** 更新时间（标准审计字段） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updateTime;
}
