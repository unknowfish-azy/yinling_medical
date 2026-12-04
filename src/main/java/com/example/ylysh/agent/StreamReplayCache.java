package com.example.ylysh.agent;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 流式问答结果短缓存：用于断线后的快速恢复。
 * <p>
 * SSE 连接中断时，前端带上 resume 标记重新请求，若同一用户同一会话在
 * {@link #TTL_MILLIS} 内已经生成过完整答复，直接回放缓存，避免重复调用大模型。
 */
@Component
public class StreamReplayCache {

    private static final long TTL_MILLIS = 60_000L;
    private static final int MAX_ENTRIES = 200;

    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    public void save(String key, String text, Map<String, Object> data) {
        if (key == null || text == null || text.isBlank()) {
            return;
        }
        cache.put(key, new Entry(text, data, System.currentTimeMillis()));
        if (cache.size() > MAX_ENTRIES) {
            cache.entrySet().stream()
                    .min((left, right) -> Long.compare(left.getValue().createdAt, right.getValue().createdAt))
                    .map(Map.Entry::getKey)
                    .ifPresent(cache::remove);
        }
    }

    public Entry get(String key) {
        if (key == null) {
            return null;
        }
        Entry entry = cache.get(key);
        if (entry == null) {
            return null;
        }
        if (System.currentTimeMillis() - entry.createdAt > TTL_MILLIS) {
            cache.remove(key);
            return null;
        }
        return entry;
    }

    public void clear(String key) {
        if (key != null) {
            cache.remove(key);
        }
    }

    public record Entry(String text, Map<String, Object> data, long createdAt) {
    }
}
