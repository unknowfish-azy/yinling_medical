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
 * 实时事件推送（SSE）。
 * <p>
 * 家属端与社区端各自维护一套连接表，避免两类账号自增ID相同导致事件串号。
 * 每个账号可维持若干条长连接（多标签页/多端），业务事件发生时由接口调用 publish 实时下发，
 * 前端无需再高频轮询。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EventStreamService {

    /** 单条连接最长存活 30 分钟，前端断线后按指数退避自动重连 */
    private static final long TIMEOUT_MILLIS = 30 * 60 * 1000L;

    /** 单个账号最大并发订阅数，超出时淘汰最早连接，防止连接泄漏与重连风暴 */
    private static final int MAX_SUBSCRIPTIONS_PER_USER = 5;

    /** 家属账号连接：family_user.id → emitters */
    private final Map<Long, List<SseEmitter>> familyEmitters = new ConcurrentHashMap<>();

    /** 社区账号连接：community_user.id → emitters，与家属连接完全隔离 */
    private final Map<Long, List<SseEmitter>> communityEmitters = new ConcurrentHashMap<>();

    private final ObjectMapper objectMapper;

    /**
     * 家属订阅事件流，返回保持打开的 SseEmitter。
     */
    public SseEmitter subscribe(Long userId) {
        return subscribe(familyEmitters, userId, "family");
    }

    /**
     * 社区工作人员订阅事件流（工单创建、转派、超时等）。
     */
    public SseEmitter subscribeCommunity(Long userId) {
        return subscribe(communityEmitters, userId, "community");
    }

    /** 推送给单个家属账号 */
    public void publishToUser(Long userId, String event, Object data) {
        publish(familyEmitters, userId, event, data);
    }

    /** 推送给多个家属账号（同一老人的所有绑定家属） */
    public void publishToUsers(Collection<Long> userIds, String event, Object data) {
        if (userIds == null) {
            return;
        }
        userIds.forEach(userId -> publish(familyEmitters, userId, event, data));
    }

    /** 推送给单个社区账号 */
    public void publishToCommunityUser(Long userId, String event, Object data) {
        publish(communityEmitters, userId, event, data);
    }

    /** 推送给同社区的全部在线工作人员 */
    public void publishToCommunityUsers(Collection<Long> userIds, String event, Object data) {
        if (userIds == null) {
            return;
        }
        userIds.forEach(userId -> publish(communityEmitters, userId, event, data));
    }

    /** 推送给所有在线家属（历史数据无法定位归属时的兜底） */
    public void broadcast(String event, Object data) {
        familyEmitters.keySet().forEach(userId -> publish(familyEmitters, userId, event, data));
    }

    private SseEmitter subscribe(Map<Long, List<SseEmitter>> registry, Long userId, String role) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MILLIS);
        registry.computeIfAbsent(userId, key -> new CopyOnWriteArrayList<>()).add(emitter);
        evictIfFull(registry, userId);

        emitter.onCompletion(() -> remove(registry, userId, emitter));
        emitter.onTimeout(() -> {
            remove(registry, userId, emitter);
            emitter.complete();
        });
        emitter.onError(error -> remove(registry, userId, emitter));

        // 立即回一条 connected，让前端确认链路已建立
        send(registry, userId, emitter, "connected", Map.of("userId", userId, "role", role));
        return emitter;
    }

    /** 超出单账号并发上限时淘汰最早连接，避免重连风暴与连接泄漏 */
    private void evictIfFull(Map<Long, List<SseEmitter>> registry, Long userId) {
        List<SseEmitter> list = registry.get(userId);
        if (list == null) {
            return;
        }
        while (list.size() > MAX_SUBSCRIPTIONS_PER_USER) {
            SseEmitter oldest = list.remove(0);
            try {
                oldest.complete();
            } catch (Exception ignored) {
                // 连接已关闭，无需处理
            }
        }
    }

    private void publish(Map<Long, List<SseEmitter>> registry, Long userId, String event, Object data) {
        if (userId == null) {
            return;
        }
        List<SseEmitter> list = registry.get(userId);
        if (list == null || list.isEmpty()) {
            return;
        }
        list.forEach(emitter -> send(registry, userId, emitter, event, data));
    }

    private void send(Map<Long, List<SseEmitter>> registry, Long userId, SseEmitter emitter,
                      String event, Object data) {
        try {
            String json = objectMapper.writeValueAsString(data);
            emitter.send(SseEmitter.event().name(event).data(json));
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE 推送失败，移除连接 userId={}，event={}", userId, event);
            remove(registry, userId, emitter);
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // 连接已关闭，无需处理
            }
        }
    }

    private void remove(Map<Long, List<SseEmitter>> registry, Long userId, SseEmitter emitter) {
        List<SseEmitter> list = registry.get(userId);
        if (list == null) {
            return;
        }
        list.remove(emitter);
        if (list.isEmpty()) {
            registry.remove(userId);
        }
    }
}
