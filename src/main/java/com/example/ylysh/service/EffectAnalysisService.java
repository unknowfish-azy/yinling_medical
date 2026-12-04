package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.AgentAlert;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.AgentAlertMapper;
import com.example.ylysh.mapper.ElderMapper;
import com.example.ylysh.mapper.MedicationPlanMapper;
import com.example.ylysh.mapper.VoiceRecordMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 干预效果评估（双重差分，Difference-in-Differences）。
 * <p>
 * 为什么需要它：现在看板上的「依从率提升」只是前后对比，时间本身就会带来变化
 * （季节、家属关注度、用药方案调整），单一前后对比无法回答"是不是系统起的作用"。
 * <p>
 * 这里用主动巡检预警做一次准自然实验：
 * <ul>
 *   <li>干预组：被家属确认并转成社区工单的预警（{@code status=1}）</li>
 *   <li>对照组：同期被家属忽略的预警（{@code status=2}）——同样被系统发现、同样收到提醒，
 *       只是没走进处置流程，因此可以作为"如果不干预会怎样"的近似</li>
 * </ul>
 * 双重差分 = (干预组后-前) - (对照组后-前)，把共同的时间趋势扣掉，
 * 剩下的才是处置流程本身的净效应。同时给出基于 Welch 标准误的近似 95% 置信区间，
 * 样本不足时明确提示"仅供参考"，不把 2 位老人的差异包装成结论。
 * <p>
 * 同时输出<b>倾向得分匹配（{@link PropensityMatcher}）</b>作为第二口径：DiD 只能扣掉共同时间趋势，
 * 扣不掉"两组人本来就不一样"（风险低的老人更容易被忽略）。PSM 用年龄、干预前依从率、应服剂次、
 * 漏服次数拟合倾向得分，只在得分接近的人之间比较，并输出匹配前后的标准化均值差（SMD）自证平衡性。
 * 两个估计并列展示，不取平均、不互相替代；PSM 不可用时明确说明样本不足，而不是悄悄退回 DiD。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EffectAnalysisService {

    /** agent_alert.status：1-已转工单（干预组） */
    private static final int ALERT_CONVERTED = 1;
    /** agent_alert.status：2-已忽略（对照组） */
    private static final int ALERT_DISMISSED = 2;
    /** 前后窗口默认天数 */
    public static final int DEFAULT_WINDOW_DAYS = 7;
    /** 每组最少老人数，低于此值不出结论 */
    private static final int MIN_ARM_ELDERS = 3;
    /** 正态近似 95% 分位 */
    private static final double Z_95 = 1.96;

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AgentAlertMapper alertMapper;
    private final VoiceRecordMapper voiceRecordMapper;
    private final MedicationPlanMapper planMapper;

    /** 应服剂次台账，可选注入：单测不建库时回退计划推算 */
    @Autowired(required = false)
    private DoseTaskService doseTaskService;

    /** 老人档案（只用于取年龄作为 PSM 协变量），可选注入：单测不建库时按 0 处理 */
    @Autowired(required = false)
    private ElderMapper elderMapper;

    /** 应服剂次：台账优先，缺失回退当前计划推算（口径见 DoseLedger） */
    private int dueBetween(List<MedicationPlan> plans, List<DoseTask> tasks,
                           LocalDate start, LocalDate endExclusive) {
        return DoseLedger.dueBetween(plans, tasks, start, endExclusive).count();
    }

    /**
     * 计算双重差分效应。
     *
     * @param elderIds  统计范围（家属绑定的老人），为空时返回不可用说明
     * @param windowDays 干预前后各取多少天，非正数回退为默认 7 天
     */
    public Map<String, Object> did(List<Long> elderIds, int windowDays) {
        return assess(elderIds, windowDays > 0 ? windowDays : DEFAULT_WINDOW_DAYS).data();
    }

    /**
     * 全区评估 + 分组分层，<b>只算一次</b>。
     * <p>
     * 管理端按社区分层时如果每个社区各调一次 {@link #did}，等于把预警、计划、记录、台账
     * 各查 N 遍，社区越多越慢；而且各社区的时间参数、样本筛选各自算一遍，
     * 分社区的数字之和未必等于全区那个数。这里先按全区算一份样本，再按分组切分重算均值，
     * 分组的净效应与总结论同源。
     *
     * @param groupOf 老人 ID → 分组名（如社区）；为空时只返回全区结果
     * @return {@code global} 全区结果（与 {@link #did} 同结构）、{@code groups} 分组名 → 分组结论
     */
    public Map<String, Object> didWithGroups(List<Long> elderIds, int windowDays,
                                             Map<Long, String> groupOf) {
        int days = windowDays > 0 ? windowDays : DEFAULT_WINDOW_DAYS;
        Assess assess = assess(elderIds, days);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("global", assess.data());
        result.put("groups", groups(assess, groupOf));
        return result;
    }

    /** 把一次全区评估的样本按分组切开，逐组用同一套估计重算 */
    private Map<String, Map<String, Object>> groups(Assess assess, Map<Long, String> groupOf) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        if (groupOf == null || groupOf.isEmpty()) {
            return result;
        }
        // 分组顺序按调用方给的顺序（社区是有序的），不按样本出现顺序，否则表里会跳来跳去
        Map<String, List<Map<String, Object>>> samplesByGroup = new LinkedHashMap<>();
        for (String group : new LinkedHashSet<>(groupOf.values())) {
            samplesByGroup.put(group, new ArrayList<>());
        }
        for (Map<String, Object> sample : assess.samples()) {
            Long elderId = idOf(sample);
            if (elderId == null) {
                continue;
            }
            String group = groupOf.get(elderId);
            if (group != null) {
                samplesByGroup.get(group).add(sample);
            }
        }
        samplesByGroup.forEach((group, samples) -> {
            List<Map<String, Object>> treated = byArm(samples, "intervention");
            List<Map<String, Object>> control = byArm(samples, "control");
            Map<String, Object> estimate = estimate(deltas(treated), deltas(control));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("interventionSamples", treated.size());
            item.put("controlSamples", control.size());
            item.put("didAvailable", estimate.get("available"));
            item.put("didAbsolute", estimate.get("absolute"));
            item.put("didSignificant", estimate.get("significant"));
            item.put("enoughSamples", estimate.get("enoughSamples"));
            item.put("note", estimate.get("note"));
            // 分组 PSM 用同一批协变量重新匹配：它是纯计算，不再查库
            Map<String, Object> psm = psm(samples, assess.covariates());
            item.put("psmAvailable", psm.get("available"));
            item.put("psmAtt", psm.get("att"));
            result.put(group, item);
        });
        return result;
    }

    private List<Map<String, Object>> byArm(List<Map<String, Object>> samples, String arm) {
        return samples.stream().filter(item -> arm.equals(item.get("arm"))).toList();
    }

    private Long idOf(Map<String, Object> sample) {
        return sample.get("elderId") instanceof Number number ? number.longValue() : null;
    }

    /** 一次评估的全部中间结果：对外是 {@code data}，对内还要样本与协变量给分组复用 */
    private record Assess(Map<String, Object> data, List<Map<String, Object>> samples,
                          Map<Long, double[]> covariates) {
    }

    private Assess assess(List<Long> elderIds, int days) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", days);
        data.put("method", "双重差分（DiD）：干预组=转工单预警，对照组=同期被忽略预警");
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));

        if (elderIds == null || elderIds.isEmpty()) {
            return new Assess(unavailable(data, "当前账号还没有绑定老人，无法评估干预效果"), List.of(), Map.of());
        }

        LocalDateTime now = LocalDateTime.now();
        // 只取"干预后窗口已经走完"的预警，避免把随访不全的样本算进来
        LocalDateTime latest = now.minusDays(days);
        LocalDateTime earliest = now.minusDays(days * 6L);
        List<AgentAlert> alerts = alertMapper.selectList(Wrappers.<AgentAlert>lambdaQuery()
                .in(AgentAlert::getElderId, elderIds)
                .in(AgentAlert::getStatus, ALERT_CONVERTED, ALERT_DISMISSED)
                .ge(AgentAlert::getCreatedAt, earliest)
                .le(AgentAlert::getCreatedAt, latest)
                .orderByAsc(AgentAlert::getCreatedAt));
        if (alerts.isEmpty()) {
            return new Assess(unavailable(data, "近 " + days * 6 + " 天内没有已处置的主动巡检预警，暂无法做对照分析"),
                    List.of(), Map.of());
        }

        // 同一老人可能在多个预警里反复出现，只取每组最早的一条，避免一个人的多次事件主导结论
        Map<String, AgentAlert> firstPerElder = new LinkedHashMap<>();
        for (AgentAlert alert : alerts) {
            if (alert.getElderId() == null || alert.getCreatedAt() == null) {
                continue;
            }
            String arm = armOf(alert.getStatus());
            firstPerElder.putIfAbsent(arm + ":" + alert.getElderId(), alert);
        }

        Set<Long> involved = new LinkedHashSet<>();
        for (AgentAlert alert : firstPerElder.values()) {
            involved.add(alert.getElderId());
        }
        Map<Long, List<MedicationPlan>> plansByElder = loadPlans(involved);
        // 记录窗口必须盖住「最老那条预警的干预前窗口」：预警可回溯 6×days，前窗再往前 days，
        // 共 7×days。原来只取 4×days，最老那批样本的前窗只剩零头记录，
        // 而分母仍按完整窗口算应服，依从率被系统性低估（越老的样本越难看）
        Map<Long, List<VoiceRecord>> recordsByElder = loadRecords(involved, earliest.minusDays(days));
        // 台账按并集范围一次捞齐（锚点日因人而异，不能按单一窗口取）；年龄同理一次批量取，
        // 别再在循环里 selectById —— 那是一位老人一次往返，样本一多就把接口拖成 N+1
        Map<Long, List<DoseTask>> tasksByElder = loadTasks(involved,
                earliest.toLocalDate().minusDays(days), now.toLocalDate().plusDays(1));
        Map<Long, Integer> ages = loadAges(involved);

        List<Map<String, Object>> treatedSamples = new ArrayList<>();
        List<Map<String, Object>> controlSamples = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        // PSM 协变量：年龄 / 干预前依从率 / 应服剂次 / 漏服次数，按老人收集
        Map<Long, double[]> covariates = new LinkedHashMap<>();
        for (Map.Entry<String, AgentAlert> entry : firstPerElder.entrySet()) {
            AgentAlert alert = entry.getValue();
            String arm = armOf(alert.getStatus());
            LocalDate anchor = alert.getCreatedAt().toLocalDate();
            LocalDate preStart = anchor.minusDays(days);
            LocalDate postEnd = anchor.plusDays(days);
            WindowRate pre = windowRate(plansByElder.get(alert.getElderId()),
                    tasksByElder.get(alert.getElderId()),
                    recordsByElder.get(alert.getElderId()), preStart, anchor);
            WindowRate post = windowRate(plansByElder.get(alert.getElderId()),
                    tasksByElder.get(alert.getElderId()),
                    recordsByElder.get(alert.getElderId()), anchor, postEnd);
            if (!pre.valid() || !post.valid()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("elderId", alert.getElderId());
                item.put("elderName", alert.getElderName());
                item.put("arm", arm);
                item.put("reason", "干预前或干预后窗口没有任何有效服药记录/应服计划，无法计算依从率");
                skipped.add(item);
                continue;
            }
            if (!covariates.containsKey(alert.getElderId())) {
                covariates.put(alert.getElderId(), new double[]{
                        ages.getOrDefault(alert.getElderId(), 0), pre.rate(), pre.due(), pre.missed()});
            }
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("elderId", alert.getElderId());
            sample.put("elderName", alert.getElderName());
            sample.put("arm", arm);
            sample.put("anchorDate", anchor.toString());
            sample.put("preRate", round(pre.rate(), 1));
            sample.put("postRate", round(post.rate(), 1));
            sample.put("delta", round(post.rate() - pre.rate(), 1));
            ("intervention".equals(arm) ? treatedSamples : controlSamples).add(sample);
        }

        Map<String, Object> intervention = armSummary(treatedSamples);
        Map<String, Object> control = armSummary(controlSamples);
        Map<String, Object> arms = new LinkedHashMap<>();
        arms.put("intervention", intervention);
        arms.put("control", control);

        List<Double> treatedDeltas = deltas(treatedSamples);
        List<Double> controlDeltas = deltas(controlSamples);
        Map<String, Object> estimate = estimate(treatedDeltas, controlDeltas);
        boolean enough = Boolean.TRUE.equals(estimate.get("enoughSamples"));

        data.put("available", true);
        data.put("arms", arms);
        data.put("did", estimate);
        List<Map<String, Object>> allSamples = concat(treatedSamples, controlSamples);
        data.put("samples", allSamples);
        // 第二口径：倾向得分匹配。DiD 扣得掉时间趋势但扣不掉"两组人本来就不一样"，
        // PSM 用协变量把可比的人配成对，两个估计并列展示，谁也不替谁下结论
        data.put("psm", psm(allSamples, covariates));
        data.put("skipped", skipped);
        data.put("caveats", caveats(arms, enough));
        return new Assess(data, allSamples, covariates);
    }

    /**
     * DiD 估计：均值差 + Welch 标准误 + 95% 区间。
     * <p>
     * 抽成独立方法是为了让「全区」与「分社区」走同一段算术——两边各写一份，
     * 迟早会出现同一个指标两种算法的老问题。
     */
    private Map<String, Object> estimate(List<Double> treatedDeltas, List<Double> controlDeltas) {
        Map<String, Object> estimate = new LinkedHashMap<>();
        boolean enough = treatedDeltas.size() >= MIN_ARM_ELDERS && controlDeltas.size() >= MIN_ARM_ELDERS;
        estimate.put("enoughSamples", enough);
        if (treatedDeltas.isEmpty() || controlDeltas.isEmpty()) {
            estimate.put("available", false);
            estimate.put("note", "干预组或对照组没有可用样本，无法估算净效应。");
            return estimate;
        }
        double treatedMean = mean(treatedDeltas);
        double controlMean = mean(controlDeltas);
        double did = treatedMean - controlMean;
        double se = Math.sqrt(variance(treatedDeltas) / treatedDeltas.size()
                + variance(controlDeltas) / controlDeltas.size());
        double lower = did - Z_95 * se;
        double upper = did + Z_95 * se;
        estimate.put("available", true);
        estimate.put("treatedDelta", round(treatedMean, 1));
        estimate.put("controlDelta", round(controlMean, 1));
        estimate.put("absolute", round(did, 1));
        estimate.put("stdError", round(se, 2));
        estimate.put("ciLower", round(lower, 1));
        estimate.put("ciUpper", round(upper, 1));
        estimate.put("significant", enough && (lower > 0 || upper < 0));
        estimate.put("interpretation", interpretation(did, lower, upper, enough,
                treatedDeltas.size(), controlDeltas.size()));
        return estimate;
    }

    /** 便捷入口：默认窗口 */
    public Map<String, Object> did(List<Long> elderIds) {
        return did(elderIds, DEFAULT_WINDOW_DAYS);
    }

    /**
     * 在已算好前后依从率的样本上做倾向得分匹配。
     * <p>
     * 只在"干预前依从率"已知的样本上匹配——这一项既是主要混杂因素，也是缺失时无法补的变量。
     */
    private Map<String, Object> psm(List<Map<String, Object>> samples, Map<Long, double[]> covariates) {
        List<PropensityMatcher.Subject> subjects = new ArrayList<>();
        for (Map<String, Object> sample : samples) {
            Object idValue = sample.get("elderId");
            Object deltaValue = sample.get("delta");
            if (!(idValue instanceof Number idNumber) || !(deltaValue instanceof Number deltaNumber)) {
                continue;
            }
            double[] x = covariates.get(idNumber.longValue());
            if (x == null) {
                continue;
            }
            subjects.add(new PropensityMatcher.Subject(idNumber.longValue(),
                    String.valueOf(sample.get("elderName")),
                    "intervention".equals(sample.get("arm")), x, deltaNumber.doubleValue()));
        }
        if (subjects.size() < PropensityMatcher.MIN_PER_ARM * 2) {
            return PropensityMatcher.unavailable("可用于匹配的老人共 " + subjects.size()
                    + " 位，倾向得分匹配要求每组至少 " + PropensityMatcher.MIN_PER_ARM + " 位",
                    (int) subjects.stream().filter(PropensityMatcher.Subject::treated).count(),
                    (int) subjects.stream().filter(s -> !s.treated()).count()).toMap();
        }
        Map<String, Object> psm = PropensityMatcher.match(subjects).toMap();
        // 与 DiD 并列时必须说明两者口径不同，避免被当成"同一结论的两个版本"
        psm.put("relationToDid", "DiD 只扣除共同时间趋势，PSM 额外用协变量匹配可比个体；"
                + "两者不一致时以区间是否跨 0 为准，不取平均。");
        return psm;
    }

    /** 老人年龄，批量取：取不到时按 0（PSM 中该协变量退化为常数，不影响其他协变量） */
    private Map<Long, Integer> loadAges(Set<Long> elderIds) {
        Map<Long, Integer> ages = new LinkedHashMap<>();
        if (elderMapper == null || elderIds.isEmpty()) {
            return ages;
        }
        try {
            List<Elder> elders = elderMapper.selectBatchIds(elderIds);
            if (elders == null) {
                return ages;
            }
            for (Elder elder : elders) {
                if (elder != null && elder.getId() != null) {
                    ages.put(elder.getId(), elder.getAge() == null ? 0 : elder.getAge());
                }
            }
        } catch (Exception e) {
            log.warn("批量读取老人年龄失败，PSM 年龄协变量按 0 处理：{}", e.getMessage());
        }
        return ages;
    }

    /**
     * 某个老人在 [start, end) 窗口内的依从率与剂次构成；没有应服计划也没有记录时 rate 为 -1。
     * 口径与看板、工具、训练特征保持同一套（{@link DoseLedger} + {@link MedicationMetrics}）。
     */
    private WindowRate windowRate(List<MedicationPlan> plans, List<DoseTask> tasks,
                                  List<VoiceRecord> records, LocalDate start, LocalDate end) {
        int due = dueBetween(plans, tasks, start, end);
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = end.atStartOfDay();
        List<VoiceRecord> inWindow = records == null ? List.of() : records.stream()
                .filter(record -> record.getCreatedAt() != null
                        && !record.getCreatedAt().isBefore(from)
                        && record.getCreatedAt().isBefore(to))
                .toList();
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(inWindow, due);
        if (!snapshot.hasEvidence()) {
            return new WindowRate(-1, due, 0);
        }
        return new WindowRate(snapshot.rate(), due, snapshot.suspected() + snapshot.severe());
    }

    /** 窗口内的依从率与构成；rate 为 -1 表示无法计算 */
    private record WindowRate(double rate, int due, int missed) {
        boolean valid() {
            return rate >= 0;
        }
    }

    private Map<String, Object> armSummary(List<Map<String, Object>> samples) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("elders", samples.size());
        if (samples.isEmpty()) {
            summary.put("preRate", null);
            summary.put("postRate", null);
            summary.put("delta", null);
            return summary;
        }
        double pre = samples.stream().mapToDouble(item -> (Double) item.get("preRate")).average().orElse(0);
        double post = samples.stream().mapToDouble(item -> (Double) item.get("postRate")).average().orElse(0);
        summary.put("preRate", round(pre, 1));
        summary.put("postRate", round(post, 1));
        summary.put("delta", round(post - pre, 1));
        summary.put("eldersDetail", samples);
        return summary;
    }

    private String interpretation(double did, double lower, double upper, boolean enough,
                                  int treated, int control) {
        if (!enough) {
            return "样本不足（干预组 " + treated + " 位、对照组 " + control + " 位，各需 ≥ "
                    + MIN_ARM_ELDERS + " 位），当前净效应仅供内部参考，不作为对外结论。";
        }
        if (lower > 0) {
            return "扣除时间趋势后，处置流程带来约 " + round(did, 1) + " 个百分点的依从率净提升"
                    + "（95% 区间 " + round(lower, 1) + " ~ " + round(upper, 1) + "）。";
        }
        if (upper < 0) {
            return "扣除时间趋势后，处置组的依从率反而低约 " + round(-did, 1)
                    + " 个百分点，需排查是否存在「越处置越差」的选择偏倚（如高风险老人更易被转单）。";
        }
        return "净效应 " + round(did, 1) + " 个百分点，95% 区间 " + round(lower, 1) + " ~ "
                + round(upper, 1) + " 跨过 0，尚不能认为处置流程有效，建议继续积累样本。";
    }

    private List<String> caveats(Map<String, Object> arms, boolean enough) {
        List<String> caveats = new ArrayList<>();
        caveats.add("对照组不是随机分配：家属选择忽略的预警可能本身风险更低，存在选择偏倚，"
                + "结论应表述为「相关」而非严格的因果效应。");
        caveats.add("前后窗口按预警生成日切分，若同一老人在窗口内再次被预警，可能混入多次干预。");
        caveats.add("依从率口径 = 已确认剂次 ÷ max(应服剂次, 已知结果剂次)，与看板、智能体工具完全一致，"
                + "避免同一指标出现两套数。");
        caveats.add("同时给出倾向得分匹配（PSM）作为第二口径：它按年龄、干预前依从率、应服剂次与漏服次数"
                + "把可比个体配对后再比较，但仍无法校正未观测混杂（如照护能力、经济状况）。");
        if (!enough) {
            caveats.add("当前每组老人数不足 " + MIN_ARM_ELDERS + " 位，置信区间很宽，仅作趋势观察。");
        }
        Object intervention = arms.get("intervention");
        if (intervention instanceof Map<?, ?> map && Integer.valueOf(0).equals(map.get("elders"))) {
            caveats.add("干预组暂无样本：需要家属把预警确认为社区工单后才会进入统计。");
        }
        return caveats;
    }

    private Map<String, Object> unavailable(Map<String, Object> data, String note) {
        data.put("available", false);
        data.put("note", note);
        data.put("arms", Map.of());
        data.put("did", Map.of("available", false));
        // 没有可用样本时也要把 psm 的字段结构给出来，前端不必判空、也不会误以为"接口没实现"
        data.put("psm", PropensityMatcher.unavailable(note, 0, 0).toMap());
        data.put("samples", List.of());
        data.put("caveats", List.of(note));
        return data;
    }

    private String armOf(Integer status) {
        return status != null && status == ALERT_CONVERTED ? "intervention" : "control";
    }

    /**
     * 台账按并集范围一次取齐。锚点日因人而异（每条预警一个前后窗口），
     * 所以不能像看板那样只取一个窗口；取并集后在内存里逐窗口切分。
     * 未注入台账服务（单测不建库）时返回空表，口径自动回退到计划推算。
     */
    private Map<Long, List<DoseTask>> loadTasks(Set<Long> elderIds, LocalDate from, LocalDate toExclusive) {
        if (doseTaskService == null || elderIds.isEmpty()) {
            return Map.of();
        }
        return doseTaskService.tasksPerElder(elderIds, from, toExclusive);
    }

    private Map<Long, List<MedicationPlan>> loadPlans(Set<Long> elderIds) {        if (elderIds.isEmpty()) {
            return Map.of();
        }
        List<MedicationPlan> plans = planMapper.selectList(Wrappers.<MedicationPlan>lambdaQuery()
                .in(MedicationPlan::getElderId, elderIds)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED)
                .eq(MedicationPlan::getDeleted, 0));
        return plans.stream().collect(Collectors.groupingBy(MedicationPlan::getElderId));
    }

    private Map<Long, List<VoiceRecord>> loadRecords(Set<Long> elderIds, LocalDateTime from) {
        if (elderIds.isEmpty()) {
            return Map.of();
        }
        List<VoiceRecord> records = voiceRecordMapper.selectList(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .ge(VoiceRecord::getCreatedAt, from)
                .orderByAsc(VoiceRecord::getCreatedAt));
        return records.stream().collect(Collectors.groupingBy(VoiceRecord::getElderId));
    }

    private List<Double> deltas(List<Map<String, Object>> samples) {
        List<Double> values = new ArrayList<>();
        for (Map<String, Object> sample : samples) {
            Object delta = sample.get("delta");
            if (delta instanceof Double value) {
                values.add(value);
            }
        }
        return values;
    }

    private List<Map<String, Object>> concat(List<Map<String, Object>> left, List<Map<String, Object>> right) {
        List<Map<String, Object>> all = new ArrayList<>(left);
        all.addAll(right);
        all.sort(Comparator.comparing(item -> String.valueOf(item.get("anchorDate"))));
        return all;
    }

    private double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    /** 样本方差（n-1）；单个样本返回 0，避免除零 */
    private double variance(List<Double> values) {
        if (values.size() < 2) {
            return 0;
        }
        double mean = mean(values);
        double sum = 0;
        for (double value : values) {
            sum += (value - mean) * (value - mean);
        }
        return sum / (values.size() - 1);
    }

    private double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}
