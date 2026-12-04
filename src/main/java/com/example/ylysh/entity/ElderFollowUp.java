package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 复诊与随访日程 elder_follow_up。
 * <p>
 * 就诊报告解决「看过什么」，这张表解决「下次什么时候去、去之前准备什么、看完药怎么调」。
 */
@Data
@TableName("elder_follow_up")
public class ElderFollowUp {

    public static final String STATUS_PLANNED = "planned";
    public static final String STATUS_DONE = "done";
    /** 已取消：常量名统一为双 L 拼写，落库值保持 "canceled" 不变 */
    public static final String STATUS_CANCELLED = "canceled";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private String hospital;

    private String department;

    private String doctor;

    @JsonFormat(pattern = "yyyy-MM-dd")
    private LocalDate visitDate;

    /** 复诊时间，如 09:30 */
    private String visitTime;

    private String purpose;

    /** 需要做的检查，逗号或换行分隔 */
    private String checkItems;

    /** 复诊前准备，如空腹、带药盒、带报告 */
    private String preparations;

    /** 建单时的在服用药快照，复诊后用于对比调整 */
    private String medicationSnapshot;

    /** planned / done / canceled */
    private String status;

    /** 复诊结论与用药调整 */
    private String postNote;

    private Long createdBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
