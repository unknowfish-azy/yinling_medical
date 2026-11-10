package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * SOS 紧急呼叫接口：触发呼救、查询事件、标记已处理。
 * <p>
 * 查询与处理均按当前家属绑定的老人做权限过滤；写入成功后通过 SSE 实时通知家属端。
 */
@RestController
@RequestMapping("/api/emergency")
@RequiredArgsConstructor
public class EmergencyController {

    private final EmergencyEventService emergencyEventService;
    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final ElderService elderService;
    private final EventStreamService eventStreamService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final NotificationService notificationService;

    /**
     * 触发紧急呼救：写入一条未处理事件。
     */
    @PostMapping("/sos")
    public Result<Long> sos(@RequestBody EmergencyEvent event) {
        event.setId(null);
        event.setEventType(event.getEventType() == null ? "SOS" : event.getEventType());
        event.setStatus(0);
        event.setNotifyLevel(1);
        event.setAckTime(null);
        event.setAckBy(null);
        event.setEscalateTime(null);
        event.setCreateTime(LocalDateTime.now());
        event.setHandleTime(null);
        event.setHandleBy(null);
        event.setHandleRemark(null);

        // 老人端上报时只带 elderId，姓名以数据库为准，避免前端传错
        Elder elder = null;
        if (event.getElderId() != null) {
            elder = elderService.getById(event.getElderId());
            if (elder != null) {
                event.setElderlyName(elder.getName());
            }
        }
        emergencyEventService.save(event);
        publish(event, "sos");

        // 多通道触达家属：站内 SSE 之外，同步推送飞书 / 短信
        notificationService.notifyElderFamily(event.getElderId(), NotificationService.SEVERITY_CRITICAL,
                "sos:" + event.getId(), "紧急呼救",
                (elder == null ? "老人" : elder.getName()) + " 触发紧急呼救，请立即联系确认安全。");

        // 呼救自动转社区工单：高风险 SLA 15 分钟，按负载自动派给网格员
        communityWorkOrderService.createOrder(event.getElderId(), event.getElderlyName(),
                elder == null ? null : elder.getPhone(), "sos",
                "老人紧急呼救",
                event.getEventType() == null ? "老人触发 SOS 紧急呼救，请立即联系确认安全。"
                        : event.getEventType() + "，请立即联系老人确认安全。",
                "high");
        return Result.ok(event.getId());
    }

    /**
     * 呼救事件列表：可按处理状态过滤，按触发时间倒序，仅返回当前家属绑定老人的事件。
     */
    @GetMapping("/list")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Integer status) {
        List<Elder> elders = familyElderService.eldersOf(UserContext.getUserId());
        if (elders.isEmpty()) {
            return Result.ok(List.of());
        }
        Set<Long> elderIds = elders.stream().map(Elder::getId).collect(Collectors.toSet());
        Set<String> elderNames = elders.stream().map(Elder::getName).collect(Collectors.toSet());
        Map<Long, Elder> elderMap = elders.stream()
                .collect(Collectors.toMap(Elder::getId, Function.identity(), (a, b) -> a));

        List<EmergencyEvent> events = emergencyEventService.list(
                new LambdaQueryWrapper<EmergencyEvent>()
                        .eq(status != null, EmergencyEvent::getStatus, status)
                        .orderByDesc(EmergencyEvent::getCreateTime));

        List<Map<String, Object>> data = events.stream()
                // 历史数据可能没有 elder_id，用老人姓名兜底匹配
                .filter(event -> event.getElderId() != null
                        ? elderIds.contains(event.getElderId())
                        : event.getElderlyName() != null && elderNames.contains(event.getElderlyName()))
                .map(event -> toVo(event, elderMap))
                .collect(Collectors.toList());
        return Result.ok(data);
    }

    /**
     * 家属点击「我已知晓」：记录已读时间与读取人，事件仍保持未处理，3 分钟内未处理会自动升级。
     */
    @PostMapping("/{id}/ack")
    public Result<LocalDateTime> ack(@PathVariable Long id) {
        EmergencyEvent event = accessibleEvent(id);
        if (event == null) {
            return Result.fail("呼救事件不存在或无权查看");
        }
        if (Integer.valueOf(1).equals(event.getStatus())) {
            return Result.fail("该事件已处理");
        }
        if (event.getAckTime() != null) {
            return Result.ok(event.getAckTime());
        }
        event.setAckTime(LocalDateTime.now());
        event.setAckBy(currentNickname());
        emergencyEventService.updateById(event);
        publish(event, "sos-update");
        return Result.ok(event.getAckTime());
    }

    /**
     * 标记事件已处理：写入处理人、处理备注与处理时间。
     */
    @PostMapping("/{id}/handle")
    public Result<Void> handle(@PathVariable Long id,
                               @RequestBody(required = false) Map<String, String> body) {
        EmergencyEvent event = accessibleEvent(id);
        if (event == null) {
            return Result.fail("呼救事件不存在或无权查看");
        }
        if (Integer.valueOf(1).equals(event.getStatus())) {
            return Result.fail("该事件已处理");
        }
        String remark = body == null ? null : body.get("remark");
        event.setStatus(1);
        event.setHandleTime(LocalDateTime.now());
        event.setHandleBy(currentNickname());
        if (remark != null && !remark.isBlank()) {
            event.setHandleRemark(remark.trim());
        }
        if (event.getAckTime() == null) {
            event.setAckTime(event.getHandleTime());
            event.setAckBy(event.getHandleBy());
        }
        emergencyEventService.updateById(event);
        publish(event, "sos-update");
        return Result.ok();
    }

    /** 当前家属可访问的事件，无权访问返回 null */
    private EmergencyEvent accessibleEvent(Long id) {
        EmergencyEvent event = emergencyEventService.getById(id);
        if (event == null) {
            return null;
        }
        List<Elder> elders = familyElderService.eldersOf(UserContext.getUserId());
        if (elders.isEmpty()) {
            return null;
        }
        if (event.getElderId() != null) {
            return elders.stream().anyMatch(elder -> elder.getId().equals(event.getElderId()))
                    ? event : null;
        }
        return elders.stream().anyMatch(elder -> Objects.equals(elder.getName(), event.getElderlyName()))
                ? event : null;
    }

    private String currentNickname() {
        FamilyUser user = familyUserService.getById(UserContext.getUserId());
        if (user == null) {
            return "家属";
        }
        return user.getNickname() == null || user.getNickname().isBlank()
                ? user.getUsername() : user.getNickname();
    }

    private Map<String, Object> toVo(EmergencyEvent event, Map<Long, Elder> elderMap) {
        Elder elder = event.getElderId() == null ? null : elderMap.get(event.getElderId());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", event.getId());
        item.put("elderId", event.getElderId());
        item.put("elderlyName", event.getElderlyName());
        item.put("phone", elder == null ? null : elder.getPhone());
        item.put("eventType", event.getEventType());
        item.put("status", event.getStatus());
        item.put("notifyLevel", event.getNotifyLevel());
        item.put("secondContact", event.getSecondContact());
        item.put("ackTime", event.getAckTime());
        item.put("ackBy", event.getAckBy());
        item.put("escalateTime", event.getEscalateTime());
        item.put("createTime", event.getCreateTime());
        item.put("handleTime", event.getHandleTime());
        item.put("handleBy", event.getHandleBy());
        item.put("handleRemark", event.getHandleRemark());
        return item;
    }

    /** 事件变化后实时推送：已知归属推给绑定家属，历史数据广播兜底 */
    private void publish(EmergencyEvent event, String type) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("id", event.getId());
        payload.put("elderId", event.getElderId());
        payload.put("elderlyName", event.getElderlyName());
        payload.put("status", event.getStatus());
        payload.put("notifyLevel", event.getNotifyLevel());

        if (event.getElderId() == null) {
            eventStreamService.broadcast("sos", payload);
            return;
        }
        eventStreamService.publishToUsers(
                familyElderService.userIdsOfElder(event.getElderId()), "sos", payload);
    }
}
