package com.example.ylysh.common;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 登录失败计数与锁定：基于 {@link SharedStateService}，可随 {@code APP_SHARED_STATE=redis}
 * 切换为多实例共享，替代单机 {@code ConcurrentHashMap} 实现。
 * <p>
 * 计数 key 由调用方携带维度（用户名 / 来源 IP），达到阈值后在窗口内拒绝登录尝试。
 */
@Component
@RequiredArgsConstructor
public class LoginAttemptGuard {

    private static final String KEY_PREFIX = "login-attempt:";

    private final SharedStateService sharedState;

    /** 账号维度最大失败次数 */
    @Value("${app.login-attempt.max-failures:5}")
    private int maxFailures;

    /** 锁定窗口（秒），计数在窗口内有效 */
    @Value("${app.login-attempt.lock-seconds:600}")
    private long lockSeconds;

    /** 单 IP 维度最大失败次数，防分布式撞库 */
    @Value("${app.login-attempt.ip-max-failures:20}")
    private int ipMaxFailures;

    public boolean isUserBlocked(String username) {
        return count(KEY_PREFIX + "user:" + username) >= maxFailures;
    }

    /** 记录一次账号失败；返回 true 表示已触发锁定 */
    public boolean recordUserFailure(String username) {
        return record(KEY_PREFIX + "user:" + username, maxFailures);
    }

    /** 账号当前失败次数，用于剩余可尝试提示 */
    public int userFailures(String username) {
        return count(KEY_PREFIX + "user:" + username);
    }

    public boolean isIpBlocked(String ip) {
        return isBlocked(KEY_PREFIX + "ip:" + ip, ipMaxFailures);
    }

    public void recordIpFailure(String ip) {
        record(KEY_PREFIX + "ip:" + ip, ipMaxFailures);
    }

    public void clearUser(String username) {
        sharedState.delete(KEY_PREFIX + "user:" + username);
    }

    public void clearIp(String ip) {
        sharedState.delete(KEY_PREFIX + "ip:" + ip);
    }

    public long getLockSeconds() {
        return lockSeconds;
    }

    private boolean isBlocked(String key, int limit) {
        return count(key) >= limit;
    }

    private int count(String key) {
        String value = sharedState.get(key);
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private boolean record(String key, int limit) {
        int count = 0;
        String value = sharedState.get(key);
        if (value != null) {
            try {
                count = Integer.parseInt(value);
            } catch (NumberFormatException ignored) {
                count = 0;
            }
        }
        count = Math.min(count + 1, limit);
        sharedState.put(key, String.valueOf(count), lockSeconds * 1000);
        return count >= limit;
    }
}
