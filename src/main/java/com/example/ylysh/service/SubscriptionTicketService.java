package com.example.ylysh.service;

import com.example.ylysh.common.SharedStateService;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * SSE 一次性订阅票据：短时效、单用户单次使用。
 * <p>
 * 事件流接口无法通过 Authorization 头传递 JWT（EventSource 不支持自定义头），
 * 直接把长时效令牌放进 URL 会进入访问日志与浏览器历史。改为先用登录态换取
 * 60 秒内有效的一次性票据，再用票据建立 SSE 连接，泄露后影响面与时间窗都极小。
 */
@Service
@RequiredArgsConstructor
public class SubscriptionTicketService {

    private static final String KEY_PREFIX = "ylysh:sse-ticket:";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SharedStateService sharedState;

    /** 票据有效期（毫秒），默认 60 秒 */
    @Value("${app.sse.ticket-ttl-seconds:60}")
    private long ttlSeconds;

    /** 为指定账号签发一张一次性订阅票据 */
    public String issue(Long userId, String role) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sharedState.put(KEY_PREFIX + ticket, userId + "|" + role, ttlSeconds * 1000);
        return ticket;
    }

    /**
     * 消费票据：读取后立即删除，保证单次使用；过期或不存在返回 null。
     */
    public Claims consume(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return null;
        }
        String value = sharedState.get(KEY_PREFIX + ticket);
        if (value == null) {
            return null;
        }
        sharedState.delete(KEY_PREFIX + ticket);
        int split = value.indexOf('|');
        if (split <= 0) {
            return null;
        }
        try {
            return new Claims(Long.valueOf(value.substring(0, split)), value.substring(split + 1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Getter
    public static class Claims {
        private final Long userId;
        private final String role;

        private Claims(Long userId, String role) {
            this.userId = userId;
            this.role = role;
        }
    }
}
