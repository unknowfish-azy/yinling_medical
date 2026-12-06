package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.mapper.MedicationEventMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 用药事实事件服务：追加、默认值、校验、核验判断与纠正。
 */
@ExtendWith(MockitoExtension.class)
class MedicationEventServiceTest {

    @Mock
    private MedicationEventMapper mapper;

    @InjectMocks
    private MedicationEventService service;

    @Test
    @DisplayName("追加事件：自动生成事件号、时间与默认未核验状态")
    void recordFillsDefaults() {
        MedicationEvent event = event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.SOURCE_PATIENT_SELF_REPORT);

        MedicationEvent saved = service.record(event);

        assertNotNull(saved.getEventId());
        assertTrue(saved.getEventId().startsWith("ME-"));
        assertNotNull(saved.getEventTime());
        assertNotNull(saved.getCreatedAt());
        assertEquals(MedicationEvent.VERIFICATION_UNVERIFIED, saved.getVerificationStatus());
        verify(mapper).insert(event);
    }

    @Test
    @DisplayName("校验：缺老人、非法类型/来源/核验状态/置信度均拒绝")
    void recordRejectsInvalidInput() {
        MedicationEvent noElder = event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.SOURCE_PATIENT_SELF_REPORT);
        noElder.setElderId(null);
        assertThrows(IllegalArgumentException.class, () -> service.record(noElder));

        assertThrows(IllegalArgumentException.class,
                () -> service.record(event("UNKNOWN", MedicationEvent.SOURCE_PATIENT_SELF_REPORT)));
        assertThrows(IllegalArgumentException.class,
                () -> service.record(event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN, "UNKNOWN")));

        MedicationEvent badStatus = event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.SOURCE_PATIENT_SELF_REPORT);
        badStatus.setVerificationStatus("MAYBE");
        assertThrows(IllegalArgumentException.class, () -> service.record(badStatus));

        MedicationEvent badConfidence = event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.SOURCE_PATIENT_SELF_REPORT);
        badConfidence.setConfidence(1.2);
        assertThrows(IllegalArgumentException.class, () -> service.record(badConfidence));
        verify(mapper, never()).insert(any(MedicationEvent.class));
    }

    @Test
    @DisplayName("纠正：追加新事件并指向被纠正事件，不更新旧事件")
    void correctAppendsSupersedingEvent() {
        MedicationEvent correction = event(MedicationEvent.TYPE_FAMILY_CONFIRMED,
                MedicationEvent.SOURCE_FAMILY_CONFIRM);
        correction.setVerificationStatus(MedicationEvent.VERIFICATION_VERIFIED);

        MedicationEvent saved = service.correct("ME-OLD", correction);

        assertEquals("ME-OLD", saved.getSupersedesEventId());
        verify(mapper).insert(correction);
        verify(mapper, never()).updateById(any(MedicationEvent.class));
    }

    @Test
    @DisplayName("核验判断：自述未核验为 false，家属确认为 true，设备开盒为 false")
    void confirmedTakenOnlyCountsVerifiedHumanConfirmation() {
        when(mapper.selectOne(any())).thenReturn(event(
                MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.SOURCE_PATIENT_SELF_REPORT));
        assertFalse(service.confirmedTaken(1L), "自述未核验不能算已服");

        MedicationEvent family = event(MedicationEvent.TYPE_FAMILY_CONFIRMED,
                MedicationEvent.SOURCE_FAMILY_CONFIRM);
        family.setVerificationStatus(MedicationEvent.VERIFICATION_VERIFIED);
        when(mapper.selectOne(any())).thenReturn(family);
        assertTrue(service.confirmedTaken(1L), "家属确认应算已服");

        MedicationEvent device = event(MedicationEvent.TYPE_DEVICE_OPENED,
                MedicationEvent.SOURCE_DEVICE_EVENT);
        device.setVerificationStatus(MedicationEvent.VERIFICATION_VERIFIED);
        when(mapper.selectOne(any())).thenReturn(device);
        assertFalse(service.confirmedTaken(1L), "开盒不等于吞服");
    }

    @Test
    @DisplayName("时间线：空 doseTaskId 返回空；查询按入参传递")
    void timelineHandlesEmptyDose() {
        assertTrue(service.timelineOfDose(null).isEmpty());

        MedicationEvent one = event(MedicationEvent.TYPE_REMINDER_SENT,
                MedicationEvent.SOURCE_SYSTEM_PLAN);
        when(mapper.selectList(any())).thenReturn(List.of(one));
        assertEquals(1, service.timeline(1L, LocalDateTime.now().minusDays(1), null).size());
    }

    @Test
    @DisplayName("最新核验状态：无事件返回 UNVERIFIED")
    void latestVerificationStatusDefaultsToUnverified() {
        when(mapper.selectOne(any())).thenReturn(null);
        assertEquals(MedicationEvent.VERIFICATION_UNVERIFIED,
                service.latestVerificationStatus(1L));
    }

    @Test
    @DisplayName("详情超长截断到 1000 字符")
    void detailIsTruncated() {
        MedicationEvent event = event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.SOURCE_PATIENT_SELF_REPORT);
        event.setDetail("啊".repeat(1200));

        service.record(event);

        assertEquals(1000, event.getDetail().length());
    }

    private MedicationEvent event(String eventType, String sourceType) {
        MedicationEvent event = new MedicationEvent();
        event.setElderId(1L);
        event.setDoseTaskId(10L);
        event.setEventType(eventType);
        event.setSourceType(sourceType);
        return event;
    }
}