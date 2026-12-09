package com.example.ylysh.service;

import com.example.ylysh.common.SharedStateService;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * JWT 主动吊销（黑名单）：以 {@code jti} 为键，在令牌剩余有效期内拒绝其继续访问。
 * <p>
 * 存储复用 {@link SharedStateService}，{@code APP_SHARED_STATE=redis} 时支持多实例共享；
 * 未设置 {@code jti} 的旧令牌无法吊销，仅对改造后签发的令牌生效。
 */
@Service
@RequiredArgsConstructor
public class TokenBlacklistService {

    private static final String KEY_PREFIX = "ylysh:token:blacklist:";

    private final SharedStateService sharedState;

    /** 吊销记录最大保留时长（秒），默认与令牌有效期一致 */
    @Value("${app.token.blacklist-ttl-seconds:43200}")
    private long blacklistTtlSeconds;

    /** 将令牌加入黑名单，返回是否成功 */
    public boolean revoke(String jti, long remainingMillis) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        long ttl = Math.min(Math.max(remainingMillis, 1000), blacklistTtlSeconds * 1000);
        sharedState.put(KEY_PREFIX + jti, "1", ttl);
        return true;
    }

    public boolean revoke(Claims claims) {
        if (claims == null || claims.getId() == null) {
            return false;
        }
        long remaining = claims.getExpiration().getTime() - System.currentTimeMillis();
        return revoke(claims.getId(), remaining);
    }

    public boolean isRevoked(String jti) {
        return jti != null && sharedState.get(KEY_PREFIX + jti) != null;
    }
}
