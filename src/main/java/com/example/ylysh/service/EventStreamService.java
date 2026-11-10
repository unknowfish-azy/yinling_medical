package com.example.ylysh.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 家属端 SSE 事件推送。
 * <p>
 * 每个家属账号维持若干条长连接（多标签页/多端），呼救、确认、升级等事件发生时
 * 由业务接口调用 publish 实时下发，前端无需再高频轮询。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EventStreamService {

    /** 单条连接最长存活 30 分钟，前端断线后按指数退避自动重连 */
    private static final long TIMEOUT_MILLIS = 30 * 60 * 1000L;

    private final Map<Long, List<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;

    /**
     * 家属订阅事件流，返回保持打开的 SseEmitter。
     */
    public SseEmitter subscribe(Long userId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MILLIS);
        emitters.computeIfAbsent(userId, key -> new CopyOnWriteArrayList<>()).add(emitter);

        emitter.onCompletion(() -> remove(userId, emitter));
        emitter.onTimeout(() -> {
            remove(userId, emitter);
            emitter.complete();
        });
        emitter.onError(error -> remove(userId, emitter));

        // 立即回一条 connected，让前端确认链路已建立
        send(userId, emitter, "connected", Map.of("userId", userId));
        return emitter;
    }

    /** 推送给单个家属账号 */
    public void publishToUser(Long userId, String event, Object data) {
        if (userId == null) {
            return;
        }
        List<SseEmitter> list = emitters.get(userId);
        if (list == null || list.isEmpty()) {
            return;
        }
        list.forEach(emitter -> send(userId, emitter, event, data));
    }

    /** 推送给多个家属账号（同一老人的所有绑定家属） */
    public void publishToUsers(Collection<Long> userIds, String event, Object data) {
        if (userIds == null) {
            return;
        }
        userIds.forEach(userId -> publishToUser(userId, event, data));
    }

    /** 推送给所有在线家属（历史数据无法定位归属时的兜底） */
    public void broadcast(String event, Object data) {
        emitters.keySet().forEach(userId -> publishToUser(userId, event, data));
    }

    private void send(Long userId, SseEmitter emitter, String event, Object data) {
        try {
            String json = objectMapper.writeValueAsString(data);
            emitter.send(SseEmitter.event().name(event).data(json));
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE 推送失败，移除连接 userId={}，event={}", userId, event);
            remove(userId, emitter);
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // 连接已关闭，无需处理
            }
        }
    }

    private void remove(Long userId, SseEmitter emitter) {
        List<SseEmitter> list = emitters.get(userId);
        if (list == null) {
            return;
        }
        list.remove(emitter);
        if (list.isEmpty()) {
            emitters.remove(userId);
        }
    }
}
