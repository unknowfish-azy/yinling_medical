package com.example.ylysh.task;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderNurseInteraction;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.ElderNurseInteractionService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 沉默守护：到了提醒时间却整天没有任何操作、也没有和数字护士说话的老人，
 * 主动通知家属，避免独居老人发生意外却无人知晓。
 * <p>
 * 只在 10:00 与 15:00 各检查一次；同一老人同一天同一时段只通知一次（bizKey 去重）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NurseSilenceGuardTask {


    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final ElderNurseInteractionService interactionService;
    private final ElderService elderService;
    private final FamilyElderService familyElderService;
    private final NotificationService notificationService;
    private final EventStreamService eventStreamService;

    @Scheduled(cron = "0 0 10,15 * * ?")
    @SchedulerLock(name = "nurseSilenceGuard", lockAtMostFor = "PT30M")
    public void checkSilence() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime dayStart = LocalDate.now().atStartOfDay();
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
        Set<Long> elderIds = plans.stream()
                .map(MedicationPlan::getElderId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());

        int alerted = 0;
        for (Long elderId : elderIds) {
            // 只有"到点已经过了一小时"的老人进入检查，避免下午才吃药的老人被误报
            boolean due = plans.stream()
                    .filter(plan -> elderId.equals(plan.getElderId()))
                    .anyMatch(plan -> plan.getRemindTime() != null
                            && plan.getRemindTime().isBefore(LocalTime.now().minusHours(1)));
            if (!due) {
                continue;
            }
            long records = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                    .eq(VoiceRecord::getElderId, elderId)
                    .ge(VoiceRecord::getCreatedAt, dayStart));
            long interactions = interactionService.count(Wrappers.<ElderNurseInteraction>lambdaQuery()
                    .eq(ElderNurseInteraction::getElderId, elderId)
                    .ge(ElderNurseInteraction::getCreatedAt, dayStart));
            if (records > 0 || interactions > 0) {
                continue;
            }

            Elder elder = elderService.getById(elderId);
            String name = elder == null || elder.getName() == null ? "老人" : elder.getName();
            String bizKey = "silence:" + elderId + ":" + LocalDate.now() + ":" + now.getHour();
            notificationService.notifyElderFamily(elderId, NotificationService.SEVERITY_WARNING,
                    bizKey, "沉默守护提醒",
                    name + " 今天到点后既没有用药打卡，也没有和数字护士说话，请电话确认是否安好。");

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "nurse-silence");
            payload.put("elderId", elderId);
            payload.put("elderName", name);
            payload.put("message", "今日无用药操作与对话，建议电话确认");
            eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "nurse", payload);
            alerted++;
        }
        if (alerted > 0) {
            log.warn("沉默守护触发，本次通知家属 {} 位老人", alerted);
        }
    }
}
