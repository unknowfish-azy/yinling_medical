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

    /** 待确认：提醒已发出，等待老人确认服药 */
    public static final int STATUS_PENDING = 0;
    /** 语音转写中 */
    public static final int STATUS_TRANSCRIBING = 1;
    /** 内容审核中 */
    public static final int STATUS_REVIEWING = 2;
    /** 已确认服药 */
    public static final int STATUS_CONFIRMED = 3;
    /** 识别/处理失败（系统侧原因，不计为老人漏服） */
    public static final int STATUS_FAILED = 4;
    /** 需关注：语音中出现不适表达等 */
    public static final int STATUS_ALERT = 5;
    /** 疑似漏服：超时 15~30 分钟未确认 */
    public static final int STATUS_SUSPECTED = 6;
    /** 严重漏服：超时 ≥30 分钟未确认 */
    public static final int STATUS_SEVERE = 7;
    /** 已跳过：老人主动表示本次不服（见 skipReason） */
    public static final int STATUS_SKIPPED = 8;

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

    /** 见本类常量：0-待确认，1-转写中，2-审核中，3-已确认，4-失败，5-需关注，6-疑似漏服，7-严重漏服，8-已跳过 */
    private Integer status;

    /** 失败原因 */
    private String errorMsg;

    /** 老人选择「稍后再提醒」后的重新计时起点，到点后继续按超时规则升级 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime snoozedUntil;

    /** 老人主动跳过本次用药的原因（如已自行服用、不愿服用） */
    private String skipReason;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    /** 状态文案；未知状态返回"未知"，避免界面出现空白 */
    public String statusText() {
        return switch (status == null ? STATUS_PENDING : status) {
            case STATUS_TRANSCRIBING -> "转写中";
            case STATUS_REVIEWING -> "审核中";
            case STATUS_CONFIRMED -> "已确认";
            case STATUS_FAILED -> "失败";
            case STATUS_ALERT -> "需关注";
            case STATUS_SUSPECTED -> "疑似漏服";
            case STATUS_SEVERE -> "严重漏服";
            case STATUS_SKIPPED -> "已跳过";
            default -> "待确认";
        };
    }

    /** 终态：已确认/失败/需关注/严重漏服/已跳过 */
    public static boolean isTerminal(Integer status) {
        return status != null
                && (status == STATUS_CONFIRMED || status == STATUS_FAILED || status == STATUS_ALERT
                || status == STATUS_SEVERE || status == STATUS_SKIPPED);
    }

    /**
     * 记录状态流转：待确认可转转写/审核/已确认/失败/需关注/疑似漏服/严重漏服/已跳过；
     * 转写中可转审核/失败；审核中可转已确认/失败/需关注；疑似漏服可升级为严重漏服；
     * 其余为终态。
     */
    public static boolean canTransit(Integer from, Integer to) {
        if (from == null || to == null) {
            return false;
        }
        if (from.equals(to)) {
            return true;
        }
        return switch (from) {
            case STATUS_PENDING -> to == STATUS_TRANSCRIBING || to == STATUS_REVIEWING
                    || to == STATUS_CONFIRMED || to == STATUS_FAILED || to == STATUS_ALERT
                    || to == STATUS_SUSPECTED || to == STATUS_SEVERE || to == STATUS_SKIPPED;
            case STATUS_TRANSCRIBING -> to == STATUS_REVIEWING || to == STATUS_FAILED;
            case STATUS_REVIEWING -> to == STATUS_CONFIRMED || to == STATUS_FAILED || to == STATUS_ALERT;
            case STATUS_SUSPECTED -> to == STATUS_SEVERE;
            default -> false;
        };
    }

    public static void assertCanTransit(Integer from, Integer to) {
        if (!canTransit(from, to)) {
            throw new IllegalStateException("上报记录状态不允许从 " + from + " 变更为 " + to);
        }
    }
}
