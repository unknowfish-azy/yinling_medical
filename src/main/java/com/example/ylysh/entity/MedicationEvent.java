package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用药事实事件（只追加）。
 * <p>
 * 与 {@link DoseTask} 的分工：
 * <ul>
 *   <li>{@code dose_task} 是当前结算台账，回答“这一顿现在算已服/漏服/跳过”；</li>
 *   <li>{@code medication_event} 是事实来源与核验轨迹，回答“谁在什么时候、基于什么证据、
 *       把这一顿认定为什么”。</li>
 * </ul>
 * 事件不允许覆盖；纠正通过 {@code supersedesEventId} 追加一条新事件。
 */
@Data
@TableName("medication_event")
public class MedicationEvent {

    /** 医嘱创建 */
    public static final String TYPE_ORDER_CREATED = "ORDER_CREATED";
    /** 计划创建 */
    public static final String TYPE_PLAN_CREATED = "PLAN_CREATED";
    /** 提醒已发送 */
    public static final String TYPE_REMINDER_SENT = "REMINDER_SENT";
    /** 患者自述已服药（未经核验） */
    public static final String TYPE_PATIENT_REPORTED_TAKEN = "PATIENT_REPORTED_TAKEN";
    /** 家属/照护者确认已服药 */
    public static final String TYPE_FAMILY_CONFIRMED = "FAMILY_CONFIRMED";
    /** 设备开盒/取药事件，不等同于吞服 */
    public static final String TYPE_DEVICE_OPENED = "DEVICE_OPENED";
    /** 漏服确认 */
    public static final String TYPE_MISSED_DOSE_CONFIRMED = "MISSED_DOSE_CONFIRMED";
    /** 主动跳过 */
    public static final String TYPE_DOSE_SKIPPED = "DOSE_SKIPPED";
    /** 剂次取消 */
    public static final String TYPE_DOSE_CANCELLED = "DOSE_CANCELLED";
    /** 确认被老人撤销：追加纠正事件，不物理删除原确认事实 */
    public static final String TYPE_DOSE_CONFIRMATION_REVOKED = "DOSE_CONFIRMATION_REVOKED";

    /** 医生医嘱 */
    public static final String SOURCE_DOCTOR_ORDER = "DOCTOR_ORDER";
    /** 系统计划/提醒 */
    public static final String SOURCE_SYSTEM_PLAN = "SYSTEM_PLAN";
    /** 患者自述 */
    public static final String SOURCE_PATIENT_SELF_REPORT = "PATIENT_SELF_REPORT";
    /** 家属确认 */
    public static final String SOURCE_FAMILY_CONFIRM = "FAMILY_CONFIRM";
    /** 设备事件 */
    public static final String SOURCE_DEVICE_EVENT = "DEVICE_EVENT";
    /** 社区/照护人员 */
    public static final String SOURCE_CARE_WORKER = "CARE_WORKER";

    /** 未核验 */
    public static final String VERIFICATION_UNVERIFIED = "UNVERIFIED";
    /** 已核验 */
    public static final String VERIFICATION_VERIFIED = "VERIFIED";
    /** 已驳回 */
    public static final String VERIFICATION_REJECTED = "REJECTED";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 业务事件号，全局唯一，例如 ME-20261206-a1b2c3d4 */
    private String eventId;

    private Long elderId;

    private Long planId;

    private Long doseTaskId;

    private String medicineName;

    private String dosage;

    private String eventType;

    private String sourceType;

    /** 来源记录ID：语音记录、照片、设备事件、工单等 */
    private String sourceId;

    private Long operatorId;

    /** elder/family/community/system */
    private String operatorRole;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime eventTime;

    /** 来源置信度 0.000-1.000 */
    private Double confidence;

    private String verificationStatus;

    private Long verifiedBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime verifiedAt;

    /** 被纠正的事件号；纠正必须追加新事件，不覆盖旧事件 */
    private String supersedesEventId;

    /** 补充说明；不要放完整病历、密钥等敏感信息 */
    private String detail;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}