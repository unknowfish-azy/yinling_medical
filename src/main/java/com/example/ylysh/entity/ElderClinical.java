package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 老人临床档案 elder_clinical。
 * <p>
 * 只存「剂量判断真正会用到」的字段：体重、eGFR、肝功能分级、过敏史、诊断。
 * 不存完整病历——数据最小化原则下，多存的每一项都是合规负担。
 * 没有档案时不阻断用药，但剂量校验会明确返回「无法判断」，而不是假装正常。
 */
@Data
@TableName("elder_clinical")
public class ElderClinical {

    @TableId(type = IdType.INPUT)
    private Long elderId;

    /** 体重 kg，用于按体重给药（如胰岛素 U/kg） */
    private BigDecimal weightKg;

    private BigDecimal heightCm;

    /** eGFR ml/min/1.73m² */
    private BigDecimal egfr;

    /** 丙氨酸氨基转移酶 U/L */
    private BigDecimal alt;

    /** 肝功能分级 A/B/C */
    private String childPugh;

    /** 过敏史，逗号分隔（来源见 dataSource：自述/专业核实） */
    private String allergies;

    /** 主要诊断，逗号分隔 */
    private String diagnoses;

    private Long updatedBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
