package com.example.ylysh.common;

/**
 * 共享状态抽象：限流等跨请求计数。
 * <p>
 * 单实例部署使用进程内实现；配置 {@code app.shared-state=redis} 后切换为 Redis，
 * 多副本之间共享同一份计数，避免“每个副本各放行一份配额”。
 */
public interface SharedStateService {

    /**
     * 尝试获取一次配额（固定窗口）。
     *
     * @param key          限流维度，如 "login:li"
     * @param limit        窗口内最大次数
     * @param windowMillis 窗口长度（毫秒）
     * @return true 表示放行
     */
    boolean tryAcquire(String key, int limit, long windowMillis);

    /** 清理长期未使用的 key（Redis 实现由 TTL 自动回收） */
    default void cleanup(long idleMillis) {
    }

    /** 当前跟踪的 key 数量，用于运维观测 */
    default int size() {
        return 0;
    }
}
