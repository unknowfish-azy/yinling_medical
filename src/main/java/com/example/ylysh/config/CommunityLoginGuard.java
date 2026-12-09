package com.example.ylysh.config;

import com.example.ylysh.common.LoginAttemptGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 社区账号登录防爆破：同一账号连续失败 5 次后锁定 10 分钟，登录成功立即清零。
 * <p>
 * 计数委托 {@link LoginAttemptGuard}（基于 {@code SharedStateService}），
 * 生产多实例部署可通过 {@code APP_SHARED_STATE=redis} 共享锁定状态。
 */
@Component
@RequiredArgsConstructor
public class CommunityLoginGuard {

    private final LoginAttemptGuard guard;

    /** 是否处于锁定期 */
    public boolean isLocked(String username) {
        return guard.isUserBlocked(username);
    }

    /** 剩余锁定秒数，未锁定返回 0 */
    public long remainingSeconds(String username) {
        return guard.isUserBlocked(username) ? guard.getLockSeconds() : 0;
    }

    /** 记录一次失败；达到阈值时进入锁定期 */
    public void recordFailure(String username) {
        guard.recordUserFailure(username);
    }

    /** 剩余可尝试次数，用于提示 */
    public int remainingAttempts(String username) {
        return Math.max(5 - guard.userFailures(username), 0);
    }

    public void clear(String username) {
        guard.clearUser(username);
    }

    /** 来源 IP 是否触发锁定 */
    public boolean isIpBlocked(String ip) {
        return guard.isIpBlocked(ip);
    }

    /** 记录一次来源 IP 失败 */
    public void recordIpFailure(String ip) {
        guard.recordIpFailure(ip);
    }
}
