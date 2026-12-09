package com.example.ylysh.common;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Redis 固定窗口计数：多副本部署时共享限流配额。
 * <p>
 * key 按窗口编号分桶，首次自增时设置过期时间；Redis 异常时降级放行，
 * 保证限流组件故障不会阻断登录、问答等主流程。
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.shared-state", havingValue = "redis")
public class RedisSharedStateService implements SharedStateService {

    private static final String PREFIX = "ylysh:rate:";

    private final StringRedisTemplate redisTemplate;

    @Override
    public boolean tryAcquire(String key, int limit, long windowMillis) {
        if (key == null || key.isBlank() || limit <= 0 || windowMillis <= 0) {
            return true;
        }
        long now = System.currentTimeMillis();
        long bucket = now / windowMillis;
        String redisKey = PREFIX + key + ":" + bucket;
        try {
            Long count = redisTemplate.opsForValue().increment(redisKey);
            if (count != null && count == 1L) {
                redisTemplate.expire(redisKey, Duration.ofMillis(windowMillis * 2));
            }
            return count == null || count <= limit;
        } catch (Exception e) {
            log.warn("Redis 限流不可用，本次放行 key={}：{}", key, e.getMessage());
            return true;
        }
    }

    @Override
    public void put(String key, String value, long ttlMillis) {
        if (key == null || key.isBlank() || value == null || ttlMillis <= 0) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(key, value, Duration.ofMillis(ttlMillis));
        } catch (Exception e) {
            log.warn("Redis 写入短时效状态失败 key={}：{}", key, e.getMessage());
        }
    }

    @Override
    public String get(String key) {
        if (key == null) {
            return null;
        }
        try {
            return redisTemplate.opsForValue().get(key);
        } catch (Exception e) {
            log.warn("Redis 读取短时效状态失败 key={}：{}", key, e.getMessage());
            return null;
        }
    }

    @Override
    public boolean delete(String key) {
        if (key == null) {
            return false;
        }
        try {
            Boolean deleted = redisTemplate.delete(key);
            return Boolean.TRUE.equals(deleted);
        } catch (Exception e) {
            log.warn("Redis 删除短时效状态失败 key={}：{}", key, e.getMessage());
            return false;
        }
    }
}
