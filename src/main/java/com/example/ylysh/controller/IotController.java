package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.IotEventService;
import com.example.ylysh.service.IotIngestService;
import com.example.ylysh.service.IotSignatureService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * IoT 设备接入：设备列表、事件流水与统一上报入口。
 * <p>
 * 上报接口同时服务真实设备与网页模拟器：
 * 真实设备直接 POST deviceSn + eventType，网页模拟器复用同一协议。
 */
@RestController
@RequestMapping("/api/iot")
@RequiredArgsConstructor
public class IotController {

    private final IotDeviceService iotDeviceService;
    private final IotEventService iotEventService;
    private final IotIngestService iotIngestService;
    private final IotSignatureService iotSignatureService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;

    /**
     * 当前家属绑定老人的设备及最近事件。
     */
    @GetMapping("/devices")
    public Result<List<Map<String, Object>>> devices() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        List<IotDevice> devices = iotDeviceService.listByElderIds(elderIds);
        Map<Long, String> elderNames = elderIds.isEmpty() ? Map.of()
                : elderService.listByIds(elderIds).stream()
                        .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        List<Map<String, Object>> data = devices.stream().map(device -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("deviceSn", device.getDeviceSn());
            item.put("deviceType", device.getDeviceType());
            item.put("deviceName", device.getDeviceName());
            item.put("model", device.getModel());
            item.put("elderId", device.getElderId());
            item.put("elderName", elderNames.get(device.getElderId()));
            item.put("status", device.getStatus());
            item.put("battery", device.getBattery());
            item.put("firmware", device.getFirmware());
            item.put("lastSeen", device.getLastSeen());
            return item;
        }).collect(Collectors.toList());
        return Result.ok(data);
    }

    /**
     * 设备事件流水：家属只能查看自己绑定老人的设备事件。
     */
    @GetMapping("/events")
    public Result<List<IotEvent>> events(@RequestParam(required = false) String deviceSn,
                                         @RequestParam(defaultValue = "20") int limit) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            return Result.ok(List.of());
        }
        int safeLimit = Math.min(100, Math.max(1, limit));
        List<IotEvent> events = iotEventService.list(Wrappers.<IotEvent>lambdaQuery()
                .in(IotEvent::getElderId, elderIds)
                .eq(deviceSn != null && !deviceSn.isBlank(), IotEvent::getDeviceSn, deviceSn)
                .orderByDesc(IotEvent::getCreateTime)
                .last("LIMIT " + safeLimit));
        return Result.ok(events);
    }

    /**
     * 设备上报入口。
     * <p>
     * 真实设备：POST { deviceSn, eventType, valueInt, valueText }
     * 网页模拟器：同一接口，便于现场演示开盒核销、心率告警与 SOS 联动。
     */
    @PostMapping("/report")
    public Result<Map<String, Object>> report(
            @RequestBody IotEvent event,
            @RequestHeader(value = "X-IoT-Timestamp", required = false) Long timestamp,
            @RequestHeader(value = "X-IoT-Nonce", required = false) String nonce,
            @RequestHeader(value = "X-IoT-Signature", required = false) String signature) {
        try {
            iotSignatureService.verify(event, timestamp, nonce, signature);
            if (!iotSignatureService.registerNonce(event.getDeviceSn(), nonce)) {
                Map<String, Object> duplicated = new LinkedHashMap<>();
                duplicated.put("duplicate", true);
                duplicated.put("message", "重复上报已忽略（nonce 已被处理）");
                return Result.ok(duplicated);
            }
            return Result.ok(iotIngestService.report(event));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 设备密钥下发：家属端鉴权后为绑定设备生成 HMAC 密钥。
     * 真实设备在产线烧录；网页模拟器通过本接口获取演示密钥并完成签名上报。
     */
    @PostMapping("/devices/{deviceSn}/secret")
    public Result<Map<String, Object>> provisionSecret(@PathVariable String deviceSn) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        IotDevice device = iotDeviceService.findBySn(deviceSn);
        if (device == null) {
            return Result.fail("设备不存在");
        }
        if (device.getElderId() == null || !elderIds.contains(device.getElderId())) {
            return Result.fail("无权操作该设备");
        }
        String secret = device.getDeviceSecret();
        boolean generated = secret == null || secret.isBlank();
        if (generated) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            secret = HexFormat.of().formatHex(bytes);
            device.setDeviceSecret(secret);
            iotDeviceService.updateById(device);
        }
        auditLogService.record("iot.device.secret", "iot_device", deviceSn,
                generated ? "首次生成并下发设备密钥" : "重新下发设备密钥", device.getElderId());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deviceSn", device.getDeviceSn());
        data.put("secret", secret);
        data.put("algorithm", "HmacSHA256");
        data.put("canonical", "deviceSn\\ntimestamp\\nnonce\\neventType\\nvalueInt\\nvalueText");
        data.put("maxSkewSeconds", 300);
        return Result.ok(data);
    }
}
