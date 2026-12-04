package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 智能体问答反馈。
 * <p>
 * 与审计日志的区别：审计只记「发生了什么」，反馈表保存「这一次回答好不好」以及
 * 当时的工具轨迹，可直接用于回归评测、差评样本复盘与提示词/意图规则迭代。
 */
@Data
@TableName("agent_feedback")
public class AgentFeedback {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long elderId;

    private String sessionId;

    /** 提问，写入时截断 */
    private String question;

    /** 回答，写入时截断 */
    private String answer;

    /** up / down */
    private String rating;

    /** 本次回答通道，用于统计降级率 */
    private String provider;

    /** 调用过的工具名，逗号分隔 */
    private String toolNames;

    /** 工具调用轨迹 JSON，仅含名称、标题、摘要、耗时等可复核信息 */
    private String toolTrace;

    private String traceId;

    private LocalDateTime createdAt;
}
