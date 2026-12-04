package com.example.ylysh.config;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 社区账号登录防爆破：同一账号连续失败 5 次后锁定 10 分钟，登录成功立即清零。
 * <p>
 * 使用进程内计数，避免为低频登录场景引入额外存储；多实例部署时可替换为 Redis。
 */
@Component
public class CommunityLoginGuard {

    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK_DURATION = Duration.ofMinutes(10);
    private static final Duration ATTEMPT_TTL = Duration.ofHours(2);

    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

    /** 是否处于锁定期 */
    public boolean isLocked(String username) {
        Attempt attempt = attempts.get(key(username));
        if (attempt == null || attempt.lockedUntil == null) {
            return false;
        }
        if (attempt.lockedUntil.isAfter(LocalDateTime.now())) {
            return true;
        }
        attempts.remove(key(username));
        return false;
    }

    /** 剩余锁定秒数，未锁定返回 0 */
    public long remainingSeconds(String username) {
        Attempt attempt = attempts.get(key(username));
        if (attempt == null || attempt.lockedUntil == null) {
            return 0;
        }
        long seconds = Duration.between(LocalDateTime.now(), attempt.lockedUntil).getSeconds();
        return Math.max(seconds, 0);
    }

    /** 记录一次失败；达到阈值时进入锁定期 */
    public void recordFailure(String username) {
        cleanExpired();
        attempts.compute(key(username), (key, exist) -> {
            int failures = exist == null ? 0 : exist.failures + 1;
            LocalDateTime now = LocalDateTime.now();
            if (failures >= MAX_FAILURES) {
                return new Attempt(failures, now.plus(LOCK_DURATION), now);
            }
            return new Attempt(failures, null, now);
        });
    }

    /** 剩余可尝试次数，用于提示 */
    public int remainingAttempts(String username) {
        Attempt attempt = attempts.get(key(username));
        return attempt == null ? MAX_FAILURES : Math.max(MAX_FAILURES - attempt.failures, 0);
    }

    public void clear(String username) {
        attempts.remove(key(username));
    }

    private void cleanExpired() {
        LocalDateTime now = LocalDateTime.now();
        attempts.entrySet().removeIf(entry -> {
            Attempt attempt = entry.getValue();
            LocalDateTime base = attempt.lockedUntil != null ? attempt.lockedUntil : attempt.lastFailureAt;
            return base != null && base.plus(ATTEMPT_TTL).isBefore(now);
        });
    }

    private String key(String username) {
        return username == null ? "" : username.trim().toLowerCase();
    }

    private record Attempt(int failures, LocalDateTime lockedUntil, LocalDateTime lastFailureAt) {
    }
}
