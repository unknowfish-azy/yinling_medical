package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderClinical;
import com.example.ylysh.entity.ElderFollowUp;
import com.example.ylysh.entity.ElderVital;
import com.example.ylysh.entity.FamilyElder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 就医随身包：把老人独自就诊时医生最需要的一页信息聚合起来。
 * <p>
 * 原先逻辑写在 {@code FamilyTravelPackController} 里，智能体也要复用，
 * 因此下沉为服务：页面与对话拿到的是同一份口径，避免两处各写一套数字。
 */
@Service
@RequiredArgsConstructor
public class TravelPackService {

    private static final DateTimeFormatter DATE_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final MedicationPlanService medicationPlanService;
    private final DoseTaskService doseTaskService;
    private final DoseCheckService doseCheckService;
    private final ElderVitalService vitalService;
    private final ElderFollowUpService followUpService;
    private final VoiceRecordService voiceRecordService;
    private final AuditLogService auditLogService;

    public Map<String, Object> build(Elder elder) {
        Long elderId = elder.getId();
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> Integer.valueOf(1).equals(plan.getStatus()))
                .sorted(Comparator.comparing(MedicationPlan::getRemindTime,
                        Comparator.nullsLast(Comparator.<java.time.LocalTime>naturalOrder())))
                .toList();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("generatedAt", LocalDateTime.now().format(DATE_FORMATTER));
        data.put("elder", elderView(elder));
        data.put("clinical", clinicalView(elderId));
        data.put("plans", plans.stream().map(this::planView).toList());
        data.put("adherence7d", adherenceOf(elderId, plans));
        data.put("recentAlerts", alertsOf(elderId));
        data.put("latestVitals", latestVitals(elderId));
        data.put("nextFollowUp", nextFollowUp(elderId));
        data.put("contacts", contactsOf(elderId));

        auditLogService.record("family.travel-pack.view", "elder", elderId,
                "查看就医随身包", elderId);
        return data;
    }

    private Map<String, Object> elderView(Elder elder) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", elder.getName());
        item.put("age", elder.getAge());
        item.put("phone", elder.getPhone());
        item.put("community", elder.getCommunity());
        item.put("homeAddress", elder.getHomeAddress());
        return item;
    }

    private Map<String, Object> clinicalView(Long elderId) {
        ElderClinical clinical = doseCheckService.clinicalOf(elderId);
        Map<String, Object> item = new LinkedHashMap<>();
        if (clinical == null) {
            item.put("recorded", false);
            item.put("allergies", null);
            item.put("diagnoses", null);
            return item;
        }
        item.put("recorded", true);
        item.put("allergies", clinical.getAllergies());
        item.put("diagnoses", clinical.getDiagnoses());
        item.put("weightKg", clinical.getWeightKg());
        item.put("egfr", clinical.getEgfr());
        item.put("childPugh", clinical.getChildPugh());
        return item;
    }

    private Map<String, Object> planView(MedicationPlan plan) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("medicineName", plan.getMedicineName());
        item.put("dosage", plan.getDosage());
        item.put("remindTime", plan.getRemindTime() == null ? null
                : plan.getRemindTime().format(TIME_FORMATTER));
        item.put("remark", plan.getRemark());
        return item;
    }

    private Map<String, Object> adherenceOf(Long elderId, List<MedicationPlan> plans) {
        Map<String, Object> board = doseTaskService.board(elderId, plans, 7);
        int due = intOf(board.get("due"));
        int taken = intOf(board.get("taken"));
        int missed = intOf(board.get("missed"));
        int unconfirmed = intOf(board.get("unconfirmed"));
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("due", due);
        item.put("taken", taken);
        item.put("missed", missed);
        item.put("unconfirmed", unconfirmed);
        item.put("rate", due == 0 ? null : Math.round(taken * 100f / due));
        return item;
    }

    private Map<String, Object> alertsOf(Long elderId) {
        LocalDateTime from = LocalDateTime.now().minusDays(7);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_ALERT)
                .ge(VoiceRecord::getCreatedAt, from)
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT 5"));
        List<Map<String, Object>> items = new ArrayList<>();
        for (VoiceRecord record : records) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("time", record.getCreatedAt() == null ? null
                    : record.getCreatedAt().format(DATE_FORMATTER));
            item.put("text", StringUtils.hasText(record.getAsrText())
                    ? record.getAsrText() : "语音确认需关注");
            items.add(item);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", records.size());
        data.put("items", items);
        return data;
    }

    private List<Map<String, Object>> latestVitals(Long elderId) {
        List<ElderVital> list = vitalService.list(Wrappers.<ElderVital>lambdaQuery()
                .eq(ElderVital::getElderId, elderId)
                .orderByDesc(ElderVital::getMeasuredAt)
                .last("LIMIT 20"));
        Map<String, ElderVital> latest = new LinkedHashMap<>();
        for (ElderVital vital : list) {
            latest.putIfAbsent(vital.getVitalType(), vital);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (ElderVital vital : latest.values()) {
            VitalRules.Assessment assessment = VitalRules.assess(vital.getVitalType(),
                    vital.getSystolic(), vital.getDiastolic(), vital.getValue());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", vital.getVitalType());
            item.put("typeText", VitalRules.typeText(vital.getVitalType()));
            item.put("text", ElderVital.TYPE_BP.equals(vital.getVitalType())
                    ? vital.getSystolic() + "/" + vital.getDiastolic() + " mmHg"
                    : vital.getValue() + " " + vital.getUnit());
            item.put("level", assessment.level());
            item.put("levelText", assessment.levelText());
            item.put("measuredAt", vital.getMeasuredAt() == null ? null
                    : vital.getMeasuredAt().format(DateTimeFormatter.ofPattern("MM-dd HH:mm")));
            items.add(item);
        }
        return items;
    }

    private Map<String, Object> nextFollowUp(Long elderId) {
        ElderFollowUp followUp = followUpService.lambdaQuery()
                .eq(ElderFollowUp::getElderId, elderId)
                .eq(ElderFollowUp::getStatus, ElderFollowUp.STATUS_PLANNED)
                .ge(ElderFollowUp::getVisitDate, LocalDate.now())
                .orderByAsc(ElderFollowUp::getVisitDate)
                .last("LIMIT 1")
                .one();
        if (followUp == null) {
            return null;
        }
        long daysLeft = ChronoUnit.DAYS.between(LocalDate.now(), followUp.getVisitDate());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("visitDate", followUp.getVisitDate().toString());
        item.put("visitTime", followUp.getVisitTime());
        item.put("hospital", followUp.getHospital());
        item.put("department", followUp.getDepartment());
        item.put("purpose", followUp.getPurpose());
        item.put("checkItems", followUp.getCheckItems());
        item.put("preparations", followUp.getPreparations());
        item.put("daysLeft", daysLeft);
        return item;
    }

    private List<Map<String, Object>> contactsOf(Long elderId) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Long userId : familyElderService.contactUserIds(elderId, 3)) {
            FamilyUser user = familyUserService.getById(userId);
            if (user == null) {
                continue;
            }
            FamilyElder binding = familyElderService.bindingOf(userId, elderId);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", StringUtils.hasText(user.getNickname())
                    ? user.getNickname() : user.getUsername());
            item.put("relation", binding == null ? null : binding.getRelation());
            item.put("phone", user.getPhone());
            item.put("onDuty", binding != null && Integer.valueOf(1).equals(binding.getOnDuty()));
            items.add(item);
        }
        return items;
    }

    private int intOf(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.intValue();
        }
        return 0;
    }
}
