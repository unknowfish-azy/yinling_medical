package com.example.ylysh.eda;

import java.util.Set;

/**
 * 任务状态。命名与落库值一致，避免枚举与字符串两套口径。
 * <p>
 * 只允许前进：除显式重试把 FAILED/TIMEOUT 放回队列外，任何状态都不回退。
 */
public enum EdaTaskStatus {

    /** 已创建但未投递（同一事务内立即投递，保留该状态便于失败排查） */
    CREATED,
    /** 已入队，等待 Worker 抢占 */
    QUEUED,
    /** 执行中，持有租约 */
    RUNNING,
    /** 需要人工确认后继续（高风险写操作） */
    WAITING_CONFIRMATION,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    TIMEOUT;

    public boolean terminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == TIMEOUT;
    }

    /** 终态集合，查询"未结束任务"时使用 */
    public static Set<EdaTaskStatus> terminalStatuses() {
        return Set.of(SUCCEEDED, FAILED, CANCELLED, TIMEOUT);
    }

    public static EdaTaskStatus parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
