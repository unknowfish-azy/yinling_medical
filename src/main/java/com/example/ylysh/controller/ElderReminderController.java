package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderReminder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderReminderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 老人端：接收家属主动提醒并回执。
 * <p>
 * 老人身份取自老人端 token，不接受前端传入 elderId。
 * 待确认提醒保留 12 小时，超时自动置为已过期，避免第二天弹出去提醒老人吃药。
 */
@RestController
@RequestMapping("/api/elder/reminders")
@RequiredArgsConstructor
public class ElderReminderController {

    private static final int PENDING_HOURS = 12;
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final ElderReminderService reminderService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final FamilyUserService familyUserService;
    private final EventStreamService eventStreamService;
    private final AuditLogService auditLogService;

    /** 最近一条待确认提醒，没有时返回空对象 */
    @GetMapping("/pending")
    public Result<Map<String, Object>> pending() {
        Long elderId = UserContext.getUserId();
        LocalDateTime deadline = LocalDateTime.now().minusHours(PENDING_HOURS);
        // 先清理超时提醒，避免老人端反复弹出昨天的内容
        reminderService.lambdaUpdate()
                .eq(ElderReminder::getElderId, elderId)
                .eq(ElderReminder::getStatus, ElderReminder.STATUS_PENDING)
                .lt(ElderReminder::getCreatedAt, deadline)
                .set(ElderReminder::getStatus, ElderReminder.STATUS_EXPIRED)
                .update();

        ElderReminder reminder = reminderService.lambdaQuery()
                .eq(ElderReminder::getElderId, elderId)
                .eq(ElderReminder::getStatus, ElderReminder.STATUS_PENDING)
                .ge(ElderReminder::getCreatedAt, deadline)
                .orderByDesc(ElderReminder::getCreatedAt)
                .last("LIMIT 1")
                .one();
        return Result.ok(reminder == null ? Map.of() : toView(reminder));
    }

    /** 老人确认收到：幂等，重复确认不报错 */
    @PostMapping("/{id}/ack")
    public Result<Map<String, Object>> ack(@PathVariable Long id) {
        Long elderId = UserContext.getUserId();
        ElderReminder reminder = reminderService.getById(id);
        if (reminder == null || !elderId.equals(reminder.getElderId())) {
            return Result.fail("该提醒不存在或不属于当前老人");
        }
        if (Integer.valueOf(ElderReminder.STATUS_PENDING).equals(reminder.getStatus())) {
            reminder.setStatus(ElderReminder.STATUS_ACKED);
            reminder.setAckAt(LocalDateTime.now());
            reminderService.updateById(reminder);
            auditLogService.record("elder.reminder.ack", "elder_reminder", reminder.getId(),
                    "老人确认家属提醒：" + reminder.getContent(), elderId);
        }
        Map<String, Object> data = toView(reminder);
        // 回执推给同一老人的全部家属，多端同时更新状态
        eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "reminder",
                Map.of("action", "acked", "reminder", data));
        return Result.ok(data);
    }

    private Map<String, Object> toView(ElderReminder reminder) {
        Elder elder = elderService.getById(reminder.getElderId());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", reminder.getId());
        item.put("elderId", reminder.getElderId());
        item.put("elderName", elder == null ? "老人" : elder.getName());
        item.put("medicineName", reminder.getMedicineName());
        item.put("dosage", reminder.getDosage());
        item.put("content", reminder.getContent());
        item.put("status", reminder.getStatus());
        item.put("statusText", FamilyReminderController.statusText(reminder.getStatus()));
        item.put("familyName", familyName(reminder.getFamilyUserId()));
        item.put("createdAt", reminder.getCreatedAt() == null ? null
                : reminder.getCreatedAt().format(FORMATTER));
        item.put("ackAt", reminder.getAckAt() == null ? null : reminder.getAckAt().format(FORMATTER));
        return item;
    }

    private String familyName(Long familyUserId) {
        if (familyUserId == null) {
            return "家人";
        }
        FamilyUser user = familyUserService.getById(familyUserId);
        if (user == null) {
            return "家人";
        }
        return StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getUsername();
    }
}
