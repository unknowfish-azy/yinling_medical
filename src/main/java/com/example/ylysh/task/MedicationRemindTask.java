package com.example.ylysh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.config.CareThresholds;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.HuaweiCloudService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.HashMap;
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


    /** 疑似漏服阈值（分钟），L2 默认值；实际按药物关键性从配置读取 */
    private static final long SUSPECTED_MISSED_MINUTES = 15;
    /** 严重漏服阈值（分钟），L2 默认值 */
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
    private final CareThresholds thresholds;
    private final DoseTaskService doseTaskService;

    /**
     * 每分钟第 0 秒执行。
     */
    @Scheduled(cron = "0 * * * * ?")
    @SchedulerLock(name = "medicationRemind", lockAtMostFor = "PT2M")
    public void remind() {
        // 忽略秒数：取当前分钟 [start, end) 区间
        LocalTime start = LocalTime.now().withSecond(0).withNano(0);
        LocalTime end = start.plusMinutes(1);
        LocalDate today = LocalDate.now();
        log.info("用药提醒扫描开始，提醒时间区间 [{} - {})", start, end);

        // 只查启用中、到点、且今天还没提醒过的计划
        LambdaQueryWrapper<MedicationPlan> wrapper = Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED)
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
                    .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED)
                    .and(w -> w.isNull(MedicationPlan::getLastRemindDate)
                            .or().lt(MedicationPlan::getLastRemindDate, today))
                    .set(MedicationPlan::getLastRemindDate, today));
            if (!claimed) {
                log.info("用药计划今日已被其他实例提醒，跳过，planId={}", plan.getId());
                continue;
            }

            try {
                String text = buildRemindText(plan, elderService.getById(plan.getElderId()));
                // 未配置华为云 AK/SK 时跳过语音合成，直接生成文字提醒记录：
                // 老人端靠文字与浏览器语音播报完成确认，避免每秒重试云端接口刷错误日志
                String audioPath = "";
                if (huaweiCloudService.isConfigured()) {
                    audioPath = huaweiCloudService.textToSpeech(text);
                    log.info("语音生成成功，planId={}，audioPath={}", plan.getId(), audioPath);
                } else {
                    log.warn("未配置华为云语音合成，本次提醒仅生成文字记录，planId={}", plan.getId());
                }

                VoiceRecord record = new VoiceRecord();
                record.setElderId(plan.getElderId());
                record.setPlanId(plan.getId());
                record.setAudioPath(audioPath);
                record.setStatus(VoiceRecord.STATUS_PENDING);
                record.setCreatedAt(LocalDateTime.now());
                voiceRecordService.save(record);
                // 台账补建：凌晨物化会跳过当天未来时间点，提醒真正触发时把这一顿补进台账
                doseTaskService.linkRecord(plan, record);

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
    @SchedulerLock(name = "medicationMissedScan", lockAtMostFor = "PT2M")
    public void scanMissedMedication() {
        LocalDateTime now = LocalDateTime.now();
        // 用最小阈值（L1 关键药）作为粗筛线，避免关键药超时 10 分钟却要等到 15 分钟才被捞起
        LocalDateTime suspectedLine = now.minusMinutes(Math.min(thresholds.getCriticalSuspectedMinutes(),
                Math.min(thresholds.getSuspectedMinutes(), thresholds.getRoutineSuspectedMinutes())));

        // 只捞粗筛线之前生成、且仍未确认的记录
        List<VoiceRecord> pendingRecords = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_PENDING)
                .le(VoiceRecord::getCreatedAt, suspectedLine));
        if (pendingRecords.isEmpty()) {
            return;
        }
        Map<Long, MedicationPlan> planCache = plansOf(pendingRecords);
        log.info("分级超时扫描开始，发现 {} 条超时未确认的语音记录", pendingRecords.size());

        for (VoiceRecord record : pendingRecords) {
            // 老人选择「稍后再提醒」时，以延后截止时间重新计时；未到点不计入超时
            LocalDateTime baseline = record.getSnoozedUntil() != null
                    && record.getSnoozedUntil().isAfter(record.getCreatedAt())
                    ? record.getSnoozedUntil() : record.getCreatedAt();
            if (baseline == null || baseline.isAfter(now)) {
                continue;
            }
            long overdueMinutes = Duration.between(baseline, now).toMinutes();

            // 按药物关键性取阈值：L1 关键药 10/20 分钟，L2 常规 15/30，L3 低风险 60/120
            MedicationPlan plan = record.getPlanId() == null ? null : planCache.get(record.getPlanId());
            String criticality = plan == null
                    ? DrugCatalog.L2 : DrugCatalog.criticalityOf(plan.getMedicineName());
            int[] limits = thresholds.missedMinutes(criticality);
            if (overdueMinutes < limits[0]) {
                continue;
            }
            boolean severe = overdueMinutes >= limits[1];
            int targetStatus = severe ? VoiceRecord.STATUS_SEVERE : VoiceRecord.STATUS_SUSPECTED;
            VoiceRecord.assertCanTransit(record.getStatus(), targetStatus);

            // 条件更新：仅当记录仍是「待确认」时才流转，避免覆盖老人的确认结果
            UpdateWrapper<VoiceRecord> wrapper = new UpdateWrapper<>();
            wrapper.eq("id", record.getId())
                    .eq("status", VoiceRecord.STATUS_PENDING)
                    .set("status", targetStatus);
            boolean updated = voiceRecordService.update(wrapper);
            if (!updated) {
                log.info("语音记录已被确认或被其他实例处理，跳过，recordId={}", record.getId());
                continue;
            }

            // 台账结算：超时未确认的剂次记为漏服，与记录状态保持同一口径
            record.setStatus(targetStatus);
            doseTaskService.settle(record);

            log.warn("{}漏服告警，recordId={}，elderId={}，关键性={}，阈值={}/{} 分钟，已超时 {} 分钟，状态 0 -> {}", 
                    severe ? "严重" : "疑似", record.getId(), record.getElderId(), criticality,
                    limits[0], limits[1], overdueMinutes, targetStatus);
            escalate(record, targetStatus, overdueMinutes, plan, criticality, limits);
        }
    }

    /** 批量加载待确认记录关联的用药计划，避免逐条查库 */
    private Map<Long, MedicationPlan> plansOf(List<VoiceRecord> records) {
        List<Long> planIds = records.stream()
                .map(VoiceRecord::getPlanId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, MedicationPlan> cache = new HashMap<>();
        if (planIds.isEmpty()) {
            return cache;
        }
        for (MedicationPlan plan : medicationPlanService.listByIds(planIds)) {
            cache.put(plan.getId(), plan);
        }
        return cache;
    }

    /**
     * 漏服升级链：疑似漏服只推送给家属；严重漏服再自动创建社区高优工单，
     * 30 分钟内同一老人已有未完成的漏服工单时不再重复建单。
     */
    private void escalate(VoiceRecord record, int status, long overdueMinutes,
                          MedicationPlan plan, String criticality, int[] limits) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "record-update");
        payload.put("elderId", record.getElderId());
        payload.put("recordId", record.getId());
        payload.put("status", status);
        payload.put("overdueMinutes", overdueMinutes);
        payload.put("criticality", criticality);
        eventStreamService.publishToUsers(
                familyElderService.userIdsOfElder(record.getElderId()), "record", payload);

        Elder elder = elderService.getById(record.getElderId());
        String elderName = elder == null ? "老人" + record.getElderId() : elder.getName();
        String medicineName = plan == null || plan.getMedicineName() == null
                ? "用药提醒" : plan.getMedicineName();
        String levelText = "L1".equals(criticality) ? "关键药物" : "用药";

        // 多通道触达：疑似漏服按警告推送，严重漏服按紧急推送；关键药物在文案里显式标注
        notificationService.notifyElderFamily(record.getElderId(),
                status == VoiceRecord.STATUS_SEVERE
                        ? NotificationService.SEVERITY_CRITICAL
                        : NotificationService.SEVERITY_WARNING,
                "missed:" + record.getId(),
                (status == VoiceRecord.STATUS_SEVERE ? "严重漏服" : "疑似漏服")
                        + ("L1".equals(criticality) ? "·关键药物" : ""),
                elderName + " 的" + levelText + "《" + medicineName + "》用药提醒已超时 " + overdueMinutes
                        + " 分钟仍未确认（阈值 " + limits[0] + "/" + limits[1]
                        + " 分钟），请及时联系确认。");

        if (status != VoiceRecord.STATUS_SEVERE) {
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
                ("L1".equals(criticality) ? "关键药物漏服：" : "漏服干预：") + elderName + " 超时未确认服药",
                "《" + medicineName + "》为 " + criticality + " 级"
                        + (plan == null || plan.getDosage() == null ? "" : "（" + plan.getDosage() + "）")
                        + "用药，提醒已超时 " + overdueMinutes + " 分钟仍未确认，疑为严重漏服，"
                        + "请电话核实并视情况上门查看。",
                "high");
        log.warn("严重漏服已自动转社区工单：recordId={}，orderNo={}，elder={}，关键性={}",
                record.getId(), order.getOrderNo(), elderName, criticality);
    }

    private String resolveMedicineName(Long planId) {
        if (planId == null) {
            return "用药提醒";
        }
        MedicationPlan plan = medicationPlanService.getById(planId);
        return plan == null || plan.getMedicineName() == null ? "用药提醒" : plan.getMedicineName();
    }

    /**
     * 提醒话术：带称呼、剂量、餐前餐后提示，关键药物单独强调。
     * <p>
     * 原来的文案是「该吃药了，请服用 X」的固定拼接，老人听到的是一条没有称呼、
     * 没有服用方式的提示；现在把药名、剂量、与餐关系、关键性一起播报。
     */
    private String buildRemindText(MedicationPlan plan, Elder elder) {
        StringBuilder text = new StringBuilder();
        if (elder != null && elder.getName() != null && !elder.getName().isBlank()) {
            text.append(elder.getName()).append("，");
        }
        text.append("该吃药了，请服用").append(plan.getMedicineName());
        if (plan.getDosage() != null && !plan.getDosage().isBlank()) {
            text.append("，剂量").append(plan.getDosage());
        }
        String mealRelation = DrugCatalog.mealRelationOf(plan.getMedicineName());
        if (!mealRelation.isBlank() && !mealRelation.contains("不限") && !mealRelation.contains("按需")) {
            text.append("，").append(mealRelation);
        }
        if (DrugCatalog.L1.equals(DrugCatalog.criticalityOf(plan.getMedicineName()))) {
            text.append("。这是关键药物，请务必按时服用，服完按一下确认");
        }
        return text.append("。").toString();
    }
}
