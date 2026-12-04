package com.example.ylysh.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话记忆：多轮裁剪、摘要、快照与并发安全。
 * <p>
 * 并发那条不是理论问题——同一家属用手机和平板各问一句，两条请求会同时读写同一个
 * {@code Session.history}（ArrayList），遍历中途被 add 就是 ConcurrentModificationException，
 * 表现为「问了没反应」。
 */
class AgentMemoryStoreTest {

    private AgentMemoryStore store(Path dir) {
        return new AgentMemoryStore(new ObjectMapper(), dir.resolve("sessions.json").toString());
    }

    @Test
    @DisplayName("超过轮次上限后压缩进摘要，历史只留最近几轮")
    void historyIsTrimmedIntoSummary(@TempDir Path dir) {
        AgentMemoryStore store = store(dir);
        for (int i = 0; i < 9; i++) {
            store.remember("u:1", 1L, List.of("plan.list"), "问题" + i, "回答" + i);
        }
        AgentMemoryStore.Session session = store.get("u:1");
        assertNotNull(session);
        assertTrue(session.getRounds() <= 6, "历史轮次上限 6，实际 " + session.getRounds());
        assertNotNull(session.getSummary());
        assertTrue(session.getSummary().contains("问题0"), "被裁掉的旧问答应进摘要：" + session.getSummary());
        assertFalse(session.getSummary().contains("问题8"), "最新一轮不应进摘要");
    }

    @Test
    @DisplayName("快照不可变：调用方改不动会话历史")
    void snapshotIsImmutable(@TempDir Path dir) {
        AgentMemoryStore store = store(dir);
        store.remember("u:1", 1L, List.of("plan.list"), "她今天吃药了吗", "已确认 2 剂");
        AgentMemoryStore.Session.Snapshot snapshot = store.get("u:1").snapshot();
        assertEquals(1, snapshot.turns().size());
        assertNull(snapshot.summary());
        try {
            snapshot.turns().add(new AgentMemoryStore.Turn("x", "y"));
            throw new AssertionError("快照应不可变");
        } catch (UnsupportedOperationException expected) {
            // 预期：拼提示词时改到快照不会污染会话
        }
    }

    @Test
    @DisplayName("并发问答不抛 ConcurrentModificationException，轮次仍受上限约束")
    void concurrentRememberIsSafe(@TempDir Path dir) throws Exception {
        AgentMemoryStore store = store(dir);
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int index = t;
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 20; i++) {
                        store.remember("u:1", 1L, List.of("record.adherence"),
                                "线程" + index + "第" + i + "问", "答" + i);
                        // 同时在另一线程上拼提示词，读到快照
                        AgentMemoryStore.Session session = store.get("u:1");
                        if (session != null) {
                            session.snapshot();
                        }
                    }
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                } finally {
                    done.countDown();
                }
            });
            worker.setDaemon(true);
            workers.add(worker);
            worker.start();
        }
        start.countDown();
        assertTrue(done.await(20, TimeUnit.SECONDS), "并发写入未在 20 秒内完成");
        assertNull(failure.get(), "并发写入抛异常：" + failure.get());
        AgentMemoryStore.Session session = store.get("u:1");
        assertNotNull(session);
        assertTrue(session.getRounds() <= 6);
        assertNotNull(session.getSummary());
    }

    @Test
    @DisplayName("12 轮 800 字会话按 token 预算压缩，关键事实不丢")
    void longSessionIsCompactedByTokenBudget(@TempDir Path dir) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode root;
        try (InputStream in = getClass().getResourceAsStream("/p1/long-session-12x800.json")) {
            assertNotNull(in, "长会话夹具不存在");
            root = mapper.readTree(in);
        }
        List<AgentMemoryStore.Turn> all = new ArrayList<>();
        for (JsonNode node : root.path("turns")) {
            all.add(new AgentMemoryStore.Turn(
                    node.path("question").asText(), node.path("answer").asText()));
        }
        int before = AgentTokenEstimator.estimateHistory(all, null);

        AgentMemoryStore store = store(dir);
        for (AgentMemoryStore.Turn turn : all) {
            store.remember("u:1", 1L, List.of("record.adherence"), turn.question(), turn.answer());
        }

        AgentMemoryStore.Session session = store.get("u:1");
        assertNotNull(session);
        AgentMemoryStore.Session.Snapshot snapshot = session.snapshot();
        assertTrue(snapshot.turns().size() <= 6, "压缩后历史轮次应受上限约束");
        assertNotNull(snapshot.summary(), "长会话应生成摘要");

        int after = AgentTokenEstimator.estimateHistory(snapshot.turns(), snapshot.summary());
        assertTrue(after <= before * 0.6,
                "压缩后 token 应不超过压缩前 60%：before=" + before + " after=" + after);

        for (String section : List.of("主诉求：", "关键事实：", "待办：", "下一步：")) {
            assertTrue(snapshot.summary().contains(section), "摘要缺少段落 " + section + "：" + snapshot.summary());
        }

        StringBuilder retained = new StringBuilder(snapshot.summary());
        for (AgentMemoryStore.Turn turn : snapshot.turns()) {
            retained.append(turn.question()).append(turn.answer());
        }
        for (String fact : List.of("依从率 82%", "血压 158/92", "呼救 2 次", "漏服 1 次")) {
            assertTrue(retained.toString().contains(fact), "关键事实丢失：" + fact);
        }
    }

    @Test
    @DisplayName("6 条短轮次不触发 token 压缩，摘要保持为空")
    void shortTurnsShouldNotTriggerCompaction(@TempDir Path dir) {
        AgentMemoryStore store = store(dir);
        for (int i = 0; i < 6; i++) {
            store.remember("u:1", 1L, List.of("plan.list"), "问题" + i, "回答" + i);
        }
        AgentMemoryStore.Session session = store.get("u:1");
        assertNotNull(session);
        assertEquals(6, session.getRounds());
        assertNull(session.getSummary());
    }

    @Test
    @DisplayName("会话落盘后能被新实例读回，重启不丢上下文")
    void sessionSurvivesRestart(@TempDir Path dir) {
        store(dir).remember("u:1", 9L, List.of("record.adherence"), "她昨天吃了吗", "已确认 1 剂");
        AgentMemoryStore restarted = store(dir);
        restarted.load();
        AgentMemoryStore.Session session = restarted.get("u:1");
        assertNotNull(session, "重启后应恢复会话");
        assertEquals(9L, session.getLastElderId());
        assertEquals(1, session.getRounds());
        assertTrue(session.getLastTools().contains("record.adherence"));
    }
}
