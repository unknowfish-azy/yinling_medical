package com.example.ylysh.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 模型异步训练任务：训练在后台线程执行，前端轮询进度，避免大样本训练导致 HTTP 超时。
 * <p>
 * 单实例同一时刻只允许一个训练任务，防止并发训练互相覆盖模型文件。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelTrainTaskService {

    private final RiskModelService riskModelService;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "model-train-task");
        thread.setDaemon(true);
        return thread;
    });

    private volatile Map<String, Object> state = idle();

    /**
     * 启动异步训练；已有任务运行时返回 started=false。
     */
    public synchronized Map<String, Object> start(Long operatorId, String operatorName) {
        if ("running".equals(state.get("status"))) {
            Map<String, Object> busy = new LinkedHashMap<>();
            busy.put("started", false);
            busy.put("message", "已有训练任务正在运行，请等待完成");
            busy.put("task", state);
            return busy;
        }
        long taskId = System.currentTimeMillis();
        LocalDateTime startedAt = LocalDateTime.now();
        Map<String, Object> running = new LinkedHashMap<>();
        running.put("status", "running");
        running.put("taskId", taskId);
        running.put("operator", operatorName == null ? "系统" : operatorName);
        running.put("startedAt", startedAt);
        running.put("stage", "读取训练样本并拟合模型");
        state = running;

        executor.submit(() -> {
            Map<String, Object> finished = new LinkedHashMap<>();
            finished.put("taskId", taskId);
            finished.put("operator", operatorName == null ? "系统" : operatorName);
            finished.put("startedAt", startedAt);
            finished.put("finishedAt", LocalDateTime.now());
            finished.put("elapsedMs", Duration.between(startedAt, LocalDateTime.now()).toMillis());
            try {
                Map<String, Object> result = riskModelService.train(operatorId, operatorName);
                boolean trained = Boolean.TRUE.equals(result.get("trained"));
                finished.put("status", trained ? "success" : "failed");
                finished.put("trained", trained);
                finished.put("activated", result.get("activated"));
                finished.put("versionStatus", result.get("versionStatus"));
                finished.put("gate", result.get("gate"));
                finished.put("message", result.get("message"));
            } catch (Exception e) {
                log.error("异步模型训练失败", e);
                finished.put("status", "failed");
                finished.put("trained", false);
                finished.put("message", "训练失败：" + e.getMessage());
            }
            state = finished;
        });

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("started", true);
        response.put("task", state);
        return response;
    }

    /** 查询当前/最近一次训练任务状态 */
    public Map<String, Object> status() {
        Map<String, Object> current = new LinkedHashMap<>(state);
        Object startedAt = current.get("startedAt");
        if ("running".equals(current.get("status")) && startedAt instanceof LocalDateTime time) {
            current.put("elapsedMs", Duration.between(time, LocalDateTime.now()).toMillis());
        }
        return current;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    private Map<String, Object> idle() {
        Map<String, Object> idle = new LinkedHashMap<>();
        idle.put("status", "idle");
        idle.put("message", "暂无训练任务");
        return idle;
    }
}
