package com.example.ylysh.eda;

import com.example.ylysh.entity.EdaTask;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 异步 Worker：只做"抢任务 + 交给运行时"，不在调度线程里执行业务。
 * <p>
 * 与 API 解耦：同一个 jar 通过 {@code EDA_WORKER_ENABLED} 决定是否承担 Worker 角色。
 * 多副本部署时靠数据库 CAS 抢占，不需要额外的分布式锁。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "eda.worker.enabled", havingValue = "true", matchIfMissing = true)
public class EdaWorker {

    private final EdaTaskService taskService;
    private final EdaAgentRuntime runtime;
    private final ExecutorService executor;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final String workerId;
    private final int concurrency;
    private final EdaProperties edaProperties;

    public EdaWorker(EdaTaskService taskService,
                     EdaAgentRuntime runtime,
                     EdaProperties edaProperties,
                     @Value("${HOSTNAME:local}") String hostname) {
        this.taskService = taskService;
        this.runtime = runtime;
        // 线程池规模属结构性参数，启动时确定，不随配置刷新变化
        this.concurrency = Math.max(1, edaProperties.getWorker().getThreads());
        this.edaProperties = edaProperties;
        this.executor = Executors.newFixedThreadPool(concurrency, runnable -> {
            Thread thread = new Thread(runnable, "eda-worker-task");
            thread.setDaemon(true);
            return thread;
        });
        this.workerId = hostname + "-" + pid() + "-"
                + UUID.randomUUID().toString().substring(0, 4);
    }

    private static String pid() {
        String name = ManagementFactory.getRuntimeMXBean().getName();
        int at = name.indexOf('@');
        return at > 0 ? name.substring(0, at) : name;
    }

    public String workerId() {
        return workerId;
    }

    @Scheduled(fixedDelayString = "${eda.worker.poll-interval-ms:1000}")
    public void poll() {
        int free = concurrency - inFlight.get();
        if (free <= 0) {
            return;
        }
        List<EdaTask> tasks;
        try {
            tasks = taskService.claim(workerId,
                    Math.min(free, Math.max(1, edaProperties.getWorker().getBatchSize())));
        } catch (Exception e) {
            log.warn("抢占任务失败，下个周期重试：{}", e.getMessage());
            return;
        }
        for (EdaTask task : tasks) {
            inFlight.incrementAndGet();
            executor.submit(() -> {
                try {
                    runtime.run(task, workerId);
                } catch (Exception e) {
                    // 运行时内部已把异常转成任务状态；这里只兜住"连状态都写不进去"的极端情况
                    log.error("任务 {} 执行线程异常", task.getTaskNo(), e);
                } finally {
                    inFlight.decrementAndGet();
                }
            });
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
