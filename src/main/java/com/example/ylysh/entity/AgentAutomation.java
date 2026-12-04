package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 智能体自动化规则：家属用一句话把重复动作交给系统按时执行。
 */
@Data
@TableName("agent_automation")
public class AgentAutomation {

    public static final String TRIGGER_DAILY = "daily";
    public static final String TRIGGER_WEEKLY = "weekly";
    public static final String TRIGGER_MISSED = "missed";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long elderId;

    private String name;

    /** daily / weekly / missed */
    private String triggerType;

    /** weekly：1=周一 … 7=周日 */
    private Integer dayOfWeek;

    /** 触发时间 HH:mm */
    private String timeOfDay;

    /** missed：连续漏服天数 */
    private Integer conditionDays;

    /** task.create / reminder.send / family.notify */
    private String actionTool;

    /** 动作参数 JSON */
    private String actionParams;

    private Integer enabled;

    private LocalDateTime lastRunAt;

    private String lastResult;

    private LocalDateTime createdAt;
}
