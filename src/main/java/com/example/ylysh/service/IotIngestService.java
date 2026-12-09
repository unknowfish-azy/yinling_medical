package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.NotifyBlockRule;
import com.example.ylysh.entity.VoiceRecord;
import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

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
    /** 设备可上报的事件类型；提前校验，避免无效类型触发去重与屏蔽规则命中计数 */
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "box_open", "heart_rate", "temp", "fall", "sos", "location", "offline");

    private final IotDeviceService iotDeviceService;
    private final IotEventService iotEventService;
    private final ElderService elderService;
    private final VoiceRecordService voiceRecordService;
    private final EmergencyEventService emergencyEventService;
    private final FamilyElderService familyElderService;
    private final EventStreamService eventStreamService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final LocationService locationService;
    private final NotifyBlockRuleService blockRuleService;
    private final IotEventDeduper eventDeduper;
    private final AlertRuleService alertRuleService;
    private final NotificationService notificationService;
    private final RateLimitService rateLimitService;

    /** 设备侧 SOS 限流开关（与 EmergencyController 共用 iot.sos.rate-limit 配置） */
    @Value("${iot.sos.rate-limit.enabled:true}")
    private boolean sosRateLimitEnabled;
    @Value("${iot.sos.rate-limit.limit:5}")
    private int sosRateLimit;
    @Value("${iot.sos.rate-limit.window-seconds:60}")
    private long sosRateLimitWindowSeconds;

    /**
     * 处理一条设备上报。
     *
     * @throws IllegalArgumentException 设备未注册或事件类型不支持
     */
    @Observed(name = "iot.ingest", contextualName = "iot-ingest")
    public Map<String, Object> report(IotEvent input) {
        if (input == null || input.getDeviceSn() == null || input.getDeviceSn().isBlank()) {
            throw new IllegalArgumentException("缺少设备序列号 deviceSn");
        }
        // 来源标记：demo/simulated 为演示数据，只落流水并打 [demo] 标记，不触发真实告警/工单/推送。
        // 未携带或非法的来源一律按 real 处理，避免把真实事件误标成演示而漏报。
        // 兼容 V45 的持久化 source 列与既有 sourceType 入参别名。
        boolean demo = IotEvent.isDemoSource(input.getSource()) || IotEvent.isDemoSource(input.getSourceType());
        IotDevice device = iotDeviceService.findBySn(input.getDeviceSn());
        if (device == null) {
            throw new IllegalArgumentException("设备未注册：" + input.getDeviceSn());
        }
        String type = input.getEventType() == null ? "" : input.getEventType().trim();
        if (type.isEmpty()) {
            throw new IllegalArgumentException("缺少事件类型 eventType");
        }
        if (!SUPPORTED_TYPES.contains(type)) {
            throw new IllegalArgumentException("不支持的事件类型：" + type);
        }

        Long elderId = device.getElderId();
        Elder elder = elderId == null ? null : elderService.getById(elderId);
        LocalDateTime now = LocalDateTime.now();

        IotEvent event = new IotEvent();
        event.setDeviceSn(device.getDeviceSn());
        event.setElderId(elderId);
        event.setEventType(type);
        event.setValueInt(input.getValueInt());
        // 归一化来源标记（real/demo），随事件在服务层流转；
        // V45 起写入独立 source 列，并保留 dedupe_note=[demo] 前缀兼容旧统计口径
        event.setSourceType(demo ? IotEvent.SOURCE_DEMO : IotEvent.SOURCE_REAL);
        event.setSource(demo ? IotEvent.SOURCE_DEMO : IotEvent.SOURCE_REAL);
        // 数字孪生四字段：采集时间（缺省取上报时间）与来源可信度（真实设备 1.000，演示/模拟 0.500）
        event.setCollectedAt(input.getCollectedAt() == null ? now : input.getCollectedAt());
        event.setConfidence(BigDecimal.valueOf(demo ? 0.500 : 1.000));
        event.setCreateTime(now);
        event.setHandled(0);
        event.setLevel("normal");

        // 统一屏蔽规则：先于业务联动执行，命中后只留事件流水，不生成工单、不通知家属。
        // SOS / 跌倒属于安全事件，规则永远不生效。
        IotEventDeduper.Result dedupe = eventDeduper.inspect(device, type, input, now);
        String ingestText = type + " " + device.getDeviceSn() + " "
                + (input.getValueText() == null ? "" : input.getValueText()) + " "
                + (input.getValueInt() == null ? "" : input.getValueInt());
        NotifyBlockRule blockRule = blockRuleService.matchIngest(type, device.getDeviceSn(), elderId, ingestText);
        if (!demo && blockRule != null && !blockRuleService.isSafetyEvent(type)) {
            event.setFingerprint(dedupe.fingerprint());
            event.setValueText((input.getValueText() == null ? type : input.getValueText())
                    + "（命中屏蔽规则 #" + blockRule.getId() + "：" + safeNote(blockRule.getNote()) + "）");
            event.setHandled(0);
            iotEventService.save(event);
            touchDevice(device, type, now);
            Map<String, Object> blocked = baseResult(event, device, elder, type, now);
            blocked.put("blocked", true);
            blocked.put("blockRuleId", blockRule.getId());
            blocked.put("blockReason", blockRule.getNote());
            blocked.put("deviceTrust", dedupe.trust());
            return blocked;
        }

        // 演示/模拟来源：按现有字段约定把来源写入 dedupe_note（[demo] 前缀），
        // 统计与风险指标据此排除；演示数据不参与去重，避免污染真实事件链。
        if (demo) {
            event.setDedupeNote(IotEvent.DEMO_NOTE_PREFIX);
        }

        // 跨源重复上报：同一老人短时间内多台设备报同一件事，归并到先到的主事件。
        if (!demo && dedupe.duplicate()) {
            event.setFingerprint(dedupe.fingerprint());
            event.setCanonicalId(dedupe.canonicalId());
            event.setDedupeNote(dedupe.note());
            event.setValueText((input.getValueText() == null ? type : input.getValueText())
                    + "（重复上报已合并）");
            event.setHandled(1);
            iotEventService.save(event);
            touchDevice(device, type, now);
            Map<String, Object> merged = baseResult(event, device, elder, type, now);
            merged.put("duplicateOf", dedupe.canonicalId());
            merged.put("dedupeNote", dedupe.note());
            merged.put("deviceTrust", dedupe.trust());
            return merged;
        }
        event.setFingerprint(dedupe.fingerprint());

        Long emergencyId = null;
        Long workOrderId = null;
        int autoConfirmed = 0;
        boolean locationAlert = false;

        switch (type) {
            case "box_open" -> {
                // 演示开盒只记录流水，不核销真实用药记录（避免污染真实用药确认证据链）
                autoConfirmed = demo ? 0 : confirmPendingRecords(elderId, now);
                event.setValueText(demo
                        ? "智能药盒开盒（演示），未核销真实用药记录"
                        : "智能药盒开盒，自动核销当天待确认用药 " + autoConfirmed + " 条");
                event.setHandled(!demo && autoConfirmed > 0 ? 1 : 0);
            }
            case "heart_rate" -> {
                int bpm = input.getValueInt() == null ? 0 : input.getValueInt();
                event.setValueText("心率 " + bpm + " bpm");
                AlertRuleService.Decision decision = alertRuleService.evaluate(type, Map.of("value", bpm));
                if (decision != null) {
                    if (demo) {
                        // 演示数据只计算级别用于展示，不触发呼救/通知/工单
                        event.setLevel(StringUtils.hasText(decision.level()) ? decision.level() : "warning");
                    } else {
                        Map<String, Object> linked = applyDecision(decision, event, "heart", elder, device,
                                "智能手环心率异常：" + bpm + " bpm",
                                "设备 " + device.getDeviceSn() + " 检测到心率 " + bpm + " bpm，超出安全阈值，需立即联系老人。");
                        if (linked != null) {
                            emergencyId = (Long) linked.get("emergencyId");
                            workOrderId = (Long) linked.get("workOrderId");
                        }
                    }
                } else if (bpm <= 0) {
                    event.setLevel("warning");
                } else if (bpm < 45 || bpm > 120) {
                    event.setLevel("danger");
                    if (!demo) {
                        Map<String, Object> linked = triggerEmergency(elder, device, "heart",
                                "智能手环心率异常：" + bpm + " bpm",
                                "设备 " + device.getDeviceSn() + " 检测到心率 " + bpm + " bpm，超出安全阈值，需立即联系老人。");
                        emergencyId = (Long) linked.get("emergencyId");
                        workOrderId = (Long) linked.get("workOrderId");
                    }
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
                AlertRuleService.Decision decision = alertRuleService.evaluate(type,
                        Map.of("value", value, "display", temp));
                if (decision != null) {
                    if (demo) {
                        event.setLevel(StringUtils.hasText(decision.level()) ? decision.level() : "warning");
                    } else {
                        Map<String, Object> linked = applyDecision(decision, event, "device", elder, device,
                                "体温异常：" + temp + " ℃",
                                "设备 " + device.getDeviceSn() + " 检测到体温 " + temp + " ℃，需排查发热或设备佩戴异常。");
                        if (linked != null) {
                            emergencyId = (Long) linked.get("emergencyId");
                            workOrderId = (Long) linked.get("workOrderId");
                        }
                    }
                } else if (value >= 390 || (value > 0 && value < 350)) {
                    event.setLevel("danger");
                    if (!demo) {
                        Map<String, Object> linked = triggerEmergency(elder, device, "device",
                                "体温异常：" + temp + " ℃",
                                "设备 " + device.getDeviceSn() + " 检测到体温 " + temp + " ℃，需排查发热或设备佩戴异常。");
                        emergencyId = (Long) linked.get("emergencyId");
                        workOrderId = (Long) linked.get("workOrderId");
                    }
                } else if (value >= 375) {
                    event.setLevel("warning");
                }
                event.setHandled(emergencyId == null ? 0 : 1);
            }
            case "fall" -> {
                event.setValueText(input.getValueText() == null ? "检测到跌倒" : input.getValueText());
                event.setLevel("danger");
                if (!demo) {
                    Map<String, Object> linked = triggerEmergency(elder, device, "sos",
                            "智能手环检测到跌倒",
                            "设备 " + device.getDeviceSn() + " 检测到跌倒动作，可能存在摔伤风险。");
                    emergencyId = (Long) linked.get("emergencyId");
                    workOrderId = (Long) linked.get("workOrderId");
                }
                event.setHandled(demo ? 0 : 1);
            }
            case "sos" -> {
                event.setValueText(input.getValueText() == null ? "手环一键呼救" : input.getValueText());
                event.setLevel("danger");
                if (!demo) {
                    Map<String, Object> linked = triggerEmergency(elder, device, "sos",
                            "智能手环一键呼救",
                            "老人通过智能手环 " + device.getDeviceSn() + " 主动发起呼救。");
                    emergencyId = (Long) linked.get("emergencyId");
                    workOrderId = (Long) linked.get("workOrderId");
                }
                event.setHandled(demo ? 0 : 1);
            }
            case "location" -> {
                var result = locationService.ingest(elderId, device.getDeviceSn(),
                        input.getValueText(), device.getBattery(), demo);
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
                event.setValueText(demo ? "设备离线（演示）" : "设备离线");
                if (!demo) {
                    device.setStatus(0);
                }
            }
            default -> throw new IllegalArgumentException("不支持的事件类型：" + type);
        }

        iotEventService.save(event);

        // 演示来源不回写真实设备的在线状态与最后活跃时间，避免污染设备状态口径
        if (!demo) {
            device.setLastSeen(now);
            if (!"offline".equals(type)) {
                device.setStatus(1);
            }
            iotDeviceService.updateById(device);
        }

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
        data.put("blocked", false);
        data.put("deviceTrust", dedupe.trust());
        data.put("source", event.getSource());
        data.put("sourceType", demo ? IotEvent.SOURCE_DEMO : IotEvent.SOURCE_REAL);
        data.put("collectedAt", event.getCollectedAt() == null ? null : event.getCollectedAt().toString());
        data.put("demo", demo);
        if (demo) {
            data.put("message", "演示数据：仅记录事件流水并打 [demo] 来源标记，未触发真实告警、工单与推送");
        }
        data.put("createTime", now.toString());
        return data;
    }

    private void touchDevice(IotDevice device, String type, LocalDateTime now) {
        device.setLastSeen(now);
        if (!"offline".equals(type)) {
            device.setStatus(1);
        }
        iotDeviceService.updateById(device);
    }

    private Map<String, Object> baseResult(IotEvent event, IotDevice device, Elder elder,
                                           String type, LocalDateTime now) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", event.getId());
        data.put("deviceSn", device.getDeviceSn());
        data.put("elderName", elder == null ? null : elder.getName());
        data.put("eventType", type);
        data.put("level", event.getLevel());
        data.put("autoConfirmed", 0);
        data.put("emergencyId", null);
        data.put("workOrderId", null);
        data.put("locationAlert", false);
        boolean eventDemo = event.isDemoSource();
        data.put("source", event.getSource());
        data.put("sourceType", eventDemo ? IotEvent.SOURCE_DEMO : IotEvent.SOURCE_REAL);
        data.put("demo", eventDemo);
        data.put("createTime", now.toString());
        return data;
    }

    private String safeNote(String note) {
        return note == null || note.isBlank() ? "未填写说明" : note;
    }

    /**
     * 应用告警规则结论：设置级别，紧急动作再走统一的呼救联动。
     *
     * @return 触发紧急联动时返回 emergencyId / workOrderId，否则 null
     */
    private Map<String, Object> applyDecision(AlertRuleService.Decision decision, IotEvent event,
                                              String source, Elder elder, IotDevice device,
                                              String fallbackTitle, String fallbackContent) {
        event.setLevel(StringUtils.hasText(decision.level()) ? decision.level() : "warning");
        if (!AlertRuleService.ACTION_EMERGENCY.equals(decision.action())) {
            return null;
        }
        return triggerEmergency(elder, device, source,
                StringUtils.hasText(decision.title()) ? decision.title() : fallbackTitle,
                StringUtils.hasText(decision.content()) ? decision.content() : fallbackContent);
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
     * 危险事件联动：写入紧急呼救、SSE 推送绑定家属、首轮通知第一联系人、自动创建社区高风险工单。
     * <p>
     * G-R3：补上首轮家属通知（此前只建单不通知）；3 分钟升级兜底仍由 EmergencyEscalateTask 负责。
     */
    // 包级可见：便于同包单元测试直接验证首轮通知/工单链路，不对外暴露
    Map<String, Object> triggerEmergency(Elder elder, IotDevice device, String source,
                                         String title, String content) {
        Long elderId = elder == null ? null : elder.getId();
        if (sosRateLimitEnabled && elderId != null
                && !rateLimitService.tryAcquire("sos:device:elder:" + elderId,
                sosRateLimit, sosRateLimitWindowSeconds * 1000)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "设备呼救请求过于频繁，请稍后再试");
        }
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

        // G-R3：设备紧急事件首轮家属通知（此前缺失，导致家属不知情）
        if (elderId != null) {
            try {
                notificationService.notifyElderPrimary(elderId, NotificationService.SEVERITY_CRITICAL,
                        "sos:" + event.getId(), "紧急呼救",
                        elderName + " 触发紧急呼救，请立即联系确认安全。");
            } catch (Exception e) {
                log.error("IoT 紧急事件首轮家属通知失败 emergencyId={}", event.getId(), e);
            }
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
