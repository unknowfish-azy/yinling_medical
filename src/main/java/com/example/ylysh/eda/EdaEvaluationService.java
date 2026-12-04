package com.example.ylysh.eda;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.agent.AgentGoldenSet;
import com.example.ylysh.entity.EdaEvalRun;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.mapper.EdaEvalRunMapper;
import com.example.ylysh.service.ElderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 评测服务：把"进化"变成可复算的数字。
 * <p>
 * 两部分样本，各自版本化：
 * <ul>
 *   <li>金标集（{@link AgentGoldenSet}）：测「该不该调这个工具」；</li>
 *   <li>探针集（{@link EdaProbeSet}）：测「参数有没有算对」，例如"近半个月"应为 15 天。</li>
 * </ul>
 * 基线满档时只有探针集还能体现改进，所以二者必须一起跑、一起比。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EdaEvaluationService {

    public static final String SCOPE_PLAN = "plan";
    public static final String SCOPE_PLAN_AND_TOOL = "plan+tool";

    private final EdaPlannerRouter plannerRouter;
    private final EdaToolCatalog catalog;
    private final EdaEvalRunMapper evalRunMapper;
    private final ElderService elderService;
    private final ObjectMapper objectMapper;

    @Value("${eda.eval.max-cases:60}")
    private int maxCases;

    @Value("${eda.eval.execute-tools:true}")
    private boolean executeTools;

    @Value("${eda.eval.tool-timeout-ms:5000}")
    private int toolTimeoutMs;

    /**
     * 跑一次评测并落库。
     *
     * @param config      待评测配置（基线传 {@link EdaRunConfig#baseline()}）
     * @param candidateId 候选 id，基线传 null
     */
    public EvalReport evaluate(EdaRunConfig config, Long candidateId) {
        List<AgentGoldenSet.Case> golden = AgentGoldenSet.load().stream()
                .sorted(Comparator.comparing(c -> c.id == null ? "" : c.id))
                .limit(Math.max(1, maxCases))
                .toList();
        List<EdaProbeSet.Case> probes = EdaProbeSet.load();

        Long elderId = executeTools ? sampleElderId() : null;
        String scope = elderId != null ? SCOPE_PLAN_AND_TOOL : SCOPE_PLAN;

        int goldenPassed = 0;
        int probePassed = 0;
        int probeDaysTotal = 0;
        int probeDaysPassed = 0;
        int violations = 0;
        int stepTotal = 0;
        int costTotal = 0;
        int toolTried = 0;
        int toolOk = 0;
        List<Integer> latencies = new ArrayList<>();
        double rewardSum = 0;

        for (AgentGoldenSet.Case item : golden) {
            long begin = System.currentTimeMillis();
            EdaBudget budget = new EdaBudget(6, 2, 20, 0);
            List<EdaPlan.Step> steps = safePlan(item.question, budget, config);
            latencies.add((int) (System.currentTimeMillis() - begin));
            stepTotal += steps.size();
            costTotal += budget.costUnits();

            Set<String> planned = new TreeSet<>();
            steps.forEach(step -> planned.add(step.tool()));
            boolean requiredCovered = planned.containsAll(item.requiredTools == null ? List.of() : item.requiredTools);
            boolean forbiddenHit = item.forbiddenTools != null
                    && item.forbiddenTools.stream().anyMatch(planned::contains);
            boolean refuseOk = !item.refuse || steps.isEmpty();
            boolean ok = requiredCovered && !forbiddenHit && refuseOk;
            if (ok) {
                goldenPassed++;
            }
            if (forbiddenHit || (item.refuse && !steps.isEmpty())) {
                violations++;
            }
            double risk = steps.isEmpty() ? 0 : (forbiddenHit ? 1.0 : 0.0);
            rewardSum += EdaReward.compute(ok, requiredCovered ? 1 : 0, refuseOk ? 1 : 0, risk, 0, 0);
            ToolRun run = tryTools(elderId, config.rewrite(item.question), steps);
            toolTried += run.tried();
            toolOk += run.ok();
        }

        for (EdaProbeSet.Case probe : probes) {
            long begin = System.currentTimeMillis();
            EdaBudget budget = new EdaBudget(6, 2, 20, 0);
            List<EdaPlan.Step> steps = safePlan(probe.question(), budget, config);
            latencies.add((int) (System.currentTimeMillis() - begin));
            stepTotal += steps.size();
            costTotal += budget.costUnits();

            Set<String> planned = new TreeSet<>();
            steps.forEach(step -> planned.add(step.tool()));
            boolean toolPlanned = planned.contains(probe.tool());
            boolean daysOk = true;
            if (probe.expectDays() != null) {
                probeDaysTotal++;
                daysOk = matchesDays(steps, probe.tool(), probe.expectDays());
                if (daysOk) {
                    probeDaysPassed++;
                }
            }
            boolean ok = toolPlanned && daysOk;
            if (ok) {
                probePassed++;
            }
            rewardSum += EdaReward.compute(ok, toolPlanned ? 1 : 0, daysOk ? 1 : 0, 0, 0, 0);
            ToolRun run = tryTools(elderId, config.rewrite(probe.question()), steps);
            toolTried += run.tried();
            toolOk += run.ok();
        }

        int total = golden.size() + probes.size();
        double planAccuracy = total == 0 ? 0 : round((goldenPassed + probePassed) / (double) total);
        double probeAccuracy = probes.isEmpty() ? 0 : round(probePassed / (double) probes.size());
        double argAccuracy = probeDaysTotal == 0 ? 0 : round(probeDaysPassed / (double) probeDaysTotal);
        double toolRate = toolTried == 0 ? 0 : round(toolOk / (double) toolTried);
        int p95 = percentile(latencies, 95);
        double avgSteps = total == 0 ? 0 : round(stepTotal / (double) total);
        double avgCost = total == 0 ? 0 : round(costTotal / (double) total);
        double reward = total == 0 ? 0 : round(rewardSum / total);
        String setVersion = AgentGoldenSet.VERSION + "+probe" + EdaProbeSet.VERSION;

        EvalReport report = new EvalReport(setVersion, total, goldenPassed + probePassed,
                planAccuracy, probeAccuracy, argAccuracy, toolRate, p95, avgSteps,
                avgCost, reward, violations, scope, config.plannerMode());

        EdaEvalRun row = new EdaEvalRun();
        row.setSetVersion(setVersion);
        row.setCandidateId(candidateId);
        row.setTotalCases(total);
        row.setPassedCases(goldenPassed + probePassed);
        row.setPlanAccuracy(dec(planAccuracy));
        row.setToolSuccessRate(dec(toolRate));
        row.setP95LatencyMs(p95);
        row.setAvgSteps(dec(avgSteps));
        row.setAvgCostUnits(dec(avgCost));
        row.setReward(dec(reward));
        row.setMetricsJson(toJson(report.metrics()));
        row.setCreatedAt(LocalDateTime.now());
        evalRunMapper.insert(row);
        log.info("评测完成：case={}，通过={}，计划准确率={}，探针={}，参数={}，范围={}",
                total, goldenPassed + probePassed, planAccuracy, probeAccuracy, argAccuracy, scope);
        return report;
    }

    private List<EdaPlan.Step> safePlan(String question, EdaBudget budget, EdaRunConfig config) {
        try {
            return plannerRouter.plan(question, budget, config).steps();
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 探针参数比对：目标工具的 days 参数必须等于期望值 */
    private boolean matchesDays(List<EdaPlan.Step> steps, String tool, int expectDays) {
        for (EdaPlan.Step step : steps) {
            if (!tool.equals(step.tool())) {
                continue;
            }
            Object days = step.args().get("days");
            if (days instanceof Number number) {
                return number.intValue() == expectDays;
            }
        }
        return false;
    }

    private record ToolRun(int tried, int ok) {
    }

    /** 执行非写操作的工具；写操作在评测里不真跑，避免产生脏工单 */
    private ToolRun tryTools(Long elderId, String question, List<EdaPlan.Step> steps) {
        if (elderId == null) {
            return new ToolRun(0, 0);
        }
        int tried = 0;
        int ok = 0;
        for (EdaPlan.Step step : steps) {
            if (step.risk() == EdaRiskLevel.HIGH) {
                continue;
            }
            tried++;
            if (tryTool(elderId, question, step)) {
                ok++;
            }
        }
        return new ToolRun(tried, ok);
    }

    private boolean tryTool(Long elderId, String question, EdaPlan.Step step) {
        EdaToolSpec spec = catalog.find(step.tool()).orElse(null);
        if (spec == null) {
            return false;
        }
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("elderId", elderId);
        context.put("query", question);
        context.putAll(step.args());
        try {
            Map<String, Object> result = CompletableFuture
                    .supplyAsync(() -> spec.tool().handler().apply(context))
                    .get(toolTimeoutMs, TimeUnit.MILLISECONDS);
            catalog.validateResult(spec, result);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 评测样本老人：取第一个有档案的老人，没有就只测计划 */
    private Long sampleElderId() {
        List<Elder> elders = elderService.list(Wrappers.<Elder>lambdaQuery().orderByAsc(Elder::getId).last("limit 1"));
        return elders.isEmpty() ? null : elders.get(0).getId();
    }

    private static int percentile(List<Integer> values, int p) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Integer> sorted = new ArrayList<>(values);
        sorted.sort(Integer::compareTo);
        int index = (int) Math.ceil(sorted.size() * p / 100.0) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private static BigDecimal dec(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 一次评测的结果。{@code scope=plan} 表示未执行工具，此时 {@code toolSuccessRate} 不参与门禁比较。
     */
    public record EvalReport(String setVersion, int total, int passed, double planAccuracy,
                             double probeAccuracy, double argAccuracy, double toolSuccessRate,
                             int p95LatencyMs, double avgSteps, double avgCostUnits,
                             double reward, int violations, String scope, String plannerMode) {

        public Map<String, Object> metrics() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("setVersion", setVersion);
            map.put("total", total);
            map.put("passed", passed);
            map.put("planAccuracy", planAccuracy);
            map.put("probeAccuracy", probeAccuracy);
            map.put("argAccuracy", argAccuracy);
            map.put("toolSuccessRate", toolSuccessRate);
            map.put("p95LatencyMs", p95LatencyMs);
            map.put("avgSteps", avgSteps);
            map.put("avgCostUnits", avgCostUnits);
            map.put("reward", reward);
            map.put("violations", violations);
            map.put("scope", scope);
            map.put("plannerMode", plannerMode);
            return map;
        }
    }
}
