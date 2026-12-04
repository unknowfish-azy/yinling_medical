package com.example.ylysh.agent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 答复级语义缓存：同一家庭在短时间内反复问同一件事（「她今天吃药了吗」），
 * 直接复用上次已通过事实校验的答复，省一次大模型调用。
 * <p>
 * 只缓存事实型答复，且写操作、待确认动作、多轮承接句都不入缓存；
 * 任何写操作成功后整体失效，避免「刚改完提醒时间，回答还是旧的」。
 */
public final class AgentAnswerCache {

    private static final int DEFAULT_MAX = 200;
    private static final long DEFAULT_TTL_MILLIS = 120_000;

    private final int maxEntries;
    private final long ttlMillis;
    /** accessOrder=true：命中即刷新到队尾，淘汰最久未用的 */
    private final Map<String, Cached> entries = new LinkedHashMap<>(32, 0.75f, true);

    public AgentAnswerCache() {
        this(DEFAULT_MAX, DEFAULT_TTL_MILLIS);
    }

    public AgentAnswerCache(int maxEntries, long ttlMillis) {
        this.maxEntries = Math.max(8, maxEntries);
        this.ttlMillis = Math.max(1_000, ttlMillis);
    }

    /**
     * 生成缓存键。归一化问法，忽略标点与空格；页面与角色参与键，
     * 因为同一句话在不同页面会走不同兜底取数。
     */
    public String key(Long userId, Long elderId, String role, String page, String question) {
        return (userId == null ? 0 : userId) + "|" + (elderId == null ? 0 : elderId) + "|"
                + (role == null ? "safety" : role) + "|" + (page == null ? "" : page) + "|"
                + normalize(question);
    }

    public synchronized Cached get(String key) {
        if (key == null) {
            return null;
        }
        Cached cached = entries.get(key);
        if (cached == null) {
            return null;
        }
        if (System.currentTimeMillis() - cached.at() > ttlMillis) {
            entries.remove(key);
            return null;
        }
        return cached;
    }

    public synchronized void put(String key, String reply, String provider) {
        put(key, reply, provider, Map.of());
    }

    /**
     * 缓存答复时一并保存证据链，命中缓存后仍能上报 tools/citations/verification，
     * 而不是只复用文本、丢掉「凭什么这么答」。
     */
    public synchronized void put(String key, String reply, String provider,
                                 Map<String, Object> evidence) {
        if (key == null || reply == null || reply.isBlank()) {
            return;
        }
        entries.put(key, new Cached(reply, provider, System.currentTimeMillis(), evidence));
        while (entries.size() > maxEntries) {
            String oldest = entries.keySet().iterator().next();
            entries.remove(oldest);
        }
    }

    /** 写操作成功后整体失效：宁可多查一次，也不让旧答复盖过新事实 */
    public synchronized void invalidate() {
        entries.clear();
    }

    public synchronized int size() {
        return entries.size();
    }

    public static String normalize(String question) {
        if (question == null) {
            return "";
        }
        return question.toLowerCase()
                .replaceAll("[\\s\\p{Punct}，。？！、；：\"'“”‘’]", "")
                .trim();
    }

    /** @param at 写入时间（毫秒）；@param evidence 生成该答复时的证据链快照 */
    public record Cached(String reply, String provider, long at, Map<String, Object> evidence) {
        public Cached(String reply, String provider, long at) {
            this(reply, provider, at, Map.of());
        }

        public Cached {
            evidence = evidence == null ? Map.of() : evidence;
        }
    }
}
