package com.example.ylysh.eda;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * EDA 智能体运行时配置：预算、任务超时、Worker 与工具默认参数。
 * <p>
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 在
 * {@code EnvironmentChangeEvent} 时自动 rebind，是构造器注入 {@code @Value} 的
 * 规范化替代路径：使用方在运行时读取，配置中心推送后无需重启即可生效。
 */
@Data
@ConfigurationProperties(prefix = "eda")
public class EdaProperties {

    /** 预算与日配额 */
    private Budget budget = new Budget();

    /** 任务超时 */
    private Task task = new Task();

    /** Worker 并发与批量 */
    private Worker worker = new Worker();

    /** 工具默认版本与超时 */
    private Tool tool = new Tool();

    @Data
    public static class Budget {
        /** 单任务最大步数 */
        private int maxStepsPerTask = 6;
        /** 单任务最大模型调用次数 */
        private int maxModelCallsPerTask = 2;
        /** 单任务最大费用单位 */
        private int maxCostUnitsPerTask = 20;
        /** 单实例每日最大任务数 */
        private int maxTasksPerDay = 5000;
    }

    @Data
    public static class Task {
        /** 任务默认超时秒数 */
        private int defaultTimeoutSeconds = 60;
    }

    @Data
    public static class Worker {
        /** Worker 并发线程数（线程池规模，启动时确定） */
        private int threads = 8;
        /** 单次抢占批量 */
        private int batchSize = 4;
    }

    @Data
    public static class Tool {
        /** 工具默认版本 */
        private String defaultVersion = "1.0";
        /** 工具默认超时毫秒 */
        private int timeoutMs = 8000;
        /** 版本覆盖，形如 toolA=1.1,toolB=2.0 */
        private String versions = "";
    }
}
