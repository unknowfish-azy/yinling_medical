package com.example.ylysh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.HuaweiCloudService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用药提醒定时任务：每分钟扫描一次到点且"今日未提醒"的用药计划，
 * 调用 TTS 生成语音提示，写入语音记录，并把该计划的最近提醒日期记为今天。
 * 计划本身保持启用状态，因此第二天到点会再次提醒。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MedicationRemindTask {

    /** 用药计划状态：1-启用 */
    private static final int PLAN_STATUS_ENABLED = 1;
    /** 语音记录状态：0-待确认（语音已生成，等待老人确认服药） */
    private static final int VOICE_STATUS_PENDING_CONFIRM = 0;
    /** 语音记录状态：6-疑似漏服（超时 15~30 分钟仍未确认） */
    private static final int VOICE_STATUS_SUSPECTED_MISSED = 6;
    /** 语音记录状态：7-严重漏服（超时 ≥30 分钟仍未确认） */
    private static final int VOICE_STATUS_SEVERELY_MISSED = 7;

    /** 疑似漏服阈值（分钟） */
    private static final long SUSPECTED_MISSED_MINUTES = 15;
    /** 严重漏服阈值（分钟） */
    private static final long SEVERE_MISSED_MINUTES = 30;

    /** 严重漏服自动建单的去重窗口（分钟） */
    private static final long WORK_ORDER_DEDUPE_MINUTES = 30;

    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final HuaweiCloudService huaweiCloudService;
    private final ElderService elderService;
    private final FamilyElderService familyElderService;
    private final EventStreamService eventStreamService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final NotificationService notificationService;

    /**
     * 每分钟第 0 秒执行。
     */
    @Scheduled(cron = "0 * * * * ?")
    public void remind() {
        // 忽略秒数：取当前分钟 [start, end) 区间
        LocalTime start = LocalTime.now().withSecond(0).withNano(0);
        LocalTime end = start.plusMinutes(1);
        LocalDate today = LocalDate.now();
        log.info("用药提醒扫描开始，提醒时间区间 [{} - {})", start, end);

        // 只查启用中、到点、且今天还没提醒过的计划
        LambdaQueryWrapper<MedicationPlan> wrapper = Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getStatus, PLAN_STATUS_ENABLED)
                .ge(MedicationPlan::getRemindTime, start)
                .lt(MedicationPlan::getRemindTime, end)
                .and(w -> w.isNull(MedicationPlan::getLastRemindDate)
                        .or().lt(MedicationPlan::getLastRemindDate, today));
        List<MedicationPlan> plans = medicationPlanService.list(wrapper);
        log.info("扫描完成，找到 {} 条待提醒用药计划", plans.size());

        for (MedicationPlan plan : plans) {
            // 抢占：把 last_remind_date 从"非今天"改为今天，只有更新成功的一方才能继续。
            // 条件更新由数据库行锁保证原子性，多实例/多线程并发扫描时不会重复合成、重复记录
            boolean claimed = medicationPlanService.update(Wrappers.<MedicationPlan>lambdaUpdate()
                    .eq(MedicationPlan::getId, plan.getId())
                    .eq(MedicationPlan::getStatus, PLAN_STATUS_ENABLED)
                    .and(w -> w.isNull(MedicationPlan::getLastRemindDate)
                            .or().lt(MedicationPlan::getLastRemindDate, today))
                    .set(MedicationPlan::getLastRemindDate, today));
            if (!claimed) {
                log.info("用药计划今日已被其他实例提醒，跳过，planId={}", plan.getId());
                continue;
            }

            try {
                String text = buildRemindText(plan);
                String audioPath = huaweiCloudService.textToSpeech(text);
                log.info("语音生成成功，planId={}，audioPath={}", plan.getId(), audioPath);

                VoiceRecord record = new VoiceRecord();
                record.setElderId(plan.getElderId());
                record.setPlanId(plan.getId());
                record.setAudioPath(audioPath);
                record.setStatus(VOICE_STATUS_PENDING_CONFIRM);
                record.setCreatedAt(LocalDateTime.now());
                voiceRecordService.save(record);

                log.info("用药提醒完成，planId={}，提醒日期={}", plan.getId(), today);
            } catch (Exception e) {
                // 语音生成或落库失败：把提醒日期回滚成原值，避免今天被误判为已提醒
                medicationPlanService.update(Wrappers.<MedicationPlan>lambdaUpdate()
                        .eq(MedicationPlan::getId, plan.getId())
                        .eq(MedicationPlan::getLastRemindDate, today)
                        .set(MedicationPlan::getLastRemindDate, plan.getLastRemindDate()));
                log.error("用药提醒处理失败，已回滚提醒日期，planId={}", plan.getId(), e);
            }
        }
    }

    /**
     * 分级超时告警：每分钟扫描仍处于「待确认」的语音记录，保证 15/30 分钟阈值及时生效。
     * <ul>
     *   <li>超时 15~30 分钟：状态 0 → 6（疑似漏服）</li>
     *   <li>超时 ≥30 分钟：状态 0 → 7（严重漏服）</li>
     * </ul>
     * 更新语句都带 {@code status = 0} 条件，老人此时刚确认服药也不会被覆盖。
     */
    @Scheduled(cron = "0 * * * * ?")
    public void scanMissedMedication() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime suspectedLine = now.minusMinutes(SUSPECTED_MISSED_MINUTES);

        // 只捞 15 分钟前生成、且仍未确认的记录
        List<VoiceRecord> pendingRecords = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getStatus, VOICE_STATUS_PENDING_CONFIRM)
                .le(VoiceRecord::getCreatedAt, suspectedLine));
        if (pendingRecords.isEmpty()) {
            return;
        }
        log.info("分级超时扫描开始，发现 {} 条超时未确认的语音记录", pendingRecords.size());

        for (VoiceRecord record : pendingRecords) {
            LocalDateTime createdAt = record.getCreatedAt();
            if (createdAt == null) {
                continue;
            }
            long overdueMinutes = Duration.between(createdAt, now).toMinutes();
            boolean severe = overdueMinutes >= SEVERE_MISSED_MINUTES;
            int targetStatus = severe ? VOICE_STATUS_SEVERELY_MISSED : VOICE_STATUS_SUSPECTED_MISSED;

            // 条件更新：仅当记录仍是「待确认」时才流转，避免覆盖老人的确认结果
            UpdateWrapper<VoiceRecord> wrapper = new UpdateWrapper<>();
            wrapper.eq("id", record.getId())
                    .eq("status", VOICE_STATUS_PENDING_CONFIRM)
                    .set("status", targetStatus);
            boolean updated = voiceRecordService.update(wrapper);
            if (!updated) {
                log.info("语音记录已被确认或被其他实例处理，跳过，recordId={}", record.getId());
                continue;
            }

            if (severe) {
                log.warn("严重漏服告警，recordId={}，elderId={}，语音生成时间={}，已超时 {} 分钟，状态 0 -> {}",
                        record.getId(), record.getElderId(), createdAt, overdueMinutes, targetStatus);
            } else {
                log.warn("疑似漏服告警，recordId={}，elderId={}，语音生成时间={}，已超时 {} 分钟，状态 0 -> {}",
                        record.getId(), record.getElderId(), createdAt, overdueMinutes, targetStatus);
            }
            escalate(record, targetStatus, overdueMinutes);
        }
    }

    /**
     * 漏服升级链：疑似漏服只推送给家属；严重漏服再自动创建社区高优工单，
     * 30 分钟内同一老人已有未完成的漏服工单时不再重复建单。
     */
    private void escalate(VoiceRecord record, int status, long overdueMinutes) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "record-update");
        payload.put("elderId", record.getElderId());
        payload.put("recordId", record.getId());
        payload.put("status", status);
        payload.put("overdueMinutes", overdueMinutes);
        eventStreamService.publishToUsers(
                familyElderService.userIdsOfElder(record.getElderId()), "record", payload);

        Elder elder = elderService.getById(record.getElderId());
        String elderName = elder == null ? "老人" + record.getElderId() : elder.getName();
        String medicineName = resolveMedicineName(record.getPlanId());

        // 多通道触达：疑似漏服按警告推送，严重漏服按紧急推送
        notificationService.notifyElderFamily(record.getElderId(),
                status == VOICE_STATUS_SEVERELY_MISSED
                        ? NotificationService.SEVERITY_CRITICAL
                        : NotificationService.SEVERITY_WARNING,
                "missed:" + record.getId(),
                status == VOICE_STATUS_SEVERELY_MISSED ? "严重漏服" : "疑似漏服",
                elderName + " 的《" + medicineName + "》用药提醒已超时 " + overdueMinutes
                        + " 分钟仍未确认，请及时联系确认。");

        if (status != VOICE_STATUS_SEVERELY_MISSED) {
            return;
        }
        boolean exists = communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .eq(CommunityWorkOrder::getElderId, record.getElderId())
                .eq(CommunityWorkOrder::getSource, "missed")
                .ne(CommunityWorkOrder::getStatus, 2)
                .ge(CommunityWorkOrder::getCreateTime,
                        LocalDateTime.now().minusMinutes(WORK_ORDER_DEDUPE_MINUTES))) > 0;
        if (exists) {
            return;
        }
        CommunityWorkOrder order = communityWorkOrderService.createOrder(
                record.getElderId(), elderName, elder == null ? null : elder.getPhone(), "missed",
                "漏服干预：" + elderName + " 超时未确认服药",
                "《" + medicineName + "》用药提醒已超时 " + overdueMinutes
                        + " 分钟仍未确认，疑为严重漏服，请电话核实并视情况上门查看。",
                "high");
        log.warn("严重漏服已自动转社区工单：recordId={}，orderNo={}，elder={}",
                record.getId(), order.getOrderNo(), elderName);
    }

    private String resolveMedicineName(Long planId) {
        if (planId == null) {
            return "用药提醒";
        }
        MedicationPlan plan = medicationPlanService.getById(planId);
        return plan == null || plan.getMedicineName() == null ? "用药提醒" : plan.getMedicineName();
    }

    private String buildRemindText(MedicationPlan plan) {
        StringBuilder text = new StringBuilder("该吃药了，请服用").append(plan.getMedicineName());
        if (plan.getDosage() != null && !plan.getDosage().isBlank()) {
            text.append("，剂量").append(plan.getDosage());
        }
        return text.append("。").toString();
    }
}
