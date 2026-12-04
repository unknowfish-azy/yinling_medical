package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 药品主数据 drug。
 * <p>
 * {@code DrugCatalog} 回答「这药关键不关键、饭前还是饭后」，
 * 这张表补的是「这个剂量、这个肾功能，合不合适」——即药师能审、能改的那部分。
 * 表里有记录时以表为准，没有时回退到内置词典，避免空表把主流程打挂。
 */
@Data
@TableName("drug")
public class DrugMaster {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 通用名 */
    private String genericName;

    /** 归一后的成分，重复用药按此比对 */
    private String ingredient;

    /** 别名/商品名，逗号分隔 */
    private String aliases;

    private String atcCode;

    /** 药理类别 */
    private String category;

    /** L1 关键 / L2 常规 / L3 低风险 */
    private String criticality;

    /** 剂型：片剂/胶囊/注射液 */
    private String dosageForm;

    /** 常用单次剂量，如 5mg */
    private String standardDose;

    /** 日剂量上限（按 doseUnit 计） */
    private BigDecimal maxDailyDose;

    /** 剂量单位：mg / g / ug / ml / U */
    private String doseUnit;

    /** 餐前/餐后/空腹/随餐/不限 */
    private String mealAdvice;

    /** 肾功能不全提示 */
    private String renalNote;

    /** 肝功能不全提示 */
    private String hepaticNote;

    /** 老年慎用/Beers 提示 */
    private String elderlyNote;

    private String source;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
