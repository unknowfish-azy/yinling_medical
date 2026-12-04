package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.depth.CausalRobustness;
import com.example.ylysh.depth.KnowledgeReasoner;
import com.example.ylysh.depth.ResourceAllocator;
import com.example.ylysh.depth.UncertaintyQuantifier;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.kg.CareKnowledgeGraph;
import com.example.ylysh.ml.RiskModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 四个"做深"能力的装配层。
 * <p>
 * 纯算法分别在 {@link UncertaintyQuantifier}、{@link CausalRobustness}、
 * {@link ResourceAllocator}、{@link KnowledgeReasoner}；本类只负责取数与拼装，
 * 不重算口径：
 * <ul>
 *   <li>依从率与剂次一律走 {@link MedicationMetrics} / {@link DoseTaskService}；</li>
 *   <li>干预效应一律走 {@link EffectAnalysisService} 的 DiD，不另算一套；</li>
 *   <li>优先名单的收益来自 {@link UpliftService}，本类不臆测收益；</li>
 *   <li>知识图谱由 {@link CareKnowledgeGraph#build} 构建，不另拼边。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DepthService {

    /** 一次上门默认占用分钟数，可由调用方覆盖 */
    public static final int DEFAULT_VISIT_MINUTES = 20;
    /** 单次分配最多纳入的候选数，避免前端一次渲染过多 */
    private static final int MAX_ALLOCATION_ITEMS = 50;

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ElderService elderService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final RiskScoringService riskScoringService;
    private final EffectAnalysisService effectAnalysisService;
    private final UpliftService upliftService;
    private final DrugKnowledgeService drugKnowledgeService;
    private final DrugInteractionService drugInteractionService;
    private final RiskModelService riskModelService;

    @Autowired(required = false)
    private DoseTaskService doseTaskService;

    // ---------------------------------------------------------------------
    // 1. 不确定性量化
    // ---------------------------------------------------------------------

    /**
     * 逐个老人给出风险分区间与弃权建议。按"区间宽度"降序，最不确定的排前面——
     * 这正是最需要补数据的对象。
     */
    public Map<String, Object> uncertainty(List<Long> elderIds) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("method", "Wilson 区间 + 证据量/特征覆盖/校准误差折算的风险区间");
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));

        if (elderIds == null || elderIds.isEmpty()) {
            data.put("available", false);
            data.put("note", "当前账号还没有绑定老人，无法评估不确定性。");
            data.put("items", List.of());
            return data;
        }

        RiskModel model = riskModelService.current().orElse(null);
        boolean featuresComplete = true;
        double ece = 0;
        double threshold = UncertaintyQuantifier.DEFAULT_THRESHOLD;
        if (model != null) {
            Map<String, Object> coverage = model.featureCoverage();
            featuresComplete = Boolean.TRUE.equals(coverage.get("complete"));
            if (model.getCalibration() != null) {
                ece = model.getCalibration().getEceAfter();
            }
            if (model.getThreshold() > 0) {
                threshold = model.getThreshold();
            }
        }

        List<Map<String, Object>> items = new ArrayList<>();
        LocalDateTime from = LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS);
        for (Long elderId : elderIds) {
            Elder elder = elderService.getById(elderId);
            if (elder == null) {
                continue;
            }
            List<MedicationPlan> plans = plansOf(elderId);
            List<VoiceRecord> records = recordsOf(elderId, from);
            int due = dueLastDays(elderId, plans, RiskScoringService.WINDOW_DAYS);
            MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(records, due);
            Map<String, Object> risk = riskScoringService.analyze(
                    elderId, elder.getName(), records, plans);
            double point = risk.get("score") instanceof Number number ? number.doubleValue() / 100.0 : 0;

            UncertaintyQuantifier.Assessment assessment = UncertaintyQuantifier.assess(
                    point, threshold, (int) snapshot.known(), (int) snapshot.confirmed(),
                    featuresComplete, ece);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", elderId);
            item.put("elderName", elder.getName());
            item.put("riskScore", risk.get("score"));
            item.put("riskLevel", risk.get("level"));
            item.put("known", snapshot.known());
            item.put("confirmed", snapshot.confirmed());
            item.putAll(assessment.toMap());
            item.put("threshold", round(threshold, 2));
            items.add(item);
        }

        items.sort(Comparator.comparingDouble((Map<String, Object> item) ->
                ((Number) item.get("width")).doubleValue()).reversed());

        long abstained = items.stream().filter(item -> Boolean.TRUE.equals(item.get("abstain"))).count();
        data.put("threshold", round(threshold, 2));
        data.put("featuresComplete", featuresComplete);
        data.put("calibrationEce", round(ece, 3));
        data.put("available", !items.isEmpty());
        data.put("abstained", abstained);
        data.put("items", items);
        data.put("summary", items.isEmpty() ? "没有可评估的老人。"
                : "共评估 " + items.size() + " 位，其中 " + abstained
                + " 位证据不足或区间跨过阈值，系统对这部分明确弃权，而不是给一个看起来很确定的数字。");
        return data;
    }

    // ---------------------------------------------------------------------
    // 2. 因果稳健性
    // ---------------------------------------------------------------------

    /**
     * 在现有 DiD 结论上补一层稳健性：E-value、显著性、可选的负对照。
     *
     * @param ncEffect 负对照效应，未知传 null
     * @param ncSe     负对照标准误，未知传 null
     */
    public Map<String, Object> causal(List<Long> elderIds, int windowDays,
                                      Double ncEffect, Double ncSe) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));

        Map<String, Object> did = effectAnalysisService.did(elderIds,
                windowDays > 0 ? windowDays : EffectAnalysisService.DEFAULT_WINDOW_DAYS);
        data.put("did", did);

        if (elderIds == null || elderIds.isEmpty()) {
            data.put("available", false);
            data.put("note", "当前账号还没有绑定老人，无法做稳健性检验。");
            return data;
        }

        Object nested = did.get("did");
        if (!(nested instanceof Map<?, ?> estimate)) {
            data.put("available", false);
            data.put("note", "干预效应暂不可用，先补齐对照样本再做稳健性检验。");
            return data;
        }
        if (!Boolean.TRUE.equals(estimate.get("available"))) {
            Object note = estimate.get("note");
            data.put("available", false);
            data.put("note", note == null ? "干预效应暂不可用。" : String.valueOf(note));
            return data;
        }

        double effect = number(estimate.get("absolute"));
        double se = number(estimate.get("stdError"));
        double sd = deltaSd(did.get("samples"));

        CausalRobustness.Assessment assessment = CausalRobustness.assess(effect, se, sd, ncEffect, ncSe);

        data.put("available", true);
        data.put("effect", round(effect, 1));
        data.put("stdError", round(se, 2));
        data.put("deltaSd", round(sd, 2));
        data.putAll(assessment.toMap());
        data.put("summary", assessment.text());
        return data;
    }

    /** 由逐人干预前后差值估计结局标准差；样本不足返回 0，宁可不出 E-value 也不编一个 */
    private double deltaSd(Object samples) {
        if (!(samples instanceof List<?> list)) {
            return 0;
        }
        List<Double> deltas = new ArrayList<>();
        for (Object one : list) {
            if (one instanceof Map<?, ?> map && map.get("delta") instanceof Number number) {
                deltas.add(number.doubleValue());
            }
        }
        if (deltas.size() < 2) {
            return 0;
        }
        double mean = deltas.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        double variance = deltas.stream()
                .mapToDouble(value -> (value - mean) * (value - mean)).sum() / (deltas.size() - 1);
        return Math.sqrt(variance);
    }

    // ---------------------------------------------------------------------
    // 3. 最优资源分配
    // ---------------------------------------------------------------------

    /**
     * 在给定人力上限下求总收益最大的分配方案，并与"按风险排序"对照。
     *
     * @param capacityMinutes 总可用分钟数
     * @param visitMinutes    单次上门分钟数，非正数回退默认值
     */
    public Map<String, Object> allocation(List<Long> elderIds, int capacityMinutes, int visitMinutes) {
        Map<String, Object> data = new LinkedHashMap<>();
        int cost = visitMinutes > 0 ? visitMinutes : DEFAULT_VISIT_MINUTES;
        data.put("visitMinutes", cost);
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));

        if (elderIds == null || elderIds.isEmpty()) {
            data.put("available", false);
            data.put("note", "当前账号还没有绑定老人，无法生成分配方案。");
            return data;
        }

        Map<String, Object> priority = upliftService.priorityList(elderIds, 14);
        data.put("source", priority.get("method"));
        data.put("sourceText", priority.get("methodText"));

        List<ResourceAllocator.Candidate> candidates = new ArrayList<>();
        Object rawItems = priority.get("items");
        if (rawItems instanceof List<?> list) {
            for (Object one : list) {
                if (!(one instanceof Map<?, ?> item)) {
                    continue;
                }
                long id = (long) number(item.get("elderId"));
                Object rawName = item.get("elderName");
                String name = rawName == null ? "老人" + id : String.valueOf(rawName);
                double gain = gainOf(item);
                double risk = number(item.get("riskScore")) / 100.0;
                candidates.add(new ResourceAllocator.Candidate(id, name, gain, cost, risk));
                if (candidates.size() >= MAX_ALLOCATION_ITEMS) {
                    break;
                }
            }
        }

        // 求解器按"分钟"累加成本（takeByOrder / knapsack 都是 used + cost <= capacity），
        // 所以传进去的必须是分钟数。之前这里折算成"人次"再传，18 人次装不下 20 分钟的一次上门，
        // 任何参数下都返回 0 覆盖——"人次"只用于展示容量，不能当容量本身。
        int capacity = Math.max(0, capacityMinutes);
        int slots = cost > 0 ? capacity / cost : 0;
        ResourceAllocator.Result result = ResourceAllocator.allocate(candidates, capacity);

        data.put("capacityMinutes", capacity);
        data.put("capacitySlots", slots);
        data.putAll(result.toMap());
        data.put("available", !candidates.isEmpty() && slots > 0);
        if (candidates.isEmpty()) {
            data.put("note", "当前没有需要干预且可估计收益的老人，暂不生成分配方案。");
        } else if (slots <= 0) {
            data.put("note", "可用人力不足一次上门，无法覆盖任何一位老人。");
        }
        return data;
    }

    /** 预期收益优先取 Uplift 的 expectedGain；缺失时退回依从缺口，并标明不是效果预测 */
    private double gainOf(Map<?, ?> item) {
        if (item.get("expectedGain") instanceof Number number) {
            return Math.max(0, number.doubleValue());
        }
        return Math.max(0, number(item.get("gap")));
    }

    // ---------------------------------------------------------------------
    // 4. 知识多跳推理
    // ---------------------------------------------------------------------

    /**
     * 对某位老人的在服药物做多跳推理与冲突检测。
     */
    public Map<String, Object> knowledge(Long elderId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));

        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            data.put("available", false);
            data.put("note", "老人不存在或已解绑。");
            return data;
        }
        List<MedicationPlan> plans = plansOf(elderId);
        List<String> names = plans.stream()
                .map(MedicationPlan::getMedicineName)
                .filter(name -> name != null && !name.isBlank())
                .distinct()
                .toList();

        data.put("elderId", elderId);
        data.put("elderName", elder.getName());
        data.put("medicines", names);

        if (names.isEmpty()) {
            data.put("available", false);
            data.put("note", "该老人当前没有启用的用药计划，暂无可推理的药物。");
            return data;
        }

        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(
                drugKnowledgeService.all(), drugInteractionService.rules(), 0);
        KnowledgeReasoner.Result result = KnowledgeReasoner.reason(graph, names);

        data.put("available", true);
        data.put("graphNodes", graph.nodes().size());
        data.put("graphEdges", graph.edges().size());
        data.putAll(result.toMap());
        data.put("summary", result.text());
        return data;
    }

    // ---------------------------------------------------------------------
    // 读数辅助：口径统一走 DoseLedger / MedicationMetrics
    // ---------------------------------------------------------------------

    private List<MedicationPlan> plansOf(Long elderId) {
        return medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
    }

    private List<VoiceRecord> recordsOf(Long elderId, LocalDateTime from) {
        return voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, from));
    }

    private int dueLastDays(Long elderId, List<MedicationPlan> plans, int days) {
        if (doseTaskService == null) {
            return DoseLedger.dueLastDays(plans, List.of(), days).count();
        }
        return doseTaskService.dueLastDays(elderId, plans, days).count();
    }

    private static double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private static double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}
