package com.example.ylysh.common;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 轻量限流：固定窗口计数，按 key（用户/账号/IP）隔离。
 * <p>
 * 用于保护登录、智能体问答与语音合成等容易被脚本高频调用的接口。
 * 默认单实例内存计数；配置 {@code app.shared-state=redis} 后自动切换为 Redis 共享计数。
 */
@Service
@RequiredArgsConstructor
public class RateLimitService {

    private final SharedStateService sharedState;

    /**
     * 尝试获取一次调用配额。
     *
     * @param key          限流维度，如 "login:li"、"agent:12"
     * @param limit        窗口内最大次数
     * @param windowMillis 窗口长度（毫秒）
     * @return true 表示放行
     */
    public boolean tryAcquire(String key, int limit, long windowMillis) {
        return sharedState.tryAcquire(key, limit, windowMillis);
    }

    /** 定期清理长期未使用的 key，避免内存无限增长 */
    public void cleanup(long idleMillis) {
        sharedState.cleanup(idleMillis);
    }

    public int size() {
        return sharedState.size();
    }
}
