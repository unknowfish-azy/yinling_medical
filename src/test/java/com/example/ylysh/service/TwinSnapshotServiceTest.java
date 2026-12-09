package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.dto.response.TwinSnapshot;
import com.example.ylysh.entity.CareSubject;
import com.example.ylysh.entity.ElderVital;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.MedicationEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 数字孪生快照聚合的单元测试：只聚合不改状态，来源与新鲜度必须如实透出。
 */
@ExtendWith(MockitoExtension.class)
class TwinSnapshotServiceTest {

    @Mock
    private CareSubjectService careSubjectService;
    @Mock
    private IotDeviceService iotDeviceService;
    @Mock
    private IotEventService iotEventService;
    @Mock
    private ElderVitalService elderVitalService;
    @Mock
    private MedicationEventService medicationEventService;

    private TwinSnapshotService service() {
        return new TwinSnapshotService(careSubjectService, iotDeviceService, iotEventService,
                elderVitalService, medicationEventService);
    }

    @Test
    @DisplayName("快照聚合设备/体征/事件/用药，并带出来源与新鲜度")
    void snapshotAggregatesAllSources() {
        LocalDateTime now = LocalDateTime.now();
        CareSubject subject = new CareSubject();
        subject.setId(10L);
        subject.setDisplayName("王秀兰");
        subject.setStatus("active");
        subject.setSubjectType(CareSubject.TYPE_ELDER);
        when(careSubjectService.findElder(1L)).thenReturn(subject);

        IotDevice device = new IotDevice();
        device.setDeviceSn("BOX-1");
        device.setDeviceType("box");
        device.setDeviceName("药盒");
        device.setStatus(1);
        device.setBattery(88);
        device.setFirmware("1.2.0");
        device.setLastSeen(now.minusHours(1));
        when(iotDeviceService.listByElderIds(List.of(1L))).thenReturn(List.of(device));

        ElderVital vital = new ElderVital();
        vital.setId(100L);
        vital.setVitalType(ElderVital.TYPE_BP);
        vital.setSystolic(128);
        vital.setDiastolic(82);
        vital.setUnit("mmHg");
        vital.setMeasuredAt(now.minusHours(2));
        vital.setSource(ElderVital.SOURCE_DEVICE);
        when(elderVitalService.list(any(Wrapper.class))).thenReturn(List.of(vital));

        IotEvent event = new IotEvent();
        event.setId(200L);
        event.setDeviceSn("BOX-1");
        event.setEventType("box_open");
        event.setLevel("normal");
        event.setSource(IotEvent.SOURCE_REAL);
        event.setConfidence(new BigDecimal("1.000"));
        event.setCollectedAt(now.minusMinutes(30));
        event.setCreateTime(now.minusMinutes(25));
        when(iotEventService.list(any(Wrapper.class))).thenReturn(List.of(event));

        MedicationEvent med = new MedicationEvent();
        med.setEventId("ME-1");
        med.setMedicineName("阿司匹林");
        med.setEventType(MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN);
        med.setSourceType(MedicationEvent.SOURCE_PATIENT_SELF_REPORT);
        med.setVerificationStatus(MedicationEvent.VERIFICATION_UNVERIFIED);
        med.setConfidence(0.95D);
        med.setEventTime(now.minusHours(3));
        when(medicationEventService.timeline(any(), any(), any())).thenReturn(List.of(med));

        TwinSnapshot snapshot = service().snapshot(1L);

        assertThat(snapshot.subject().displayName()).isEqualTo("王秀兰");
        assertThat(snapshot.subject().source()).isEqualTo(CareSubject.TYPE_ELDER);
        assertThat(snapshot.devices()).hasSize(1);
        assertThat(snapshot.devices().get(0).freshness()).isEqualTo("fresh");
        assertThat(snapshot.vitals().get(0).source()).isEqualTo(ElderVital.SOURCE_DEVICE);
        assertThat(snapshot.vitals().get(0).freshness()).isEqualTo("fresh");
        assertThat(snapshot.events().get(0).source()).isEqualTo(IotEvent.SOURCE_REAL);
        assertThat(snapshot.events().get(0).confidence()).isEqualByComparingTo("1.000");
        assertThat(snapshot.medication().total()).isEqualTo(1);
        assertThat(snapshot.medication().recent().get(0).medicineName()).isEqualTo("阿司匹林");
        assertThat(snapshot.medication().recent().get(0).verificationStatus())
                .isEqualTo(MedicationEvent.VERIFICATION_UNVERIFIED);
        assertThat(snapshot.freshness().overall()).isEqualTo("fresh");
        assertThat(snapshot.freshness().basis()).isEqualTo("at-least-one-source-fresh");
    }

    @Test
    @DisplayName("没有任何数据时新鲜度为 unknown，不误报 fresh")
    void snapshotWithoutDataReportsUnknownFreshness() {
        when(careSubjectService.findElder(2L)).thenReturn(null);
        when(iotDeviceService.listByElderIds(List.of(2L))).thenReturn(List.of());
        when(elderVitalService.list(any(Wrapper.class))).thenReturn(List.of());
        when(iotEventService.list(any(Wrapper.class))).thenReturn(List.of());
        when(medicationEventService.timeline(any(), any(), any())).thenReturn(List.of());

        TwinSnapshot snapshot = service().snapshot(2L);

        assertThat(snapshot.subject().displayName()).isNull();
        assertThat(snapshot.devices()).isEmpty();
        assertThat(snapshot.freshness().overall()).isEqualTo("unknown");
        assertThat(snapshot.freshness().basis()).isEqualTo("no-data");
    }

    @Test
    @DisplayName("过期数据判定为 stale")
    void staleDataIsDetected() {
        LocalDateTime now = LocalDateTime.now();
        ElderVital vital = new ElderVital();
        vital.setId(1L);
        vital.setVitalType(ElderVital.TYPE_HEART);
        vital.setValue(new BigDecimal("72"));
        vital.setMeasuredAt(now.minusDays(3));
        when(careSubjectService.findElder(3L)).thenReturn(null);
        when(iotDeviceService.listByElderIds(List.of(3L))).thenReturn(List.of());
        when(elderVitalService.list(any(Wrapper.class))).thenReturn(List.of(vital));
        when(iotEventService.list(any(Wrapper.class))).thenReturn(List.of());
        when(medicationEventService.timeline(any(), any(), any())).thenReturn(List.of());

        TwinSnapshot snapshot = service().snapshot(3L);

        assertThat(snapshot.vitals().get(0).freshness()).isEqualTo("stale");
        assertThat(snapshot.freshness().overall()).isEqualTo("stale");
    }

    @Test
    @DisplayName("freshnessOf 纯函数：null→unknown，阈值内→fresh，超阈值→stale")
    void freshnessOfIsPure() {
        LocalDateTime now = LocalDateTime.now();
        assertThat(TwinSnapshotService.freshnessOf(null, Duration.ofHours(12))).isEqualTo("unknown");
        assertThat(TwinSnapshotService.freshnessOf(now.minusHours(1), Duration.ofHours(12))).isEqualTo("fresh");
        assertThat(TwinSnapshotService.freshnessOf(now.minusHours(13), Duration.ofHours(12))).isEqualTo("stale");
    }
}
