package com.example.ylysh.service;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.DoseTaskMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 结算/补记/取消节点的事实事件映射。
 * 核心边界：自述未核验、设备开盒不等于吞服、家属补记才 VERIFIED。
 */
@ExtendWith(MockitoExtension.class)
class DoseTaskServiceMedicationEventTest {

    @Mock
    private DoseTaskMapper doseTaskMapper;

    @Mock
    private MedicationEventService eventService;

    private DoseTaskService service() {
        return new DoseTaskService(doseTaskMapper, eventService);
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    @DisplayName("老人语音确认：记录为自述未核验，不能直接算已服")
    void elderConfirmBecomesUnverifiedSelfReport() {
        DoseTask task = task(DoseTask.STATUS_PENDING);
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, "voice", null);
        when(doseTaskMapper.selectOne(any())).thenReturn(task);
        when(doseTaskMapper.updateById(any(DoseTask.class))).thenReturn(1);

        service().settle(record);

        MedicationEvent event = captureEvent();
        assertEquals(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN, event.getEventType());
        assertEquals(MedicationEvent.SOURCE_PATIENT_SELF_REPORT, event.getSourceType());
        assertEquals(MedicationEvent.VERIFICATION_UNVERIFIED, event.getVerificationStatus());
        assertEquals("99", event.getSourceId());
    }

    @Test
    @DisplayName("照片确认：仍为自述未核验，置信度低于纯语音")
    void photoConfirmIsStillUnverified() {
        DoseTask task = task(DoseTask.STATUS_PENDING);
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, "both", null);
        when(doseTaskMapper.selectOne(any())).thenReturn(task);
        when(doseTaskMapper.updateById(any(DoseTask.class))).thenReturn(1);

        service().settle(record);

        MedicationEvent event = captureEvent();
        assertEquals(MedicationEvent.VERIFICATION_UNVERIFIED, event.getVerificationStatus());
        assertEquals(0.80, event.getConfidence());
    }

    @Test
    @DisplayName("超时漏服：系统判定为已核验漏服")
    void suspectedBecomesVerifiedMissed() {
        DoseTask task = task(DoseTask.STATUS_PENDING);
        VoiceRecord record = record(VoiceRecord.STATUS_SUSPECTED, "voice", null);
        when(doseTaskMapper.selectOne(any())).thenReturn(task);
        when(doseTaskMapper.updateById(any(DoseTask.class))).thenReturn(1);

        service().settle(record);

        MedicationEvent event = captureEvent();
        assertEquals(MedicationEvent.TYPE_MISSED_DOSE_CONFIRMED, event.getEventType());
        assertEquals(MedicationEvent.SOURCE_SYSTEM_PLAN, event.getSourceType());
        assertEquals(MedicationEvent.VERIFICATION_VERIFIED, event.getVerificationStatus());
    }

    @Test
    @DisplayName("主动跳过：记录为自述未核验跳过")
    void skipReasonBecomesUnverifiedSkipped() {
        DoseTask task = task(DoseTask.STATUS_PENDING);
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, "voice", "医嘱停药");
        when(doseTaskMapper.selectOne(any())).thenReturn(task);
        when(doseTaskMapper.updateById(any(DoseTask.class))).thenReturn(1);

        service().settle(record);

        MedicationEvent event = captureEvent();
        assertEquals(MedicationEvent.TYPE_DOSE_SKIPPED, event.getEventType());
        assertEquals(MedicationEvent.SOURCE_PATIENT_SELF_REPORT, event.getSourceType());
        assertEquals(MedicationEvent.VERIFICATION_UNVERIFIED, event.getVerificationStatus());
    }

    @Test
    @DisplayName("家属人工补记：记录为家属确认，已核验")
    void familyManualConfirmIsVerified() {
        DoseTask task = task(DoseTask.STATUS_PENDING);
        when(doseTaskMapper.update(any(), any())).thenReturn(1);
        when(doseTaskMapper.selectById(10L)).thenReturn(task);
        UserContext.setUserId(7L);
        UserContext.setRole(UserContext.ROLE_FAMILY);

        assertTrue(service().markManual(10L, DoseTask.STATUS_TAKEN));

        MedicationEvent event = captureEvent();
        assertEquals(MedicationEvent.TYPE_FAMILY_CONFIRMED, event.getEventType());
        assertEquals(MedicationEvent.SOURCE_FAMILY_CONFIRM, event.getSourceType());
        assertEquals(MedicationEvent.VERIFICATION_VERIFIED, event.getVerificationStatus());
        assertEquals(7L, event.getOperatorId());
        assertEquals("family", event.getOperatorRole());
    }

    @Test
    @DisplayName("人工补记失败：不写事实事件")
    void failedManualMarkDoesNotRecordEvent() {
        when(doseTaskMapper.update(any(), any())).thenReturn(0);

        assertFalse(service().markManual(10L, DoseTask.STATUS_TAKEN));
        verify(eventService, never()).record(any());
    }

    @Test
    @DisplayName("取消未来剂次：记录 DOSE_CANCELLED，来源为系统计划")
    void cancelFutureRecordsCancelledEvents() {
        DoseTask task = task(DoseTask.STATUS_PENDING);
        when(doseTaskMapper.selectList(any())).thenReturn(List.of(task));
        when(doseTaskMapper.update(any(), any())).thenReturn(1);

        assertEquals(1, service().cancelFuture(20L, LocalDate.now()));

        MedicationEvent event = captureEvent();
        assertEquals(MedicationEvent.TYPE_DOSE_CANCELLED, event.getEventType());
        assertEquals(MedicationEvent.SOURCE_SYSTEM_PLAN, event.getSourceType());
        assertEquals(MedicationEvent.VERIFICATION_VERIFIED, event.getVerificationStatus());
    }

    @Test
    @DisplayName("事件写入异常不影响结算主流程")
    void eventFailureDoesNotBreakSettlement() {
        DoseTask task = task(DoseTask.STATUS_PENDING);
        VoiceRecord record = record(VoiceRecord.STATUS_CONFIRMED, "voice", null);
        when(doseTaskMapper.selectOne(any())).thenReturn(task);
        when(doseTaskMapper.updateById(any(DoseTask.class))).thenReturn(1);
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(eventService).record(any());

        service().settle(record);

        verify(doseTaskMapper).updateById(any(DoseTask.class));
    }

    private MedicationEvent captureEvent() {
        ArgumentCaptor<MedicationEvent> captor = ArgumentCaptor.forClass(MedicationEvent.class);
        verify(eventService).record(captor.capture());
        return captor.getValue();
    }

    private DoseTask task(int status) {
        DoseTask task = new DoseTask();
        task.setId(10L);
        task.setElderId(1L);
        task.setPlanId(20L);
        task.setMedicineName("二甲双胍");
        task.setDosage("0.5g");
        task.setDueDate(LocalDate.now());
        task.setDueTime(LocalTime.of(8, 0));
        task.setStatus(status);
        return task;
    }

    private VoiceRecord record(int status, String evidenceType, String skipReason) {
        VoiceRecord record = new VoiceRecord();
        record.setId(99L);
        record.setElderId(1L);
        record.setStatus(status);
        record.setEvidenceType(evidenceType);
        record.setSkipReason(skipReason);
        return record;
    }
}