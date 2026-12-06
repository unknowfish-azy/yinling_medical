package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.mapper.MedicationEventMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 用药事实事件服务。
 * <p>
 * 只提供追加与查询，不提供 update/delete：事实一旦记录就不能被覆盖；
 * 纠正通过 {@link #correct(String, MedicationEvent)} 追加新事件，并用
 * {@code supersedesEventId} 指向被纠正事件。
 */
@Service
@RequiredArgsConstructor
public class MedicationEventService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private static final Set<String> EVENT_TYPES = Set.of(
            MedicationEvent.TYPE_ORDER_CREATED,
            MedicationEvent.TYPE_PLAN_CREATED,
            MedicationEvent.TYPE_REMINDER_SENT,
            MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
            MedicationEvent.TYPE_FAMILY_CONFIRMED,
            MedicationEvent.TYPE_DEVICE_OPENED,
            MedicationEvent.TYPE_MISSED_DOSE_CONFIRMED,
            MedicationEvent.TYPE_DOSE_SKIPPED,
            MedicationEvent.TYPE_DOSE_CANCELLED,
            MedicationEvent.TYPE_DOSE_CONFIRMATION_REVOKED
    );

    private static final Set<String> SOURCE_TYPES = Set.of(
            MedicationEvent.SOURCE_DOCTOR_ORDER,
            MedicationEvent.SOURCE_SYSTEM_PLAN,
            MedicationEvent.SOURCE_PATIENT_SELF_REPORT,
            MedicationEvent.SOURCE_FAMILY_CONFIRM,
            MedicationEvent.SOURCE_DEVICE_EVENT,
            MedicationEvent.SOURCE_CARE_WORKER
    );

    private static final Set<String> VERIFICATION_STATUSES = Set.of(
            MedicationEvent.VERIFICATION_UNVERIFIED,
            MedicationEvent.VERIFICATION_VERIFIED,
            MedicationEvent.VERIFICATION_REJECTED
    );

    private final MedicationEventMapper mapper;

    /**
     * 追加一条事实事件。
     */
    public MedicationEvent record(MedicationEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("用药事件不能为空");
        }
        if (event.getElderId() == null) {
            throw new IllegalArgumentException("用药事件必须指定老人");
        }
        requireAllowed(event.getEventType(), EVENT_TYPES, "eventType");
        requireAllowed(event.getSourceType(), SOURCE_TYPES, "sourceType");
        String verification = event.getVerificationStatus();
        if (verification == null || verification.isBlank()) {
            verification = MedicationEvent.VERIFICATION_UNVERIFIED;
        }
        requireAllowed(verification, VERIFICATION_STATUSES, "verificationStatus");
        if (event.getConfidence() != null
                && (event.getConfidence() < 0D || event.getConfidence() > 1D)) {
            throw new IllegalArgumentException("confidence 必须在 0 到 1 之间");
        }

        LocalDateTime now = LocalDateTime.now();
        if (event.getEventTime() == null) {
            event.setEventTime(now);
        }
        if (event.getEventId() == null || event.getEventId().isBlank()) {
            event.setEventId("ME-" + LocalDate.now().format(DAY) + "-"
                    + UUID.randomUUID().toString().substring(0, 8));
        }
        event.setVerificationStatus(verification);
        event.setCreatedAt(now);
        if (event.getDetail() != null && event.getDetail().length() > 1000) {
            event.setDetail(event.getDetail().substring(0, 1000));
        }
        mapper.insert(event);
        return event;
    }

    /**
     * 追加纠正事件；旧事件保留，不做更新。
     */
    public MedicationEvent correct(String supersededEventId, MedicationEvent correction) {
        if (supersededEventId == null || supersededEventId.isBlank()) {
            throw new IllegalArgumentException("被纠正事件号不能为空");
        }
        if (correction == null) {
            throw new IllegalArgumentException("纠正事件不能为空");
        }
        correction.setSupersedesEventId(supersededEventId);
        return record(correction);
    }

    /** 某位老人的事件时间线，默认最近 30 天 */
    public List<MedicationEvent> timeline(Long elderId, LocalDateTime from, LocalDateTime to) {
        if (elderId == null) {
            throw new IllegalArgumentException("老人ID不能为空");
        }
        LocalDateTime end = to == null ? LocalDateTime.now().plusSeconds(1) : to;
        LocalDateTime start = from == null ? end.minusDays(30) : from;
        return mapper.selectList(Wrappers.<MedicationEvent>lambdaQuery()
                .eq(MedicationEvent::getElderId, elderId)
                .ge(MedicationEvent::getEventTime, start)
                .lt(MedicationEvent::getEventTime, end)
                .orderByAsc(MedicationEvent::getEventTime)
                .orderByAsc(MedicationEvent::getId));
    }

    /** 某个剂次的完整事件序列，用于回放 */
    public List<MedicationEvent> timelineOfDose(Long doseTaskId) {
        if (doseTaskId == null) {
            return List.of();
        }
        return mapper.selectList(Wrappers.<MedicationEvent>lambdaQuery()
                .eq(MedicationEvent::getDoseTaskId, doseTaskId)
                .orderByAsc(MedicationEvent::getEventTime)
                .orderByAsc(MedicationEvent::getId));
    }

    /**
     * 是否已由可核验来源确认服药。
     * <p>
     * 自述（UNVERIFIED）返回 false；家属/照护者确认（VERIFIED）返回 true；
     * 设备开盒即使 VERIFIED 也不返回 true，因为开盒不等于吞服。
     */
    public boolean confirmedTaken(Long doseTaskId) {
        MedicationEvent latest = latestOfDose(doseTaskId);
        if (latest == null || !MedicationEvent.VERIFICATION_VERIFIED.equals(latest.getVerificationStatus())) {
            return false;
        }
        return MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN.equals(latest.getEventType())
                || MedicationEvent.TYPE_FAMILY_CONFIRMED.equals(latest.getEventType());
    }

    /** 某剂次最新一条事件的核验状态；没有事件返回 UNVERIFIED */
    public String latestVerificationStatus(Long doseTaskId) {
        MedicationEvent latest = latestOfDose(doseTaskId);
        return latest == null ? MedicationEvent.VERIFICATION_UNVERIFIED : latest.getVerificationStatus();
    }

    /** 某剂次最新一条事实事件；没有事件返回 null。撤销前用它判断是否已被核验 */
    public MedicationEvent latestEvent(Long doseTaskId) {
        return latestOfDose(doseTaskId);
    }

    /** 某条语音记录是否已经追加过撤销事件（没有剂次台账时的幂等判断） */
    public boolean hasRevocation(Long elderId, Long voiceRecordId) {
        if (elderId == null || voiceRecordId == null) {
            return false;
        }
        return mapper.selectCount(Wrappers.<MedicationEvent>lambdaQuery()
                .eq(MedicationEvent::getElderId, elderId)
                .eq(MedicationEvent::getSourceId, String.valueOf(voiceRecordId))
                .eq(MedicationEvent::getEventType, MedicationEvent.TYPE_DOSE_CONFIRMATION_REVOKED)) > 0;
    }

    private MedicationEvent latestOfDose(Long doseTaskId) {
        if (doseTaskId == null) {
            return null;
        }
        return mapper.selectOne(Wrappers.<MedicationEvent>lambdaQuery()
                .eq(MedicationEvent::getDoseTaskId, doseTaskId)
                .orderByDesc(MedicationEvent::getEventTime)
                .orderByDesc(MedicationEvent::getId)
                .last("LIMIT 1"));
    }

    private static void requireAllowed(String value, Set<String> allowed, String field) {
        if (value == null || !allowed.contains(value)) {
            throw new IllegalArgumentException(field + " 不合法：" + value);
        }
    }
}