package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 进化候选版本。只允许低风险对象产生候选：提示词、路由、重试、阈值。
 */
@Data
@TableName("eda_candidate")
public class EdaCandidate {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String candidateKey;

    private String kind;

    private String payloadJson;

    private String baselineJson;

    private String metricsJson;

    private String gateResultJson;

    private String status;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
