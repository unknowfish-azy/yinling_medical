package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.IotEventService;
import com.example.ylysh.service.LocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 社区工作台：工单接单/完成、SLA 看板、老人与设备总览。
 * <p>
 * 仅 role=community 的令牌可访问，且所有数据按登录人所属社区隔离：
 * 网格员与社区医生只能看到本社区的老人、设备与工单。
 */
@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
public class CommunityController {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final CommunityWorkOrderService communityWorkOrderService;
    private final CommunityUserService communityUserService;
    private final ElderService elderService;
    private final IotDeviceService iotDeviceService;
    private final IotEventService iotEventService;
    private final LocationService locationService;

    /**
     * 社区看板：工单状态、今日新增/完成、平均响应时长、SLA 超时与 7 日趋势，
     * 同时附带设备在线率与今日危险事件数。
     */
    @GetMapping("/dashboard")
    public Result<Map<String, Object>> dashboard() {
        List<Long> elderIds = communityElderIds();
        Map<String, Object> data = communityWorkOrderService.dashboard(UserContext.getUserId(), elderIds);

        List<IotDevice> devices = devicesOf(elderIds);
        long online = devices.stream().filter(device -> Integer.valueOf(1).equals(device.getStatus())).count();
        LocalDateTime todayStart = LocalDateTime.now().toLocalDate().atStartOfDay();
        List<String> deviceSns = devices.stream().map(IotDevice::getDeviceSn).collect(Collectors.toList());
        long dangerToday = deviceSns.isEmpty() ? 0 : iotEventService.count(Wrappers.<IotEvent>lambdaQuery()
                .eq(IotEvent::getLevel, "danger")
                .ge(IotEvent::getCreateTime, todayStart)
                .in(IotEvent::getDeviceSn, deviceSns));

        data.put("elders", elderIds.size());
        data.put("devices", devices.size());
        data.put("onlineDevices", online);
        data.put("deviceOnlineRate", devices.isEmpty() ? 100.0
                : Math.round(online * 1000.0 / devices.size()) / 10.0);
        data.put("dangerToday", dangerToday);
        data.put("updatedAt", LocalDateTime.now().format(TIME_FORMATTER));
        return Result.ok(data);
    }

    /**
     * 工单列表：status 为空查全部；mine=true 只看派给我的工单。
     */
    @GetMapping("/orders")
    public Result<List<Map<String, Object>>> orders(@RequestParam(required = false) Integer status,
                                                    @RequestParam(defaultValue = "false") boolean mine) {
        return Result.ok(communityWorkOrderService.listVo(status, mine,
                UserContext.getUserId(), communityElderIds()));
    }

    /**
     * 接单：把工单状态置为处理中，并记录首次响应时间。
     */
    @PostMapping("/orders/{id}/accept")
    public Result<Void> accept(@PathVariable Long id) {
        if (!orderInCommunity(id)) {
            return Result.fail("无权处理该工单");
        }
        boolean ok = communityWorkOrderService.accept(id, UserContext.getUserId());
        return ok ? Result.ok() : Result.fail("接单失败：工单已被他人接单或已完成");
    }

    /**
     * 完成工单：记录处理结果备注，形成社区干预闭环。
     */
    @PostMapping("/orders/{id}/finish")
    public Result<Void> finish(@PathVariable Long id,
                               @RequestBody(required = false) Map<String, String> body) {
        if (!orderInCommunity(id)) {
            return Result.fail("无权处理该工单");
        }
        String remark = body == null ? null : body.get("remark");
        boolean ok = communityWorkOrderService.finish(id, UserContext.getUserId(), remark);
        return ok ? Result.ok() : Result.fail("完成失败：工单已被他人接单或已完成");
    }

    /**
     * 手工建单：社区人员发现漏服、情绪异常等情况时可主动发起关怀工单。
     */
    @PostMapping("/orders")
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        Long elderId = body.get("elderId") instanceof Number number ? number.longValue() : null;
        Elder elder = elderId == null ? null : elderService.getById(elderId);
        if (elder == null || !communityElderIds().contains(elder.getId())) {
            return Result.fail("请选择本社区需要关怀的老人");
        }
        String title = stringValue(body.get("title"));
        if (title.isBlank()) {
            return Result.fail("请填写工单标题");
        }
        String riskLevel = stringValue(body.get("riskLevel"));
        CommunityWorkOrder order = communityWorkOrderService.createOrder(elder.getId(), elder.getName(),
                elder.getPhone(), "manual", title.trim(), stringValue(body.get("content")),
                riskLevel.isBlank() ? "medium" : riskLevel);
        return Result.ok(Map.of("id", order.getId(), "orderNo", order.getOrderNo(),
                "deadline", String.valueOf(order.getDeadline())));
    }

    /**
     * 老人档案列表：手工建单时选择对象，只返回本社区老人。
     */
    @GetMapping("/elders")
    public Result<List<Map<String, Object>>> elders() {
        List<Map<String, Object>> data = communityElders().stream().map(elder -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", elder.getId());
            item.put("name", elder.getName());
            item.put("age", elder.getAge());
            item.put("phone", elder.getPhone());
            item.put("community", elder.getCommunity());
            return item;
        }).collect(Collectors.toList());
        return Result.ok(data);
    }

    /**
     * 设备总览：在线状态、电量与最近一条事件，帮助社区人员判断设备是否可用。
     */
    @GetMapping("/devices")
    public Result<List<Map<String, Object>>> devices() {
        List<Long> elderIds = communityElderIds();
        List<IotDevice> devices = devicesOf(elderIds);
        Map<Long, String> elderNames = communityElders().stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        List<Map<String, Object>> data = devices.stream().map(device -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("deviceSn", device.getDeviceSn());
            item.put("deviceType", device.getDeviceType());
            item.put("deviceName", device.getDeviceName());
            item.put("elderId", device.getElderId());
            item.put("elderName", elderNames.get(device.getElderId()));
            item.put("status", device.getStatus());
            item.put("battery", device.getBattery());
            item.put("lastSeen", device.getLastSeen());
            IotEvent lastEvent = iotEventService.getOne(Wrappers.<IotEvent>lambdaQuery()
                    .eq(IotEvent::getDeviceSn, device.getDeviceSn())
                    .orderByDesc(IotEvent::getCreateTime)
                    .last("LIMIT 1"));
            if (lastEvent != null) {
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("eventType", lastEvent.getEventType());
                event.put("level", lastEvent.getLevel());
                event.put("valueText", lastEvent.getValueText());
                event.put("createTime", lastEvent.getCreateTime());
                item.put("lastEvent", event);
            }
            return item;
        }).collect(Collectors.toList());
        return Result.ok(data);
    }

    /**
     * 老人实时位置分布：只返回本社区老人，用于社区端地图打点与走失排查。
     */
    @GetMapping("/locations")
    public Result<List<Map<String, Object>>> locations() {
        return Result.ok(locationService.overview(communityElderIds()));
    }

    /** 当前登录社区人员可管辖的老人ID；社区信息缺失时按无权处理 */
    private List<Long> communityElderIds() {
        return communityElders().stream().map(Elder::getId).collect(Collectors.toList());
    }

    private List<Elder> communityElders() {
        CommunityUser user = communityUserService.getById(UserContext.getUserId());
        if (user == null || user.getCommunity() == null || user.getCommunity().isBlank()) {
            return List.of();
        }
        return elderService.list(Wrappers.<Elder>lambdaQuery()
                .eq(Elder::getCommunity, user.getCommunity()));
    }

    private List<IotDevice> devicesOf(List<Long> elderIds) {
        if (elderIds.isEmpty()) {
            return List.of();
        }
        return iotDeviceService.list(Wrappers.<IotDevice>lambdaQuery()
                .in(IotDevice::getElderId, elderIds));
    }

    private boolean orderInCommunity(Long orderId) {
        CommunityWorkOrder order = orderId == null ? null : communityWorkOrderService.getById(orderId);
        return order != null && communityElderIds().contains(order.getElderId());
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
