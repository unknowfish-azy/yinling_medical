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
import com.example.ylysh.service.IotDeviceCommandService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.IotEventHourlyService;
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
    private final IotDeviceCommandService iotDeviceCommandService;
    private final IotEventService iotEventService;
    private final IotIngestService iotIngestService;
    private final IotSignatureService iotSignatureService;
    private final IotEventHourlyService iotEventHourlyService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;

    /**
     * 当前家属绑定老人的设备及最近事件。
     */
    @GetMapping("/devices")
    public Result<List<Map<String, Object>>> devices() {
        boolean admin = UserContext.ROLE_ADMIN.equals(UserContext.getRole());
        List<IotDevice> devices = admin
                ? iotDeviceService.list(Wrappers.<IotDevice>lambdaQuery()
                        .orderByAsc(IotDevice::getElderId)
                        .orderByAsc(IotDevice::getDeviceType))
                : iotDeviceService.listByElderIds(familyElderService.elderIdsOf(UserContext.getUserId()));
        List<Long> elderIds = devices.stream()
                .map(IotDevice::getElderId)
                .filter(id -> id != null)
                .distinct()
                .toList();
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
        boolean admin = UserContext.ROLE_ADMIN.equals(UserContext.getRole());
        List<Long> elderIds = admin ? List.of() : familyElderService.elderIdsOf(UserContext.getUserId());
        if (!admin && elderIds.isEmpty()) {
            return Result.ok(List.of());
        }
        int safeLimit = Math.min(100, Math.max(1, limit));
        var query = Wrappers.<IotEvent>lambdaQuery()
                .eq(deviceSn != null && !deviceSn.isBlank(), IotEvent::getDeviceSn, deviceSn);
        if (!admin) {
            query.in(IotEvent::getElderId, elderIds);
        }
        query.orderByDesc(IotEvent::getCreateTime).last("LIMIT " + safeLimit);
        return Result.ok(iotEventService.list(query));
    }

    /**
     * 近 N 小时事件聚合：趋势图 / 大屏直接读小时表，不再扫全量事件流水。
     * 家属只能查看自己绑定老人的数据。
     */
    @GetMapping("/stats/hourly")
    public Result<List<Map<String, Object>>> hourlyStats(@RequestParam(defaultValue = "24") int hours) {
        boolean admin = UserContext.ROLE_ADMIN.equals(UserContext.getRole());
        List<Long> elderIds = admin ? null : familyElderService.elderIdsOf(UserContext.getUserId());
        if (!admin && (elderIds == null || elderIds.isEmpty())) {
            return Result.ok(List.of());
        }
        return Result.ok(iotEventHourlyService.recent(hours, elderIds));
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
     * 绑定设备：把未绑定的药盒/手环挂到当前家庭可写的老人名下。
     * 已绑定其他老人的设备必须先解绑，避免一次操作把别人的设备抢走。
     */
    @PostMapping("/devices/bind")
    public Result<Map<String, Object>> bindDevice(@RequestBody Map<String, Object> body) {
        String deviceSn = body == null || body.get("deviceSn") == null
                ? "" : String.valueOf(body.get("deviceSn")).trim();
        Long elderId = toLong(body == null ? null : body.get("elderId"));
        if (deviceSn.isBlank()) {
            return Result.fail("请提供设备序列号");
        }
        if (elderId == null) {
            return Result.fail("请指定要绑定的老人");
        }
        boolean admin = UserContext.ROLE_ADMIN.equals(UserContext.getRole());
        if (!admin && !familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能为自己绑定的老人绑定设备");
        }
        if (!admin && !familyElderService.canWrite(UserContext.getUserId(), elderId)) {
            return Result.fail("只读成员不能绑定设备，请联系主联系人操作");
        }
        try {
            return Result.ok(iotDeviceCommandService.bind(deviceSn, elderId));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 解绑设备 */
    @PostMapping("/devices/{deviceSn}/unbind")
    public Result<Map<String, Object>> unbindDevice(@PathVariable String deviceSn) {
        IotDevice device = iotDeviceService.findBySn(deviceSn);
        String denied = checkManageable(device);
        if (denied != null) {
            return Result.fail(denied);
        }
        try {
            return Result.ok(iotDeviceCommandService.unbind(deviceSn));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 远程重启：指令落事件流水，设备下次上线执行 */
    @PostMapping("/devices/{deviceSn}/restart")
    public Result<Map<String, Object>> restartDevice(@PathVariable String deviceSn) {
        return sendCommand(deviceSn, "restart");
    }

    /** 远程校准：零点校准，主要针对药盒称重 */
    @PostMapping("/devices/{deviceSn}/calibrate")
    public Result<Map<String, Object>> calibrateDevice(@PathVariable String deviceSn) {
        return sendCommand(deviceSn, "calibrate");
    }

    private Result<Map<String, Object>> sendCommand(String deviceSn, String command) {
        IotDevice device = iotDeviceService.findBySn(deviceSn);
        String denied = checkManageable(device);
        if (denied != null) {
            return Result.fail(denied);
        }
        try {
            return Result.ok(iotDeviceCommandService.command(deviceSn, command));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 设备是否可被当前账号管理：设备必须已绑定，且当前家属对所属老人有写权限；
     * 管理员不受社区/家庭范围限制。
     */
    private String checkManageable(IotDevice device) {
        if (device == null) {
            return "设备不存在";
        }
        if (UserContext.ROLE_ADMIN.equals(UserContext.getRole())) {
            return null;
        }
        Long elderId = device.getElderId();
        if (elderId == null) {
            return "设备尚未绑定老人，请先绑定";
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return "无权操作该设备";
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), elderId)) {
            return "只读成员不能管理设备，请联系主联系人操作";
        }
        return null;
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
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
        boolean admin = UserContext.ROLE_ADMIN.equals(UserContext.getRole());
        if (device.getElderId() == null || (!admin && !elderIds.contains(device.getElderId()))) {
            return Result.fail("无权操作该设备");
        }
        // 密钥能离线自签任意设备事件（SOS / 跌倒 / 心率危险值），等价于写权限。
        // 只读成员拿到它就能绕过 canWrite 直接伪造告警，所以这里必须按写权限收口。
        if (!admin && !familyElderService.canWrite(UserContext.getUserId(), device.getElderId())) {
            return Result.fail("只读成员不能获取设备密钥");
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
