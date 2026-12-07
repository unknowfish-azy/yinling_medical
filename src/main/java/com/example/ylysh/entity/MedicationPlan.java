package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * 用药计划表 medication_plan。
 * 一条记录 = 一位老人 + 一种药 + 一个提醒时间点。
 */
@Data
@TableName("medication_plan")
public class MedicationPlan {

    /** 停用：不再物化新的应服剂次 */
    public static final int STATUS_DISABLED = 0;
    /** 启用：参与每日提醒与台账物化。仅允许从「已核方」转入 */
    public static final int STATUS_ENABLED = 1;

    /**
     * 待核方：新建/变更后等待专业复核（智能体创建的草稿/建议也落在此状态）。
     * 未通过剂量/药品目录校验的同样停留在此状态，不得直接启用。
     */
    public static final int STATUS_PENDING_REVIEW = 2;

    /** 已核方：经专业角色复核通过，才允许启用 */
    public static final int STATUS_APPROVED = 3;

    /** 驳回：专业复核不通过 */
    public static final int STATUS_REJECTED = 4;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 老人ID */
    private Long elderId;

    /** 药品名称 */
    private String medicineName;

    /** 单次剂量，如 1片 / 5ml */
    private String dosage;

    /** 每日提醒时间 */
    @JsonFormat(pattern = "HH:mm:ss")
    private LocalTime remindTime;

    /** 见本类常量：0-停用，1-启用，2-待核方，3-已核方，4-驳回 */
    private Integer status;

    /** 当前版本号，从 1 开始；每次变更由服务层递增并写入历史表 */
    private Integer version;

    /** 当前版本生效时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime effectiveFrom;

    /** 当前版本失效时间，为空表示仍在生效 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime effectiveTo;

    /** 最近一次提醒日期：等于今天表示今日已提醒，用于每日重复提醒去重 */
    @JsonFormat(pattern = "yyyy-MM-dd")
    private LocalDate lastRemindDate;

    /** 备注（用药禁忌、医嘱等） */
    private String remark;

    /** 剩余库存（按片/粒等最小单位计），为空表示未开启库存管理 */
    private Integer stockQuantity;

    /** 每次用量（最小单位），默认 1 */
    private Integer unitsPerDose;

    /** 逻辑删除：0-未删除，1-已删除 */
    @TableLogic
    private Integer deleted;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
