package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 社区协同工单：SOS、严重漏服、心率异常、设备离线等事件自动生成，
 * 按风险等级设定 SLA，超时自动升级重派。
 */
@Data
@TableName("community_work_order")
public class CommunityWorkOrder {

    /** 待接单 */
    public static final int STATUS_PENDING = 0;
    /** 处理中 */
    public static final int STATUS_PROCESSING = 1;
    /** 已完成（终态） */
    public static final int STATUS_DONE = 2;
    /** 已超时（等待重派后接单） */
    public static final int STATUS_OVERDUE = 3;

    /** 家属回访：待确认 */
    public static final int CONFIRM_STATUS_PENDING = 0;
    /** 家属回访：已确认 */
    public static final int CONFIRM_STATUS_CONFIRMED = 1;
    /** 家属回访：有异议 */
    public static final int CONFIRM_STATUS_DISPUTED = 2;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 工单号，如 WO20261110-0001 */
    private String orderNo;

    private Long elderId;

    /** 老人姓名（冗余，便于列表直接展示） */
    private String elderName;

    private String elderPhone;

    /** 来源：sos-呼救，missed-漏服，heart-心率异常，device-设备异常，manual-手动创建 */
    private String source;

    private String title;

    private String content;

    /** 风险等级：high/medium/low */
    private String riskLevel;

    /** 处理人ID（community_user.id） */
    private Long assigneeId;

    private String assigneeName;

    /** 处理人角色：grid/doctor */
    private String assigneeRole;

    /** 见本类常量：0-待接单，1-处理中，2-已完成，3-已超时 */
    private Integer status;

    /** SLA 时限（分钟） */
    private Integer slaMinutes;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime deadline;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime acceptTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime finishTime;

    private String finishRemark;

    /** 升级级别：normal-常规，street-上报街道，emergency-联动急救 */
    private String escalateLevel;

    private String escalateReason;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime escalateTime;

    private Long escalateBy;

    /** 是否需要上门：0-否，1-是 */
    private Integer visitRequired;

    /** 见本类常量：0-待确认，1-已确认，2-有异议 */
    private Integer confirmStatus;

    private String confirmRemark;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime confirmTime;

    private Long confirmBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    /** 终态：已完成 */
    public static boolean isTerminal(Integer status) {
        return status != null && status == STATUS_DONE;
    }

    /**
     * 工单状态流转：待接单可转处理中/已完成/已超时；处理中可转已完成/已超时（也允许改派回处理中）；
     * 已超时可重派回待接单或转处理中/已完成；已完成为终态。
     */
    public static boolean canTransit(Integer from, Integer to) {
        if (from == null || to == null) {
            return false;
        }
        if (from.equals(to)) {
            return true;
        }
        return switch (from) {
            case STATUS_PENDING -> to == STATUS_PROCESSING || to == STATUS_DONE || to == STATUS_OVERDUE;
            case STATUS_PROCESSING -> to == STATUS_PROCESSING || to == STATUS_DONE || to == STATUS_OVERDUE;
            case STATUS_OVERDUE -> to == STATUS_PENDING || to == STATUS_PROCESSING || to == STATUS_DONE;
            default -> false;
        };
    }

    public static void assertCanTransit(Integer from, Integer to) {
        if (!canTransit(from, to)) {
            throw new IllegalStateException("工单状态不允许从 " + from + " 变更为 " + to);
        }
    }
}
