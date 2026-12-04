package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 用药知识掌握度（按账号 + 知识节点）。
 * <p>
 * 存的是「上次答完时的分数 + 上次答题时间」，展示时再按天数衰减——
 * 不在后台每天批量刷分，避免定时任务漏跑导致分数长期虚高。
 */
@Data
@TableName("kg_mastery")
public class KnowledgeMastery {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 账号来源：family / community（两套自增 ID 不能混用） */
    private String role;

    /** 对应端账号 ID */
    private Long userId;

    /** 知识节点，如 drug:阿司匹林 */
    private String nodeKey;

    /** 节点显示名 */
    private String nodeLabel;

    /** 掌握度 0~1（上次答题后的分数，未衰减） */
    private BigDecimal score;

    private Integer attempts;

    private Integer correct;

    /** 最近一次答题时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastAnswerAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
