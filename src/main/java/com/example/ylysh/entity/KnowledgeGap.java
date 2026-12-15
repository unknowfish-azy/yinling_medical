package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 护理知识库检索缺口：智能体没答上来的问题落一条，
 * 运营按频次回看就能知道"该补哪一块知识"，而不是拍脑袋扩充条目。
 */
@Data
@TableName("knowledge_gap")
public class KnowledgeGap {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 原始检索词（截断 500 字） */
    private String query;

    /** 归一化检索词，用于把"血压怎么测""血压 测量"合成同一类缺口 */
    private String normalized;

    /** 来源场景：agent / knowledge_api / tool */
    private String scene;

    private Long elderId;

    private Long userId;

    /** 本次检索最高分，0 表示完全没命中 */
    private BigDecimal bestScore;

    /** 命中条数 */
    private Integer hits;

    /**
     * 缺口状态：OPEN / IN_PROGRESS / RESOLVED / IGNORED。
     * 未处理的新缺口落库即 OPEN，运营补录知识后流转到 RESOLVED。
     */
    private String status;

    /**
     * 缺口类目：未收录 / 未给推荐量 / 误路由 / 虚假前提 / 概念混淆 / 其他。
     * 记录时按命中情况推断，运营可修正。
     */
    private String category;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime resolvedAt;

    /** 处理说明 */
    private String resolutionNote;

    /** 处理人账号 */
    private Long resolvedBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
