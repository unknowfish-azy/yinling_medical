package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 智能体长期记忆：用户在对话里明确要求记住的事实（称呼、忌口等）。
 * 一条记录 = 一位老人 + 一个记忆键，同一键再次写入即覆盖。
 */
@Data
@TableName("agent_long_memory")
public class AgentLongMemory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private Long userId;

    /** 记忆键：称呼 / 饮食禁忌 / 过敏 / 偏好 / 备注 */
    private String memKey;

    private String memValue;

    /** 原始问句，便于回溯这条记忆从哪来 */
    private String source;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
