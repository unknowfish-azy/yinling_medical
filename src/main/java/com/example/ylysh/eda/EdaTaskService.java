package com.example.ylysh.eda;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.EdaTask;
import com.example.ylysh.entity.EdaTaskAttempt;
import com.example.ylysh.entity.EdaTaskEvent;
import com.example.ylysh.entity.EdaTaskStep;
import com.example.ylysh.mapper.EdaTaskAttemptMapper;
import com.example.ylysh.mapper.EdaTaskEventMapper;
import com.example.ylysh.mapper.EdaTaskMapper;
import com.example.ylysh.mapper.EdaTaskStepMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 任务生命周期服务。
 * <p>
 * 三条纪律：
 * <ol>
 *   <li>状态只经 {@link EdaTaskStateMachine} 变化，每次变化写一条事件；</li>
 *   <li>抢占用 CAS（{@code WHERE status='QUEUED'}），不做"先查后改"；</li>
 *   <li>重试只新增 attempt，不覆盖失败记录。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EdaTaskService {

    private static final int MAX_STEP_OUTPUT_CHARS = 4000;
    private static final DateTimeFormatter NO_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final EdaTaskMapper taskMapper;
    private final EdaTaskAttemptMapper attemptMapper;
    private final EdaTaskStepMapper stepMapper;
    private final EdaTaskEventMapper eventMapper;
    private final ObjectMapper objectMapper;

    @Value("${eda.retry.backoff-seconds:2}")
    private int backoffSeconds;

    @Value("${eda.retry.max-attempts:3}")
    private int defaultMaxAttempts;

    @Value("${eda.worker.lease-seconds:120}")
    private int leaseSeconds;

    /** 创建任务；同幂等键重复提交返回原任务，不产生第二条执行 */
    @Transactional
    public EdaTask create(EdaTaskCommand command) {
        EdaTask existing = findByKey(command.idempotencyKey());
        if (existing != null) {
            return existing;
        }
        LocalDateTime now = LocalDateTime.now();
        EdaTask task = new EdaTask();
        task.setTaskNo(newTaskNo());
        task.setRequestId(command.requestId());
        task.setTraceId(command.traceId());
        task.setScene(command.scene());
        task.setUserId(command.userId());
        task.setElderId(command.elderId());
        task.setQuestion(command.question());
        task.setInputJson(command.inputJson());
        task.setStatus(EdaTaskStatus.CREATED.name());
        task.setPriority(command.priority() == null ? 5 : command.priority());
        task.setAttemptCount(0);
        task.setMaxAttempts(command.maxAttempts() == null ? defaultMaxAttempts : command.maxAttempts());
        task.setTimeoutSeconds(command.timeoutSeconds());
        task.setStepCount(0);
        task.setIdempotencyKey(command.idempotencyKey());
        task.setNextRunAt(now);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        taskMapper.insert(task);
        appendEvent(task.getId(), null, EdaTaskStatus.CREATED, "任务创建", "user:" + command.userId());
        enqueue(task, "创建后入队", "system");
        task.setStatus(EdaTaskStatus.QUEUED.name());
        return task;
    }

    public EdaTask findByKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        return taskMapper.selectOne(Wrappers.<EdaTask>lambdaQuery()
                .eq(EdaTask::getIdempotencyKey, idempotencyKey).last("limit 1"));
    }

    public EdaTask find(String taskNo) {
        return taskMapper.selectOne(Wrappers.<EdaTask>lambdaQuery()
                .eq(EdaTask::getTaskNo, taskNo).last("limit 1"));
    }

    public EdaTask findById(Long id) {
        return taskMapper.selectById(id);
    }

    public List<EdaTask> listByUser(Long userId, int limit) {
        return taskMapper.selectList(Wrappers.<EdaTask>lambdaQuery()
                .eq(EdaTask::getUserId, userId)
                .orderByDesc(EdaTask::getId)
                .last("limit " + clampLimit(limit)));
    }

    public List<EdaTask> list(String status, int limit) {
        return taskMapper.selectList(Wrappers.<EdaTask>lambdaQuery()
                .eq(status != null && !status.isBlank(), EdaTask::getStatus, status)
                .orderByDesc(EdaTask::getId)
                .last("limit " + clampLimit(limit)));
    }

    private static int clampLimit(int limit) {
        return Math.max(1, Math.min(200, limit));
    }

    /** 创建后入队：CREATED -> QUEUED，写事件 */
    public void enqueue(EdaTask task, String reason, String actor) {
        transition(task.getId(), EdaTaskStatus.QUEUED, reason, actor, update -> update
                .set(EdaTask::getWorkerId, null)
                .set(EdaTask::getLeaseUntil, null)
                .set(EdaTask::getNextRunAt, LocalDateTime.now()));
    }

    /**
     * Worker 抢占：只抢 QUEUED 且到期的任务，用状态 CAS 保证同一任务不会被两个 Worker 同时执行。
     */
    public List<EdaTask> claim(String workerId, int limit) {
        LocalDateTime now = LocalDateTime.now();
        List<EdaTask> candidates = taskMapper.selectList(Wrappers.<EdaTask>lambdaQuery()
                .eq(EdaTask::getStatus, EdaTaskStatus.QUEUED.name())
                .and(w -> w.isNull(EdaTask::getNextRunAt).or().le(EdaTask::getNextRunAt, now))
                .orderByAsc(EdaTask::getPriority)
                .orderByAsc(EdaTask::getId)
                .last("limit " + clampLimit(limit)));

        List<EdaTask> claimed = new ArrayList<>();
        for (EdaTask candidate : candidates) {
            EdaTask patch = new EdaTask();
            patch.setStatus(EdaTaskStatus.RUNNING.name());
            patch.setWorkerId(workerId);
            patch.setStartedAt(now);
            patch.setLeaseUntil(now.plusSeconds(leaseSeconds));
            patch.setUpdatedAt(now);
            int rows = taskMapper.update(patch, Wrappers.<EdaTask>lambdaUpdate()
                    .eq(EdaTask::getId, candidate.getId())
                    .eq(EdaTask::getStatus, EdaTaskStatus.QUEUED.name()));
            if (rows == 1) {
                appendEvent(candidate.getId(), EdaTaskStatus.QUEUED, EdaTaskStatus.RUNNING,
                        "Worker 抢占", "worker:" + workerId);
                claimed.add(taskMapper.selectById(candidate.getId()));
            }
        }
        return claimed;
    }

    /** 开始一次新的执行尝试，返回 attemptNo */
    @Transactional
    public int beginAttempt(EdaTask task, String workerId) {
        LocalDateTime now = LocalDateTime.now();
        int next = (task.getAttemptCount() == null ? 0 : task.getAttemptCount()) + 1;
        EdaTask patch = new EdaTask();
        patch.setAttemptCount(next);
        patch.setStartedAt(now);
        patch.setUpdatedAt(now);
        int rows = taskMapper.update(patch, Wrappers.<EdaTask>lambdaUpdate()
                .eq(EdaTask::getId, task.getId())
                .eq(EdaTask::getAttemptCount, task.getAttemptCount()));
        if (rows != 1) {
            throw new EdaPlanException(EdaErrorCode.DUPLICATE_DELIVERY, "该任务已被其他执行者开始");
        }
        EdaTaskAttempt attempt = new EdaTaskAttempt();
        attempt.setTaskId(task.getId());
        attempt.setAttemptNo(next);
        attempt.setStatus(EdaTaskStatus.RUNNING.name());
        attempt.setWorkerId(workerId);
        attempt.setSteps(0);
        attempt.setModelCalls(0);
        attempt.setCostUnits(0);
        attempt.setStartedAt(now);
        attemptMapper.insert(attempt);
        task.setAttemptCount(next);
        return next;
    }

    /** 记录一步执行，并维护任务步数 */
    public void recordStep(EdaTask task, int attemptNo, EdaPlan.Step step, String toolVersion, String status,
                           Map<String, Object> output, int durationMs, EdaErrorCode errorCode) {
        EdaTaskStep row = new EdaTaskStep();
        row.setTaskId(task.getId());
        row.setAttemptNo(attemptNo);
        row.setStepNo(step.no());
        row.setToolName(step.tool());
        row.setToolVersion(toolVersion);
        row.setRiskLevel(step.risk().name());
        row.setStatus(status);
        row.setInputJson(toJson(step.args()));
        row.setOutputJson(truncate(toJson(output)));
        row.setDurationMs(durationMs);
        row.setErrorCode(errorCode == null ? null : errorCode.name());
        row.setCreatedAt(LocalDateTime.now());
        stepMapper.insert(row);

        taskMapper.update(null, Wrappers.<EdaTask>lambdaUpdate()
                .eq(EdaTask::getId, task.getId())
                .setSql("step_count = step_count + 1")
                .set(EdaTask::getUpdatedAt, LocalDateTime.now()));
    }

    /** 落库计划与本次生效配置：这是事后回放与归因的唯一依据 */
    public void savePlan(EdaTask task, String planJson, String plannerMode, String configVersion) {
        taskMapper.update(null, Wrappers.<EdaTask>lambdaUpdate()
                .eq(EdaTask::getId, task.getId())
                .set(EdaTask::getPlanJson, planJson)
                .set(EdaTask::getPlannerMode, plannerMode)
                .set(EdaTask::getConfigVersion, configVersion)
                .set(EdaTask::getUpdatedAt, LocalDateTime.now()));
        task.setPlanJson(planJson);
        task.setPlannerMode(plannerMode);
        task.setConfigVersion(configVersion);
    }

    public void heartbeat(EdaTask task) {
        taskMapper.update(null, Wrappers.<EdaTask>lambdaUpdate()
                .eq(EdaTask::getId, task.getId())
                .eq(EdaTask::getStatus, EdaTaskStatus.RUNNING.name())
                .set(EdaTask::getLeaseUntil, LocalDateTime.now().plusSeconds(leaseSeconds)));
    }

    /** 进入等待确认：记下停在第几步，人工确认后从该步继续 */
    public void waitConfirmation(EdaTask task, int stepNo, Map<String, Object> result) {
        transition(task.getId(), EdaTaskStatus.WAITING_CONFIRMATION, "高风险操作待确认", "system", update -> update
                .set(EdaTask::getResultJson, toJson(result))
                .set(EdaTask::getResumeStep, stepNo)
                .set(EdaTask::getResumeConfirmed, 0));
        finishAttempt(task, EdaTaskStatus.WAITING_CONFIRMATION, null, null);
        task.setResumeStep(stepNo);
        task.setResumeConfirmed(0);
    }

    /** 记录执行进度：下一步从哪开始、是否已确认 */
    public void markProgress(EdaTask task, int nextStep, boolean confirmed) {
        int flag = confirmed ? 1 : 0;
        taskMapper.update(null, Wrappers.<EdaTask>lambdaUpdate()
                .eq(EdaTask::getId, task.getId())
                .set(EdaTask::getResumeStep, nextStep)
                .set(EdaTask::getResumeConfirmed, flag));
        task.setResumeStep(nextStep);
        task.setResumeConfirmed(flag);
    }

    public void succeed(EdaTask task, Map<String, Object> result, double reward, Map<String, Object> cost) {
        transition(task.getId(), EdaTaskStatus.SUCCEEDED, "执行完成", "system", update -> update
                .set(EdaTask::getResultJson, toJson(result))
                .set(EdaTask::getReward, BigDecimal.valueOf(reward).setScale(4, RoundingMode.HALF_UP))
                .set(EdaTask::getCostJson, toJson(cost))
                .set(EdaTask::getErrorCode, null)
                .set(EdaTask::getErrorMessage, null));
        finishAttempt(task, EdaTaskStatus.SUCCEEDED, null, null);
    }

    /**
     * 失败处理：可重试且还有次数时退回队列（指数退避），否则落到 FAILED/TIMEOUT。
     *
     * @return 是否已排入重试
     */
    public boolean fail(EdaTask task, EdaErrorCode code, String message, boolean retryable, String actor) {
        EdaTask current = taskMapper.selectById(task.getId());
        if (current == null) {
            return false;
        }
        EdaTaskStatus status = EdaTaskStatus.parse(current.getStatus());
        if (status == null || status.terminal()) {
            return false;
        }
        boolean canRetry = retryable
                && (current.getAttemptCount() == null || current.getAttemptCount() < current.getMaxAttempts());
        if (canRetry) {
            int delay = backoffSeconds * (1 << Math.max(0, current.getAttemptCount() - 1));
            int wait = Math.min(60, Math.max(backoffSeconds, delay));
            transition(current.getId(), EdaTaskStatus.QUEUED, code.name() + "：" + message, actor, update -> update
                    .set(EdaTask::getWorkerId, null)
                    .set(EdaTask::getLeaseUntil, null)
                    .set(EdaTask::getNextRunAt, LocalDateTime.now().plusSeconds(wait))
                    .set(EdaTask::getErrorCode, code.name())
                    .set(EdaTask::getErrorMessage, truncateText(message, 480)));
            finishAttempt(task, EdaTaskStatus.FAILED, code, message + "（将重试）");
            return true;
        }
        EdaTaskStatus terminal = code == EdaErrorCode.TIMEOUT ? EdaTaskStatus.TIMEOUT : EdaTaskStatus.FAILED;
        transition(current.getId(), terminal, code.name() + "：" + message, actor, update -> update
                .set(EdaTask::getWorkerId, null)
                .set(EdaTask::getLeaseUntil, null)
                .set(EdaTask::getErrorCode, code.name())
                .set(EdaTask::getErrorMessage, truncateText(message, 480)));
        finishAttempt(task, terminal, code, message);
        return false;
    }

    public void cancel(EdaTask task, String actor) {
        EdaTask current = taskMapper.selectById(task.getId());
        if (current == null) {
            return;
        }
        EdaTaskStatus status = EdaTaskStatus.parse(current.getStatus());
        if (status == null || !EdaTaskStateMachine.cancellable(status)) {
            throw new IllegalStateException("当前状态不可取消：" + current.getStatus());
        }
        transition(current.getId(), EdaTaskStatus.CANCELLED, "用户取消", actor, update -> update
                .set(EdaTask::getWorkerId, null)
                .set(EdaTask::getLeaseUntil, null));
        finishAttempt(task, EdaTaskStatus.CANCELLED, null, null);
    }

    /** 人工重试：只允许 FAILED / TIMEOUT，新建一次 attempt */
    public EdaTask retry(EdaTask task, String actor) {
        EdaTaskStatus status = EdaTaskStatus.parse(task.getStatus());
        if (!EdaTaskStateMachine.canTransit(status, EdaTaskStatus.QUEUED)) {
            throw new IllegalStateException("当前状态不可重试：" + task.getStatus());
        }
        int maxAttempts = (task.getMaxAttempts() == null ? defaultMaxAttempts : task.getMaxAttempts()) + 1;
        transition(task.getId(), EdaTaskStatus.QUEUED, "人工重试", actor, update -> update
                .set(EdaTask::getWorkerId, null)
                .set(EdaTask::getLeaseUntil, null)
                .set(EdaTask::getNextRunAt, LocalDateTime.now())
                .set(EdaTask::getFinishedAt, null)
                .set(EdaTask::getMaxAttempts, maxAttempts));
        task.setStatus(EdaTaskStatus.QUEUED.name());
        task.setMaxAttempts(maxAttempts);
        task.setFinishedAt(null);
        return task;
    }

    /** 确认后继续：WAITING_CONFIRMATION -> QUEUED，由 Worker 从未执行的步骤继续 */
    public EdaTask confirm(EdaTask task, String actor) {
        EdaTaskStatus status = EdaTaskStatus.parse(task.getStatus());
        if (status != EdaTaskStatus.WAITING_CONFIRMATION) {
            throw new IllegalStateException("当前状态无需确认：" + task.getStatus());
        }
        transition(task.getId(), EdaTaskStatus.QUEUED, "人工确认后继续", actor, update -> update
                .set(EdaTask::getWorkerId, null)
                .set(EdaTask::getLeaseUntil, null)
                .set(EdaTask::getNextRunAt, LocalDateTime.now())
                .set(EdaTask::getResumeConfirmed, 1));
        task.setStatus(EdaTaskStatus.QUEUED.name());
        task.setResumeConfirmed(1);
        return task;
    }

    /**
     * 看门狗：回收租约过期的 RUNNING 任务。
     * 服务重启或 Worker 崩溃时，任务不会永远卡在 RUNNING。
     */
    public int recoverExpiredLeases() {
        LocalDateTime now = LocalDateTime.now();
        List<EdaTask> expired = taskMapper.selectList(Wrappers.<EdaTask>lambdaQuery()
                .eq(EdaTask::getStatus, EdaTaskStatus.RUNNING.name())
                .isNotNull(EdaTask::getLeaseUntil)
                .lt(EdaTask::getLeaseUntil, now)
                .last("limit 50"));
        int recovered = 0;
        for (EdaTask task : expired) {
            EdaTask patch = new EdaTask();
            patch.setStatus(EdaTaskStatus.QUEUED.name());
            patch.setWorkerId(null);
            patch.setNextRunAt(now);
            patch.setUpdatedAt(now);
            patch.setErrorMessage("执行租约过期，已重新排队");
            int rows = taskMapper.update(patch, Wrappers.<EdaTask>lambdaUpdate()
                    .eq(EdaTask::getId, task.getId())
                    .eq(EdaTask::getStatus, EdaTaskStatus.RUNNING.name())
                    .lt(EdaTask::getLeaseUntil, now)
                    .set(EdaTask::getLeaseUntil, null)
                    .set(EdaTask::getWorkerId, null));
            if (rows == 1) {
                appendEvent(task.getId(), EdaTaskStatus.RUNNING, EdaTaskStatus.QUEUED,
                        "租约过期回收", "watchdog");
                finishAttempt(task, EdaTaskStatus.FAILED, EdaErrorCode.LEASE_LOST, "租约过期");
                recovered++;
            }
        }
        return recovered;
    }

    /** 超时兜底：只处理正在执行的任务；等待人工确认不计入执行时长 */
    public int sweepTimeouts() {
        LocalDateTime now = LocalDateTime.now();
        List<EdaTask> running = taskMapper.selectList(Wrappers.<EdaTask>lambdaQuery()
                .eq(EdaTask::getStatus, EdaTaskStatus.RUNNING.name())
                .isNotNull(EdaTask::getStartedAt)
                .last("limit 100"));
        int swept = 0;
        for (EdaTask task : running) {
            int timeout = task.getTimeoutSeconds() == null ? 60 : task.getTimeoutSeconds();
            if (task.getStartedAt().plusSeconds(timeout).isAfter(now)) {
                continue;
            }
            fail(task, EdaErrorCode.TIMEOUT, "执行超过 " + timeout + " 秒", true, "watchdog");
            swept++;
        }
        return swept;
    }

    /** 事件 + 步骤详情，供接口回放 */
    public Map<String, Object> detail(EdaTask task) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("taskNo", task.getTaskNo());
        view.put("scene", task.getScene());
        view.put("status", task.getStatus());
        view.put("elderId", task.getElderId());
        view.put("question", task.getQuestion());
        view.put("attemptCount", task.getAttemptCount());
        view.put("maxAttempts", task.getMaxAttempts());
        view.put("stepCount", task.getStepCount());
        view.put("plannerMode", task.getPlannerMode());
        view.put("configVersion", task.getConfigVersion());
        view.put("errorCode", task.getErrorCode());
        view.put("errorMessage", task.getErrorMessage());
        view.put("errorText", EdaErrorCode.messageOf(task.getErrorCode()));
        view.put("reward", task.getReward());
        view.put("createdAt", task.getCreatedAt());
        view.put("startedAt", task.getStartedAt());
        view.put("finishedAt", task.getFinishedAt());
        view.put("result", readJson(task.getResultJson()));
        view.put("plan", readJson(task.getPlanJson()));
        view.put("cost", readJson(task.getCostJson()));
        view.put("attempts", attemptMapper.selectList(Wrappers.<EdaTaskAttempt>lambdaQuery()
                .eq(EdaTaskAttempt::getTaskId, task.getId()).orderByAsc(EdaTaskAttempt::getAttemptNo)));
        view.put("steps", stepMapper.selectList(Wrappers.<EdaTaskStep>lambdaQuery()
                .eq(EdaTaskStep::getTaskId, task.getId())
                .orderByAsc(EdaTaskStep::getAttemptNo).orderByAsc(EdaTaskStep::getStepNo)));
        view.put("events", eventMapper.selectList(Wrappers.<EdaTaskEvent>lambdaQuery()
                .eq(EdaTaskEvent::getTaskId, task.getId()).orderByAsc(EdaTaskEvent::getId)));
        return view;
    }

    public Map<String, Object> stats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        for (EdaTaskStatus status : EdaTaskStatus.values()) {
            Long count = taskMapper.selectCount(Wrappers.<EdaTask>lambdaQuery()
                    .eq(EdaTask::getStatus, status.name()));
            stats.put(status.name(), count == null ? 0 : count);
        }
        return stats;
    }

    /** 状态迁移的唯一入口：CAS 更新 + 事件落库 */
    private void transition(Long taskId, EdaTaskStatus to, String reason, String actor,
                            Consumer<LambdaUpdateWrapper<EdaTask>> customizer) {
        EdaTask current = taskMapper.selectById(taskId);
        if (current == null) {
            throw new IllegalStateException("任务不存在：" + taskId);
        }
        EdaTaskStatus from = EdaTaskStatus.parse(current.getStatus());
        EdaTaskStateMachine.assertCanTransit(from, to);

        LocalDateTime now = LocalDateTime.now();
        LambdaUpdateWrapper<EdaTask> update = Wrappers.<EdaTask>lambdaUpdate()
                .eq(EdaTask::getId, taskId)
                .eq(EdaTask::getStatus, current.getStatus())
                .set(EdaTask::getStatus, to.name())
                .set(EdaTask::getUpdatedAt, now);
        if (to.terminal()) {
            update.set(EdaTask::getFinishedAt, now);
        }
        if (customizer != null) {
            customizer.accept(update);
        }
        int rows = taskMapper.update(null, update);
        if (rows != 1) {
            // 并发变化（如用户取消与 Worker 完成同时发生）优先，交给调用方按最新状态处理
            EdaTask latest = taskMapper.selectById(taskId);
            throw new IllegalStateException("任务状态已变化，当前："
                    + (latest == null ? "unknown" : latest.getStatus()));
        }
        appendEvent(taskId, from, to, reason, actor);
    }

    private void appendEvent(Long taskId, EdaTaskStatus from, EdaTaskStatus to, String reason, String actor) {
        EdaTaskEvent event = new EdaTaskEvent();
        event.setTaskId(taskId);
        event.setFromStatus(from == null ? null : from.name());
        event.setToStatus(to.name());
        event.setReason(truncateText(reason, 190));
        event.setActor(actor);
        event.setCreatedAt(LocalDateTime.now());
        eventMapper.insert(event);
    }

    private void finishAttempt(EdaTask task, EdaTaskStatus status, EdaErrorCode code, String message) {
        EdaTaskAttempt attempt = attemptMapper.selectOne(Wrappers.<EdaTaskAttempt>lambdaQuery()
                .eq(EdaTaskAttempt::getTaskId, task.getId())
                .orderByDesc(EdaTaskAttempt::getAttemptNo)
                .last("limit 1"));
        if (attempt == null || attempt.getFinishedAt() != null) {
            return;
        }
        attempt.setStatus(status.name());
        attempt.setFinishedAt(LocalDateTime.now());
        attempt.setErrorCode(code == null ? null : code.name());
        attempt.setErrorMessage(truncateText(message, 480));
        attemptMapper.updateById(attempt);
    }

    private static String newTaskNo() {
        return "T" + LocalDateTime.now().format(NO_FORMAT)
                + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private Object readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }

    private String truncate(String json) {
        return truncateText(json, MAX_STEP_OUTPUT_CHARS);
    }

    private static String truncateText(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
