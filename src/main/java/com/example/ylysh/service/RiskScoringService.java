package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.ml.RiskFeatureExtractor;
import com.example.ylysh.ml.RiskFeatures;
import com.example.ylysh.ml.RiskModel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 可解释的 AI 用药风险评分模型。
 * <p>
 * 从依从性、及时性、提醒响应、情绪表达、稳定性五个维度计算 0~100 风险分，
 * 每个维度都会输出健康分、权重、扣分贡献与真实数据依据，方便家属复核。
 * 未来 24 小时漏服概率优先由训练好的逻辑回归模型（{@link RiskModelService}）预测，
 * 模型未训练或不可用时自动回退到规则基线。
 */
@Service
@RequiredArgsConstructor
public class RiskScoringService {

    private final RiskFeatureExtractor featureExtractor;
    private final RiskModelService riskModelService;

    /** 统计窗口（天） */
    public static final int WINDOW_DAYS = 14;

    private static final int STATUS_PENDING = 0;
    private static final int STATUS_CONFIRMED = 3;
    private static final int STATUS_ALERT = 5;
    private static final int STATUS_SUSPECTED = 6;
    private static final int STATUS_SEVERE = 7;

    private static final DateTimeFormatter DAY_FORMATTER = DateTimeFormatter.ofPattern("MM-dd");
    private static final DateTimeFormatter DOSE_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    /**
     * 单个老人的风险评分与干预建议。
     *
     * @param elderId   老人ID
     * @param elderName 老人姓名
     * @param records   近 {@link #WINDOW_DAYS} 天的用药记录
     */
    public Map<String, Object> analyze(Long elderId, String elderName, List<VoiceRecord> records) {
        return analyze(elderId, elderName, records, List.of());
    }

    /**
     * 在评分基础上叠加个体基线与未来 24 小时漏服预测。
     *
     * @param plans 当前启用的用药计划，用于推算未来 24 小时的待服药时间点
     */
    public Map<String, Object> analyze(Long elderId, String elderName, List<VoiceRecord> records,
                                       List<MedicationPlan> plans) {
        LocalDateTime now = LocalDateTime.now();
        int total = records.size();
        long confirmed = count(records, STATUS_CONFIRMED);
        long pending = count(records, STATUS_PENDING);
        long alert = count(records, STATUS_ALERT);
        long suspected = count(records, STATUS_SUSPECTED);
        long severe = count(records, STATUS_SEVERE);

        double adherence = total == 0 ? 100.0 : confirmed * 100.0 / total;
        double timely = 100.0 - Math.min(100.0, suspected * 8.0 + severe * 15.0);
        double response = 100.0 - Math.min(100.0, pending * 12.0);
        double emotion = 100.0 - Math.min(100.0, alert * 10.0);

        // 稳定性：最近 7 天与前 7 天依从率差值，波动越大风险越高
        LocalDateTime weekAgo = now.minusDays(7);
        long recentTotal = records.stream()
                .filter(record -> record.getCreatedAt() != null && record.getCreatedAt().isAfter(weekAgo))
                .count();
        long recentConfirmed = records.stream()
                .filter(record -> record.getCreatedAt() != null && record.getCreatedAt().isAfter(weekAgo))
                .filter(record -> Integer.valueOf(STATUS_CONFIRMED).equals(record.getStatus()))
                .count();
        long olderTotal = total - recentTotal;
        double recentRate = recentTotal == 0 ? adherence : recentConfirmed * 100.0 / recentTotal;
        double olderRate = olderTotal == 0 ? adherence
                : (confirmed - recentConfirmed) * 100.0 / olderTotal;
        double stability = 100.0 - Math.min(100.0, Math.abs(recentRate - olderRate) * 1.5);

        // 五维可解释评分：每个维度给出健康分、权重、扣分贡献与判定依据
        List<Map<String, Object>> explain = new ArrayList<>();
        explain.add(explainItem("用药依从", 0.35, adherence,
                "近 " + WINDOW_DAYS + " 天共 " + total + " 条记录，已确认 " + confirmed
                        + " 次，依从率 " + oneDecimal(adherence) + "%"));
        explain.add(explainItem("按时服药", 0.30, timely,
                "疑似漏服 " + suspected + " 次、严重漏服 " + severe
                        + " 次（每次分别扣 8 / 15 分）"));
        explain.add(explainItem("提醒响应", 0.15, response,
                "仍有 " + pending + " 条提醒待确认（每条扣 12 分）"));
        explain.add(explainItem("情绪稳定", 0.10, emotion,
                "语音中命中不适/负面表达 " + alert + " 次（每次扣 10 分）"));
        explain.add(explainItem("状态稳定", 0.10, stability,
                "近 7 天依从率 " + oneDecimal(recentRate) + "%，前 7 天 " + oneDecimal(olderRate)
                        + "%，波动 " + oneDecimal(Math.abs(recentRate - olderRate)) + " 个百分点"));

        double risk = explain.stream()
                .mapToDouble(item -> ((Number) item.get("contribution")).doubleValue())
                .sum();
        int score = (int) Math.round(Math.max(0, Math.min(100, risk)));

        // 计算式：35%×依从扣分 + 30%×及时扣分 + … = 总分
        String formulaText = explain.stream()
                .map(item -> item.get("weightPercent") + "%×" + item.get("deduction"))
                .collect(Collectors.joining(" + ")) + " = " + oneDecimal(risk);

        String level;
        String levelColor;
        if (score >= 60) {
            level = "极高风险";
            levelColor = "#dc2626";
        } else if (score >= 40) {
            level = "高风险";
            levelColor = "#ea580c";
        } else if (score >= 20) {
            level = "中风险";
            levelColor = "#d97706";
        } else {
            level = "低风险";
            levelColor = "#0d9488";
        }

        List<String> factors = new ArrayList<>();
        if (severe > 0) {
            factors.add("严重漏服 " + severe + " 次");
        }
        if (suspected > 0) {
            factors.add("疑似漏服 " + suspected + " 次");
        }
        if (alert > 0) {
            factors.add("不适表达 " + alert + " 次");
        }
        if (pending > 0) {
            factors.add("待确认提醒 " + pending + " 条");
        }
        if (factors.isEmpty()) {
            factors.add("近 " + WINDOW_DAYS + " 天无明显异常");
        }

        List<String> suggestions = new ArrayList<>();
        if (severe > 0) {
            suggestions.add("出现严重漏服，建议今天与老人一起检查药盒，并设置家属电话二次提醒。");
        }
        if (suspected > 0) {
            suggestions.add("存在超时未确认，建议把提醒时间提前 10 分钟，避开老人午休或外出时段。");
        }
        if (alert > 0) {
            suggestions.add("语音中出现不适表达，建议 24 小时内回访，必要时协助预约复诊。");
        }
        if (adherence < 70 && total > 0) {
            suggestions.add("依从率仅 " + Math.round(adherence) + "%，建议简化用药方案或由家属代为分装每日药量。");
        }

        // 个体基线：与本人前 7 天对比，而不是只看绝对值
        Map<String, Object> baseline = baseline(recentRate, olderRate, recentTotal, olderTotal);
        if (Boolean.TRUE.equals(baseline.get("decline"))) {
            suggestions.add("近 7 天依从率较本人基线下降 "
                    + Math.abs(((Number) baseline.get("delta")).doubleValue())
                    + " 个百分点，建议把本周列为重点观察期，每天固定时间电话确认。");
        }

        // 未来 24 小时漏服概率预测：基于本人历史漏服率与待执行计划
        Map<String, Object> forecast = forecast(plans, records, now);
        double expectedMissed = ((Number) forecast.get("expectedMissed")).doubleValue();
        if (expectedMissed >= 1) {
            suggestions.add("模型预测未来 24 小时约有 " + expectedMissed + " 次漏服风险，重点时段为 "
                    + forecast.get("peakAt") + "（" + forecast.get("peakMedicine") + "）。");
        }

        if (suggestions.isEmpty()) {
            suggestions.add(kindTip(score));
        }

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", total);
        stats.put("confirmed", confirmed);
        stats.put("pending", pending);
        stats.put("alert", alert);
        stats.put("suspected", suspected);
        stats.put("severe", severe);
        stats.put("adherence", oneDecimal(adherence));

        List<Map<String, Object>> radar = new ArrayList<>();
        radar.add(radarItem("用药依从", adherence));
        radar.add(radarItem("按时服药", timely));
        radar.add(radarItem("提醒响应", response));
        radar.add(radarItem("情绪稳定", emotion));
        radar.add(radarItem("状态稳定", stability));

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("elderId", elderId);
        item.put("elderName", elderName);
        item.put("score", score);
        item.put("level", level);
        item.put("levelColor", levelColor);
        item.put("radar", radar);
        item.put("factors", factors);
        item.put("suggestions", suggestions);
        item.put("stats", stats);
        item.put("explain", explain);
        item.put("formulaText", formulaText);
        item.put("riskRaw", oneDecimal(risk));
        RiskModel trainedModel = riskModelService.current().orElse(null);
        item.put("modelNote", trainedModel == null
                ? "评分完全基于近 " + WINDOW_DAYS
                        + " 天真实行为记录，按五维权重线性加权，每一项扣分都可追溯；"
                        + "训练风险模型后，未来 24 小时漏服概率将改由模型预测，训练与评测可在「AI 模型中心」完成。"
                : "五维评分基于近 " + WINDOW_DAYS + " 天真实行为记录，每一项扣分都可追溯；"
                        + "未来 24 小时漏服概率由已训练的 " + trainedModel.getVersion()
                        + " 模型（测试集 AUC "
                        + (trainedModel.getMetrics() == null ? "—" : trainedModel.getMetrics().getAuc())
                        + "）预测，完整评测可在「AI 模型中心」复核。");
        item.put("windowDays", WINDOW_DAYS);
        item.put("baseline", baseline);
        item.put("trend", trend(records));
        item.put("forecast", forecast);
        return item;
    }

    /**
     * 个体基线：与本人前 7 天依从率对比，判定是否明显偏离。
     */
    private Map<String, Object> baseline(double recentRate, double olderRate,
                                         long recentTotal, long olderTotal) {
        double delta = oneDecimal(recentRate - olderRate);
        boolean enough = recentTotal > 0 && olderTotal > 0;
        String text;
        if (!enough) {
            text = "有效记录不足，暂按整体依从率作为个人基线";
        } else if (delta <= -10) {
            text = "较本人前 7 天下降 " + Math.abs(delta) + " 个百分点，明显偏离个人基线";
        } else if (delta >= 10) {
            text = "较本人前 7 天提升 " + delta + " 个百分点，高于个人基线";
        } else {
            text = "与本人前 7 天基本持平（波动 " + Math.abs(delta) + " 个百分点）";
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recent7Adherence", oneDecimal(recentRate));
        data.put("previous7Adherence", oneDecimal(olderRate));
        data.put("delta", delta);
        data.put("recent7Records", recentTotal);
        data.put("previous7Records", olderTotal);
        data.put("decline", enough && delta <= -10);
        data.put("text", text);
        return data;
    }

    /**
     * 近 14 天每日依从率与漏服次数，供前端绘制趋势曲线。
     */
    private List<Map<String, Object>> trend(List<VoiceRecord> records) {
        Map<LocalDate, List<VoiceRecord>> byDay = records.stream()
                .filter(record -> record.getCreatedAt() != null)
                .collect(Collectors.groupingBy(record -> record.getCreatedAt().toLocalDate()));
        List<Map<String, Object>> points = new ArrayList<>(WINDOW_DAYS);
        LocalDate today = LocalDate.now();
        for (int i = WINDOW_DAYS - 1; i >= 0; i--) {
            LocalDate day = today.minusDays(i);
            List<VoiceRecord> dayRecords = byDay.getOrDefault(day, List.of());
            long total = dayRecords.size();
            long confirmed = count(dayRecords, STATUS_CONFIRMED);
            long missed = dayRecords.stream()
                    .filter(record -> Integer.valueOf(STATUS_SUSPECTED).equals(record.getStatus())
                            || Integer.valueOf(STATUS_SEVERE).equals(record.getStatus()))
                    .count();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.format(DAY_FORMATTER));
            point.put("total", total);
            point.put("confirmed", confirmed);
            point.put("missed", missed);
            point.put("rate", total == 0 ? null : oneDecimal(confirmed * 100.0 / total));
            points.add(point);
        }
        return points;
    }

    /**
     * 未来 24 小时漏服概率：本人近 14 天/近 7 天漏服率 + 严重漏服事件 + 时段修正。
     */
    private Map<String, Object> forecast(List<MedicationPlan> plans, List<VoiceRecord> records,
                                         LocalDateTime now) {
        List<MedicationPlan> safePlans = plans == null ? List.of() : plans;
        long total14 = records.size();
        long missed14 = records.stream()
                .filter(record -> Integer.valueOf(STATUS_SUSPECTED).equals(record.getStatus())
                        || Integer.valueOf(STATUS_SEVERE).equals(record.getStatus()))
                .count();
        LocalDateTime weekAgo = now.minusDays(7);
        List<VoiceRecord> recent = records.stream()
                .filter(record -> record.getCreatedAt() != null && record.getCreatedAt().isAfter(weekAgo))
                .collect(Collectors.toList());
        long missed7 = recent.stream()
                .filter(record -> Integer.valueOf(STATUS_SUSPECTED).equals(record.getStatus())
                        || Integer.valueOf(STATUS_SEVERE).equals(record.getStatus()))
                .count();
        boolean severe7 = recent.stream()
                .anyMatch(record -> Integer.valueOf(STATUS_SEVERE).equals(record.getStatus()));

        // 规则基线：模型不可用时的兜底概率
        double miss14 = total14 == 0 ? 0.10 : Math.min(0.90, missed14 * 1.0 / total14);
        double miss7 = recent.isEmpty() ? miss14 : Math.min(0.90, missed7 * 1.0 / recent.size());
        double base = Math.min(0.90, 0.55 * miss14 + 0.30 * miss7 + (severe7 ? 0.15 : 0));

        RiskModel trainedModel = riskModelService.current().orElse(null);
        LocalDateTime end = now.plusHours(24);
        List<ForecastDose> doses = new ArrayList<>();
        for (MedicationPlan plan : safePlans) {
            if (plan.getRemindTime() == null) {
                continue;
            }
            for (int dayOffset = 0; dayOffset <= 1; dayOffset++) {
                LocalDateTime remindAt = now.toLocalDate().plusDays(dayOffset).atTime(plan.getRemindTime());
                if (remindAt.isBefore(now) || remindAt.isAfter(end)) {
                    continue;
                }
                int hour = plan.getRemindTime().getHour();
                // 规则兜底：晚间与清晨时段老人更容易漏服，做小幅上调
                double timeFactor = hour >= 20 ? 0.07 : (hour <= 7 ? 0.05 : 0);
                double probability = Math.max(0.05, Math.min(0.95, base + timeFactor));

                // 已训练模型：用与训练时完全一致的特征做在线推理
                if (trainedModel != null) {
                    RiskFeatures features = featureExtractor.features(records, remindAt, plan.getId());
                    double predicted = riskModelService.predict(features);
                    if (predicted >= 0) {
                        probability = predicted;
                    }
                }
                doses.add(new ForecastDose(plan.getId(), plan.getMedicineName(), plan.getDosage(),
                        remindAt, probability));
            }
        }
        doses.sort(Comparator.comparing(ForecastDose::remindAt));

        List<Map<String, Object>> doseItems = new ArrayList<>(doses.size());
        double expected = 0;
        ForecastDose peak = null;
        for (ForecastDose dose : doses) {
            expected += dose.probability();
            if (peak == null || dose.probability() > peak.probability()) {
                peak = dose;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("planId", dose.planId());
            item.put("medicineName", dose.medicineName());
            item.put("dosage", dose.dosage());
            item.put("remindAt", dose.remindAt().format(DOSE_FORMATTER));
            item.put("probability", Math.round(dose.probability() * 100));
            double probability = dose.probability();
            item.put("level", probability >= 0.5 ? "高" : probability >= 0.3 ? "中" : "低");
            doseItems.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowHours", 24);
        data.put("doseCount", doseItems.size());
        data.put("expectedMissed", oneDecimal(expected));
        data.put("doses", doseItems);
        data.put("peakAt", peak == null ? "—" : peak.remindAt().format(DOSE_FORMATTER));
        data.put("peakMedicine", peak == null ? "—" : peak.medicineName());
        data.put("peakProbability", peak == null ? 0 : Math.round(peak.probability() * 100));
        String forecastNote;
        if (doseItems.isEmpty()) {
            forecastNote = "近 24 小时没有待执行的用药计划，补充计划后可启用提前预警。";
        } else if (trainedModel == null) {
            forecastNote = "概率由本人近 14 天漏服率、近 7 天漏服率与严重漏服事件加权得出，仅用于提前干预。";
        } else {
            double auc = trainedModel.getMetrics() == null ? 0 : trainedModel.getMetrics().getAuc();
            forecastNote = "概率由已训练的 " + trainedModel.getVersion() + " 模型按近 7/14 天依从率、连续漏服、"
                    + "时段等 " + RiskFeatures.size() + " 个特征预测（测试集 AUC " + auc
                    + "），可在「AI 模型中心」复核完整评测。";
        }
        data.put("note", forecastNote);
        data.put("modelSource", trainedModel == null ? "heuristic" : "trained");
        data.put("modelVersion", trainedModel == null ? "heuristic-v1" : trainedModel.getVersion());
        if (trainedModel != null && trainedModel.getMetrics() != null) {
            data.put("modelAuc", trainedModel.getMetrics().getAuc());
        }
        return data;
    }

    private record ForecastDose(Long planId, String medicineName, String dosage,
                                LocalDateTime remindAt, double probability) {
    }

    /**
     * 构造单个评分维度的可解释明细。
     */
    private Map<String, Object> explainItem(String name, double weight, double health, String evidence) {
        double healthScore = Math.max(0, Math.min(100, health));
        double deduction = 100 - healthScore;
        double contribution = deduction * weight;

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("weight", weight);
        item.put("weightPercent", (int) Math.round(weight * 100));
        item.put("health", oneDecimal(healthScore));
        item.put("deduction", oneDecimal(deduction));
        item.put("contribution", oneDecimal(contribution));
        item.put("evidence", evidence);
        item.put("formula", "(100 − " + oneDecimal(healthScore) + ") × "
                + Math.round(weight * 100) + "% = " + oneDecimal(contribution));
        return item;
    }

    private double oneDecimal(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private String kindTip(int score) {
        if (score >= 40) {
            return "风险偏高，建议每日固定时间电话确认服药情况，并关注老人情绪变化。";
        }
        if (score >= 20) {
            return "存在轻度风险，建议保持每日一次电话关怀，提醒按时服药。";
        }
        return "用药情况稳定，保持每日一次电话关怀即可。";
    }

    private Map<String, Object> radarItem(String name, double value) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("value", Math.round(Math.max(0, Math.min(100, value)) * 10) / 10.0);
        return item;
    }

    private long count(List<VoiceRecord> records, int status) {
        return records.stream().filter(record -> Integer.valueOf(status).equals(record.getStatus())).count();
    }
}
