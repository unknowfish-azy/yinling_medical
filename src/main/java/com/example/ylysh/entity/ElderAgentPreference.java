package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 智能体的长期沟通偏好：称呼、忌讳话题。
 * <p>
 * 刻意只覆盖"怎么说"，不覆盖"是什么"。家族史、过敏、剂量这些必须来自结构化档案，
 * 允许从对话里沉淀，等于给了模型一条编造病史的通道。
 */
@Data
@TableName("elder_agent_preference")
public class ElderAgentPreference {

    /** 称呼 */
    public static final String KEY_NICKNAME = "nickname";
    /** 忌讳话题 */
    public static final String KEY_AVOID = "avoid";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private String prefKey;

    private String prefValue;

    /** 用户原话，供确认与回滚 */
    private String source;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
