package com.example.ylysh.task;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 呼救升级链定时任务。
 * <p>
 * 规则：SOS 发起后 3 分钟内家属未标记处理，自动把通知级别从 1 升级到 2，
 * 并按紧急联系人优先级通知第二联系人（含短信/飞书通道）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmergencyEscalateTask {

    /** 未处理升级阈值（分钟） */
    private static final long ESCALATE_MINUTES = 3;
    /** 通知级别：1-已通知家属 */
    private static final int NOTIFY_LEVEL_FAMILY = 1;
    /** 通知级别：2-已升级第二联系人 */
    private static final int NOTIFY_LEVEL_ESCALATED = 2;

    private final EmergencyEventService emergencyEventService;
    private final FamilyElderService familyElderService;
    private final EventStreamService eventStreamService;
    private final NotificationService notificationService;

    /**
     * 每 30 秒扫描一次超时未处理的呼救事件。
     */
    @Scheduled(fixedDelay = 30000)
    @SchedulerLock(name = "emergencyEscalate", lockAtMostFor = "PT2M")
    public void escalateUnhandled() {
        LocalDateTime deadline = LocalDateTime.now().minusMinutes(ESCALATE_MINUTES);
        List<EmergencyEvent> events = emergencyEventService.list(
                Wrappers.<EmergencyEvent>lambdaQuery()
                        .eq(EmergencyEvent::getStatus, 0)
                        .le(EmergencyEvent::getNotifyLevel, NOTIFY_LEVEL_FAMILY)
                        .le(EmergencyEvent::getCreateTime, deadline));
        if (events.isEmpty()) {
            return;
        }

        for (EmergencyEvent event : events) {
            String secondContact = secondContactName(event.getElderId());
            // 条件更新：只有仍未处理、仍处于一级通知时才升级，避免并发重复升级
            boolean updated = emergencyEventService.update(
                    Wrappers.<EmergencyEvent>lambdaUpdate()
                            .eq(EmergencyEvent::getId, event.getId())
                            .eq(EmergencyEvent::getStatus, 0)
                            .le(EmergencyEvent::getNotifyLevel, NOTIFY_LEVEL_FAMILY)
                            .set(EmergencyEvent::getNotifyLevel, NOTIFY_LEVEL_ESCALATED)
                            .set(EmergencyEvent::getSecondContact, secondContact)
                            .set(EmergencyEvent::getEscalateTime, LocalDateTime.now()));
            if (updated) {
                log.warn("呼救超时 {} 分钟未处理，已升级通知第二联系人：eventId={}，老人={}，第二联系人={}",
                        ESCALATE_MINUTES, event.getId(), event.getElderlyName(), secondContact);
                pushEscalation(event);
                notifyEscalation(event, secondContact);
            }
        }
    }

    /** 升级后实时推送，家属端立即弹窗并再次鸣响警报 */
    private void pushEscalation(EmergencyEvent event) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("type", "sos-escalate");
        payload.put("id", event.getId());
        payload.put("elderId", event.getElderId());
        payload.put("elderlyName", event.getElderlyName());
        payload.put("status", 0);
        payload.put("notifyLevel", NOTIFY_LEVEL_ESCALATED);
        if (event.getElderId() == null) {
            eventStreamService.broadcast("sos", payload);
            return;
        }
        eventStreamService.publishToUsers(
                familyElderService.userIdsOfElder(event.getElderId()), "sos", payload);
    }

    /** 按优先级通知前两位联系人，bizKey 与首轮区分，确保升级消息不会被去重吞掉 */
    private void notifyEscalation(EmergencyEvent event, String secondContact) {
        if (event.getElderId() == null) {
            return;
        }
        try {
            notificationService.notifyElderContacts(event.getElderId(), 2,
                    NotificationService.SEVERITY_CRITICAL,
                    "sos-escalate:" + event.getId(),
                    "呼救升级：3 分钟未处理",
                    event.getElderlyName() + " 的紧急呼救 3 分钟未处理，请联系第二联系人"
                            + (secondContact == null ? "并尽快上门确认" : "（" + secondContact + "）"));
        } catch (Exception e) {
            log.warn("呼救升级通知发送失败 eventId={}：{}", event.getId(), e.getMessage());
        }
    }

    /** 第二联系人称呼：按值班优先、优先级排序取第二位 */
    private String secondContactName(Long elderId) {
        if (elderId == null) {
            return null;
        }
        try {
            List<Map<String, Object>> members = familyElderService.memberViews(elderId);
            return members.stream()
                    .filter(item -> "active".equals(item.get("status")))
                    .skip(1)
                    .map(item -> String.valueOf(item.get("nickname")))
                    .findFirst()
                    .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }
}
