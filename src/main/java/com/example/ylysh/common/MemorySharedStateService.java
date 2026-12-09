package com.example.ylysh.common;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内固定窗口计数：单实例部署的默认实现。
 */
@Service
@ConditionalOnProperty(name = "app.shared-state", havingValue = "memory", matchIfMissing = true)
public class MemorySharedStateService implements SharedStateService {

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    /** 短时效键值（一次性订阅票据等），过期后视为不存在 */
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    @Override
    public boolean tryAcquire(String key, int limit, long windowMillis) {
        if (key == null || key.isBlank() || limit <= 0) {
            return true;
        }
        long now = System.currentTimeMillis();
        Window window = windows.computeIfAbsent(key, ignored -> new Window(now));
        synchronized (window) {
            if (now - window.start >= windowMillis) {
                window.start = now;
                window.count = 0;
            }
            if (window.count >= limit) {
                return false;
            }
            window.count++;
            return true;
        }
    }

    @Override
    public void cleanup(long idleMillis) {
        long now = System.currentTimeMillis();
        windows.entrySet().removeIf(entry -> now - entry.getValue().start > idleMillis);
    }

    @Override
    public int size() {
        return windows.size();
    }

    @Override
    public void put(String key, String value, long ttlMillis) {
        if (key == null || key.isBlank() || value == null || ttlMillis <= 0) {
            return;
        }
        entries.put(key, new Entry(value, System.currentTimeMillis() + ttlMillis));
    }

    @Override
    public String get(String key) {
        if (key == null) {
            return null;
        }
        Entry entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.expireAt <= System.currentTimeMillis()) {
            entries.remove(key);
            return null;
        }
        return entry.value;
    }

    @Override
    public boolean delete(String key) {
        return key != null && entries.remove(key) != null;
    }

    private static class Window {
        private long start;
        private int count;

        private Window(long start) {
            this.start = start;
        }
    }

    private static class Entry {
        private final String value;
        private final long expireAt;

        private Entry(String value, long expireAt) {
            this.value = value;
            this.expireAt = expireAt;
        }
    }
}
