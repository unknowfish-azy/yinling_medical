package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用药知识答题流水：掌握度看「当前多高」，流水看「怎么变成这么高的」。
 * 画像雷达按 {@code dimension} 聚合，错题复盘按 {@code correct=0} 回查。
 */
@Data
@TableName("kg_answer_log")
public class KnowledgeAnswerLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 账号来源：family / community */
    private String role;

    private Long userId;

    /** 题目键，如 TIMING:阿司匹林 */
    private String questionKey;

    /** 关联知识节点 */
    private String nodeKey;

    /** 维度：TIMING / CATEGORY / SPECIAL / INTERACTION */
    private String dimension;

    private String drugName;

    private String choice;

    private String correctOption;

    /** 1 答对 0 答错 */
    private Integer correct;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
