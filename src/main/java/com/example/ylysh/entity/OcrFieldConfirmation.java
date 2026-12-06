package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * OCR 字段级确认记录。
 * <p>
 * 与原图的关系通过 {@code sourceBlockIds} 与 {@code regionX/Y/Width/Height} 保留，
 * 不在业务表里保存图片本身；确认动作保留原值、修正值、操作人与时间，
 * 便于追溯"这个药品名是 OCR 给的还是人改的"。
 */
@Data
@TableName("ocr_field_confirmation")
public class OcrFieldConfirmation {

    /** 高置信度，未进入必须复核队列，但仍需用户显式提交确认 */
    public static final String STATUS_AUTO_ACCEPTED = "AUTO_ACCEPTED";
    /** 待人工确认 */
    public static final String STATUS_PENDING = "PENDING";
    /** 人工确认，值与 OCR 归一值一致 */
    public static final String STATUS_CONFIRMED = "CONFIRMED";
    /** 人工修正，值与 OCR 归一值不同 */
    public static final String STATUS_CORRECTED = "CORRECTED";
    /** 人工判定该字段不可用 */
    public static final String STATUS_REJECTED = "REJECTED";

    public static final String STANDARDIZED = "STANDARDIZED";
    public static final String UNSTANDARDIZED = "UNSTANDARDIZED";

    /** 药名是唯一参与药品标准化的字段 */
    public static final String FIELD_DRUG_NAME = "drug_name";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String recognitionId;

    private Long elderId;

    private String fieldKey;

    private String fieldLabel;

    private String rawValue;

    private String normalizedValue;

    private Double confidence;

    /** 原图文字块ID，逗号分隔 */
    private String sourceBlockIds;

    private Integer regionX;

    private Integer regionY;

    private Integer regionWidth;

    private Integer regionHeight;

    private String status;

    /** 是否必须人工确认：低置信度字段恒为 true */
    private Boolean requiresReview;

    private String standardizedName;

    private String ingredient;

    /** STANDARDIZED / UNSTANDARDIZED */
    private String standardizationStatus;

    private String confirmedValue;

    private Long confirmedBy;

    private String confirmedRole;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime confirmedAt;

    private String remark;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    /** 字段当前对外的有效值：人工确认值优先，其次归一值，最后原值 */
    public String effectiveValue() {
        if (confirmedValue != null && !confirmedValue.isBlank()) {
            return confirmedValue;
        }
        if (normalizedValue != null && !normalizedValue.isBlank()) {
            return normalizedValue;
        }
        return rawValue;
    }
}