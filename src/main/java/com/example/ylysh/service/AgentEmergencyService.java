package com.example.ylysh.service;

import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能体紧急处置：把对话里的紧急描述落成 SOS 事件，按现有呼救链路通知家属并转社区高优工单。
 * <p>
 * 与按钮呼救保持同一张表、同一套通知级别，避免「语音说摔倒」和「按 SOS」在系统里是两种事件。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentEmergencyService {

    private final EmergencyEventService emergencyEventService;
    private final NotificationService notificationService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final EventStreamService eventStreamService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;

    /**
     * 触发一次紧急事件。
     *
     * @param reason 识别到的紧急原因，如「摔倒/起不来」
     * @return 已落库的事件，便于回显事件 id
     */
    public EmergencyEvent raise(Elder elder, String reason) {
        Long elderId = elder.getId();
        String name = elder.getName() == null || elder.getName().isBlank() ? "老人" : elder.getName();
        // 5 分钟内同一老人已经因对话触发过呼救：复用该事件，避免重复弹窗与重复派单
        List<EmergencyEvent> recent = emergencyEventService.list(Wrappers.<EmergencyEvent>lambdaQuery()
                .eq(EmergencyEvent::getElderId, elderId)
                .eq(EmergencyEvent::getStatus, 0)
                .likeRight(EmergencyEvent::getEventType, "SOS（对话识别")
                .ge(EmergencyEvent::getCreateTime, LocalDateTime.now().minusMinutes(5))
                .orderByDesc(EmergencyEvent::getCreateTime)
                .last("LIMIT 1"));
        if (!recent.isEmpty()) {
            return recent.get(0);
        }
        EmergencyEvent event = new EmergencyEvent();
        event.setElderId(elderId);
        event.setElderlyName(name);
        event.setEventType("SOS（对话识别：" + reason + "）");
        event.setStatus(0);
        event.setNotifyLevel(1);
        event.setCreateTime(LocalDateTime.now());
        emergencyEventService.save(event);

        try {
            notificationService.notifyElderFamily(elderId, NotificationService.SEVERITY_CRITICAL,
                    "agent-sos:" + event.getId(), "紧急呼救：老人可能" + reason,
                    name + " 在对话中报告「" + reason + "」，智能体已直接触发呼救，请立即联系确认安全。");
        } catch (Exception e) {
            log.warn("SOS 家属通知失败 elderId={}：{}", elderId, e.getMessage());
        }
        // 通知与工单是辅助动作：任一失败都不能影响 SOS 事件本身已落库、已回显
        try {
            communityWorkOrderService.createOrder(elderId, name, elder.getPhone(),
                    "sos", "老人紧急求助（对话识别）",
                    "智能体识别到老人描述「" + reason + "」，请立即电话核实并安排上门。", "high");
        } catch (Exception e) {
            log.warn("SOS 工单创建失败 elderId={}：{}", elderId, e.getMessage());
        }
        auditLogService.record("agent.emergency.raise", "emergency_event", event.getId(),
                "对话识别紧急情况：" + reason + "；原话已进入轨迹", elderId);

        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "sos");
            payload.put("id", event.getId());
            payload.put("elderId", elderId);
            payload.put("elderlyName", name);
            payload.put("status", 0);
            eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "sos", payload);
        } catch (Exception e) {
            log.warn("SOS 实时推送失败 elderId={}：{}", elderId, e.getMessage());
        }
        return event;
    }
}
