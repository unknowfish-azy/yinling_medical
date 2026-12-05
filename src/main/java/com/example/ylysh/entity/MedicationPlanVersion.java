package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * 用药方案历史版本。一条记录 = 某个计划在某次变更后的完整快照。
 * <p>
 * 只追加不修改：计划本身的当前值在 medication_plan，历史追溯与版本对比全部读本表。
 */
@Data
@TableName("medication_plan_version")
public class MedicationPlanVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用药计划ID */
    private Long planId;

    /** 老人ID，按老人审计时使用 */
    private Long elderId;

    /** 版本号，从 1 开始递增 */
    private Integer version;

    /** BASELINE / CREATE / UPDATE / ENABLE / DISABLE */
    private String changeType;

    private String medicineName;

    private String dosage;

    @JsonFormat(pattern = "HH:mm:ss")
    private LocalTime remindTime;

    /** 0-停用，1-启用 */
    private Integer status;

    private String remark;

    private Integer stockQuantity;

    private Integer unitsPerDose;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime effectiveFrom;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime effectiveTo;

    /** 本次变更字段，逗号分隔，如 dosage,remindTime */
    private String changedFields;

    /** 变更前快照 JSON */
    private String beforeJson;

    /** 变更后快照 JSON */
    private String afterJson;

    /** 操作人ID，系统任务为空 */
    private Long operatorId;

    /** 操作人角色：family/elder/community/admin/system */
    private String operatorRole;

    private String changeReason;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}