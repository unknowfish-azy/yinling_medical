package com.example.ylysh.service;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 家属端短文本语音合成。
 * <p>
 * 与老人端数字人播报复用华为云 SIS，但额外做了两件事：
 * <ol>
 *   <li>进程内缓存：同一句答复只合成一次，重复朗读直接返回缓存，避免重复计费；</li>
 *   <li>8 秒超时：云端不可用时快速失败，前端立刻降级浏览器语音，不阻塞对话。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShortTtsService {

    /** 单次合成文本上限，与前端截断保持一致 */
    private static final int MAX_CHARS = 300;
    /** 缓存条目上限 */
    private static final int MAX_CACHE = 200;
    /** 缓存有效期：30 分钟 */
    private static final long TTL_MILLIS = 30 * 60 * 1000L;
    /** 云端合成超时：超过即降级 */
    private static final long TIMEOUT_SECONDS = 8;

    private final HuaweiCloudService huaweiCloudService;
    private final AgentMetricsService metricsService;

    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "short-tts");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * 合成短文本语音。云端不可用时返回 fallback 标记，由前端使用浏览器语音。
     */
    public Map<String, Object> synthesize(String text) {
        String normalized = text == null ? "" : text.trim();
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("待合成文本不能为空");
        }
        if (normalized.length() > MAX_CHARS) {
            normalized = normalized.substring(0, MAX_CHARS);
        }

        String key = hash(normalized);
        long now = System.currentTimeMillis();
        CacheEntry cached = cache.get(key);
        if (cached != null && now - cached.createdAt < TTL_MILLIS) {
            metricsService.ttsSynthesized(true);
            return result(normalized, cached.audio, true);
        }

        try {
            final String content = normalized;
            Future<byte[]> future = executor.submit(() -> huaweiCloudService.synthesize(content));
            byte[] audio = future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (audio == null || audio.length == 0) {
                throw new IllegalStateException("TTS 返回空音频");
            }
            cache.put(key, new CacheEntry(audio, now));
            evictIfNeeded();
            metricsService.ttsSynthesized(false);
            return result(normalized, audio, false);
        } catch (Exception e) {
            metricsService.ttsFallback();
            log.warn("短文本语音合成失败，前端降级浏览器 TTS，chars={}，原因={}",
                    normalized.length(), e.getMessage());
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("text", normalized);
            data.put("fallback", true);
            data.put("message", "云端语音暂不可用，已切换本地播报");
            return data;
        }
    }

    private Map<String, Object> result(String text, byte[] audio, boolean cached) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", text);
        data.put("audioBase64", Base64.getEncoder().encodeToString(audio));
        data.put("mime", "audio/mpeg");
        data.put("provider", "HuaweiCloud SIS TTS");
        data.put("cached", cached);
        return data;
    }

    private void evictIfNeeded() {
        if (cache.size() <= MAX_CACHE) {
            return;
        }
        cache.entrySet().stream()
                .min(Comparator.comparingLong(entry -> entry.getValue().createdAt))
                .map(Map.Entry::getKey)
                .ifPresent(cache::remove);
    }

    private String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (Exception e) {
            return String.valueOf(text.hashCode());
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    private record CacheEntry(byte[] audio, long createdAt) {
    }
}
