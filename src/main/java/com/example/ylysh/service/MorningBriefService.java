package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.home.DailyBriefComposer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 每日晨间简报：07:30 给每位有家属绑定的老人生成三段式小结并推送。
 * <p>
 * 与首页小结共用 {@link DailyBriefComposer} 的口径：昨天应服/已确认/漏服走
 * {@link DoseTaskService} 台账，风险分与漏服预测走 {@link RiskScoringService} 的 14 天窗口，
 * 异常条数与「异常预警」页同范围。推送按「老人 + 日期」做 bizKey，一天只会有一条。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MorningBriefService {

    private static final DateTimeFormatter DAY_FORMAT = DateTimeFormatter.ofPattern("M月d日");

    private final ElderService elderService;
    private final FamilyElderService familyElderService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final DoseTaskService doseTaskService;
    private final RiskScoringService riskScoringService;
    private final NotificationService notificationService;
    private final ElderFollowUpService followUpService;
    private final MedicationStockService medicationStockService;

    /**
     * 给全部老人推送晨间简报。
     *
     * @return 扫描数、推送数、跳过数，便于定时任务日志与手工触发核对
     */
    public Map<String, Object> sendMorningBriefs() {
        List<Elder> elders = elderService.list();
        int sent = 0;
        int skipped = 0;
        for (Elder elder : elders) {
            if (elder.getId() == null || familyElderService.userIdsOfElder(elder.getId()).isEmpty()) {
                skipped++;
                continue;
            }
            try {
                Map<String, Object> brief = compose(elder);
                String text = String.valueOf(brief.get("text")) + proactiveNotes(elder.getId());
                notificationService.notifyElderFamily(elder.getId(), NotificationService.SEVERITY_INFO,
                        "agent-brief:" + elder.getId() + ":" + LocalDate.now(),
                        "今日照护简报", text);
                sent++;
            } catch (Exception e) {
                // 单个老人失败不能拦住其他人：记录后继续
                log.warn("晨间简报生成失败 elderId={}：{}", elder.getId(), e.getMessage());
                skipped++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scanned", elders.size());
        result.put("sent", sent);
        result.put("skipped", skipped);
        return result;
    }

    /** 单个老人的简报：数字全部来自台账与风险服务，这里只负责组装口径 */
    private Map<String, Object> compose(Elder elder) {
        Long elderId = elder.getId();
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, yesterday.atStartOfDay())
                .lt(VoiceRecord::getCreatedAt, today.atStartOfDay()));
        MedicationMetrics.Snapshot snapshot = doseTaskService.snapshotOf(
                elderId, plans, yesterday, today, records);

        List<VoiceRecord> recent = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now()
                        .minusDays(RiskScoringService.WINDOW_DAYS)));
        Map<String, Object> risk = riskScoringService.analyze(elderId,
                elder.getName() == null ? "老人" : elder.getName(), recent, plans);
        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = risk.get("forecast") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("due", snapshot.due());
        facts.put("confirmed", snapshot.confirmed());
        facts.put("known", snapshot.known());
        facts.put("missed", snapshot.missed());
        facts.put("adherence", snapshot.known() == 0 ? -1 : snapshot.roundedRate());
        facts.put("yesterdayLabel", yesterday.format(DAY_FORMAT));
        facts.put("elderName", elder.getName());
        facts.put("elderCount", 1);
        facts.put("alerts", alertCount(elderId));
        facts.put("windowDays", RiskScoringService.WINDOW_DAYS);
        facts.put("risk", risk.get("score"));
        facts.put("riskLevel", risk.get("level"));
        facts.put("forecast", forecast);
        facts.put("expectedMissed", forecast.get("expectedMissed"));
        facts.put("weakDrugs", List.of());
        return DailyBriefComposer.compose(facts);
    }

    /**
     * 主动化补充：把"三天内要复诊""药快没了"这类需要提前行动的事，直接附在晨间简报里。
     * 只做提示，不替用户下单或改计划，避免每天自动产生写操作。
     */
    private String proactiveNotes(Long elderId) {
        StringBuilder notes = new StringBuilder();
        java.time.LocalDate today = java.time.LocalDate.now();
        var followUp = followUpService.lambdaQuery()
                .eq(com.example.ylysh.entity.ElderFollowUp::getElderId, elderId)
                .eq(com.example.ylysh.entity.ElderFollowUp::getStatus,
                        com.example.ylysh.entity.ElderFollowUp.STATUS_PLANNED)
                .ge(com.example.ylysh.entity.ElderFollowUp::getVisitDate, today)
                .le(com.example.ylysh.entity.ElderFollowUp::getVisitDate, today.plusDays(3))
                .orderByAsc(com.example.ylysh.entity.ElderFollowUp::getVisitDate)
                .last("LIMIT 1")
                .one();
        if (followUp != null) {
            long days = java.time.temporal.ChronoUnit.DAYS.between(today, followUp.getVisitDate());
            notes.append("\n\n复诊提醒：").append(followUp.getVisitDate().format(DAY_FORMAT))
                    .append(days == 0 ? " 今天复诊" : " 还有 " + days + " 天")
                    .append(followUp.getHospital() == null ? "" : "，" + followUp.getHospital())
                    .append("。需要我帮你排就医准备吗？");
        }
        List<Map<String, Object>> alerts = medicationStockService.alerts(List.of(elderId), 3);
        if (!alerts.isEmpty()) {
            Map<String, Object> first = alerts.get(0);
            notes.append("\n\n补药提醒：").append(first.get("medicineName"))
                    .append(" 约剩 ").append(first.get("daysLeft")).append(" 天")
                    .append(alerts.size() > 1 ? " 等 " + alerts.size() + " 种药" : "")
                    .append("，要不要直接发起补药工单？");
        }
        return notes.toString();
    }

    /** 与「异常预警」页同范围：该老人全部时间的需关注记录 */
    private int alertCount(Long elderId) {
        long total = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_ALERT));
        return (int) total;
    }
}
