package com.example.ylysh.controller;

import com.example.ylysh.agent.AgentIntentPlanner;
import com.example.ylysh.agent.AgentTool;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.TraceIdFilter;
import com.example.ylysh.eda.EdaAccessGuard;
import com.example.ylysh.eda.EdaDailyBudget;
import com.example.ylysh.eda.EdaErrorCode;
import com.example.ylysh.eda.EdaTaskCommand;
import com.example.ylysh.eda.EdaTaskService;
import com.example.ylysh.eda.EdaTaskStatus;
import com.example.ylysh.entity.EdaTask;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 家属端任务接口：只负责创建、查询、取消与确认，不承担执行。
 * <p>
 * 创建即返回 taskNo，前端凭它轮询；执行由 Worker 异步完成，
 * 因此接口响应时间与工具耗时、模型耗时无关。
 */
@Slf4j
@RestController
@RequestMapping("/api/eda")
@RequiredArgsConstructor
public class EdaTaskController {

    private final EdaTaskService taskService;
    private final EdaAccessGuard accessGuard;
    private final RateLimitService rateLimitService;
    private final EdaDailyBudget dailyBudget;
    private final ObjectMapper objectMapper;

    @Value("${eda.task.default-timeout-seconds:60}")
    private int defaultTimeoutSeconds;

    @Value("${eda.task.max-per-minute:10}")
    private int maxPerMinute;

    @PostMapping("/tasks")
    public Result<Map<String, Object>> create(@RequestBody CreateRequest request) {
        try {
            Long userId = UserContext.getUserId();
            if (!rateLimitService.tryAcquire("eda:create:" + userId, maxPerMinute, 60_000L)) {
                return Result.fail("提交太频繁，请稍后再试");
            }
            if (!dailyBudget.tryAcquire()) {
                return Result.fail("今日任务配额已用完，请明天再试或联系管理员");
            }
            if (request == null || request.question() == null || request.question().isBlank()) {
                return Result.fail("请输入要处理的内容");
            }
            String question = request.question().trim();
            if (question.length() > 1000) {
                return Result.fail("内容过长，请控制在 1000 字以内");
            }
            // 只读问题（如「血压最近怎么样」）不要求写权限；含新增/修改/删除意图的按写任务处理，
            // 创建时就拦截只读成员，避免进入规划后再失败。
            Long elderId = isWriteIntent(question)
                    ? accessGuard.requireWriteScope(request.elderId())
                    : accessGuard.requireSubmitScope(request.elderId());
            String scene = request.scene() == null || request.scene().isBlank() ? "care.qa" : request.scene();

            Map<String, Object> input = new LinkedHashMap<>();
            input.put("question", question);
            input.put("scene", scene);
            input.put("elderId", elderId);

            EdaTask task = taskService.create(new EdaTaskCommand(
                    scene,
                    userId,
                    elderId,
                    question,
                    toJson(input),
                    request.requestId() == null ? UUID.randomUUID().toString() : request.requestId(),
                    MDC.get(TraceIdFilter.TRACE_ID),
                    request.idempotencyKey(),
                    5,
                    request.maxAttempts(),
                    request.timeoutSeconds() == null || request.timeoutSeconds() <= 0
                            ? defaultTimeoutSeconds
                            : Math.min(600, request.timeoutSeconds())));
            return Result.ok(summary(task));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        } catch (Exception e) {
            log.error("创建任务失败", e);
            return Result.fail("创建任务失败，请稍后重试");
        }
    }

    @GetMapping("/tasks/{taskNo}")
    public Result<Map<String, Object>> detail(@PathVariable String taskNo) {
        EdaTask task = taskService.find(taskNo);
        if (task == null) {
            return Result.fail("任务不存在");
        }
        try {
            accessGuard.requireViewScope(task.getUserId(), task.getElderId());
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
        return Result.ok(taskService.detail(task));
    }

    @GetMapping("/tasks")
    public Result<List<Map<String, Object>>> list(@RequestParam(defaultValue = "20") int limit) {
        Long userId = UserContext.getUserId();
        List<Map<String, Object>> list = taskService.listByUser(userId, limit).stream()
                .map(EdaTaskController::summary)
                .toList();
        return Result.ok(list);
    }

    @PostMapping("/tasks/{taskNo}/cancel")
    public Result<Map<String, Object>> cancel(@PathVariable String taskNo) {
        EdaTask task = taskService.find(taskNo);
        if (task == null) {
            return Result.fail("任务不存在");
        }
        try {
            accessGuard.requireViewScope(task.getUserId(), task.getElderId());
            taskService.cancel(task, "user:" + UserContext.getUserId());
            return Result.ok(summary(taskService.find(taskNo)));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 高风险步骤的人工确认：确认后由 Worker 从该步继续 */
    @PostMapping("/tasks/{taskNo}/confirm")
    public Result<Map<String, Object>> confirm(@PathVariable String taskNo) {
        EdaTask task = taskService.find(taskNo);
        if (task == null) {
            return Result.fail("任务不存在");
        }
        try {
            // 待确认步骤一定是高风险（写）步骤：确认即代表同意写入，必须校验写权限，
            // 不能只校验查看范围。权限按当前登录账号判定，而不是沿用 task.userId。
            accessGuard.requireWriteScope(task.getElderId());
            taskService.confirm(task, "user:" + UserContext.getUserId());
            return Result.ok(summary(taskService.find(taskNo)));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 判断问题是否包含写意图（新增/修改/删除等 mutating 工具），只读问题返回 false。 */
    private boolean isWriteIntent(String question) {
        for (String toolName : AgentIntentPlanner.tools(question)) {
            if (AgentTool.MUTATING_TOOLS.contains(toolName)) {
                return true;
            }
        }
        return false;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    static Map<String, Object> summary(EdaTask task) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("taskNo", task.getTaskNo());
        view.put("status", task.getStatus());
        view.put("scene", task.getScene());
        view.put("elderId", task.getElderId());
        view.put("question", task.getQuestion());
        view.put("attemptCount", task.getAttemptCount());
        view.put("stepCount", task.getStepCount());
        view.put("errorCode", task.getErrorCode());
        view.put("errorText", EdaErrorCode.messageOf(task.getErrorCode()));
        view.put("createdAt", task.getCreatedAt());
        view.put("finishedAt", task.getFinishedAt());
        view.put("pollAfterMs", task.getFinishedAt() == null ? 1000 : 0);
        view.put("serverTime", LocalDateTime.now());
        return view;
    }

    /**
     * 入参。idempotencyKey 由前端为同一次提交生成，重复点击不会产生第二条任务。
     */
    public record CreateRequest(Long elderId, String question, String scene,
                                String idempotencyKey, String requestId,
                                Integer maxAttempts, Integer timeoutSeconds) {
    }
}
