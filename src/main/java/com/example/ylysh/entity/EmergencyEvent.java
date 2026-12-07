package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * SOS 紧急呼叫事件表 emergency_event。
 */
@Data
@TableName("emergency_event")
public class EmergencyEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 老人ID（P0 后一律按归属校验，不再按姓名兜底） */
    private Long elderId;

    /** 老人姓名 */
    private String elderlyName;

    /** 事件类型，默认 SOS */
    private String eventType;

    /** 处理状态：0-未处理，1-已处理 */
    private Integer status;

    /** 通知级别：1-已通知家属，2-已升级第二联系人 */
    private Integer notifyLevel;

    /** 第二联系人（第一联系人 3 分钟未响应时升级通知） */
    private String secondContact;

    /** 家属已读（接单）时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime ackTime;

    /** 点击「我已知晓」的家属称呼 */
    private String ackBy;

    /** 处理人家属称呼 */
    private String handleBy;

    /** 处理备注（联系情况、处置结果） */
    private String handleRemark;

    /** 升级通知第二联系人的时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime escalateTime;

    /** 触发时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    /** 客户端幂等ID：老人端离线补发时生成，避免重复呼救/重复通知 */
    private String clientEventId;

    /** 处理时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime handleTime;

    // ===== P0 整改新增字段（V41 迁移） =====

    /** 设备序列号：仅用于匿名呼救签名校验与归属定位，不落库 */
    @TableField(exist = false)
    private String deviceSn;

    /** 首轮家属通知投递状态：pending/sent/failed/skipped */
    @TableField(value = "notify_status")
    private String notifyStatus;

    /** 社区工单创建状态：pending/created/failed */
    @TableField(value = "work_order_status")
    private String workOrderStatus;

    /** 社区工单号，便于通知成功而工单失败时追踪 */
    @TableField(value = "work_order_no")
    private String workOrderNo;

    /** 通知或建单失败原因（截断至 255 字符） */
    @TableField(value = "delivery_fail_reason")
    private String deliveryFailReason;
}
