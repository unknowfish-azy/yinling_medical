package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 评测记录：同一金标集版本下，基线与候选各跑一次才能算差异。
 */
@Data
@TableName("eda_eval_run")
public class EdaEvalRun {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String setVersion;

    private Long candidateId;

    private Integer totalCases;

    private Integer passedCases;

    private BigDecimal planAccuracy;

    private BigDecimal toolSuccessRate;

    private Integer p95LatencyMs;

    private BigDecimal avgSteps;

    private BigDecimal avgCostUnits;

    private BigDecimal reward;

    private String metricsJson;

    private LocalDateTime createdAt;
}
