package com.example.ylysh.agent;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 智能体会话记忆：保存最近若干轮问答与上次使用的工具，用于多轮追问与代称消解。
 * <p>
 * 采用内存存储 + 30 分钟过期 + 会话总数上限，避免记忆无限增长；
 * key 由"用户ID:会话ID"组成，确保不同家属、不同会话之间完全隔离。
 */
@Component
public class AgentMemoryStore {

    private static final int MAX_TURNS = 6;
    private static final int MAX_SESSIONS = 500;
    private static final long TTL_MILLIS = 30 * 60 * 1000L;

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    /** 读取会话，过期则清理并返回 null */
    public Session get(String key) {
        Session session = sessions.get(key);
        if (session == null) {
            return null;
        }
        if (System.currentTimeMillis() - session.updatedAt > TTL_MILLIS) {
            sessions.remove(key);
            return null;
        }
        return session;
    }

    /** 记录一轮问答，并更新上次使用的工具与老人 */
    public Session remember(String key, Long elderId, List<String> tools, String question, String answer) {
        Session session = sessions.computeIfAbsent(key, ignored -> new Session());
        session.lastElderId = elderId;
        session.lastTools = new ArrayList<>(tools);
        session.history.add(new Turn(question, answer));
        while (session.history.size() > MAX_TURNS) {
            session.history.remove(0);
        }
        session.updatedAt = System.currentTimeMillis();
        evictIfNeeded();
        return session;
    }

    private void evictIfNeeded() {
        if (sessions.size() <= MAX_SESSIONS) {
            return;
        }
        sessions.entrySet().stream()
                .min(Comparator.comparingLong(entry -> entry.getValue().updatedAt))
                .map(Map.Entry::getKey)
                .ifPresent(sessions::remove);
    }

    public static class Session {
        private Long lastElderId;
        private List<String> lastTools = new ArrayList<>();
        private final List<Turn> history = new ArrayList<>();
        private long updatedAt = System.currentTimeMillis();

        public Long getLastElderId() {
            return lastElderId;
        }

        public List<String> getLastTools() {
            return lastTools;
        }

        public List<Turn> getHistory() {
            return history;
        }

        public int getRounds() {
            return history.size();
        }
    }

    public record Turn(String question, String answer) {
    }
}
