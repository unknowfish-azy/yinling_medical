package com.example.ylysh.eda;

import com.example.ylysh.agent.AgentDisclaimer;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.EdaTask;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 智能体运行时：规划 → 逐步执行 → 校验 → 结算。
 * <p>
 * 三条硬约束：
 * <ul>
 *   <li>所有工具执行都走 {@link EdaToolCatalog} 的校验，参数不合法直接拒绝；</li>
 *   <li>高风险步骤一律停在 {@link EdaTaskStatus#WAITING_CONFIRMATION}，不代用户执行；</li>
 *   <li>预算（步数/模型调用/费用/时长）越界即中止，不靠"跑完再说"。</li>
 * </ul>
 */
@Slf4j
@Service
public class EdaAgentRuntime {

    private final EdaTaskService taskService;
    private final EdaConfigResolver configResolver;
    private final EdaPlannerRouter plannerRouter;
    private final EdaToolCatalog catalog;
    private final ElderService elderService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final ExecutorService toolPool;

    private final int maxSteps;
    private final int maxModelCalls;
    private final int maxCostUnits;
    private final int defaultTimeoutSeconds;

    public EdaAgentRuntime(EdaTaskService taskService,
                           EdaConfigResolver configResolver,
                           EdaPlannerRouter plannerRouter,
                           EdaToolCatalog catalog,
                           ElderService elderService,
                           FamilyElderService familyElderService,
                           AuditLogService auditLogService,
                           ObjectMapper objectMapper,
                           @Value("${eda.budget.max-steps-per-task:6}") int maxSteps,
                           @Value("${eda.budget.max-model-calls-per-task:2}") int maxModelCalls,
                           @Value("${eda.budget.max-cost-units-per-task:20}") int maxCostUnits,
                           @Value("${eda.task.default-timeout-seconds:60}") int defaultTimeoutSeconds,
                           @Value("${eda.worker.threads:8}") int threads) {
        this.taskService = taskService;
        this.configResolver = configResolver;
        this.plannerRouter = plannerRouter;
        this.catalog = catalog;
        this.elderService = elderService;
        this.familyElderService = familyElderService;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.maxSteps = maxSteps;
        this.maxModelCalls = maxModelCalls;
        this.maxCostUnits = maxCostUnits;
        this.defaultTimeoutSeconds = defaultTimeoutSeconds;
        AtomicInteger seq = new AtomicInteger();
        this.toolPool = Executors.newFixedThreadPool(Math.max(2, threads), runnable -> {
            Thread thread = new Thread(runnable, "eda-tool-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    public void shutdown() {
        toolPool.shutdownNow();
    }

    /** 执行一次任务；异常不外抛，统一转成任务失败/重试 */
    public void run(EdaTask claimed, String workerId) {
        EdaTask task = taskService.findById(claimed.getId());
        if (task == null) {
            return;
        }
        EdaTaskStatus status = EdaTaskStatus.parse(task.getStatus());
        if (status == null || status.terminal() || status == EdaTaskStatus.WAITING_CONFIRMATION) {
            return;
        }

        EdaRunConfig config = configResolver.resolve(task.getTaskNo());
        int timeout = task.getTimeoutSeconds() == null ? defaultTimeoutSeconds : task.getTimeoutSeconds();
        EdaBudget budget = new EdaBudget(maxSteps, maxModelCalls, maxCostUnits,
                System.currentTimeMillis() + timeout * 1000L);

        int startAt = task.getResumeStep() == null ? 1 : Math.max(1, task.getResumeStep());
        boolean confirmed = task.getResumeConfirmed() != null && task.getResumeConfirmed() == 1;
        EdaPlan plan = readPlan(task.getPlanJson());
        try {
            if (plan == null) {
                plan = plannerRouter.plan(task.getQuestion(), budget, config);
                taskService.savePlan(task, toJson(planMap(plan)), plan.mode(), config.version());
                startAt = 1;
                confirmed = false;
            }
        } catch (EdaBudget.Exceeded e) {
            taskService.fail(task, e.code(), e.getMessage(), false, "worker:" + workerId);
            return;
        } catch (Exception e) {
            taskService.fail(task, EdaErrorCode.PLAN_FAILED, safeMessage(e), true, "worker:" + workerId);
            return;
        }

        int attemptNo;
        try {
            attemptNo = taskService.beginAttempt(task, workerId);
        } catch (EdaPlanException e) {
            log.info("任务 {} 已被其他执行者接管，跳过", task.getTaskNo());
            return;
        }

        // 工具内部会写审计日志，线程里补上发起人身份，审计才追得到人
        UserContext.setUserId(task.getUserId());
        UserContext.setRole(UserContext.ROLE_FAMILY);
        try {
            // 执行链写权限校验：不能因为 task.userId 是提交人就默认可写。
            // 计划含 mutating 步骤时，必须确认提交人对老人仍有写权限，否则拒绝并审计。
            if (requiresWrite(plan)
                    && !familyElderService.canWrite(task.getUserId(), task.getElderId())) {
                auditLogService.record("eda.task.denied", "elder", task.getElderId(),
                        "EDA 任务被拒：提交人对该老人无写权限，taskNo=" + task.getTaskNo()
                                + "，计划包含写工具", task.getElderId());
                log.warn("任务 {} 被拒：用户 {} 对老人 {} 无写权限", task.getTaskNo(),
                        task.getUserId(), task.getElderId());
                taskService.fail(task, EdaErrorCode.PERMISSION_DENIED,
                        "当前账号对该老人只有查看权限，不能执行该写任务", false, "worker:" + workerId);
                return;
            }
            execute(task, plan, startAt, confirmed, budget, attemptNo, config);
        } finally {
            UserContext.clear();
        }
    }

    /** 计划是否包含写工具（高风险步骤一定是写操作）。 */
    private boolean requiresWrite(EdaPlan plan) {
        if (plan == null || plan.steps() == null) {
            return false;
        }
        for (EdaPlan.Step step : plan.steps()) {
            if (catalog.find(step.tool()).map(EdaToolSpec::mutating).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    private void execute(EdaTask task, EdaPlan plan, int startAt, boolean confirmed,
                         EdaBudget budget, int attemptNo, EdaRunConfig config) {
        List<Map<String, Object>> toolResults = new ArrayList<>();
        List<String> summaries = new ArrayList<>();
        Set<String> disclaimers = new LinkedHashSet<>();
        String elderName = elderName(task.getElderId());
        int success = 0;
        int withData = 0;
        int highRisk = 0;
        int executed = 0;

        try {
            for (EdaPlan.Step step : plan.steps()) {
                if (step.no() < startAt) {
                    continue;
                }
                EdaTask latest = taskService.findById(task.getId());
                if (latest == null || EdaTaskStatus.CANCELLED.name().equals(latest.getStatus())) {
                    log.info("任务 {} 已被取消，停止执行", task.getTaskNo());
                    return;
                }

                EdaToolSpec spec = catalog.find(step.tool()).orElseThrow(() ->
                        new EdaPlanException(EdaErrorCode.INVALID_INPUT, "计划包含未注册工具：" + step.tool()));

                boolean preApproved = confirmed && step.no() == startAt;
                if (spec.risk().requiresConfirmation() && !preApproved) {
                    taskService.waitConfirmation(task, step.no(), pendingPayload(task, plan, step));
                    return;
                }

                budget.beforeStep();
                executed++;
                long begin = System.currentTimeMillis();
                Map<String, Object> result;
                try {
                    result = invoke(spec, task, step, elderName);
                    catalog.validateResult(spec, result);
                } catch (TimeoutException e) {
                    taskService.recordStep(task, attemptNo, step, spec.version(), "TIMEOUT",
                            Map.of("error", "单步超时"), elapsed(begin), EdaErrorCode.TIMEOUT);
                    throw new EdaPlanException(EdaErrorCode.TIMEOUT,
                            "工具 " + spec.name() + " 超过 " + spec.timeoutMs() + " 毫秒未返回", e);
                } catch (Exception e) {
                    taskService.recordStep(task, attemptNo, step, spec.version(), "FAILED",
                            Map.of("error", safeMessage(e)), elapsed(begin), EdaErrorCode.TOOL_FAILED);
                    throw new EdaPlanException(EdaErrorCode.TOOL_FAILED,
                            "工具 " + spec.name() + " 执行失败：" + safeMessage(e), e);
                }

                budget.charge(costOf(spec));
                taskService.recordStep(task, attemptNo, step, spec.version(), "SUCCESS",
                        result, elapsed(begin), null);
                success++;
                if (hasData(result)) {
                    withData++;
                }
                if (spec.risk() == EdaRiskLevel.HIGH) {
                    highRisk++;
                }
                String summary = String.valueOf(result.get("summary"));
                summaries.add(AgentDisclaimer.strip(summary));
                disclaimers.addAll(AgentDisclaimer.collect(summary));
                Map<String, Object> toolView = new LinkedHashMap<>();
                toolView.put("tool", spec.name());
                toolView.put("version", spec.version());
                toolView.put("risk", spec.risk().name());
                toolView.put("summary", AgentDisclaimer.strip(summary));
                toolResults.add(toolView);

                if (preApproved) {
                    // 确认过的那一步已执行完，后续高风险步骤仍需再次确认
                    taskService.markProgress(task, step.no() + 1, false);
                }
                taskService.heartbeat(task);
            }

            EdaResultVerifier.Verdict verdict =
                    EdaResultVerifier.evaluate(executed, success, withData, highRisk);
            double costNorm = maxCostUnits <= 0 ? 0 : Math.min(1.0, budget.costUnits() / (double) maxCostUnits);
            double reward = EdaReward.compute(true, verdict.evidence(), verdict.verifyPass(),
                    verdict.riskPenalty(), 0, costNorm);

            Map<String, Object> result = new LinkedHashMap<>();
            String text = plan.empty() ? plan.note() : String.join("\n", summaries);
            result.put("summary", disclaimers.isEmpty() ? text : text + "\n" + String.join(" ", disclaimers));
            result.put("tools", toolResults);
            result.put("refused", plan.empty());
            result.put("scene", task.getScene());
            result.put("elderId", task.getElderId());
            result.put("plannerMode", plan.mode());
            result.put("plannerVersion", plan.version());
            result.put("configVersion", config.version());
            result.put("steps", executed);
            result.put("verdict", Map.of(
                    "evidence", verdict.evidence(),
                    "verifyPass", verdict.verifyPass(),
                    "riskPenalty", verdict.riskPenalty()));

            Map<String, Object> cost = new LinkedHashMap<>();
            cost.put("steps", budget.steps());
            cost.put("modelCalls", budget.modelCalls());
            cost.put("costUnits", budget.costUnits());
            cost.put("maxSteps", maxSteps);
            cost.put("maxCostUnits", maxCostUnits);
            taskService.succeed(task, result, reward, cost);
        } catch (EdaBudget.Exceeded e) {
            boolean retryable = e.code() == EdaErrorCode.TIMEOUT;
            taskService.fail(task, e.code(), e.getMessage(), retryable, "worker");
        } catch (IllegalStateException e) {
            // 用户取消或人工重试抢先改了状态：本次执行作废，不覆盖对方的决定
            log.info("任务 {} 状态已被其他操作改变，结束本次执行：{}", task.getTaskNo(), e.getMessage());
        } catch (EdaPlanException e) {
            boolean retryable = e.code() != EdaErrorCode.INVALID_INPUT
                    && e.code() != EdaErrorCode.PERMISSION_DENIED
                    && e.code() != EdaErrorCode.BUDGET_EXCEEDED;
            taskService.fail(task, e.code(), e.getMessage(), retryable, "worker");
        } catch (Exception e) {
            log.error("任务 {} 执行异常", task.getTaskNo(), e);
            taskService.fail(task, EdaErrorCode.INTERNAL, safeMessage(e), true, "worker");
        }
    }

    private Map<String, Object> invoke(EdaToolSpec spec, EdaTask task, EdaPlan.Step step, String elderName)
            throws Exception {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("elderId", task.getElderId());
        context.put("elderName", elderName);
        context.put("query", task.getQuestion());
        context.putAll(step.args());
        CompletableFuture<Map<String, Object>> future =
                CompletableFuture.supplyAsync(() -> spec.tool().handler().apply(context), toolPool);
        return future.get(spec.timeoutMs(), TimeUnit.MILLISECONDS);
    }

    private Map<String, Object> pendingPayload(EdaTask task, EdaPlan plan, EdaPlan.Step step) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requiresConfirmation", true);
        payload.put("summary", "这一步会写入数据或对外通知，需要您确认后才执行。");
        payload.put("pendingStep", stepView(step));
        payload.put("planMode", plan.mode());
        payload.put("elderId", task.getElderId());
        return payload;
    }

    private static int costOf(EdaToolSpec spec) {
        return spec.risk() == EdaRiskLevel.HIGH ? 2 : 1;
    }

    private static boolean hasData(Map<String, Object> result) {
        Object data = result.get("data");
        if (data == null) {
            return false;
        }
        if (data instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        if (data instanceof java.util.Collection<?> collection) {
            return !collection.isEmpty();
        }
        return true;
    }

    private String elderName(Long elderId) {
        if (elderId == null) {
            return null;
        }
        Elder elder = elderService.getById(elderId);
        return elder == null ? null : elder.getName();
    }

    private static int elapsed(long begin) {
        return (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - begin);
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        // 日志脱敏：只保留首行，避免把堆栈或连接串写进任务表
        String firstLine = message.split("\\R", 2)[0];
        return firstLine.length() > 180 ? firstLine.substring(0, 180) : firstLine;
    }

    private Map<String, Object> planMap(EdaPlan plan) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("mode", plan.mode());
        map.put("version", plan.version());
        map.put("note", plan.note());
        map.put("steps", plan.steps().stream().map(EdaAgentRuntime::stepView).toList());
        return map;
    }

    private static Map<String, Object> stepView(EdaPlan.Step step) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("no", step.no());
        map.put("tool", step.tool());
        map.put("args", step.args());
        map.put("risk", step.risk().name());
        return map;
    }

    private EdaPlan readPlan(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode stepsNode = root.path("steps");
            if (!stepsNode.isArray() || stepsNode.isEmpty()) {
                return null;
            }
            List<EdaPlan.Step> steps = new ArrayList<>();
            for (JsonNode node : stepsNode) {
                Map<String, Object> args = objectMapper.convertValue(node.path("args"),
                        objectMapper.getTypeFactory().constructMapType(LinkedHashMap.class,
                                String.class, Object.class));
                steps.add(new EdaPlan.Step(node.path("no").asInt(steps.size() + 1),
                        node.path("tool").asText(""), args,
                        EdaRiskLevel.parse(node.path("risk").asText("LOW"))));
            }
            return new EdaPlan(root.path("mode").asText("rule"), root.path("version").asText(""),
                    steps, root.path("note").asText(""));
        } catch (Exception e) {
            log.warn("任务计划快照无法解析，将重新规划：{}", e.getMessage());
            return null;
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }
}
