package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 社区工单处理时间线：建单、接单、转派、升级、完成、家属确认等关键动作留痕，
 * 用于社区端详情时间轴与家属端进度追溯。
 */
@Data
@TableName("community_work_order_event")
public class CommunityWorkOrderEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long orderId;

    /** created/accepted/transferred/finished/escalated/confirmed/overdue/reopened */
    private String action;

    private String actionLabel;

    private Long operatorId;

    private String operatorName;

    /** grid/doctor/family/system */
    private String operatorRole;

    private String remark;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
