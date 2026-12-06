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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 事件状态机语义：只追加、纠正指向旧事件、回放有序、时间窗口可约束。
 */
@ExtendWith(MockitoExtension.class)
class MedicationEventStateMachineTest {

    @Mock
    private MedicationEventMapper mapper;

    @InjectMocks
    private MedicationEventService service;

    @Test
    @DisplayName("纠正只追加新事件，不更新/删除被纠正事件")
    void correctionOnlyAppends() {
        MedicationEvent original = event(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN,
                MedicationEvent.SOURCE_PATIENT_SELF_REPORT);
        service.record(original);

        MedicationEvent correction = event(MedicationEvent.TYPE_FAMILY_CONFIRMED,
                MedicationEvent.SOURCE_FAMILY_CONFIRM);
        correction.setVerificationStatus(MedicationEvent.VERIFICATION_VERIFIED);
        service.correct(original.getEventId(), correction);

        ArgumentCaptor<MedicationEvent> captor = ArgumentCaptor.forClass(MedicationEvent.class);
        verify(mapper, times(2)).insert(captor.capture());
        List<MedicationEvent> inserted = captor.getAllValues();
        assertEquals(original.getEventId(), inserted.get(1).getSupersedesEventId());
        verify(mapper, never()).updateById(any(MedicationEvent.class));
        verify(mapper, never()).deleteById(any(MedicationEvent.class));
    }

    @Test
    @DisplayName("纠正必须指定被纠正事件号")
    void correctionRequiresSupersededId() {
        MedicationEvent correction = event(MedicationEvent.TYPE_FAMILY_CONFIRMED,
                MedicationEvent.SOURCE_FAMILY_CONFIRM);
        assertThrows(IllegalArgumentException.class, () -> service.correct(null, correction));
        assertThrows(IllegalArgumentException.class, () -> service.correct("  ", correction));
    }

    @Test
    @DisplayName("同一剂次回放：只读查询，不新增或修改事件")
    void replayIsReadOnly() {
        when(mapper.selectList(any())).thenReturn(List.of());

        assertTrue(service.timelineOfDose(10L).isEmpty());

        verify(mapper).selectList(any());
        verify(mapper, never()).insert(any(MedicationEvent.class));
        verify(mapper, never()).updateById(any(MedicationEvent.class));
        verify(mapper, never()).deleteById(any(MedicationEvent.class));
    }

    @Test
    @DisplayName("缺少剂次ID时回放直接返回空，不查库")
    void replayWithoutDoseReturnsEmpty() {
        assertTrue(service.timelineOfDose(null).isEmpty());
        verifyNoInteractions(mapper);
    }

    @Test
    @DisplayName("外部传入的事件时间原样保留")
    void explicitEventTimeIsPreserved() {
        MedicationEvent event = event(MedicationEvent.TYPE_ORDER_CREATED,
                MedicationEvent.SOURCE_DOCTOR_ORDER);
        LocalDateTime fixed = LocalDateTime.of(2026, 12, 1, 8, 30);
        event.setEventTime(fixed);

        MedicationEvent saved = service.record(event);

        assertNotNull(saved.getEventId());
        assertEquals(fixed, saved.getEventTime());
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