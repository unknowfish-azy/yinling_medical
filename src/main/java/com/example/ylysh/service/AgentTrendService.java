package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.ElderVital;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 趋势与异常洞察：把「今天怎么样」升级成「最近在变好还是变差」。
 * <p>
 * 所有数字都来自同一套口径：应服剂次与已确认走 {@link DoseTaskService#snapshotOf}，
 * 风险分与漏服预测走 {@link RiskScoringService}，体征走家属录入的 elder_vital。
 * 这里只做窗口对比，不自行推算依从率，避免同一句话出现两个口径。
 */
@Service
@RequiredArgsConstructor
public class AgentTrendService {

    private static final int DEFAULT_DAYS = 7;

    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final DoseTaskService doseTaskService;
    private final RiskScoringService riskScoringService;
    private final ElderVitalService elderVitalService;
    private final ElderService elderService;

    /**
     * 近 N 天与前 N 天的对比。
     *
     * @param days 统计天数，3~30，默认 7
     */
    public Map<String, Object> insight(Long elderId, Integer days) {
        int window = days == null ? DEFAULT_DAYS : Math.max(3, Math.min(30, days));
        LocalDate today = LocalDate.now();
        LocalDate currentStart = today.minusDays(window - 1L);
        LocalDate previousStart = currentStart.minusDays(window);
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));

        List<VoiceRecord> currentRecords = recordsBetween(elderId, currentStart, today.plusDays(1));
        List<VoiceRecord> previousRecords = recordsBetween(elderId, previousStart, currentStart);
        MedicationMetrics.Snapshot current = doseTaskService.snapshotOf(
                elderId, plans, currentStart, today.plusDays(1), currentRecords);
        MedicationMetrics.Snapshot previous = doseTaskService.snapshotOf(
                elderId, plans, previousStart, currentStart, previousRecords);

        double currentRate = current.known() == 0 ? -1 : current.roundedRate();
        double previousRate = previous.known() == 0 ? -1 : previous.roundedRate();
        Double delta = currentRate < 0 || previousRate < 0 ? null
                : BigDecimal.valueOf(currentRate - previousRate)
                .setScale(1, RoundingMode.HALF_UP).doubleValue();

        List<VoiceRecord> riskRecords = recordsBetween(elderId,
                today.minusDays(RiskScoringService.WINDOW_DAYS - 1L), today.plusDays(1));
        var elder = elderService.getById(elderId);
        String elderName = elder == null || elder.getName() == null || elder.getName().isBlank()
                ? "老人" : elder.getName();
        Map<String, Object> risk = riskScoringService.analyze(elderId, elderName, riskRecords, plans);
        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = risk.get("forecast") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();

        VitalTrend vitals = vitalTrend(elderId, currentStart, today.plusDays(1), previousStart);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", window);
        data.put("currentRate", currentRate < 0 ? null : currentRate);
        data.put("previousRate", previousRate < 0 ? null : previousRate);
        data.put("delta", delta);
        data.put("currentDue", current.due());
        data.put("currentConfirmed", current.confirmed());
        data.put("currentMissed", current.missed());
        data.put("previousMissed", previous.missed());
        data.put("riskScore", risk.get("score"));
        data.put("riskLevel", risk.get("level"));
        data.put("expectedMissed", forecast.get("expectedMissed"));
        data.put("bpCurrent", vitals.bpCurrent());
        data.put("bpPrevious", vitals.bpPrevious());
        data.put("glucoseCurrent", vitals.glucoseCurrent());
        data.put("glucosePrevious", vitals.glucosePrevious());
        data.put("vitalCount", vitals.count());

        StringBuilder summary = new StringBuilder("近 " + window + " 天");
        summary.append(currentRate < 0 ? "没有可判定的服药结果"
                : "依从率 " + currentRate + "%");
        if (delta != null) {
            if (delta > 0) {
                summary.append("，比前 ").append(window).append(" 天上升 ")
                        .append(delta).append(" 个百分点");
            } else if (delta < 0) {
                summary.append("，比前 ").append(window).append(" 天下降 ")
                        .append(Math.abs(delta)).append(" 个百分点");
            } else {
                summary.append("，与前 ").append(window).append(" 天持平");
            }
        }
        summary.append("；风险分 ").append(risk.get("score"))
                .append("（").append(risk.get("level")).append("）");
        Object expected = forecast.get("expectedMissed");
        if (expected instanceof Number number) {
            summary.append("，未来 24 小时预计漏服 ").append(number).append(" 剂");
        }
        if (vitals.bpCurrent() != null) {
            summary.append("；血压均值 ").append(vitals.bpCurrent());
        }
        if (vitals.glucoseCurrent() != null) {
            summary.append("；血糖均值 ").append(vitals.glucoseCurrent()).append(" mmol/L");
        }
        summary.append("。");
        data.put("summary", summary.toString());
        return data;
    }

    private List<VoiceRecord> recordsBetween(Long elderId, LocalDate start, LocalDate endExclusive) {
        return voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, start.atStartOfDay())
                .lt(VoiceRecord::getCreatedAt, endExclusive.atStartOfDay()));
    }

    /** 体征窗口对比：血压用收缩压/舒张压均值，血糖单独给；没有记录就返回 null */
    private VitalTrend vitalTrend(Long elderId, LocalDate currentStart, LocalDate currentEnd,
                                  LocalDate previousStart) {
        List<ElderVital> rows = elderVitalService.list(Wrappers.<ElderVital>lambdaQuery()
                .eq(ElderVital::getElderId, elderId)
                .ge(ElderVital::getMeasuredAt, previousStart.atStartOfDay())
                .lt(ElderVital::getMeasuredAt, currentEnd.atStartOfDay())
                .orderByAsc(ElderVital::getMeasuredAt));
        List<ElderVital> current = rows.stream()
                .filter(row -> !row.getMeasuredAt().isBefore(currentStart.atStartOfDay()))
                .toList();
        List<ElderVital> previous = rows.stream()
                .filter(row -> row.getMeasuredAt().isBefore(currentStart.atStartOfDay()))
                .toList();
        return new VitalTrend(bpText(current), bpText(previous),
                averageText(current, ElderVital.TYPE_GLUCOSE),
                averageText(previous, ElderVital.TYPE_GLUCOSE), rows.size());
    }

    private String bpText(List<ElderVital> rows) {
        List<ElderVital> bp = rows.stream()
                .filter(row -> ElderVital.TYPE_BP.equals(row.getVitalType()))
                .filter(row -> row.getSystolic() != null && row.getDiastolic() != null)
                .toList();
        if (bp.isEmpty()) {
            return null;
        }
        double systolic = bp.stream().mapToInt(ElderVital::getSystolic).average().orElse(0);
        double diastolic = bp.stream().mapToInt(ElderVital::getDiastolic).average().orElse(0);
        return Math.round(systolic) + "/" + Math.round(diastolic) + " mmHg";
    }

    private String averageText(List<ElderVital> rows, String type) {
        List<BigDecimal> values = rows.stream()
                .filter(row -> type.equals(row.getVitalType()))
                .map(ElderVital::getValue)
                .filter(java.util.Objects::nonNull)
                .toList();
        BigDecimal average = VitalRules.average(values);
        return average == null ? null : average.toPlainString();
    }

    private record VitalTrend(String bpCurrent, String bpPrevious, String glucoseCurrent,
                              String glucosePrevious, int count) {
    }
}
