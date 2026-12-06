package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.entity.VoiceRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 老人端确认撤销。
 * <p>
 * 约束（来自 U-02 设计评审）：
 * <ul>
 *   <li>不做物理删除：语音记录回到待确认，剂次回到待服，原确认事实保留；</li>
 *   <li>只允许确认后 2 分钟内、且尚未被家属/照护者核验时撤销；</li>
 *   <li>重复撤销返回同样的成功结果，不重复追加纠正事件；</li>
 *   <li>撤销与纠正事件在同一事务内，避免出现“记录已回退、事件没留下”的半截状态。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class DoseUndoService {

    /** 撤销时间窗：2 分钟 */
    public static final Duration UNDO_WINDOW = Duration.ofMinutes(2);

    private final VoiceRecordService voiceRecordService;
    private final DoseTaskService doseTaskService;
    private final MedicationEventService medicationEventService;
    private final AuditLogService auditLogService;

    /**
     * 撤销当前老人自己的确认。
     *
     * @param operatorId     当前登录老人ID
     * @param voiceRecordId  语音记录ID
     * @param operatorRole   操作人角色（elder）
     */
    @Transactional
    public Map<String, Object> undo(Long operatorId, Long voiceRecordId, String operatorRole) {
        VoiceRecord record = voiceRecordId == null ? null : voiceRecordService.getById(voiceRecordId);
        if (record == null || operatorId == null || !operatorId.equals(record.getElderId())) {
            throw new IllegalStateException("提醒不存在或不属于当前老人");
        }

        DoseTask task = doseTaskService.taskOfRecord(record.getId());
        MedicationEvent latest = task == null ? null : medicationEventService.latestEvent(task.getId());
        boolean revocationExists = isRevocation(latest)
                || (task == null && medicationEventService.hasRevocation(record.getElderId(), record.getId()));

        if (Integer.valueOf(VoiceRecord.STATUS_PENDING).equals(record.getStatus())) {
            if (revocationExists) {
                return result(record.getId(), true);
            }
            throw new IllegalStateException("这条提醒尚未确认，无需撤销");
        }
        if (!Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(record.getStatus())) {
            throw new IllegalStateException("只有已确认的提醒可以撤销");
        }

        LocalDateTime confirmedAt = record.getUpdatedAt() == null ? record.getCreatedAt() : record.getUpdatedAt();
        if (confirmedAt == null || confirmedAt.isBefore(LocalDateTime.now().minus(UNDO_WINDOW))) {
            throw new IllegalStateException("已超过 2 分钟撤销时限，请联系家属协助处理");
        }
        if (latest != null
                && MedicationEvent.VERIFICATION_VERIFIED.equals(latest.getVerificationStatus())) {
            throw new IllegalStateException("该记录已由家属核验，不能直接撤销，请联系家属处理");
        }

        boolean updated = voiceRecordService.update(new UpdateWrapper<VoiceRecord>()
                .eq("id", record.getId())
                .eq("status", VoiceRecord.STATUS_CONFIRMED)
                .set("status", VoiceRecord.STATUS_PENDING));
        if (!updated) {
            VoiceRecord current = voiceRecordService.getById(record.getId());
            boolean currentRevoked = current != null
                    && Integer.valueOf(VoiceRecord.STATUS_PENDING).equals(current.getStatus())
                    && (isRevocation(task == null ? null : medicationEventService.latestEvent(task.getId()))
                    || (task == null && medicationEventService.hasRevocation(record.getElderId(), record.getId())));
            if (currentRevoked) {
                return result(record.getId(), true);
            }
            throw new IllegalStateException("这条提醒已被其他操作处理，请刷新后再试");
        }

        boolean reopened = task != null && doseTaskService.reopenConfirmed(record.getId());
        if (!revocationExists && (task == null || reopened)) {
            appendRevocation(record, task, latest, operatorId, operatorRole);
        }
        auditLogService.record("voice.confirm.undo", "voice_record", record.getId(),
                "老人撤销本次确认，记录回到待确认", record.getElderId());
        return result(record.getId(), revocationExists);
    }

    private boolean isRevocation(MedicationEvent event) {
        return event != null && MedicationEvent.TYPE_DOSE_CONFIRMATION_REVOKED.equals(event.getEventType());
    }

    private void appendRevocation(VoiceRecord record, DoseTask task, MedicationEvent superseded,
                                  Long operatorId, String operatorRole) {
        MedicationEvent event = new MedicationEvent();
        event.setElderId(record.getElderId());
        event.setPlanId(record.getPlanId());
        event.setDoseTaskId(task == null ? null : task.getId());
        if (task != null) {
            event.setMedicineName(task.getMedicineName());
            event.setDosage(task.getDosage());
        }
        event.setEventType(MedicationEvent.TYPE_DOSE_CONFIRMATION_REVOKED);
        event.setSourceType(MedicationEvent.SOURCE_PATIENT_SELF_REPORT);
        event.setSourceId(String.valueOf(record.getId()));
        event.setOperatorId(operatorId);
        event.setOperatorRole(operatorRole == null || operatorRole.isBlank() ? "elder" : operatorRole);
        event.setEventTime(LocalDateTime.now());
        event.setConfidence(1.0);
        event.setVerificationStatus(MedicationEvent.VERIFICATION_UNVERIFIED);
        event.setSupersedesEventId(superseded == null ? null : superseded.getEventId());
        event.setDetail("老人撤销确认，记录回到待确认");
        medicationEventService.record(event);
    }

    private Map<String, Object> result(Long voiceRecordId, boolean alreadyRevoked) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("voiceRecordId", voiceRecordId);
        data.put("status", VoiceRecord.STATUS_PENDING);
        data.put("revoked", true);
        data.put("alreadyRevoked", alreadyRevoked);
        data.put("message", "已撤销本次确认，可以重新打卡");
        return data;
    }
}