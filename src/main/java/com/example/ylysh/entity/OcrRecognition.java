package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * OCR 识别任务（一次上传一条）。
 * <p>
 * 识别成功只代表图片里读到了文字，不代表药品身份已经核验：
 * 任务本身只记录识别上下文与复核状态，字段级结论在
 * {@link OcrFieldConfirmation}，必须由人工逐字段确认后才能回写用药档案。
 */
@Data
@TableName("ocr_recognition")
public class OcrRecognition {

    /** 全部字段高置信度，无需进入复核队列 */
    public static final String STATUS_AUTO_ACCEPTED = "AUTO_ACCEPTED";
    /** 存在待确认字段，需要在队列里人工处理 */
    public static final String STATUS_PENDING_REVIEW = "PENDING_REVIEW";
    /** 人工已逐字段确认完成 */
    public static final String STATUS_CONFIRMED = "CONFIRMED";
    /** 未识别出任何字段，无法进入字段确认 */
    public static final String STATUS_EMPTY = "EMPTY";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 业务识别号，全局唯一，例如 OCR-20261206-a1b2c3d4 */
    private String recognitionId;

    private Long elderId;

    private String documentType;

    private Double documentTypeConfidence;

    private Integer imageWidth;

    private Integer imageHeight;

    private Integer blockCount;

    /** 结构化告警，逗号分隔；不含原图与敏感文本 */
    private String warningText;

    /** AUTO_ACCEPTED / PENDING_REVIEW / CONFIRMED / EMPTY */
    private String reviewStatus;

    private Long createdBy;

    /** family / elder / community / admin */
    private String createdRole;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}