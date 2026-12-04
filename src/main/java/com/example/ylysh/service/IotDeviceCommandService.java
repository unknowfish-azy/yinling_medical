package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * IoT 设备运维指令：绑定、解绑、远程重启与校准。
 * <p>
 * 设备本身没有长连接，指令只能先落到 {@code iot_event} 流水（event_type=command），
 * 设备下次上线拉取或运维人员现场核验时执行；接口返回“已下发”而非“已完成”，
 * 不把排队中的指令说成已经生效。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IotDeviceCommandService {

    /** 当前支持的远程指令；新增指令必须同时补前端说明与审计文案 */
    private static final Set<String> SUPPORTED_COMMANDS = Set.of("restart", "calibrate");

    private final IotDeviceService iotDeviceService;
    private final IotEventService iotEventService;
    private final AuditLogService auditLogService;

    /** 把设备绑定到老人；已绑定同一老人时幂等返回 */
    public Map<String, Object> bind(String deviceSn, Long elderId) {
        if (elderId == null) {
            throw new IllegalArgumentException("请指定要绑定的老人");
        }
        IotDevice device = requireDevice(deviceSn);
        if (device.getElderId() != null && !device.getElderId().equals(elderId)) {
            throw new IllegalArgumentException("该设备已绑定到其他老人，请先解绑");
        }
        boolean changed = device.getElderId() == null;
        if (changed) {
            iotDeviceService.update(Wrappers.<IotDevice>lambdaUpdate()
                    .eq(IotDevice::getId, device.getId())
                    .set(IotDevice::getElderId, elderId));
        }
        auditLogService.record("iot.device.bind", "iot_device", device.getDeviceSn(),
                changed ? "设备绑定到老人：" + elderId : "设备已在该老人名下，跳过重复绑定", elderId);

        Map<String, Object> data = base(device);
        data.put("elderId", elderId);
        data.put("bound", true);
        data.put("changed", changed);
        data.put("message", changed ? "设备已绑定" : "设备原本就绑定在该老人名下");
        return data;
    }

    /** 解绑设备：清空归属，设备后续上报不再落到老人档案 */
    public Map<String, Object> unbind(String deviceSn) {
        IotDevice device = requireDevice(deviceSn);
        Long oldElderId = device.getElderId();
        if (oldElderId == null) {
            Map<String, Object> data = base(device);
            data.put("bound", false);
            data.put("changed", false);
            data.put("message", "设备当前未绑定老人");
            return data;
        }
        iotDeviceService.update(Wrappers.<IotDevice>lambdaUpdate()
                .eq(IotDevice::getId, device.getId())
                .set(IotDevice::getElderId, null));
        auditLogService.record("iot.device.unbind", "iot_device", device.getDeviceSn(),
                "设备解绑，原老人：" + oldElderId, oldElderId);

        Map<String, Object> data = base(device);
        data.put("bound", false);
        data.put("changed", true);
        data.put("previousElderId", oldElderId);
        data.put("message", "设备已解绑");
        return data;
    }

    /** 下发远程指令：restart 重启 / calibrate 零点校准 */
    public Map<String, Object> command(String deviceSn, String command) {
        IotDevice device = requireDevice(deviceSn);
        String cmd = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_COMMANDS.contains(cmd)) {
            throw new IllegalArgumentException("不支持的设备指令：" + command);
        }
        if (device.getElderId() == null) {
            throw new IllegalArgumentException("设备尚未绑定老人，请先绑定后再下发指令");
        }
        String label = "restart".equals(cmd) ? "远程重启" : "零点校准";
        LocalDateTime now = LocalDateTime.now();

        IotEvent event = new IotEvent();
        event.setDeviceSn(device.getDeviceSn());
        event.setElderId(device.getElderId());
        event.setEventType("command");
        event.setValueText(label + "指令已下发");
        event.setLevel("normal");
        event.setHandled(0);
        event.setCreateTime(now);
        iotEventService.save(event);

        auditLogService.record("iot.device." + cmd, "iot_device", device.getDeviceSn(),
                label + "指令已下发，事件 id：" + event.getId(), device.getElderId());

        Map<String, Object> data = base(device);
        data.put("command", cmd);
        data.put("status", "sent");
        data.put("eventId", event.getId());
        data.put("sentAt", now.toString());
        data.put("message", label + "指令已下发，设备下次上线时执行");
        return data;
    }

    private IotDevice requireDevice(String deviceSn) {
        IotDevice device = iotDeviceService.findBySn(deviceSn);
        if (device == null) {
            throw new IllegalArgumentException("设备不存在：" + deviceSn);
        }
        return device;
    }

    private Map<String, Object> base(IotDevice device) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deviceSn", device.getDeviceSn());
        data.put("deviceType", device.getDeviceType());
        data.put("deviceName", device.getDeviceName());
        data.put("online", device.getStatus() != null && device.getStatus() == 1);
        data.put("battery", device.getBattery());
        return data;
    }
}
