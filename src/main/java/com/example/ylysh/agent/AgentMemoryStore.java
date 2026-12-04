package com.example.ylysh.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 智能体会话记忆：保存最近若干轮问答与上次使用的工具，用于多轮追问与代称消解。
 * <p>
 * 采用"内存 + 本地文件"双层存储：
 * <ul>
 *   <li>key 由"用户ID:会话ID"组成，确保不同家属、不同会话之间完全隔离；</li>
 *   <li>每次问答后异步落盘，应用重启后仍能恢复最近会话；</li>
 *   <li>超过 {@link #MAX_TURNS} 轮的旧问答会压缩成摘要，既保留上下文又控制长度。</li>
 * </ul>
 */
@Slf4j
@Component
public class AgentMemoryStore {

    private static final int MAX_TURNS = 6;
    private static final int MAX_SESSIONS = 500;
    private static final long TTL_MILLIS = 30 * 60 * 1000L;
    /** 摘要保留的最大字符数，避免长会话无限膨胀 */
    private static final int SUMMARY_MAX_LENGTH = 400;

    /** 上下文 token 预算：超过触发阈值后保留最近若干轮，其余压缩进四段摘要 */
    @Value("${care.agent.context.max-tokens:6000}")
    private int contextMaxTokens = 6000;
    @Value("${care.agent.context.trigger-ratio:0.5}")
    private double contextTriggerRatio = 0.5;
    @Value("${care.agent.context.retain-turns:3}")
    private int retainTurns = 3;
    @Value("${care.agent.context.summary-max-chars:600}")
    private int summaryMaxChars = 600;
    @Value("${care.agent.context.compaction-enabled:true}")
    private boolean compactionEnabled = true;

    private final ObjectMapper objectMapper;
    private final Path storePath;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public AgentMemoryStore(ObjectMapper objectMapper,
                            @Value("${agent.memory.path:./data/agent-sessions.json}") String path) {
        this.objectMapper = objectMapper;
        this.storePath = Paths.get(path).toAbsolutePath();
    }

    /** 启动时恢复最近 30 分钟内的会话，过期数据直接丢弃 */
    @PostConstruct
    public void load() {
        if (!Files.isRegularFile(storePath)) {
            return;
        }
        try {
            PersistedStore store = objectMapper.readValue(storePath.toFile(), PersistedStore.class);
            if (store == null || store.sessions == null) {
                return;
            }
            long now = System.currentTimeMillis();
            store.sessions.forEach((key, persisted) -> {
                if (persisted == null || now - persisted.updatedAt > TTL_MILLIS) {
                    return;
                }
                Session session = new Session();
                session.lastElderId = persisted.lastElderId;
                session.lastTools = persisted.lastTools == null
                        ? new ArrayList<>() : new ArrayList<>(persisted.lastTools);
                if (persisted.history != null) {
                    session.seed(persisted.history);
                }
                session.summary = persisted.summary;
                session.updatedAt = persisted.updatedAt;
                sessions.put(key, session);
            });
            log.info("智能体会话记忆加载完成，恢复 {} 个会话：{}", sessions.size(), storePath);
        } catch (Exception e) {
            log.warn("智能体会话记忆加载失败，按空会话启动：{}", e.getMessage());
        }
    }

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
        synchronized (session) {
            session.lastElderId = elderId;
            session.lastTools = new ArrayList<>(tools);
            session.history.add(new Turn(question, answer));
            // 先按 token 压力压缩：保留最近 retainTurns 轮，其余交给四段摘要
            compactByTokenBudget(session);
            // 再按轮次硬上限兜底：短会话不会触发 token 压缩，仍需防止无限增长
            while (session.history.size() > MAX_TURNS) {
                appendSummary(session, session.history.remove(0));
            }
            session.updatedAt = System.currentTimeMillis();
        }
        evictIfNeeded();
        persist();
        return session;
    }

    /**
     * token 预算压缩：历史估算超过 {@code maxTokens × triggerRatio} 时，
     * 保留最新 {@code retainTurns} 轮，其余被裁问答交给 {@link AgentSummaryComposer}。
     * 摘要生成异常时退回旧的逐条摘要，保证历史不丢。
     */
    private void compactByTokenBudget(Session session) {
        if (!compactionEnabled) {
            return;
        }
        int threshold = (int) Math.floor(contextMaxTokens * contextTriggerRatio);
        int retain = Math.max(1, Math.min(retainTurns, MAX_TURNS));
        if (AgentTokenEstimator.estimateHistory(session.history, session.summary) <= threshold) {
            return;
        }
        List<Turn> evicted = new ArrayList<>();
        // 一旦超过阈值就压到保留轮次，而不是只删到刚好低于阈值：
        // 后者会在每轮都删一条，摘要频繁重写，最近上下文反而不稳定。
        while (session.history.size() > retain) {
            evicted.add(session.history.remove(0));
        }
        if (evicted.isEmpty()) {
            return;
        }
        try {
            session.summary = AgentSummaryComposer.compose(session.summary, evicted, summaryMaxChars);
        } catch (Exception e) {
            log.warn("会话摘要压缩失败，退回逐条摘要：{}", e.getMessage());
            for (Turn turn : evicted) {
                appendSummary(session, turn);
            }
        }
    }

    /** 把被裁剪的旧问答压缩进摘要，保留更早上下文的"记忆" */
    private void appendSummary(Session session, Turn turn) {
        if (turn == null) {
            return;
        }
        StringBuilder summary = new StringBuilder(session.summary == null ? "" : session.summary);
        if (summary.length() > 0) {
            summary.append("；");
        }
        summary.append("Q:").append(abbreviate(turn.question()))
                .append(" A:").append(abbreviate(turn.answer()));
        if (summary.length() > SUMMARY_MAX_LENGTH) {
            summary.delete(0, summary.length() - SUMMARY_MAX_LENGTH);
        }
        session.summary = summary.toString();
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 60 ? text.substring(0, 60) + "…" : text;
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

    /** 会话落盘：写入失败只记录日志，不影响正常问答 */
    private synchronized void persist() {
        try {
            Path parent = storePath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            PersistedStore store = new PersistedStore();
            store.sessions = new LinkedHashMap<>();
            sessions.forEach((key, session) -> {
                PersistedSession persisted = new PersistedSession();
                synchronized (session) {
                    persisted.lastElderId = session.lastElderId;
                    persisted.lastTools = session.lastTools;
                    persisted.history = session.historySnapshot();
                    persisted.summary = session.summary;
                    persisted.updatedAt = session.updatedAt;
                }
                store.sessions.put(key, persisted);
            });
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(storePath.toFile(), store);
        } catch (Exception e) {
            log.warn("智能体会话落盘失败：{}", e.getMessage());
        }
    }

    public static class Session {
        private Long lastElderId;
        private List<String> lastTools = new ArrayList<>();
        private final List<Turn> history = new ArrayList<>();
        private String summary;
        private long updatedAt = System.currentTimeMillis();

        public Long getLastElderId() {
            return lastElderId;
        }

        public List<String> getLastTools() {
            return lastTools;
        }

        /**
         * 历史快照：拼提示词与落盘时用副本，避免与同一会话的下一次问答并发写 ArrayList
         * （同一家属手机与平板同时提问时，遍历中途被 add 会抛 ConcurrentModificationException）。
         */
        public synchronized List<Turn> historySnapshot() {
            return List.copyOf(history);
        }

        /** 摘要与历史的同一时刻快照，拼提示词时两者必须来自同一轮次，不能一边新一边旧 */
        public synchronized Snapshot snapshot() {
            return new Snapshot(summary, List.copyOf(history));
        }

        /** 会话快照 */
        public record Snapshot(String summary, List<Turn> turns) {
        }

        /** 启动恢复时一次性灌入历史，不经过逐轮裁剪 */
        void seed(List<Turn> turns) {
            if (turns != null) {
                history.addAll(turns);
            }
        }

        synchronized int rounds() {
            return history.size();
        }

        public synchronized String getSummary() {
            return summary;
        }

        public int getRounds() {
            return rounds();
        }
    }

    public record Turn(String question, String answer) {
    }

    /** 落盘结构：key -> 会话快照 */
    public static class PersistedStore {
        public Map<String, PersistedSession> sessions = new LinkedHashMap<>();
    }

    public static class PersistedSession {
        public Long lastElderId;
        public List<String> lastTools;
        public List<Turn> history;
        public String summary;
        public long updatedAt;
    }
}
