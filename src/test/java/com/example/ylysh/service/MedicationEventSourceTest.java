package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.mapper.MedicationEventMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 五类事实来源的可区分性与核验边界。
 * <p>
 * 验收口径：医嘱、计划、自述、家属确认、设备事件分别落不同 sourceType；
 * 自述未核验不得视为已服药；设备开盒即使 VERIFIED 也不等于吞服。
 */
@ExtendWith(MockitoExtension.class)
class MedicationEventSourceTest {

    @Mock
    private MedicationEventMapper mapper;

    @InjectMocks
    private MedicationEventService service;

    @Test
    @DisplayName("五类来源分别可写入并保留来源、操作人与置信度")
    void fiveSourceTypesAreDistinguishable() {
        Map<String, String> mapping = new LinkedHashMap<>();
        mapping.put(MedicationEvent.SOURCE_DOCTOR_ORDER, MedicationEvent.TYPE_ORDER_CREATED);
        mapping.put(MedicationEvent.SOURCE_SYSTEM_PLAN, MedicationEvent.TYPE_REMINDER_SENT);
        mapping.put(MedicationEvent.SOURCE_PATIENT_SELF_REPORT, MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN);
        mapping.put(MedicationEvent.SOURCE_FAMILY_CONFIRM, MedicationEvent.TYPE_FAMILY_CONFIRMED);
        mapping.put(MedicationEvent.SOURCE_DEVICE_EVENT, MedicationEvent.TYPE_DEVICE_OPENED);
        mapping.put(MedicationEvent.SOURCE_CARE_WORKER, MedicationEvent.TYPE_FAMILY_CONFIRMED);

        mapping.forEach((source, type) -> {
            MedicationEvent event = new MedicationEvent();
            event.setElderId(1L);
            event.setDoseTaskId(10L);
            event.setEventType(type);
            event.setSourceType(source);
            event.setSourceId("SRC-" + source);
            event.setOperatorId(7L);
            event.setConfidence(0.9);

            MedicationEvent saved = service.record(event);

            assertEquals(source, saved.getSourceType());
            assertEquals("SRC-" + source, saved.getSourceId());
            assertEquals(7L, saved.getOperatorId());
            assertEquals(0.9, saved.getConfidence());
        });
    }

    @Test
    @DisplayName("自述未核验不得视为已服药")
    void unverifiedSelfReportIsNotTaken() {
        when(mapper.selectOne(any())).thenReturn(event(
                MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.SOURCE_PATIENT_SELF_REPORT,
                MedicationEvent.VERIFICATION_UNVERIFIED));

        assertFalse(service.confirmedTaken(10L));
    }

    @Test
    @DisplayName("家属确认已核验才视为已服药")
    void verifiedFamilyConfirmationIsTaken() {
        when(mapper.selectOne(any())).thenReturn(event(
                MedicationEvent.TYPE_FAMILY_CONFIRMED,
                MedicationEvent.SOURCE_FAMILY_CONFIRM,
                MedicationEvent.VERIFICATION_VERIFIED));

        assertTrue(service.confirmedTaken(10L));
    }

    @Test
    @DisplayName("设备开盒即使已核验也不等于吞服")
    void verifiedDeviceOpenIsNotIngestion() {
        when(mapper.selectOne(any())).thenReturn(event(
                MedicationEvent.TYPE_DEVICE_OPENED,
                MedicationEvent.SOURCE_DEVICE_EVENT,
                MedicationEvent.VERIFICATION_VERIFIED));

        assertFalse(service.confirmedTaken(10L));
    }

    @Test
    @DisplayName("非法来源类型被拒绝且不落库")
    void unsupportedSourceIsRejected() {
        MedicationEvent event = event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                "FAMILY_GUESS", MedicationEvent.VERIFICATION_UNVERIFIED);

        assertThrows(IllegalArgumentException.class, () -> service.record(event));
        verify(mapper, never()).insert(any(MedicationEvent.class));
    }

    private MedicationEvent event(String type, String source, String verification) {
        MedicationEvent event = new MedicationEvent();
        event.setElderId(1L);
        event.setDoseTaskId(10L);
        event.setEventType(type);
        event.setSourceType(source);
        event.setVerificationStatus(verification);
        return event;
    }
}