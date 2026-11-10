package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 语音上报记录表 voice_report。
 * 边缘端录音上传后写入，ASR / 内容审核结果异步回填。
 */
@Data
@TableName("voice_report")
public class VoiceRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 老人ID */
    private Long elderId;

    /** 关联的用药计划ID（可为空） */
    private Long planId;

    /** 上报设备编号（Atlas 开发板 SN） */
    private String deviceSn;

    /** 音频存储路径 / OBS URL */
    private String audioPath;

    /** 音频时长（毫秒） */
    private Integer audioDuration;

    /** ASR 语音识别文本 */
    private String asrText;

    /** 内容审核结论：0-通过，1-疑似，2-违规，3-审核失败 */
    private Integer moderationResult;

    /** 内容审核命中标签，如 normal / politics / abuse */
    private String moderationLabel;

    /** 服药现场照片路径（证据链） */
    private String photoPath;

    /** 取证方式：voice-语音，photo-照片，both-双因子 */
    private String evidenceType;

    /** 照片 OCR 核验结论：matched/mismatch/uncertain/unreadable/degraded/unverified */
    private String photoVerifyStatus;

    /** 照片核验置信度 0-100 */
    private Integer photoVerifyConfidence;

    /** 照片核验说明：识别药名、剂量比对与处理建议 */
    private String photoVerifyDetail;

    /** 照片核验时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime photoVerifyTime;

    /** 处理状态：0-待确认，1-转写中，2-审核中，3-已确认（老人确认服药），4-失败，5-需关注，6-疑似漏服，7-严重漏服 */
    private Integer status;

    /** 失败原因 */
    private String errorMsg;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
