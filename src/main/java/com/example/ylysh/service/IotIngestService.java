package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.VoiceRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * IoT 事件接入服务：设备上报统一入口。
 * <p>
 * 规则：
 * <ul>
 *   <li>智能药盒开盒 → 自动核销当天待确认的用药记录</li>
 *   <li>手环心率越界 / 跌倒 / SOS → 生成紧急呼救事件、SSE 推送家属，并自动创建社区工单</li>
 *   <li>所有事件落 iot_event 流水，便于追溯与效果评估</li>
 * </ul>
 * 真实设备与网页模拟器共用本接口，设备身份由 deviceSn 识别。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IotIngestService {

    /** 语音记录：0-待确认，3-已确认 */
    private static final int RECORD_PENDING = 0;
    private static final int RECORD_CONFIRMED = 3;

    private final IotDeviceService iotDeviceService;
    private final IotEventService iotEventService;
    private final ElderService elderService;
    private final VoiceRecordService voiceRecordService;
    private final EmergencyEventService emergencyEventService;
    private final FamilyElderService familyElderService;
    private final EventStreamService eventStreamService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final LocationService locationService;

    /**
     * 处理一条设备上报。
     *
     * @throws IllegalArgumentException 设备未注册或事件类型不支持
     */
    public Map<String, Object> report(IotEvent input) {
        if (input == null || input.getDeviceSn() == null || input.getDeviceSn().isBlank()) {
            throw new IllegalArgumentException("缺少设备序列号 deviceSn");
        }
        IotDevice device = iotDeviceService.findBySn(input.getDeviceSn());
        if (device == null) {
            throw new IllegalArgumentException("设备未注册：" + input.getDeviceSn());
        }
        String type = input.getEventType() == null ? "" : input.getEventType().trim();
        if (type.isEmpty()) {
            throw new IllegalArgumentException("缺少事件类型 eventType");
        }

        Long elderId = device.getElderId();
        Elder elder = elderId == null ? null : elderService.getById(elderId);
        LocalDateTime now = LocalDateTime.now();

        IotEvent event = new IotEvent();
        event.setDeviceSn(device.getDeviceSn());
        event.setElderId(elderId);
        event.setEventType(type);
        event.setValueInt(input.getValueInt());
        event.setCreateTime(now);
        event.setHandled(0);
        event.setLevel("normal");

        Long emergencyId = null;
        Long workOrderId = null;
        int autoConfirmed = 0;
        boolean locationAlert = false;

        switch (type) {
            case "box_open" -> {
                autoConfirmed = confirmPendingRecords(elderId, now);
                event.setValueText("智能药盒开盒，自动核销当天待确认用药 " + autoConfirmed + " 条");
                event.setHandled(autoConfirmed > 0 ? 1 : 0);
            }
            case "heart_rate" -> {
                int bpm = input.getValueInt() == null ? 0 : input.getValueInt();
                event.setValueText("心率 " + bpm + " bpm");
                if (bpm <= 0) {
                    event.setLevel("warning");
                } else if (bpm < 45 || bpm > 120) {
                    event.setLevel("danger");
                    Map<String, Object> linked = triggerEmergency(elder, device, "heart",
                            "智能手环心率异常：" + bpm + " bpm",
                            "设备 " + device.getDeviceSn() + " 检测到心率 " + bpm + " bpm，超出安全阈值，需立即联系老人。");
                    emergencyId = (Long) linked.get("emergencyId");
                    workOrderId = (Long) linked.get("workOrderId");
                } else if (bpm < 55 || bpm > 100) {
                    event.setLevel("warning");
                }
                event.setHandled(emergencyId == null ? 0 : 1);
            }
            case "temp" -> {
                int value = input.getValueInt() == null ? 0 : input.getValueInt();
                // 体温以 0.1℃ 为单位上报，如 375 表示 37.5℃
                double temp = value / 10.0;
                event.setValueText("体温 " + temp + " ℃");
                if (value >= 390 || (value > 0 && value < 350)) {
                    event.setLevel("danger");
                    Map<String, Object> linked = triggerEmergency(elder, device, "device",
                            "体温异常：" + temp + " ℃",
                            "设备 " + device.getDeviceSn() + " 检测到体温 " + temp + " ℃，需排查发热或设备佩戴异常。");
                    emergencyId = (Long) linked.get("emergencyId");
                    workOrderId = (Long) linked.get("workOrderId");
                } else if (value >= 375) {
                    event.setLevel("warning");
                }
                event.setHandled(emergencyId == null ? 0 : 1);
            }
            case "fall" -> {
                event.setValueText(input.getValueText() == null ? "检测到跌倒" : input.getValueText());
                event.setLevel("danger");
                Map<String, Object> linked = triggerEmergency(elder, device, "sos",
                        "智能手环检测到跌倒",
                        "设备 " + device.getDeviceSn() + " 检测到跌倒动作，可能存在摔伤风险。");
                emergencyId = (Long) linked.get("emergencyId");
                workOrderId = (Long) linked.get("workOrderId");
                event.setHandled(1);
            }
            case "sos" -> {
                event.setValueText(input.getValueText() == null ? "手环一键呼救" : input.getValueText());
                event.setLevel("danger");
                Map<String, Object> linked = triggerEmergency(elder, device, "sos",
                        "智能手环一键呼救",
                        "老人通过智能手环 " + device.getDeviceSn() + " 主动发起呼救。");
                emergencyId = (Long) linked.get("emergencyId");
                workOrderId = (Long) linked.get("workOrderId");
                event.setHandled(1);
            }
            case "location" -> {
                var result = locationService.ingest(elderId, device.getDeviceSn(),
                        input.getValueText(), device.getBattery());
                locationAlert = result.alertTriggered();
                event.setHandled(locationAlert ? 1 : 0);
                event.setLevel(locationAlert ? "danger" : "normal");
                var point = result.point();
                event.setValueText(point == null ? result.message()
                        : "定位上报：" + (point.getAddress() == null
                        ? point.getLng().stripTrailingZeros().toPlainString() + ","
                        + point.getLat().stripTrailingZeros().toPlainString()
                        : point.getAddress()));
            }
            case "offline" -> {
                event.setLevel("warning");
                event.setValueText("设备离线");
                device.setStatus(0);
            }
            default -> throw new IllegalArgumentException("不支持的事件类型：" + type);
        }

        iotEventService.save(event);

        device.setLastSeen(now);
        if (!"offline".equals(type)) {
            device.setStatus(1);
        }
        iotDeviceService.updateById(device);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", event.getId());
        data.put("deviceSn", device.getDeviceSn());
        data.put("elderName", elder == null ? null : elder.getName());
        data.put("eventType", type);
        data.put("level", event.getLevel());
        data.put("autoConfirmed", autoConfirmed);
        data.put("emergencyId", emergencyId);
        data.put("workOrderId", workOrderId);
        data.put("locationAlert", locationAlert);
        data.put("createTime", now.toString());
        return data;
    }

    /**
     * 智能药盒开盒自动核销：把当天仍待确认的记录标记为已确认，
     * 并写明取证方式为设备开盒，形成完整的用药证据链。
     */
    private int confirmPendingRecords(Long elderId, LocalDateTime now) {
        if (elderId == null) {
            return 0;
        }
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        long pending = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, RECORD_PENDING)
                .ge(VoiceRecord::getCreatedAt, todayStart));
        if (pending == 0) {
            return 0;
        }
        voiceRecordService.update(Wrappers.<VoiceRecord>lambdaUpdate()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, RECORD_PENDING)
                .ge(VoiceRecord::getCreatedAt, todayStart)
                .set(VoiceRecord::getStatus, RECORD_CONFIRMED)
                .set(VoiceRecord::getEvidenceType, "box")
                .set(VoiceRecord::getUpdatedAt, now)
                .setSql("asr_text = CONCAT(COALESCE(asr_text, ''), '（智能药盒开盒自动核销）')"));
        return (int) pending;
    }

    /**
     * 危险事件联动：写入紧急呼救、SSE 推送绑定家属、自动创建社区高风险工单。
     */
    private Map<String, Object> triggerEmergency(Elder elder, IotDevice device, String source,
                                                 String title, String content) {
        Long elderId = elder == null ? null : elder.getId();
        String elderName = elder == null ? "未知老人" : elder.getName();

        EmergencyEvent event = new EmergencyEvent();
        event.setElderId(elderId);
        event.setElderlyName(elderName);
        event.setEventType(title + "（设备自动告警）");
        event.setStatus(0);
        event.setNotifyLevel(1);
        event.setSecondContact("社区网格员（IoT 自动派单）");
        event.setCreateTime(LocalDateTime.now());
        emergencyEventService.save(event);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "sos");
        payload.put("id", event.getId());
        payload.put("elderId", elderId);
        payload.put("elderlyName", elderName);
        payload.put("status", 0);
        payload.put("notifyLevel", 1);
        if (elderId == null) {
            eventStreamService.broadcast("sos", payload);
        } else {
            eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "sos", payload);
        }

        CommunityWorkOrder order = communityWorkOrderService.createOrder(elderId, elderName,
                elder == null ? null : elder.getPhone(), source, title, content, "high");

        log.warn("IoT 危险事件联动：{}，老人={}，呼救ID={}，工单={}", title, elderName,
                event.getId(), order.getOrderNo());

        Map<String, Object> linked = new LinkedHashMap<>();
        linked.put("emergencyId", event.getId());
        linked.put("workOrderId", order.getId());
        return linked;
    }
}
