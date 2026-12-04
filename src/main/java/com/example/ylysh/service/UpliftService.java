package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 优先干预名单：把"效果评估"从群体结论落到"先联系谁"。
 * <p>
 * Uplift 建模需要随机实验或充足的个体级对照，演示环境里两者都不具备，
 * 所以这里不假装做因果机器学习，而是把已有的两个量拼起来：
 * <ol>
 *   <li>个体缺口：这位老人距达标还差多少个百分点（来自统一的依从率口径）；</li>
 *   <li>群体净效应：处置流程平均能提升多少个百分点（优先取倾向得分匹配的 ATT，
 *       样本不足时退回双重差分；两者都没有就只按缺口排序）。</li>
 * </ol>
 * 预期提升取两者较小值——个体的提升既不可能超过自身缺口，也不应在缺少证据时
 * 假设高于群体平均水平。排出来的名单用于"今天先打给谁"，不作为疗效承诺。
 * <p>
 * 净效应不可用（缺对照、样本不足）时退化为"只看缺口"的排序，并在 {@code method}
 * 与 {@code caveats} 里明确写出来，不把两种口径混成同一个数字。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UpliftService {

    /** 依从率达标线：90% 以上通常视为达标，改善空间按这条线算而不是按 100% */
    private static final double TARGET_RATE = 90;
    /** 名单最多几人，够当天排班用即可 */
    private static final int MAX_ITEMS = 10;
    private static final int DEFAULT_DAYS = 14;

    private final ElderService elderService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final RiskScoringService riskScoringService;
    private final EffectAnalysisService effectAnalysisService;

    /** 应服剂次台账，可选注入：单测不建库时回退计划推算 */
    @Autowired(required = false)
    private DoseTaskService doseTaskService;

    /**
     * 应服口径与服药结果一次算齐，返回「老人 ID → 窗口快照」。
     * <p>
     * 台账可用时走 {@link DoseTaskService#snapshotPerElder}（一条 IN 查询）；
     * 未注入台账服务（单测不建库）时按计划推算，口径仍由 {@link DoseLedger} 决定。
     */
    private Map<Long, MedicationMetrics.Snapshot> snapshotsOf(List<Long> elderIds,
                                                              Map<Long, List<MedicationPlan>> plans,
                                                              Map<Long, List<VoiceRecord>> records,
                                                              LocalDate start, LocalDate endExclusive) {
        if (doseTaskService != null) {
            return doseTaskService.snapshotPerElder(elderIds,
                    id -> plans.getOrDefault(id, List.of()), start, endExclusive,
                    id -> inWindow(records.getOrDefault(id, List.of()), start, endExclusive));
        }
        Map<Long, MedicationMetrics.Snapshot> snapshots = new LinkedHashMap<>();
        for (Long elderId : elderIds) {
            int due = DoseLedger.dueBetween(plans.getOrDefault(elderId, List.of()), List.of(),
                    start, endExclusive).count();
            snapshots.put(elderId, MedicationMetrics.of(
                    inWindow(records.getOrDefault(elderId, List.of()), start, endExclusive), due));
        }
        return snapshots;
    }

    /**
     * 按统计窗口过滤记录。
     * <p>
     * 取数窗口是 {@code max(依从窗口, 风险窗口)} 天（风险分固定要 14 天），
     * 直接把它们全塞进 {@link MedicationMetrics} 会让 7 天口径的统计把 14 天的记录算成"已知结果"。
     */
    private List<VoiceRecord> inWindow(List<VoiceRecord> records, LocalDate start, LocalDate endExclusive) {
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = endExclusive.atStartOfDay();
        return records.stream()
                .filter(record -> record.getCreatedAt() != null
                        && !record.getCreatedAt().isBefore(from)
                        && record.getCreatedAt().isBefore(to))
                .toList();
    }

    /**
     * 生成优先干预名单。
     *
     * @param elderIds 统计范围（家属或社区可见的老人），为空时返回不可用说明
     * @param days     依从率统计窗口，默认 14 天，限制在 7~30 天
     */
    public Map<String, Object> priorityList(List<Long> elderIds, int days) {
        return priorityList(elderIds, days, null);
    }

    /**
     * 同上，但由调用方把已经算好的效应评估传进来。
     * <p>
     * 管理端的 {@code /effect} 既要展示全区 DiD，又要用同一份净效应给名单排名。
     * 如果不传，名单这里会再跑一遍完整评估——预警、计划、记录、台账各查一次，
     * 一次请求算两遍；更糟的是这里固定用默认 7 天窗口，
     * 与面板上 14/30 天的结论不是同一个数，「预期提升」和上面的净效应对不上。
     *
     * @param effectAnalysis {@code /effect} 的全区结果（含 {@code did} 与 {@code psm} 两块），
     *                       为空时回退为自行调用评估服务
     */
    public Map<String, Object> priorityList(List<Long> elderIds, int days,
                                            Map<String, Object> effectAnalysis) {
        int window = days <= 0 ? DEFAULT_DAYS : Math.min(30, Math.max(7, days));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", window);
        data.put("targetRate", TARGET_RATE);

        if (elderIds == null || elderIds.isEmpty()) {
            data.put("available", false);
            data.put("note", "当前账号没有绑定老人，无法生成干预名单。");
            return data;
        }

        Effect effect = effect(effectAnalysis, elderIds);
        Double gainBasis = effect.best();
        List<Map<String, Object>> items = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();

        LocalDateTime from = LocalDateTime.now().minusDays(Math.max(window, RiskScoringService.WINDOW_DAYS));
        LocalDate start = LocalDate.now().minusDays(window - 1L);
        LocalDate endExclusive = LocalDate.now().plusDays(1);
        // 全部一次取齐：逐人 getById / 查计划 / 查记录 / 查台账是每位老人 4 次往返，
        // 全区名单几十上百位老人时，这个接口会被自己拖慢
        Map<Long, Elder> elders = eldersOf(elderIds);
        Map<Long, List<MedicationPlan>> plansByElder = plansOf(elderIds);
        Map<Long, List<VoiceRecord>> recordsByElder = recordsOf(elderIds, from);
        Map<Long, MedicationMetrics.Snapshot> snapshots =
                snapshotsOf(elderIds, plansByElder, recordsByElder, start, endExclusive);

        for (Long elderId : elderIds) {
            Elder elder = elders.get(elderId);
            if (elder == null) {
                continue;
            }
            List<MedicationPlan> plans = plansByElder.getOrDefault(elderId, List.of());
            // 风险分要给足 14 天，依从率只认本期窗口，两份记录各用各的
            List<VoiceRecord> wider = recordsByElder.getOrDefault(elderId, List.of());
            MedicationMetrics.Snapshot snapshot = snapshots.get(elderId);
            if (snapshot == null) {
                snapshot = MedicationMetrics.of(inWindow(wider, start, endExclusive), 0);
            }
            int due = snapshot.due();
            // 只有「应服」没有「结果」时算不出行为：0% 可能是数据没跑，也可能是真的没吃，
            // 因此这类老人先排除，提示社区补齐确认，而不是直接排进名单
            if (!snapshot.hasEvidence() || snapshot.known() == 0) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("elderId", elderId);
                one.put("elderName", elder.getName());
                one.put("reason", due <= 0 ? "没有启用的用药计划" : "窗口内没有任何服药结果，需先补确认");
                skipped.add(one);
                continue;
            }

            double adherence = snapshot.roundedRate();
            double gap = Math.max(0, round(TARGET_RATE - adherence));
            if (gap <= 0) {
                // 已达标的人不需要干预，列进名单只会挤掉真正需要的人
                continue;
            }

            Map<String, Object> risk = riskScoringService.analyze(elderId, elder.getName(), wider, plans);
            int riskScore = risk.get("score") instanceof Number number ? number.intValue() : 0;

            Double expectedGain = gainBasis != null ? Math.min(gap, round(gainBasis)) : null;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", elderId);
            item.put("elderName", elder.getName());
            item.put("age", elder.getAge());
            item.put("adherence", adherence);
            item.put("gap", gap);
            item.put("expectedGain", expectedGain);
            item.put("riskScore", riskScore);
            item.put("riskLevel", risk.get("level"));
            item.put("due", snapshot.due());
            item.put("confirmed", snapshot.confirmed());
            item.put("suspected", snapshot.suspected());
            item.put("severe", snapshot.severe());
            item.put("reason", reason(elder.getName(), adherence, gap, expectedGain, snapshot));
            items.add(item);
        }

        // 有净效应时按预期提升排序，否则按缺口排序；同分时风险分高的先联系
        Comparator<Map<String, Object>> order = Comparator
                .comparingDouble((Map<String, Object> item) -> item.get("expectedGain") == null ? -1
                        : ((Number) item.get("expectedGain")).doubleValue()).reversed()
                .thenComparing(Comparator.comparingDouble(
                        (Map<String, Object> item) -> ((Number) item.get("gap")).doubleValue()).reversed())
                .thenComparing(Comparator.comparingInt(
                        (Map<String, Object> item) -> ((Number) item.get("riskScore")).intValue()).reversed());
        items.sort(order);

        List<Map<String, Object>> top = items.size() > MAX_ITEMS ? items.subList(0, MAX_ITEMS) : items;
        // 名次在截断之后再编号，避免前端看到 11、12 却只有 10 条
        for (int i = 0; i < top.size(); i++) {
            top.get(i).put("rank", i + 1);
        }

        boolean effectBased = gainBasis != null;
        data.put("available", !top.isEmpty());
        data.put("method", effectBased ? ("psm".equals(effect.source()) ? "psm_att" : "did_gap") : "gap_only");
        data.put("methodText", effectBased
                ? (("psm".equals(effect.source())
                        ? "预期提升 = min(自身缺口, 倾向得分匹配估计的净效应 ATT)"
                        : "预期提升 = min(自身缺口, 处置流程净效应)") + "，按预期提升排序")
                : "缺少可用对照，仅按依从缺口排序（不是效果预测）");
        data.put("netEffect", gainBasis);
        data.put("effectSource", effectBased ? effect.source() : null);
        data.put("psmAtt", effect.psmAtt());
        data.put("didEffect", effect.didEffect());
        if (effect.note() != null) {
            data.put("effectNote", effect.note());
        }
        data.put("candidateCount", items.size());
        data.put("items", top);
        data.put("skipped", skipped);
        data.put("caveats", caveats(effectBased, effect.source()));
        if (top.isEmpty()) {
            data.put("note", "当前没有需要优先干预的老人：窗口内有证据的老人均已达到 "
                    + (int) TARGET_RATE + "% 依从率，或缺少可判定的服药记录。");
        }
        return data;
    }

    /**
     * 读数：按 ID 批量取老人档案。抽成受保护方法，便于单测按老人注入数据，
     * 不必让 mock 去猜 MyBatis-Plus 的 wrapper 参数。
     */
    protected Map<Long, Elder> eldersOf(Collection<Long> elderIds) {
        Map<Long, Elder> elders = new LinkedHashMap<>();
        if (elderIds == null || elderIds.isEmpty()) {
            return elders;
        }
        List<Elder> found = elderService.listByIds(elderIds);
        if (found == null) {
            return elders;
        }
        for (Elder elder : found) {
            if (elder != null && elder.getId() != null) {
                elders.put(elder.getId(), elder);
            }
        }
        return elders;
    }

    /** 读数：一批老人启用中的用药计划，一次 IN 查询后按老人分组 */
    protected Map<Long, List<MedicationPlan>> plansOf(Collection<Long> elderIds) {
        if (elderIds == null || elderIds.isEmpty()) {
            return Map.of();
        }
        return medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                        .in(MedicationPlan::getElderId, elderIds)
                        .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED))
                .stream().collect(Collectors.groupingBy(MedicationPlan::getElderId));
    }

    /** 读数：一批老人在 from 之后的服药记录，一次 IN 查询后按老人分组 */
    protected Map<Long, List<VoiceRecord>> recordsOf(Collection<Long> elderIds, LocalDateTime from) {
        if (elderIds == null || elderIds.isEmpty()) {
            return Map.of();
        }
        return voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                        .in(VoiceRecord::getElderId, elderIds)
                        .ge(VoiceRecord::getCreatedAt, from))
                .stream().collect(Collectors.groupingBy(VoiceRecord::getElderId));
    }

    /**
     * 取群体效应作为"预期提升"的上限。
     * <p>
     * 优先用倾向得分匹配的 ATT：它按年龄、干预前依从率、应服剂次、漏服次数把可比个体配成对，
     * 比直接相减的 DiD 更接近"同样的人被干预会怎样"。PSM 样本不足时退回 DiD 净效应，
     * 两者都不可用才退化为"只看缺口"，并在 {@code effectSource} 里标明用的是哪一套。
     */
    private Effect effect(Map<String, Object> precomputed, List<Long> elderIds) {
        if (precomputed != null && !precomputed.isEmpty()) {
            Effect shared = readEffect(precomputed);
            // 传进来的这份评估可能整体不可用（样本不够），这时 effectSource 会是 none，
            // 但仍比再查一遍库有价值：结论与面板同源，不用两套口径各说各话
            return shared;
        }
        try {
            return readEffect(effectAnalysisService.did(elderIds));
        } catch (Exception e) {
            log.warn("优先干预名单取效果评估失败，退化为缺口排序：{}", e.getMessage());
            return new Effect(null, null, "none", "效果评估调用失败：" + e.getMessage());
        }
    }

    /** 从一份效应评估结果里取净效应：PSM ATT 优先，退回 DiD，都没有就退化为缺口排序 */
    private Effect readEffect(Map<String, Object> analysis) {
        Double psmAtt = positive(analysis.get("psm"), "att");
        Double didEffect = null;
        Object estimate = analysis.get("did");
        if (estimate instanceof Map<?, ?> map
                && Boolean.TRUE.equals(map.get("available"))
                && Boolean.TRUE.equals(map.get("enoughSamples"))
                && map.get("absolute") instanceof Number number) {
            double value = number.doubleValue();
            didEffect = value > 0 ? value : null;
        }
        if (psmAtt != null) {
            return new Effect(psmAtt, didEffect, "psm", "净效应取自倾向得分匹配（1:1 最近邻 + 平衡性检验）");
        }
        if (didEffect != null) {
            return new Effect(null, didEffect, "did", "倾向得分匹配样本不足，净效应退回双重差分");
        }
        return new Effect(null, null, "none", "两种效应估计都不可用，名单只按缺口排序");
    }

    /** 从 PSM/DiD 结果块里取一个为正的数值，不可用或非正时返回 null */
    private Double positive(Object block, String key) {
        if (!(block instanceof Map<?, ?> map) || !Boolean.TRUE.equals(map.get("available"))) {
            return null;
        }
        if (!(map.get(key) instanceof Number number)) {
            return null;
        }
        double value = number.doubleValue();
        return value > 0 ? value : null;
    }

    /** 群体效应：psmAtt / didEffect 两者最多一个非空，source 说明取自哪一套 */
    private record Effect(Double psmAtt, Double didEffect, String source, String note) {
        Double best() {
            return psmAtt != null ? psmAtt : didEffect;
        }
    }

    private String reason(String name, double adherence, double gap, Double expectedGain,
                          MedicationMetrics.Snapshot snapshot) {
        StringBuilder reason = new StringBuilder()
                .append("近 ").append(snapshot.due()).append(" 剂应服中已确认 ")
                .append(snapshot.confirmed()).append(" 剂，依从率 ")
                .append(adherence).append("%，距达标线还有 ").append(gap).append(" 个百分点");
        if (snapshot.severe() + snapshot.suspected() > 0) {
            reason.append("（疑似漏服 ").append(snapshot.suspected())
                    .append(" 次、严重漏服 ").append(snapshot.severe()).append(" 次）");
        }
        reason.append("。");
        if (expectedGain != null) {
            reason.append("按处置流程平均净效应估计可提升约 ").append(expectedGain).append(" 个百分点");
            reason.append(gap < expectedGain ? "（受自身缺口限制），" : "，");
        }
        reason.append("建议今天先联系 ").append(name).append(" 的家属核对用药。");
        return reason.toString();
    }

    private List<String> caveats(boolean effectBased, String source) {
        List<String> caveats = new ArrayList<>();
        caveats.add("名单是观察性推断，不是个体因果：个体对处置流程的反应可能差异很大。");
        if (effectBased && "psm".equals(source)) {
            caveats.add("净效应来自倾向得分匹配（ATT）：已按年龄、干预前依从率、应服剂次、漏服次数平衡两组，"
                    + "但照护能力、经济状况等未观测因素无法校正。");
        } else if (effectBased) {
            caveats.add("净效应来自群体双重差分，对照组为「家属选择忽略」的预警，存在选择偏倚。");
        } else {
            caveats.add("当前没有足够对照样本，名单只按改善空间排序，不代表干预一定有效。");
        }
        caveats.add("依从率按应服剂次计算；窗口内没有证据的老人不会进入名单，需先补上服药确认。");
        return caveats;
    }

    private double round(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
