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

    /** 0-待接单，1-处理中，2-已完成，3-已超时 */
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

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
