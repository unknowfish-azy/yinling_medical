package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家属主动提醒 elder_reminder。
 * <p>
 * 与用药计划不同：计划回答「以后每天几点提醒」，这张表回答「家属此刻想让老人做一件事」。
 * 老人端数字护士朗读后回执，家属端据此确认提醒已送达，而不是只看告警。
 */
@Data
@TableName("elder_reminder")
public class ElderReminder {

    public static final int STATUS_PENDING = 0;
    public static final int STATUS_ACKED = 1;
    public static final int STATUS_EXPIRED = 2;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    /** 发起提醒的家属账号ID */
    private Long familyUserId;

    /** 关联的用药计划，可为空 */
    private Long planId;

    private String medicineName;

    private String dosage;

    /** 提醒正文，数字护士直接朗读 */
    private String content;

    /** 0待确认 1老人已确认 2已过期 */
    private Integer status;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime ackAt;
}
