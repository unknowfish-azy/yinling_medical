package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.entity.VoiceRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 撤销确认的边界：时间窗、核验状态、重复调用一致性与无剂次台账场景。
 */
@ExtendWith(MockitoExtension.class)
class DoseUndoServiceTest {

    @Mock
    private VoiceRecordService voiceRecordService;
    @Mock
    private DoseTaskService doseTaskService;
    @Mock
    private MedicationEventService medicationEventService;
    @Mock
    private AuditLogService auditLogService;

    @InjectMocks
    private DoseUndoService service;

    @Test
    @DisplayName("确认后 2 分钟内且未核验：记录回到待确认并追加纠正事件")
    void undoWithinWindowAppendsCorrection() {
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, LocalDateTime.now().minusSeconds(30));
        when(voiceRecordService.getById(10L)).thenReturn(record);
        DoseTask task = new DoseTask();
        task.setId(88L);
        task.setElderId(1L);
        task.setMedicineName("二甲双胍");
        when(doseTaskService.taskOfRecord(10L)).thenReturn(task);
        MedicationEvent taken = event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.VERIFICATION_UNVERIFIED, "ME-OLD");
        when(medicationEventService.latestEvent(88L)).thenReturn(taken);
        when(voiceRecordService.update(any(Wrapper.class))).thenReturn(true);
        when(doseTaskService.reopenConfirmed(10L)).thenReturn(true);

        Map<String, Object> result = service.undo(1L, 10L, "elder");

        assertEquals(VoiceRecord.STATUS_PENDING, result.get("status"));
        assertEquals(true, result.get("revoked"));
        assertEquals(false, result.get("alreadyRevoked"));
        ArgumentCaptor<MedicationEvent> captor = ArgumentCaptor.forClass(MedicationEvent.class);
        verify(medicationEventService).record(captor.capture());
        assertEquals(MedicationEvent.TYPE_DOSE_CONFIRMATION_REVOKED, captor.getValue().getEventType());
        assertEquals("ME-OLD", captor.getValue().getSupersedesEventId());
        assertEquals(88L, captor.getValue().getDoseTaskId());
    }

    @Test
    @DisplayName("超过 2 分钟拒绝撤销")
    void undoOutsideWindowIsRejected() {
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, LocalDateTime.now().minusMinutes(3));
        when(voiceRecordService.getById(10L)).thenReturn(record);

        assertThrows(IllegalStateException.class, () -> service.undo(1L, 10L, "elder"));
        verify(voiceRecordService, never()).update(any(Wrapper.class));
    }

    @Test
    @DisplayName("已被家属核验拒绝撤销")
    void verifiedRecordCannotBeUndone() {
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, LocalDateTime.now().minusSeconds(10));
        when(voiceRecordService.getById(10L)).thenReturn(record);
        DoseTask task = new DoseTask();
        task.setId(88L);
        when(doseTaskService.taskOfRecord(10L)).thenReturn(task);
        when(medicationEventService.latestEvent(88L)).thenReturn(event(
                MedicationEvent.TYPE_FAMILY_CONFIRMED, MedicationEvent.VERIFICATION_VERIFIED, "ME-V"));

        assertThrows(IllegalStateException.class, () -> service.undo(1L, 10L, "elder"));
        verify(voiceRecordService, never()).update(any(Wrapper.class));
    }

    @Test
    @DisplayName("重复撤销返回一致成功结果，不重复写事件")
    void repeatedUndoIsIdempotent() {
        VoiceRecord record = record(VoiceRecord.STATUS_PENDING, LocalDateTime.now());
        when(voiceRecordService.getById(10L)).thenReturn(record);
        DoseTask task = new DoseTask();
        task.setId(88L);
        when(doseTaskService.taskOfRecord(10L)).thenReturn(task);
        when(medicationEventService.latestEvent(88L)).thenReturn(event(
                MedicationEvent.TYPE_DOSE_CONFIRMATION_REVOKED,
                MedicationEvent.VERIFICATION_UNVERIFIED, "ME-REVOKE"));

        Map<String, Object> result = service.undo(1L, 10L, "elder");

        assertEquals(VoiceRecord.STATUS_PENDING, result.get("status"));
        assertEquals(true, result.get("alreadyRevoked"));
        verify(medicationEventService, never()).record(any(MedicationEvent.class));
        verify(voiceRecordService, never()).update(any(Wrapper.class));
    }

    @Test
    @DisplayName("不是本人记录拒绝撤销")
    void otherElderCannotUndo() {
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, LocalDateTime.now());
        record.setElderId(2L);
        when(voiceRecordService.getById(10L)).thenReturn(record);

        assertThrows(IllegalStateException.class, () -> service.undo(1L, 10L, "elder"));
    }

    @Test
    @DisplayName("没有剂次台账时仍回退记录并留下撤销事件")
    void undoWithoutDoseTaskStillRecordsEvent() {
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, LocalDateTime.now().minusSeconds(5));
        when(voiceRecordService.getById(10L)).thenReturn(record);
        when(doseTaskService.taskOfRecord(10L)).thenReturn(null);
        when(medicationEventService.hasRevocation(1L, 10L)).thenReturn(false);
        when(voiceRecordService.update(any(Wrapper.class))).thenReturn(true);

        Map<String, Object> result = service.undo(1L, 10L, "elder");

        assertEquals(true, result.get("revoked"));
        verify(medicationEventService).record(any(MedicationEvent.class));
        verify(doseTaskService, never()).reopenConfirmed(eq(10L));
    }

    private VoiceRecord record(int status, LocalDateTime updatedAt) {
        VoiceRecord record = new VoiceRecord();
        record.setId(10L);
        record.setElderId(1L);
        record.setPlanId(3L);
        record.setStatus(status);
        record.setUpdatedAt(updatedAt);
        record.setCreatedAt(updatedAt.minusMinutes(1));
        return record;
    }

    private MedicationEvent event(String type, String verification, String eventId) {
        MedicationEvent event = new MedicationEvent();
        event.setEventId(eventId);
        event.setEventType(type);
        event.setVerificationStatus(verification);
        return event;
    }
}