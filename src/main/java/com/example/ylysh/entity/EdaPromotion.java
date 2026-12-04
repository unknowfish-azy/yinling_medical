package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 晋级记录：生效与回滚都只改本行状态，历史候选内容保持不变。
 */
@Data
@TableName("eda_promotion")
public class EdaPromotion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long candidateId;

    private String kind;

    private Integer grayPercent;

    private String status;

    private String gateResultJson;

    private String approvedBy;

    private LocalDateTime activatedAt;

    private LocalDateTime rolledBackAt;

    private String rollbackReason;

    private LocalDateTime createdAt;
}
