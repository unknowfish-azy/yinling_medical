package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.FamilyElder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 老人端：查看守护自己的家属信息，用于老人端展示亲人头像与称呼。
 */
@RestController
@RequestMapping("/api/elder")
@RequiredArgsConstructor
public class ElderFamilyController {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    /** 用药计划状态：1-启用 */
    private static final int PLAN_STATUS_ENABLED = 1;
    /** 语音记录状态：3-已确认 */
    private static final int RECORD_STATUS_CONFIRMED = 3;
    /** 语音记录状态：5-需关注 */
    private static final int RECORD_STATUS_ALERT = 5;
    /** 语音记录状态：6-疑似漏服，7-严重漏服 */
    private static final int RECORD_STATUS_SUSPECTED = 6;
    private static final int RECORD_STATUS_SEVERE = 7;

    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;

    @GetMapping("/family")
    public Result<List<Map<String, Object>>> family() {
        List<FamilyElder> bindings = familyElderService.list(
                Wrappers.<FamilyElder>lambdaQuery().eq(FamilyElder::getElderId, UserContext.getUserId()));

        List<Map<String, Object>> families = new ArrayList<>();
        for (FamilyElder binding : bindings) {
            FamilyUser user = familyUserService.getById(binding.getUserId());
            if (user == null) {
                continue;
            }
            String nickname = (user.getNickname() == null || user.getNickname().isBlank())
                    ? user.getUsername()
                    : user.getNickname();

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", user.getId());
            item.put("nickname", nickname);
            item.put("relation", binding.getRelation());
            item.put("avatarText", nickname.substring(0, 1));
            // 老人端点击家属头像可直接拨号，因此返回完整号码；展示时由前端决定是否脱敏
            item.put("phone", user.getPhone() == null ? "" : user.getPhone());
            item.put("phoneMasked", maskPhone(user.getPhone()));
            families.add(item);
        }
        return Result.ok(families);
    }

    /**
     * 老人端：今日用药时间轴。
     * 把当天启用的用药计划按提醒时间排序，并结合当天语音记录给出「已吃 / 待吃 / 已漏服」状态，
     * 让老人不用记也能一眼看清今天还剩几次药。
     */
    @GetMapping("/today-plans")
    public Result<Map<String, Object>> todayPlans() {
        Long elderId = UserContext.getUserId();
        LocalDate today = LocalDate.now();
        LocalTime now = LocalTime.now();

        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, PLAN_STATUS_ENABLED)
                .orderByAsc(MedicationPlan::getRemindTime));

        Map<Long, VoiceRecord> latestRecords = new HashMap<>();
        if (!plans.isEmpty()) {
            List<Long> planIds = plans.stream().map(MedicationPlan::getId).collect(Collectors.toList());
            List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                    .eq(VoiceRecord::getElderId, elderId)
                    .in(VoiceRecord::getPlanId, planIds)
                    .ge(VoiceRecord::getCreatedAt, today.atStartOfDay())
                    .lt(VoiceRecord::getCreatedAt, today.plusDays(1).atStartOfDay())
                    .orderByAsc(VoiceRecord::getCreatedAt));
            for (VoiceRecord record : records) {
                latestRecords.put(record.getPlanId(), record);
            }
        }

        List<Map<String, Object>> items = new ArrayList<>();
        int taken = 0;
        for (MedicationPlan plan : plans) {
            VoiceRecord record = latestRecords.get(plan.getId());
            String state = resolveState(plan, record, now);
            if ("taken".equals(state)) {
                taken++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("planId", plan.getId());
            item.put("medicineName", plan.getMedicineName());
            item.put("dosage", plan.getDosage());
            item.put("remark", plan.getRemark());
            item.put("remindTime", plan.getRemindTime() == null ? null : plan.getRemindTime().format(TIME_FORMATTER));
            item.put("state", state);
            item.put("stateText", stateText(state));
            item.put("recordId", record == null ? null : record.getId());
            items.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("date", today.toString());
        data.put("items", items);
        data.put("total", items.size());
        data.put("taken", taken);
        data.put("remaining", Math.max(0, items.size() - taken));
        return Result.ok(data);
    }

    /** 今日单条计划状态：已吃 / 待确认 / 已漏服 / 需关注 / 待吃 */
    private String resolveState(MedicationPlan plan, VoiceRecord record, LocalTime now) {
        if (record != null && record.getStatus() != null) {
            int status = record.getStatus();
            if (status == RECORD_STATUS_CONFIRMED) {
                return "taken";
            }
            if (status == RECORD_STATUS_SUSPECTED || status == RECORD_STATUS_SEVERE) {
                return "missed";
            }
            if (status == RECORD_STATUS_ALERT) {
                return "attention";
            }
            return "pending";
        }
        // 还没有生成提醒记录：未到提醒时间显示「待吃」，过点未提醒按待确认处理
        if (plan.getRemindTime() != null && plan.getRemindTime().isAfter(now)) {
            return "upcoming";
        }
        return "pending";
    }

    private String stateText(String state) {
        switch (state) {
            case "taken":
                return "已吃";
            case "missed":
                return "已漏服";
            case "attention":
                return "需关注";
            case "pending":
                return "待确认";
            default:
                return "待吃";
        }
    }

    /** 手机号脱敏：138****8000 */
    private String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return "";
        }
        if (phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
