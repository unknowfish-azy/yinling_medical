package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 主动巡检预警：智能体每日扫描老人风险，达到阈值后生成待确认记录，
 * 由家属确认转社区工单或忽略，形成"主动发现 → 人工确认 → 闭环处置"。
 */
@Data
@TableName("agent_alert")
public class AgentAlert {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private String elderName;

    /** 巡检时的风险分 */
    private Integer riskScore;

    /** 风险等级：high / medium */
    private String riskLevel;

    /** 主要风险因素，顿号分隔 */
    private String factors;

    /** 建议动作 */
    private String suggestion;

    /** 0-待确认，1-已转工单，2-已忽略 */
    private Integer status;

    /** 确认转单后的工单ID */
    private Long workOrderId;

    /** 巡检日期，与老人ID组成唯一键，保证同一天不重复预警 */
    private LocalDate scanDate;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime handledAt;

    /** 处理人（家属账号ID） */
    private Long handledBy;
}
