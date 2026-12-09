package com.example.ylysh.dto.response;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 数字孪生状态快照（只读聚合）。
 * <p>
 * 回答「这个主体此刻的状态是什么」，把设备、生命体征、事实事件、用药事件聚合到一份结构里，
 * 每条数据都带来源（source）与新鲜度（freshness），避免把自述、设备证据、演示数据混为一谈。
 * <p>
 * 该结构是前端孪生状态映射（twinState）的契约来源，字段语义见 {@code docs/v2/audit/digital-twin.md}。
 */
public record TwinSnapshot(
        Subject subject,
        List<Device> devices,
        List<Vital> vitals,
        List<Event> events,
        Medication medication,
        Freshness freshness) {

    public record Subject(
            Long elderId,
            Long subjectId,
            String displayName,
            String status,
            String source) {
    }

    public record Device(
            String deviceSn,
            String deviceType,
            String deviceName,
            Integer status,
            Integer battery,
            String firmware,
            @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime lastSeen,
            String freshness) {
    }

    public record Vital(
            Long id,
            String vitalType,
            Integer systolic,
            Integer diastolic,
            BigDecimal value,
            String unit,
            @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime measuredAt,
            Long recorderUserId,
            String source,
            String freshness) {
    }

    public record Event(
            Long id,
            String deviceSn,
            String eventType,
            String level,
            String source,
            BigDecimal confidence,
            @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime collectedAt,
            @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime createTime,
            String freshness) {
    }

    public record Medication(
            int total,
            List<MedicationItem> recent) {
    }

    public record MedicationItem(
            String eventId,
            String medicineName,
            String eventType,
            String sourceType,
            String verificationStatus,
            Double confidence,
            @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime eventTime) {
    }

    public record Freshness(
            String overall,
            @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime latestVitalAt,
            @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime latestEventAt,
            String basis) {
    }
}
