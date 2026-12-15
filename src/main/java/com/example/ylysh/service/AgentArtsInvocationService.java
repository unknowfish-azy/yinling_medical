package com.example.ylysh.service;

import com.example.ylysh.agent.AgentArtsProtocol;
import com.example.ylysh.agent.CareAgentService;
import com.example.ylysh.common.UserContext;
import io.micrometer.observation.annotation.Observed;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;

/**
 * AgentArts 运行时调用编排：HTTP {@code /invocations} 与 WebSocket {@code /ws} 共用这一处。
 * <p>
 * 抽出来的原因很实际：鉴权、运行身份绑定、异常兜底如果有两份实现，
 * 迟早出现「HTTP 拒了、WS 放过去」的不一致，而这种不一致不会被普通回归发现。
 * <p>
 * 平台没有家属登录态，因此调用前把线程身份绑定到配置的运行账号，
 * 调用结束无论成败都清理，避免线程池复用把身份串到下一个请求。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentArtsInvocationService {

    private final CareAgentService careAgentService;
    /** 可观测：tracing 关闭时容器里没有 Tracer Bean，用 ObjectProvider 容忍缺失 */
    private final ObjectProvider<Tracer> tracerProvider;

    @Value("${agentarts.runtime.enabled:true}")
    private boolean runtimeEnabled;

    @Value("${agentarts.runtime.api-key:}")
    private String runtimeApiKey;

    @Value("${agentarts.runtime.user-id:0}")
    private Long runtimeUserId;

    /**
     * 一次调用的结果。
     * <p>
     * status 为 0 表示「没有走到业务层」（未配置/被拒），控制器据此映射 HTTP 状态码，
     * WS 通道则统一转成 {@code event=error} 帧。
     */
    public record Outcome(boolean ok, int status, String message, String reply, String sessionId,
                          Long elderId, Object steps, String provider) {

        public static Outcome failure(int status, String message) {
            return new Outcome(false, status, message, "", "", null, null, "");
        }
    }

    /**
     * 运行时鉴权：只在配置了密钥时才可能通过。
     * <p>
     * 常量时间比较，避免按字节比较的时序侧信道；同时接受 Authorization: Bearer，
     * 兼容平台按标准 OAuth 风格配置请求头的场景。
     */
    public boolean authorized(String apiKey, String authorization, String mcpApiKey) {
        String expected = runtimeApiKey == null ? "" : runtimeApiKey.trim();
        if (expected.isEmpty()) {
            return false;
        }
        String provided = apiKey;
        if (provided == null || provided.isBlank()) {
            provided = mcpApiKey;
        }
        if (provided == null || provided.isBlank()) {
            provided = bearer(authorization);
        }
        if (provided == null || provided.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                provided.trim().getBytes(StandardCharsets.UTF_8));
    }

    public boolean enabled() {
        return runtimeEnabled;
    }

    /**
     * 执行一次调用。入参形状与 {@link AgentArtsProtocol} 的解析规则一致：
     * message/query 或 OpenAI 兼容的 messages。
     *
     * @param payload         平台请求体
     * @param headerSessionId 平台请求头里的会话ID，优先级高于请求体
     */
    @Observed(name = "agentarts.invocation",
            contextualName = "agentarts-invocation",
            lowCardinalityKeyValues = {"channel", "agentarts"})
    public Outcome invoke(Map<String, Object> payload, String headerSessionId) {
        if (!runtimeEnabled) {
            return Outcome.failure(503, "AgentArts 运行时端点未启用");
        }
        if (runtimeUserId == null || runtimeUserId <= 0) {
            return Outcome.failure(503, "未配置运行身份：请设置 agentarts.runtime.user-id（运行时绑定家属账号）");
        }
        Map<String, Object> body = payload == null ? Map.of() : payload;
        String message = AgentArtsProtocol.extractMessage(body);
        if (message.isBlank()) {
            return Outcome.failure(400, "缺少用户问题：请传 message/query，或 OpenAI 兼容的 messages 数组");
        }
        String sessionId = AgentArtsProtocol.extractSessionId(body, headerSessionId);
        if (sessionId.isBlank()) {
            sessionId = "agentarts-" + UUID.randomUUID();
        }
        Long elderId = AgentArtsProtocol.extractElderId(body);
        boolean confirm = AgentArtsProtocol.extractConfirm(body);
        String role = AgentArtsProtocol.extractRole(body);

        tagSpan(sessionId, elderId, role);
        long start = System.currentTimeMillis();
        UserContext.setUserId(runtimeUserId);
        UserContext.setRole(UserContext.ROLE_FAMILY);
        try {
            Map<String, Object> result = careAgentService.chat(message, elderId, confirm, sessionId,
                    "/agentarts", "AgentArts 运行时", role, Map.of());
            String reply = result == null ? "" : String.valueOf(result.getOrDefault("reply", ""));
            Object steps = result == null ? null : result.get("steps");
            String provider = result == null ? "" : String.valueOf(result.getOrDefault("provider", ""));
            log.info("AgentArts 运行时调用完成，session={}，耗时 {} ms", sessionId,
                    System.currentTimeMillis() - start);
            return new Outcome(true, 200, "", reply, sessionId, elderId, steps, provider);
        } catch (Exception e) {
            log.warn("AgentArts 运行时调用失败，session={}，耗时 {} ms，原因：{}",
                    sessionId, System.currentTimeMillis() - start, e.getMessage());
            return Outcome.failure(500, "智能体执行失败：" + e.getMessage());
        } finally {
            UserContext.clear();
        }
    }

    /**
     * 观测属性：把平台会话 ID 与老人 ID 写进当前 Span。
     * <p>
     * 不这些属性，平台侧调用链只能看到「调了一次 /invocations」，
     * 无法把某条链路和具体老人、具体会话对上，排查时等于没有链路。
     */
    private void tagSpan(String sessionId, Long elderId, String role) {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) {
            return;
        }
        Span span = tracer.currentSpan();
        if (span == null) {
            return;
        }
        span.tag("agentarts.session_id", sessionId);
        if (elderId != null) {
            span.tag("agentarts.elder_id", String.valueOf(elderId));
        }
        span.tag("agentarts.role", role == null ? "" : role);
    }

    private static String bearer(String authorization) {
        if (authorization == null) {
            return null;
        }
        String value = authorization.trim();
        return value.regionMatches(true, 0, "Bearer ", 0, 7) ? value.substring(7).trim() : null;
    }
}
