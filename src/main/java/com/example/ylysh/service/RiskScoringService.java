package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.ElderLocationPoint;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.ElderLocationPointMapper;
import com.example.ylysh.mapper.IotEventMapper;
import com.example.ylysh.ml                                                                                                                                                                                                                                                         .RiskFeatureExtractor;
import com.example.ylysh.ml.RiskFeatures;
import com.example.ylysh.ml.RiskModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
@Slf4j
public class RiskScoringService {

    private final RiskFeatureExtractor featureExtractor;
    private final RiskModelService riskModelService;

    /**
     * 多模态融合信号的数据源。用可选注入而不是构造参数：
     * 一是单元测试可以只测纯评分逻辑，二是未来拆分模块时不会牵动构造签名。
     */
    @Autowired(required = false)
    private IotEventMapper iotEventMapper;

    @Autowired(required = false)
    private ElderLocationPointMapper locationPointMapper;

    /**
     * 应服剂次台账。可选注入：纯评分单测没有台账，回退到计划推算，
     * 口径由 {@link DoseLedger} 统一，不会因此出现第二套分母。
     */
    @Autowired(required = false)
    private DoseTaskService doseTaskService;

    /** 统计窗口（天） */
    public static final int WINDOW_DAYS = 14;

    /** 夜间时段：22:00 - 06:00，夜间外出是走失与跌倒的前兆 */
    private static final int NIGHT_START_HOUR = 22;
    private static final int NIGHT_END_HOUR = 6;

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
     * 近 N 天应服剂次：有台账走台账，没台账（单测/未迁移库）按当前计划推算。
     * 上层只调这一个方法，避免评分、工具、看板各写一套。
     */
    private int dueLastDays(Long elderId, List<MedicationPlan> plans, int days) {
        if (doseTaskService == null || elderId == null) {
            return DoseLedger.dueLastDays(plans, List.of(), days).count();
        }
        return doseTaskService.dueLastDays(elderId, plans, days).count();
    }

    /**
     * 在评分基础上叠加个体基线与未来 24 小时漏服预测。
     *
     * @param plans 当前启用的用药计划，用于推算未来 24 小时的待服药时间点
     */
    public Map<String, Object> analyze(Long elderId, String elderName, List<VoiceRecord> records,
                                       List<MedicationPlan> plans) {
        // 单老人入口（工具、测试等）保持原行为：逐人查询融合信号
        LocalDateTime now = LocalDateTime.now();
        return analyzeInternal(elderId, elderName, records, plans, fusion(elderId, now), now);
    }

    /**
     * OPT-02 批量入口：调用方已在循环外一次性预取融合信号时传入，
     * 避免 N 位老人重复执行 3N 次体征/位置查询。
     *
     * @param preloaded {@link #prefetchFusion} 的返回值之一；为 null 时按「不可用」处理
     */
    public Map<String, Object> analyze(Long elderId, String elderName, List<VoiceRecord> records,
                                       List<MedicationPlan> plans, Fusion preloaded) {
        return analyzeInternal(elderId, elderName, records, plans,
                preloaded == null ? Fusion.EMPTY : preloaded, LocalDateTime.now());
    }

    private Map<String, Object> analyzeInternal(Long elderId, String elderName, List<VoiceRecord> records,
                                                List<MedicationPlan> plans, Fusion fusion,
                                                LocalDateTime now) {
        // 契约：分母固定按 WINDOW_DAYS 天的应服剂次算（ElderRiskIndex 也只认这个窗口）。
        // 调用方传进来的记录窗口可能更长——周报 7 天、就诊报告 30/90 天、干预名单 30 天——
        // 不在这里裁掉多余记录，就会出现"7 天分子 ÷ 14 天分母"甚至"90 天分子 ÷ 14 天分母"，
        // 同一份报告里两个依从率对不上（100% 依从 + 高风险 同时出现）。
        List<VoiceRecord> safeRecords = MedicationMetrics.window(records, now.minusDays(WINDOW_DAYS));
        List<MedicationPlan> safePlans = plans == null ? List.of() : plans;

        // 依从率口径统一走 MedicationMetrics：分母是「应服剂次」，不是记录条数
        int due14 = dueLastDays(elderId, safePlans, WINDOW_DAYS);
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(safeRecords, due14);
        long total = snapshot.total();
        long confirmed = snapshot.confirmed();
        long pending = snapshot.pending();
        long alert = snapshot.alert();
        long suspected = snapshot.suspected();
        long severe = snapshot.severe();

        double adherence = snapshot.hasEvidence() ? snapshot.rate() : 100.0;
        double timely = 100.0 - Math.min(100.0, suspected * 8.0 + severe * 15.0);
        double response = 100.0 - Math.min(100.0, pending * 12.0);

        // 多模态融合：语音不适表达 + 手环心率异常 + 跌倒，共同构成「情绪与体征」维度
        double emotionDeduction = alert * 10.0 + fusion.heartAlerts7() * 8.0 + fusion.falls7() * 25.0;
        double emotion = 100.0 - Math.min(100.0, emotionDeduction);

        // 稳定性：最近 7 天与前 7 天依从率差值 + 夜间外出次数，波动越大风险越高
        LocalDateTime weekAgo = now.minusDays(7);
        List<VoiceRecord> recent = safeRecords.stream()
                .filter(record -> record.getCreatedAt() != null && record.getCreatedAt().isAfter(weekAgo))
                .collect(Collectors.toList());
        List<VoiceRecord> older = safeRecords.stream()
                .filter(record -> record.getCreatedAt() != null && !record.getCreatedAt().isAfter(weekAgo))
                .collect(Collectors.toList());
        int due7 = dueLastDays(elderId, safePlans, 7);
        long recentTotal = recent.size();
        long olderTotal = older.size();
        double recentRate = rateOr(recent, due7, adherence);
        double olderRate = rateOr(older, Math.max(0, due14 - due7), adherence);
        double stability = 100.0 - Math.min(100.0,
                Math.abs(recentRate - olderRate) * 1.5 + fusion.nightOut7() * 10.0);

        // 五维可解释评分：每个维度给出健康分、权重、扣分贡献与判定依据
        List<Map<String, Object>> explain = new ArrayList<>();
        explain.add(explainItem("用药依从", 0.35, adherence, adherenceEvidence(snapshot)));
        explain.add(explainItem("按时服药", 0.30, timely,
                "疑似漏服 " + suspected + " 次、严重漏服 " + severe
                        + " 次（每次分别扣 8 / 15 分）"));
        explain.add(explainItem("提醒响应", 0.15, response,
                "仍有 " + pending + " 条提醒待确认（每条扣 12 分；"
                        + "转写中/审核中/失败的 " + (snapshot.inProgress() + snapshot.failed())
                        + " 条属系统侧结果未知，不计入依从率"));
        explain.add(explainItem("情绪与体征", 0.10, emotion,
                "语音不适表达 " + alert + " 次" + fusion.evidenceText()));
        explain.add(explainItem("状态稳定", 0.10, stability,
                "近 7 天依从率 " + oneDecimal(recentRate) + "%，前 7 天 " + oneDecimal(olderRate)
                        + "%，波动 " + oneDecimal(Math.abs(recentRate - olderRate)) + " 个百分点"
                        + (fusion.nightOut7() > 0 ? "；夜间外出 " + fusion.nightOut7() + " 次" : "")));

        double risk = explain.stream()
                .mapToDouble(item -> ((Number) item.get("contribution")).doubleValue())
                .sum();
        int score = (int) Math.round(Math.max(0, Math.min(100, risk)));

        // 计算式：35%×依从扣分 + 30%×及时扣分 + … = 总分
        String formulaText = explain.stream()
                .map(item -> item.get("weightPercent") + "%×" + item.get("deduction"))
                .collect(Collectors.joining(" + ")) + " = " + oneDecimal(risk);

        // 分档只在 ElderRiskIndex.band() 定义一次；这里只把档位翻译成文案与颜色
        String level = ElderRiskIndex.levelLabel(score);
        String levelColor = switch (ElderRiskIndex.band(score)) {
            case ElderRiskIndex.CRITICAL -> "#dc2626";
            case ElderRiskIndex.HIGH -> "#ea580c";
            case ElderRiskIndex.MEDIUM -> "#d97706";
            default -> "#0d9488";
        };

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
        if (fusion.heartAlerts7() > 0) {
            factors.add("心率异常 " + fusion.heartAlerts7() + " 次");
        }
        if (fusion.nightOut7() > 0) {
            factors.add("夜间外出 " + fusion.nightOut7() + " 次");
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
        Map<String, Object> forecast = forecast(elderId, safePlans, safeRecords, now, snapshot, due14, due7);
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
        // 对外一律用 null 表示「没有明确结果」：-1 会被前端当成有效值显示成「-1%」，
        // 而且 Jackson 会把 null 键整个抹掉，正好让 == null 判空生效
        stats.put("adherence", snapshot.rateOrNull());
        stats.put("due", snapshot.due());
        stats.put("known", snapshot.known());
        stats.put("unknown", snapshot.unknown());
        stats.put("denominator", snapshot.denominator());
        stats.put("hasEvidence", snapshot.hasEvidence());

        List<Map<String, Object>> radar = new ArrayList<>();
        radar.add(radarItem("用药依从", adherence));
        radar.add(radarItem("按时服药", timely));
        radar.add(radarItem("提醒响应", response));
        radar.add(radarItem("情绪与体征", emotion));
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
        item.put("trend", trend(elderId, safeRecords, safePlans));
        item.put("forecast", forecast);
        item.put("fusion", fusion.toMap());
        item.put("metricNote", "依从率 = 已确认剂次 ÷ max(应服剂次, 已知结果剂次)；"
                + "待确认/转写中/审核中/失败不计入分母。应服剂次 " + snapshot.due()
                + " 剂，已知结果 " + snapshot.known() + " 剂，结果未知 " + snapshot.unknown() + " 条。");
        return item;
    }

    /**
     * 区间依从率；无有效数据时退回整体依从率，避免把"没有数据"当成"表现良好"或"表现很差"。
     */
    private double rateOr(List<VoiceRecord> records, int due, double fallback) {
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(records, due);
        return snapshot.hasEvidence() ? snapshot.rate() : fallback;
    }

    /** 依从率维度的可解释依据：把"分母怎么来的"直接写出来，家属与评委都能复核 */
    private String adherenceEvidence(MedicationMetrics.Snapshot snapshot) {
        if (!snapshot.hasEvidence()) {
            return "近 " + WINDOW_DAYS + " 天没有可判定的服药结果（无启用计划或无已知结果），"
                    + "该维度按满分计且不扣分——这只表示「暂无证据」，不代表已经按时服药";
        }
        StringBuilder text = new StringBuilder("近 " + WINDOW_DAYS + " 天应服 " + snapshot.due()
                + " 剂、已确认 " + snapshot.confirmed() + " 剂，依从率 "
                + oneDecimal(snapshot.rate()) + "%（分母取应服剂次与已知结果剂次中的较大值 "
                + snapshot.denominator() + "）");
        if (snapshot.unknown() > 0) {
            text.append("；另有 ").append(snapshot.unknown())
                    .append(" 条结果未知（待确认/转写中/审核中/失败），不计入分母");
        }
        return text.toString();
    }

    /**
     * 多模态融合信号：手环心率异常、跌倒、夜间外出。
     * <p>
     * 以前这些数据只用于触发告警，不参与风险评估；现在作为「情绪与体征」「状态稳定」
     * 两个维度的扣分依据，并原样回传，便于前端与审计复核。
     */
    private Fusion fusion(Long elderId, LocalDateTime now) {
        if (elderId == null) {
            return Fusion.EMPTY;
        }
        LocalDateTime from = now.minusDays(7);
        int heart = 0;
        int falls = 0;
        boolean vitalsUnavailable = false;
        if (iotEventMapper != null) {
            try {
                heart = iotEventMapper.selectCount(Wrappers.<IotEvent>lambdaQuery()
                        .eq(IotEvent::getElderId, elderId)
                        .eq(IotEvent::getEventType, "heart_rate")
                        .in(IotEvent::getLevel, List.of("warning", "danger"))
                        .ge(IotEvent::getCreateTime, from)
                        // 风险指标排除演示/模拟来源（[demo] 约定标记）
                        .and(w -> w.isNull(IotEvent::getDedupeNote)
                                .or().notLike(IotEvent::getDedupeNote, IotEvent.DEMO_NOTE_PREFIX + "%"))).intValue();
                falls = iotEventMapper.selectCount(Wrappers.<IotEvent>lambdaQuery()
                        .eq(IotEvent::getElderId, elderId)
                        .eq(IotEvent::getEventType, "fall")
                        .ge(IotEvent::getCreateTime, from)
                        .and(w -> w.isNull(IotEvent::getDedupeNote)
                                .or().notLike(IotEvent::getDedupeNote, IotEvent.DEMO_NOTE_PREFIX + "%"))).intValue();
            } catch (Exception e) {
                // 不能把「查询失败」记成「没有异常」：那会把跌倒 3 次的老人算成低风险。
                // 主评分继续走，但必须留痕并告诉调用方这个维度没有证据
                vitalsUnavailable = true;
                heart = 0;
                falls = 0;
                log.warn("体征事件查询失败，风险分本次不扣体征维度 elderId={}：{}", elderId, e.getMessage());
            }
        }
        Set<LocalDate> nightDates = new HashSet<>();
        boolean locationUnavailable = false;
        if (locationPointMapper != null) {
            try {
                List<ElderLocationPoint> points = locationPointMapper.selectList(
                        Wrappers.<ElderLocationPoint>lambdaQuery()
                                .eq(ElderLocationPoint::getElderId, elderId)
                                .ge(ElderLocationPoint::getRecordTime, from)
                                // 夜间外出维度排除演示/模拟定位点
                                .and(w -> w.isNull(ElderLocationPoint::getSource)
                                        .or().ne(ElderLocationPoint::getSource,
                                                ElderLocationPoint.SOURCE_DEMO)));
                for (ElderLocationPoint point : points) {
                    if (point.getRecordTime() == null) {
                        continue;
                    }
                    int hour = point.getRecordTime().getHour();
                    if (hour >= NIGHT_START_HOUR || hour < NIGHT_END_HOUR) {
                        nightDates.add(point.getRecordTime().toLocalDate());
                    }
                }
            } catch (Exception e) {
                locationUnavailable = true;
                nightDates.clear();
                log.warn("夜间位置查询失败，风险分本次不扣夜间外出维度 elderId={}：{}", elderId, e.getMessage());
            }
        }
        return new Fusion(heart, falls, nightDates.size(), vitalsUnavailable, locationUnavailable);
    }

    /**
     * OPT-02：批量预取融合信号。
     * <p>
     * 一次聚合查询取齐心率异常/跌倒计数，一次位置查询统计夜间外出天数，替代每位老人 3 次查询。
     * 失败语义与原 {@link #fusion} 一致：查询失败时对应维度整体标记「不可用」，绝不把失败当成 0。
     *
     * @return key = elderId；入参为空或无有效 ID 时返回空 Map
     */
    public Map<Long, Fusion> prefetchFusion(Collection<Long> elderIds, LocalDateTime now) {
        List<Long> ids = elderIds == null ? List.of()
                : elderIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty() || now == null) {
            return Map.of();
        }
        LocalDateTime from = now.minusDays(7);
        Map<Long, Integer> heart = new HashMap<>();
        Map<Long, Integer> falls = new HashMap<>();
        boolean vitalsUnavailable = false;
        if (iotEventMapper != null) {
            try {
                fillCounts(iotEventMapper.selectMaps(Wrappers.<IotEvent>query()
                                .select("elder_id", "COUNT(*) AS cnt")
                                .in("elder_id", ids)
                                .eq("event_type", "heart_rate")
                                .in("level", List.of("warning", "danger"))
                                .ge("create_time", from)
                                .apply("(dedupe_note IS NULL OR dedupe_note NOT LIKE '[demo]%')")
                                .groupBy("elder_id")), heart);
                fillCounts(iotEventMapper.selectMaps(Wrappers.<IotEvent>query()
                                .select("elder_id", "COUNT(*) AS cnt")
                                .in("elder_id", ids)
                                .eq("event_type", "fall")
                                .ge("create_time", from)
                                .apply("(dedupe_note IS NULL OR dedupe_note NOT LIKE '[demo]%')")
                                .groupBy("elder_id")), falls);
            } catch (Exception e) {
                // 与单老人版一致：查询失败不能记成「没有异常」，整批标记不可用
                vitalsUnavailable = true;
                heart.clear();
                falls.clear();
                log.warn("批量体征事件查询失败，风险分本次不扣体征维度：{}", e.getMessage());
            }
        }
        Map<Long, Integer> nightOut = new HashMap<>();
        boolean locationUnavailable = false;
        if (locationPointMapper != null) {
            try {
                List<ElderLocationPoint> points = locationPointMapper.selectList(
                        Wrappers.<ElderLocationPoint>lambdaQuery()
                                .in(ElderLocationPoint::getElderId, ids)
                                .ge(ElderLocationPoint::getRecordTime, from)
                                .and(w -> w.isNull(ElderLocationPoint::getSource)
                                        .or().ne(ElderLocationPoint::getSource,
                                                ElderLocationPoint.SOURCE_DEMO)));
                Map<Long, Set<LocalDate>> nightDates = new HashMap<>();
                for (ElderLocationPoint point : points) {
                    if (point.getRecordTime() == null) {
                        continue;
                    }
                    int hour = point.getRecordTime().getHour();
                    if (hour >= NIGHT_START_HOUR || hour < NIGHT_END_HOUR) {
                        nightDates.computeIfAbsent(point.getElderId(), key -> new HashSet<>())
                                .add(point.getRecordTime().toLocalDate());
                    }
                }
                nightDates.forEach((elderId, dates) -> nightOut.put(elderId, dates.size()));
            } catch (Exception e) {
                locationUnavailable = true;
                nightOut.clear();
                log.warn("批量夜间位置查询失败，风险分本次不扣夜间外出维度：{}", e.getMessage());
            }
        }
        Map<Long, Fusion> result = new LinkedHashMap<>();
        for (Long elderId : ids) {
            result.put(elderId, new Fusion(heart.getOrDefault(elderId, 0),
                    falls.getOrDefault(elderId, 0), nightOut.getOrDefault(elderId, 0),
                    vitalsUnavailable, locationUnavailable));
        }
        return result;
    }

    /** 把 {@code selectMaps} 的聚合行（elder_id/cnt）填入目标 Map */
    private void fillCounts(List<Map<String, Object>> rows, Map<Long, Integer> target) {
        for (Map<String, Object> row : rows) {
            Object elderRaw = row.get("elder_id");
            Object cntRaw = row.get("cnt");
            if (elderRaw instanceof Number && cntRaw instanceof Number) {
                target.put(((Number) elderRaw).longValue(), ((Number) cntRaw).intValue());
            }
        }
    }

    /** 融合信号快照；不可用时各项为 0，但要把「不可用」明确说出来 */
    public record Fusion(int heartAlerts7, int falls7, int nightOut7,
                          boolean vitalsUnavailable, boolean locationUnavailable) {

        static final Fusion EMPTY = new Fusion(0, 0, 0, false, false);

        String evidenceText() {
            if (vitalsUnavailable) {
                return "（体征数据暂不可用，本次未据此扣分；不等于没有异常）";
            }
            if (heartAlerts7 == 0 && falls7 == 0) {
                return "（未接入体征数据时不扣分）";
            }
            StringBuilder text = new StringBuilder();
            if (heartAlerts7 > 0) {
                text.append("、心率异常 ").append(heartAlerts7).append(" 次（每次扣 8 分）");
            }
            if (falls7 > 0) {
                text.append("、跌倒 ").append(falls7).append(" 次（每次扣 25 分）");
            }
            return text.toString();
        }

        Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("heartAlerts7", heartAlerts7);
            data.put("falls7", falls7);
            data.put("nightOut7", nightOut7);
            data.put("vitalsUnavailable", vitalsUnavailable);
            data.put("locationUnavailable", locationUnavailable);
            data.put("sources", "iot_event + elder_location_point");
            return data;
        }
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
    private List<Map<String, Object>> trend(Long elderId, List<VoiceRecord> records,
                                            List<MedicationPlan> plans) {
        Map<LocalDate, List<VoiceRecord>> byDay = records.stream()
                .filter(record -> record.getCreatedAt() != null)
                .collect(Collectors.groupingBy(record -> record.getCreatedAt().toLocalDate()));
        List<Map<String, Object>> points = new ArrayList<>(WINDOW_DAYS);
        LocalDate today = LocalDate.now();
        // 优化点 OPT-01：原实现逐日调用 doseTaskService.dueOn(...)，一次评分会打 14 次 DB。
        // 改为循环外一次性按天批量取台账（内部只查一次 tasksBetween），再用 Map 在循环内 O(1) 取值，
        // 分母口径完全不变（仍是应服剂次），只是把 14 次查询压成 1 次。
        Map<LocalDate, DoseLedger.Due> dueByDay = (doseTaskService == null || elderId == null)
                ? Map.of()
                : doseTaskService.duePerDay(elderId, plans,
                        today.minusDays(WINDOW_DAYS - 1L), today.plusDays(1));
        for (int i = WINDOW_DAYS - 1; i >= 0; i--) {
            LocalDate day = today.minusDays(i);
            List<VoiceRecord> dayRecords = byDay.getOrDefault(day, List.of());
            // 逐日也用应服剂次做分母：这一度是按记录条数算的，
            // 于是同一个老人的趋势线和 KPI 依从率能差出二十个百分点
            int due = dueByDay.isEmpty()
                    ? DoseLedger.dueOn(plans, List.of(), day).count()
                    : dueByDay.getOrDefault(day, new DoseLedger.Due(0, 0, 0)).count();
            MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(dayRecords, due);
            long missed = snapshot.missed();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.format(DAY_FORMATTER));
            point.put("total", dayRecords.size());
            point.put("confirmed", snapshot.confirmed());
            point.put("missed", missed);
            point.put("due", due);
            // 没有明确结果的那天为 null：折线断开，不画成 0%
            Double rate = snapshot.rateOrNull();
            point.put("rate", rate == null ? null : oneDecimal(rate));
            points.add(point);
        }
        return points;
    }

    /**
     * 未来 24 小时漏服概率：本人近 14 天/近 7 天漏服率 + 严重漏服事件 + 时段修正。
     * <p>
     * 漏服率的分母与全站口径一致：{@code max(应服剂次, 已知结果剂次)}。
     * 这里曾经用 {@code records.size()} 当分母——记录条数是提醒触发的产物，
     * 含待确认(0)/转写中(1)/审核中(2)/失败(4)，既不是应服也不是已知结果：
     * 14 天应服 28 剂、只有 3 条记录时会被算成 33% 漏服率，而真实是 3.6%。
     */
    private Map<String, Object> forecast(Long elderId, List<MedicationPlan> plans,
                                         List<VoiceRecord> records, LocalDateTime now,
                                         MedicationMetrics.Snapshot snapshot, int due14, int due7) {
        // 设备事件用与训练一致的口径：近 8 天，特征内部再按每个提醒时间点截断
        List<IotEvent> iotEvents = recentIot(elderId, now.minusDays(8));
        List<MedicationPlan> safePlans = plans == null ? List.of() : plans;
        long missed14 = records.stream()
                .filter(record -> Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(record.getStatus())
                        || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(record.getStatus()))
                .count();
        LocalDateTime weekAgo = now.minusDays(7);
        List<VoiceRecord> recent = records.stream()
                .filter(record -> record.getCreatedAt() != null && record.getCreatedAt().isAfter(weekAgo))
                .collect(Collectors.toList());
        long missed7 = recent.stream()
                .filter(record -> Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(record.getStatus())
                        || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(record.getStatus()))
                .count();
        long known7 = recent.stream()
                .filter(record -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(record.getStatus())
                        || Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(record.getStatus())
                        || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(record.getStatus()))
                .count();
        boolean severe7 = recent.stream()
                .anyMatch(record -> Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(record.getStatus()));

        // 规则基线：模型不可用时的兜底概率
        int denom14 = Math.max(due14, snapshot.known());
        int denom7 = Math.max(due7, (int) known7);
        double miss14 = denom14 == 0 ? 0.10 : Math.min(0.90, missed14 * 1.0 / denom14);
        double miss7 = denom7 == 0 ? miss14 : Math.min(0.90, missed7 * 1.0 / denom7);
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
                RiskFeatures features = null;
                if (trainedModel != null) {
                    features = featureExtractor.features(records, remindAt, plan.getId(), iotEvents);
                    double predicted = riskModelService.predict(features);
                    if (predicted >= 0) {
                        probability = predicted;
                    }
                }
                doses.add(new ForecastDose(plan.getId(), plan.getMedicineName(), plan.getDosage(),
                        remindAt, probability, features));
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
            // 阈值跟随模型的校准尺度：Platt 校准后概率整体下移，固定 0.5/0.3 会把高风险误判为低风险
            double highThreshold = trainedModel != null && trainedModel.getBestThreshold() > 0
                    ? trainedModel.getBestThreshold() : 0.5;
            double midThreshold = Math.max(0.15, highThreshold * 0.6);
            item.put("level", probability >= highThreshold ? "高" : probability >= midThreshold ? "中" : "低");
            if (trainedModel != null && dose.features() != null) {
                List<Map<String, Object>> contributions = trainedModel.explain(dose.features());
                List<Map<String, Object>> top = contributions.subList(0, Math.min(3, contributions.size()));
                item.put("contributions", top);
                StringBuilder reason = new StringBuilder();
                for (Map<String, Object> contribution : top) {
                    if (reason.length() > 0) {
                        reason.append("；");
                    }
                    reason.append(contribution.get("name")).append(" ")
                            .append(contribution.get("contribution"));
                }
                item.put("explanation", reason.toString());
                // 反事实建议：把提醒提前 30 分钟后风险会怎么变，给家属一个可直接执行的动作
                Map<String, Object> counterfactual = counterfactual(records, iotEvents, dose.planId(),
                        dose.medicineName(), dose.remindAt(), dose.probability(), trainedModel);
                if (counterfactual != null) {
                    item.put("counterfactual", counterfactual);
                }
            }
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
                                LocalDateTime remindAt, double probability, RiskFeatures features) {
    }

    /**
     * 反事实建议：保持其他条件不变，把提醒时间提前 30 分钟重新推理。
     * 只有风险确实下降时才返回，避免给出无效建议。
     */
    /** 近期设备事件；表不存在或查询失败时返回空列表，等价于「无设备模态」 */
    private List<IotEvent> recentIot(Long elderId, LocalDateTime from) {
        if (iotEventMapper == null || elderId == null) {
            return List.of();
        }
        try {
            return iotEventMapper.selectList(Wrappers.<IotEvent>lambdaQuery()
                    .eq(IotEvent::getElderId, elderId)
                    .ge(IotEvent::getCreateTime, from)
                    .orderByAsc(IotEvent::getCreateTime)
                    .last("LIMIT 500"));
        } catch (Exception e) {
            log.warn("读取设备事件失败，本次预测不含设备模态：{}", e.getMessage());
            return List.of();
        }
    }

    private Map<String, Object> counterfactual(List<VoiceRecord> records, List<IotEvent> iotEvents,
                                               Long planId, String medicineName, LocalDateTime remindAt,
                                               double before, RiskModel model) {
        if (model == null || remindAt == null || before < 0.2) {
            return null;
        }
        LocalDateTime earlier = remindAt.minusMinutes(30);
        if (earlier.isBefore(LocalDateTime.now())) {
            return null;
        }
        try {
            RiskFeatures shifted = featureExtractor.features(records, earlier, planId, iotEvents);
            double after = model.predict(shifted);
            if (after < 0 || after >= before - 0.01) {
                return null;
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("action", "提前 30 分钟提醒");
            data.put("from", remindAt.format(DOSE_FORMATTER));
            data.put("to", earlier.format(DOSE_FORMATTER));
            data.put("before", Math.round(before * 100));
            data.put("after", Math.round(after * 100));
            data.put("delta", Math.round((before - after) * 100));
            data.put("text", "如果把「" + medicineName + "」的提醒从 "
                    + remindAt.format(DOSE_FORMATTER) + " 提前到 " + earlier.format(DOSE_FORMATTER)
                    + "，预计漏服概率从 " + Math.round(before * 100) + "% 降到 "
                    + Math.round(after * 100) + "%");
            return data;
        } catch (Exception e) {
            return null;
        }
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

    /**
     * 建议文案按唯一入口的四档给，不再自己写 40/20 阈值。
     * 自建阈值会让"中风险"配"存在轻度风险"这类同屏两种分级措辞，
     * 到 60 分以上又没有对应的处置强度。
     */
    private String kindTip(int score) {
        return switch (ElderRiskIndex.band(score)) {
            case ElderRiskIndex.CRITICAL ->
                    "风险很高，建议今日内电话核实，并同步社区网格员上门查看用药与身体状况。";
            case ElderRiskIndex.HIGH ->
                    "风险偏高，建议每日固定时间电话确认服药情况，并关注老人情绪变化。";
            case ElderRiskIndex.MEDIUM ->
                    "存在轻度风险，建议保持每日一次电话关怀，提醒按时服药。";
            default -> "用药情况稳定，保持每日一次电话关怀即可。";
        };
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
