package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.ylysh.dto.response.TwinSnapshot;
import com.example.ylysh.entity.CareSubject;
import com.example.ylysh.entity.ElderVital;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.MedicationEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

/**
 * 数字孪生状态快照（只读聚合）。
 * <p>
 * 只做「读取 + 聚合」，不写库、不改状态：把主体、设备、生命体征、事实事件、用药事件聚合成一份
 * 带来源与新鲜度的快照，供前端孪生状态映射使用。真实/演示数据来源在字段层面区分，
 * 调用方不能仅凭一个字段触发告警，必须结合 {@code source} 与 {@code freshness}。
 */
@Service
@RequiredArgsConstructor
public class TwinSnapshotService {

    /** 事件新鲜度阈值：超过视为过期 */
    public static final Duration EVENT_TTL = Duration.ofHours(12);
    /** 体征新鲜度阈值：超过视为过期 */
    public static final Duration VITAL_TTL = Duration.ofHours(24);
    /** 设备在线新鲜度阈值：超过视为离线/过期 */
    public static final Duration DEVICE_TTL = Duration.ofHours(24);

    private static final int MAX_EVENTS = 20;
    private static final int MAX_VITALS = 20;
    private static final int MAX_MEDICATION = 10;

    private final CareSubjectService careSubjectService;
    private final IotDeviceService iotDeviceService;
    private final IotEventService iotEventService;
    private final ElderVitalService elderVitalService;
    private final MedicationEventService medicationEventService;

    public TwinSnapshot snapshot(Long elderId) {
        CareSubject subject = careSubjectService.findElder(elderId);
        List<IotDevice> devices = iotDeviceService.listByElderIds(List.of(elderId));

        List<ElderVital> vitals = elderVitalService.list(new LambdaQueryWrapper<ElderVital>()
                .eq(ElderVital::getElderId, elderId)
                .orderByDesc(ElderVital::getMeasuredAt)
                .last("LIMIT " + MAX_VITALS));

        List<IotEvent> events = iotEventService.list(new LambdaQueryWrapper<IotEvent>()
                .eq(IotEvent::getElderId, elderId)
                .orderByDesc(IotEvent::getCreateTime)
                .last("LIMIT " + MAX_EVENTS));

        // 用药事实事件只提供时间线（只追加、不可覆盖），这里取最近 30 天再截断
        List<MedicationEvent> medications = medicationEventService.timeline(
                elderId, LocalDateTime.now().minusDays(30), null);

        LocalDateTime latestVitalAt = vitals.stream()
                .map(ElderVital::getMeasuredAt)
                .filter(t -> t != null)
                .max(Comparator.naturalOrder())
                .orElse(null);
        LocalDateTime latestEventAt = events.stream()
                .map(e -> e.getCollectedAt() == null ? e.getCreateTime() : e.getCollectedAt())
                .filter(t -> t != null)
                .max(Comparator.naturalOrder())
                .orElse(null);

        return new TwinSnapshot(
                toSubject(elderId, subject),
                devices.stream().map(this::toDevice).toList(),
                vitals.stream().map(this::toVital).toList(),
                events.stream().map(this::toEvent).toList(),
                new TwinSnapshot.Medication(
                        medications.size(),
                        medications.stream()
                                .sorted(Comparator.comparing(MedicationEvent::getEventTime).reversed())
                                .limit(MAX_MEDICATION)
                                .map(this::toMedication)
                                .toList()),
                freshness(latestVitalAt, latestEventAt));
    }

    private TwinSnapshot.Subject toSubject(Long elderId, CareSubject subject) {
        if (subject == null) {
            return new TwinSnapshot.Subject(elderId, null, null, null, null);
        }
        return new TwinSnapshot.Subject(elderId, subject.getId(), subject.getDisplayName(),
                subject.getStatus(), CareSubject.TYPE_ELDER);
    }

    private TwinSnapshot.Device toDevice(IotDevice device) {
        String freshness = device.getLastSeen() == null
                ? "unknown"
                : freshnessOf(device.getLastSeen(), DEVICE_TTL);
        return new TwinSnapshot.Device(device.getDeviceSn(), device.getDeviceType(), device.getDeviceName(),
                device.getStatus(), device.getBattery(), device.getFirmware(), device.getLastSeen(), freshness);
    }

    private TwinSnapshot.Vital toVital(ElderVital vital) {
        return new TwinSnapshot.Vital(vital.getId(), vital.getVitalType(), vital.getSystolic(), vital.getDiastolic(),
                vital.getValue(), vital.getUnit(), vital.getMeasuredAt(), vital.getRecorderUserId(),
                vital.getSource(), freshnessOf(vital.getMeasuredAt(), VITAL_TTL));
    }

    private TwinSnapshot.Event toEvent(IotEvent event) {
        LocalDateTime collected = event.getCollectedAt() == null ? event.getCreateTime() : event.getCollectedAt();
        return new TwinSnapshot.Event(event.getId(), event.getDeviceSn(), event.getEventType(), event.getLevel(),
                event.getSource(), event.getConfidence(), collected, event.getCreateTime(),
                freshnessOf(collected, EVENT_TTL));
    }

    private TwinSnapshot.MedicationItem toMedication(MedicationEvent event) {
        return new TwinSnapshot.MedicationItem(event.getEventId(), event.getMedicineName(), event.getEventType(),
                event.getSourceType(), event.getVerificationStatus(), event.getConfidence(), event.getEventTime());
    }

    private TwinSnapshot.Freshness freshness(LocalDateTime latestVitalAt, LocalDateTime latestEventAt) {
        boolean vitalFresh = latestVitalAt != null && freshnessOf(latestVitalAt, VITAL_TTL).equals("fresh");
        boolean eventFresh = latestEventAt != null && freshnessOf(latestEventAt, EVENT_TTL).equals("fresh");
        String overall;
        String basis;
        if (latestVitalAt == null && latestEventAt == null) {
            overall = "unknown";
            basis = "no-data";
        } else if (vitalFresh || eventFresh) {
            overall = "fresh";
            basis = "at-least-one-source-fresh";
        } else {
            overall = "stale";
            basis = "all-sources-stale";
        }
        return new TwinSnapshot.Freshness(overall, latestVitalAt, latestEventAt, basis);
    }

    /** 纯函数：按阈值把一个时间点映射成 fresh / stale / unknown，便于单测。 */
    public static String freshnessOf(LocalDateTime at, Duration ttl) {
        if (at == null) {
            return "unknown";
        }
        long ageSeconds = Math.abs(Duration.between(at, LocalDateTime.now()).getSeconds());
        return ageSeconds <= ttl.getSeconds() ? "fresh" : "stale";
    }
}
