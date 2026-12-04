package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderReminder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderReminderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 家属主动提醒：家属点一下，老人端数字护士朗读，老人确认后家属收到回执。
 * <p>
 * 这条链路补的是「家属能当场干预」：原有告警回答的是「发生了什么」，
 * 这里回答「我现在能做什么」，两者不互相替代。
 */
@RestController
@RequestMapping("/api/family/reminders")
@RequiredArgsConstructor
public class FamilyReminderController {

    private static final int MAX_CONTENT = 300;
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final ElderReminderService reminderService;
    private final MedicationPlanService medicationPlanService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final EventStreamService eventStreamService;
    private final AuditLogService auditLogService;

    /** 发起提醒：body: { elderId, planId?, medicineName?, dosage?, message? } */
    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        Long elderId = toLong(body.get("elderId"));
        if (elderId == null) {
            return Result.fail("请选择要提醒的老人");
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("未绑定该老人，无法发送提醒");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), elderId)) {
            return Result.fail("只读成员不能发送提醒");
        }

        Long planId = toLong(body.get("planId"));
        String medicineName = text(body.get("medicineName"));
        String dosage = text(body.get("dosage"));
        // 关联计划时补全药名与剂量，避免家属只选了下拉却忘了填药名
        if (planId != null) {
            MedicationPlan plan = medicationPlanService.getById(planId);
            if (plan != null && elderId.equals(plan.getElderId())) {
                if (medicineName == null) {
                    medicineName = plan.getMedicineName();
                }
                if (dosage == null) {
                    dosage = plan.getDosage();
                }
            } else {
                planId = null;
            }
        }

        String content = buildContent(text(body.get("message")), medicineName, dosage);
        if (content == null) {
            return Result.fail("请填写提醒内容，或选择要提醒的药品");
        }

        ElderReminder reminder = new ElderReminder();
        reminder.setElderId(elderId);
        reminder.setFamilyUserId(UserContext.getUserId());
        reminder.setPlanId(planId);
        reminder.setMedicineName(medicineName);
        reminder.setDosage(dosage);
        reminder.setContent(content);
        reminder.setStatus(ElderReminder.STATUS_PENDING);
        reminder.setCreatedAt(LocalDateTime.now());
        reminderService.save(reminder);

        auditLogService.record("family.reminder.create", "elder_reminder", reminder.getId(),
                "家属主动提醒：" + content, elderId);

        Map<String, Object> data = toView(reminder, elderName(elderId));
        // 同步给同一老人的其他家属，避免多人重复提醒或以为没人管
        eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "reminder",
                Map.of("action", "created", "reminder", data));
        return Result.ok(data);
    }

    /** 提醒记录：默认最近 20 条，含待确认与已确认 */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam Long elderId,
                                                  @RequestParam(defaultValue = "20") int limit) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能查看已绑定老人的提醒");
        }
        int size = Math.min(50, Math.max(1, limit));
        List<ElderReminder> reminders = reminderService.list(Wrappers.<ElderReminder>lambdaQuery()
                .eq(ElderReminder::getElderId, elderId)
                .orderByDesc(ElderReminder::getCreatedAt)
                .last("LIMIT " + size));
        String name = elderName(elderId);
        return Result.ok(reminders.stream().map(item -> toView(item, name)).collect(Collectors.toList()));
    }

    private String buildContent(String message, String medicineName, String dosage) {
        if (message != null && !message.isBlank()) {
            return truncate(message);
        }
        if (medicineName == null || medicineName.isBlank()) {
            return null;
        }
        String base = "该吃" + medicineName + "了" + (dosage == null ? "" : "，" + dosage) + "，记得按时服药。";
        return truncate(base);
    }

    private String truncate(String value) {
        String trimmed = value.trim();
        return trimmed.length() > MAX_CONTENT ? trimmed.substring(0, MAX_CONTENT) : trimmed;
    }

    private Map<String, Object> toView(ElderReminder reminder, String elderName) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", reminder.getId());
        item.put("elderId", reminder.getElderId());
        item.put("elderName", elderName);
        item.put("medicineName", reminder.getMedicineName());
        item.put("dosage", reminder.getDosage());
        item.put("content", reminder.getContent());
        item.put("status", reminder.getStatus());
        item.put("statusText", statusText(reminder.getStatus()));
        item.put("createdAt", reminder.getCreatedAt() == null ? null
                : reminder.getCreatedAt().format(FORMATTER));
        item.put("ackAt", reminder.getAckAt() == null ? null : reminder.getAckAt().format(FORMATTER));
        return item;
    }

    public static String statusText(Integer status) {
        if (status == null) {
            return "待确认";
        }
        return switch (status) {
            case ElderReminder.STATUS_ACKED -> "老人已确认";
            case ElderReminder.STATUS_EXPIRED -> "已过期";
            default -> "待确认";
        };
    }

    private String elderName(Long elderId) {
        Elder elder = elderService.getById(elderId);
        return elder == null ? "老人" + elderId : elder.getName();
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Long toLong(Object value) {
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
}
