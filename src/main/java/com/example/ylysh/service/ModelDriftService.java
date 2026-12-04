package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.ml.DriftMath;
import com.example.ylysh.ml.RiskFeatureExtractor;
import com.example.ylysh.ml.RiskFeatures;
import com.example.ylysh.ml.RiskModel;
import com.example.ylysh.ml.RiskSample;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 特征漂移监控：比较当前窗口的特征分布与训练时基线，提前发现"模型该重训了"。
 * <p>
 * 主判定指标是 SMD（标准化均值差）：≥0.5 关注，≥1.0 视为明显漂移，对样本量不敏感；
 * PSI 作为分布形状的参考指标，优先使用训练集分位数边界做等频分桶，
 * 样本不足 20 条时只报告 SMD，避免小样本把 PSI 放大成假漂移。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelDriftService {

    /** SMD（标准化均值差）判定阈值：0.5 关注、1.0 明显漂移 */
    private static final double SMD_WATCH = 0.5;
    private static final double SMD_DRIFT = 1.0;
    /** PSI 仅作参考指标 */
    private static final double PSI_WATCH = 0.1;
    private static final double PSI_DRIFT = 0.25;
    /** SMD 可计算的最小样本量 */
    private static final int MIN_SMD_SAMPLES = 5;
    /** PSI 可计算的最小样本量 */
    private static final int MIN_PSI_SAMPLES = 20;
    private static final DateTimeFormatter WEEK_FORMATTER = DateTimeFormatter.ofPattern("MM-dd");

    private final VoiceRecordService voiceRecordService;
    private final RiskModelService riskModelService;
    private final AuditLogService auditLogService;
    private final RiskFeatureExtractor featureExtractor = new RiskFeatureExtractor();

    /** 计算最近 {@code days} 天的特征漂移情况 */
    public Map<String, Object> analyze(int days) {
        Map<String, Object> result = new LinkedHashMap<>();
        RiskModel model = riskModelService.current().orElse(null);
        if (model == null || model.getMeans() == null || model.getStds() == null) {
            result.put("available", false);
            result.put("message", "尚未加载可用模型，无法计算特征漂移");
            return result;
        }
        List<RiskSample> samples = samplesOf(days);
        if (samples.size() < MIN_SMD_SAMPLES) {
            result.put("available", false);
            result.put("message", "最近 " + days + " 天可评估样本仅 " + samples.size()
                    + " 条，至少需要 " + MIN_SMD_SAMPLES + " 条才能计算漂移");
            result.put("sampleSize", samples.size());
            return result;
        }

        boolean psiAvailable = samples.size() >= MIN_PSI_SAMPLES;
        Map<String, Object> summary = summarize(samples, model, psiAvailable);
        result.putAll(summary);
        result.put("available", true);
        result.put("windowDays", days);
        result.put("modelVersion", model.getVersion());
        result.put("metric", "SMD");
        result.put("thresholds", Map.of("watch", SMD_WATCH, "drift", SMD_DRIFT, "metric", "SMD"));
        if (!psiAvailable) {
            result.put("note", "样本仅 " + samples.size() + " 条，仅报告 SMD；PSI 需要 ≥"
                    + MIN_PSI_SAMPLES + " 条才稳定");
        }
        result.put("checkedAt", LocalDateTime.now());
        boolean retrain = "明显漂移".equals(summary.get("overall"));
        result.put("retrainRecommended", retrain);
        int monitored = summary.get("monitoredDims") == null
                ? RiskFeatures.size() : ((Number) summary.get("monitoredDims")).intValue();
        String coverageNote = monitored < RiskFeatures.size()
                ? "（只覆盖模型实际训练过的 " + monitored + "/" + RiskFeatures.size()
                        + " 维，其余维度重训后才纳入监控）"
                : "";
        result.put("coverageNote", coverageNote);
        result.put("retrainReason", retrain
                ? "特征 " + summary.get("maxFeature") + " 的 SMD 达到 " + summary.get("maxSmd")
                        + "，建议立即重训并复核召回率" + coverageNote
                : "已监控的 " + monitored + " 维特征分布稳定，暂不需要重训" + coverageNote);
        return result;
    }

    /**
     * 漂移历史趋势：按周回看最近 {@code weeks} 周，供前端绘制趋势曲线。
     * 每周独立计算 SMD 与 PSI，样本不足的周返回 available=false。
     */
    public Map<String, Object> history(int weeks) {
        int span = Math.max(2, Math.min(12, weeks));
        Map<String, Object> result = new LinkedHashMap<>();
        RiskModel model = riskModelService.current().orElse(null);
        if (model == null || model.getMeans() == null || model.getStds() == null) {
            result.put("available", false);
            result.put("message", "尚未加载可用模型，无法计算漂移趋势");
            return result;
        }
        List<RiskSample> samples = samplesOf(span * 7);
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> points = new ArrayList<>();
        for (int index = span - 1; index >= 0; index--) {
            LocalDateTime end = now.minusDays(index * 7L);
            LocalDateTime start = end.minusDays(7);
            List<RiskSample> window = samples.stream()
                    .filter(sample -> sample.time() != null
                            && !sample.time().isBefore(start) && sample.time().isBefore(end))
                    .toList();
            boolean psiAvailable = window.size() >= MIN_PSI_SAMPLES;
            Map<String, Object> point = summarize(window, model, psiAvailable);
            // 趋势只保留汇总指标，避免接口响应携带 8 周 × 11 个特征的明细
            point.remove("features");
            point.put("label", start.format(WEEK_FORMATTER) + "~" + end.format(WEEK_FORMATTER));
            point.put("endDate", end.toLocalDate().toString());
            points.add(point);
        }
        result.put("available", true);
        result.put("weeks", span);
        result.put("points", points);
        result.put("checkedAt", LocalDateTime.now());
        return result;
    }

    /** 每周一凌晨 3:30 自动巡检，结果写入审计日志，便于形成模型运维闭环 */
    @Scheduled(cron = "0 30 3 * * MON")
    public void weeklyCheck() {
        try {
            Map<String, Object> report = analyze(7);
            if (!Boolean.TRUE.equals(report.get("available"))) {
                log.info("模型漂移巡检跳过：{}", report.get("message"));
                return;
            }
            auditLogService.record("model.drift.check", "risk_model", null,
                    "每周特征漂移巡检：" + report.get("overall")
                            + "，最大 SMD=" + report.get("maxSmd")
                            + "（" + report.get("maxFeature") + "），最大 PSI=" + report.get("maxPsi")
                            + "，样本 " + report.get("sampleSize") + " 条", null);
        } catch (Exception e) {
            log.warn("模型漂移巡检失败：{}", e.getMessage());
        }
    }

    private List<RiskSample> samplesOf(int days) {
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(days))
                .orderByAsc(VoiceRecord::getCreatedAt));
        return featureExtractor.extractAll(featureExtractor.groupByElder(records));
    }

    /** 汇总一个样本窗口：逐特征 SMD/PSI 与整体结论 */
    Map<String, Object> summarize(List<RiskSample> samples, RiskModel model,
                                  boolean psiAvailable) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("sampleSize", samples.size());
        if (samples.size() < MIN_SMD_SAMPLES) {
            summary.put("available", false);
            summary.put("overall", "样本不足");
            summary.put("maxSmd", null);
            summary.put("maxPsi", null);
            summary.put("maxFeature", "—");
            summary.put("driftCount", 0);
            summary.put("watchCount", 0);
            summary.put("features", List.of());
            return summary;
        }

        List<Map<String, Object>> features = buildFeatures(samples, model, psiAvailable);
        double maxPsi = 0;
        double maxSmd = 0;
        String maxFeature = "—";
        int watchCount = 0;
        int driftCount = 0;
        for (Map<String, Object> item : features) {
            // 「未参与训练」的维度没有 SMD/PSI：旧模型只见过 11 维，新加的 4 维本来就不在它的
            // 训练分布里，拿它算漂移是无意义的。跳过而不是当 0，否则会把「没数据」算成「很稳定」。
            if (item.get("smd") == null) {
                continue;
            }
            double smd = ((Number) item.get("smd")).doubleValue();
            double psi = item.get("psi") == null ? 0 : ((Number) item.get("psi")).doubleValue();
            maxPsi = Math.max(maxPsi, psi);
            String status = String.valueOf(item.get("status"));
            if ("漂移".equals(status)) {
                driftCount++;
            } else if ("关注".equals(status)) {
                watchCount++;
            }
            if (smd > maxSmd) {
                maxSmd = smd;
                maxFeature = String.valueOf(item.get("name"));
            }
        }
        // 排序时把无 SMD 的条目排到最后，避免比较器里再拆箱 null
        features.sort((left, right) -> Double.compare(
                right.get("smd") == null ? -1 : ((Number) right.get("smd")).doubleValue(),
                left.get("smd") == null ? -1 : ((Number) left.get("smd")).doubleValue()));

        String overall = driftCount > 0 ? "明显漂移" : watchCount > 0 ? "需要关注" : "分布稳定";
        summary.put("available", true);
        summary.put("psiAvailable", psiAvailable);
        summary.put("maxSmd", round(maxSmd, 3));
        summary.put("maxPsi", psiAvailable ? round(maxPsi, 4) : null);
        summary.put("maxFeature", maxFeature);
        summary.put("overall", overall);
        summary.put("driftCount", driftCount);
        summary.put("watchCount", watchCount);
        // 明确「监控了几维」：旧模型只见过 11 维时，结论只对这 11 维成立
        int monitored = 0;
        for (Map<String, Object> item : features) {
            if (item.get("smd") != null) {
                monitored++;
            }
        }
        summary.put("monitoredDims", monitored);
        summary.put("totalDims", RiskFeatures.size());
        summary.put("features", features);
        summary.put("retrainRecommended", "明显漂移".equals(overall));
        summary.put("advice", switch (overall) {
            case "明显漂移" -> "检测到特征分布显著偏移，建议尽快重训并复核召回率";
            case "需要关注" -> "部分特征开始偏移，建议扩大监控并准备重训";
            default -> "特征分布与训练时接近，模型可继续使用";
        });
        return summary;
    }

    List<Map<String, Object>> buildFeatures(List<RiskSample> samples, RiskModel model,
                                            boolean psiAvailable) {
        List<Map<String, Object>> features = new ArrayList<>();
        boolean edgesAvailable = model.getPsiEdges() != null
                && model.getPsiEdges().length == RiskFeatures.size();
        // 旧模型可能只见过 11 维：按模型实际维度遍历，多出来的新特征单独标「未参与训练」。
        // 直接按 RiskFeatures.size() 遍历会越界（这一条在真机上踩过：模型卡直接 500）。
        int trainedDims = model.getMeans() == null ? 0 : model.getMeans().length;
        int dims = Math.min(RiskFeatures.size(), trainedDims);
        for (int i = 0; i < dims; i++) {
            double mean = model.getMeans()[i];
            double std = model.getStds()[i];
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", RiskFeatures.KEYS.get(i));
            item.put("name", RiskFeatures.NAMES.get(i));
            item.put("trainMean", round(mean, 4));
            // 训练期无变异的特征无法定义分布偏移，直接跳过，避免 PSI 被放大成假漂移
            if (std < 1e-6) {
                item.put("smd", 0);
                item.put("psi", 0);
                item.put("status", "无变异");
                item.put("currentMean", null);
                features.add(item);
                continue;
            }
            double currentSum = 0;
            Double psi = null;
            if (psiAvailable) {
                int[] buckets = new int[6];
                for (RiskSample sample : samples) {
                    double value = sample.features().toVector()[i];
                    currentSum += value;
                    buckets[edgesAvailable
                            ? DriftMath.bucketIndex(value, model.getPsiEdges()[i])
                            : DriftMath.normalBucket((value - mean) / std)]++;
                }
                psi = DriftMath.psi(buckets, samples.size());
            } else {
                for (RiskSample sample : samples) {
                    currentSum += sample.features().toVector()[i];
                }
            }
            double currentMean = currentSum / samples.size();
            // SMD 对样本量与分桶方式不敏感，作为主判定指标；PSI 保留作参考
            double smd = Math.abs(currentMean - mean) / std;
            String status = smd >= SMD_DRIFT ? "漂移" : smd >= SMD_WATCH ? "关注" : "稳定";
            item.put("smd", round(smd, 3));
            item.put("psi", psi == null ? null : round(psi, 4));
            item.put("status", status);
            item.put("currentMean", round(currentMean, 4));
            features.add(item);
        }
        for (int i = dims; i < RiskFeatures.size(); i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", RiskFeatures.KEYS.get(i));
            item.put("name", RiskFeatures.NAMES.get(i));
            item.put("trainMean", null);
            item.put("smd", null);
            item.put("psi", null);
            item.put("currentMean", null);
            item.put("status", "未参与训练");
            item.put("note", "该维度在模型训练时还不在特征集里，重训后才会进入漂移监控");
            features.add(item);
        }
        return features;
    }

    private double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}
