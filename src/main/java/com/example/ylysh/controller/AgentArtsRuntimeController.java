package com.example.ylysh.controller;

import com.example.ylysh.agent.AgentArtsProtocol;
import com.example.ylysh.service.AgentArtsInvocationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 华为云 AgentArts 高代码运行时的 HTTP 接入端点。
 * <p>
 * 路径与 {@code agentarts-sdk} 的 {@code AgentArtsRuntimeApp} 保持一致：
 * {@code GET /ping} 健康检查、{@code POST /invocations} 调用智能体。
 * 鉴权、运行身份绑定与异常兜底都在 {@link AgentArtsInvocationService}，
 * 与 WebSocket {@code /ws} 共用同一份实现。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class AgentArtsRuntimeController {

    private final AgentArtsInvocationService invocationService;

    /**
     * 健康检查。返回结构与 agentarts-sdk 一致，平台据此判断实例是否就绪。
     * <p>
     * 不返回 4xx/5xx：存活探测只看「进程能否应答」，配置缺失应体现在 /invocations，
     * 否则平台会把「少配一个变量」误判成实例崩溃。
     */
    @GetMapping("/ping")
    public Map<String, Object> ping() {
        return AgentArtsProtocol.ping(Instant.now().getEpochSecond());
    }

    /**
     * 调用智能体。兼容两种请求形状：
     * <ul>
     *   <li>自建契约：{@code {message, sessionId, elderId, role, confirm}}；</li>
     *   <li>托管运行时的 OpenAI 兼容请求：{@code {messages, model}}，按 chat.completion 返回。</li>
     * </ul>
     */
    @PostMapping("/invocations")
    public ResponseEntity<Object> invoke(@RequestBody(required = false) Map<String, Object> payload,
                                         @RequestHeader(value = "X-AgentArts-Api-Key", required = false) String apiKey,
                                         @RequestHeader(value = "X-Hw-Agentarts-Session-Id", required = false) String hwSessionId,
                                         @RequestHeader(value = "X-AgentArts-Session-Id", required = false) String sessionHeader,
                                         @RequestHeader(value = "Authorization", required = false) String authorization,
                                         @RequestHeader(value = "X-Mcp-Api-Key", required = false) String mcpApiKey) {
        if (!invocationService.authorized(apiKey, authorization, mcpApiKey)) {
            return error(HttpStatus.UNAUTHORIZED,
                    "运行时鉴权失败：请配置 agentarts.runtime.api-key 并在请求头 X-AgentArts-Api-Key 中携带");
        }

        Map<String, Object> body = payload == null ? Map.of() : payload;
        String sessionId = firstNonBlank(hwSessionId, sessionHeader);
        AgentArtsInvocationService.Outcome outcome = invocationService.invoke(body, sessionId);
        if (!outcome.ok()) {
            HttpStatus status = outcome.status() == 400 ? HttpStatus.BAD_REQUEST
                    : outcome.status() == 503 ? HttpStatus.SERVICE_UNAVAILABLE
                    : HttpStatus.INTERNAL_SERVER_ERROR;
            return error(status, outcome.message());
        }

        if (AgentArtsProtocol.isOpenAiStyle(body)) {
            String model = body.get("model") == null ? "" : String.valueOf(body.get("model"));
            return ResponseEntity.ok(AgentArtsProtocol.openAiCompletion(model, outcome.reply(),
                    Instant.now().getEpochSecond()));
        }
        return ResponseEntity.ok(AgentArtsProtocol.runtimeResponse(outcome.reply(), outcome.sessionId(),
                outcome.elderId(), outcome.steps(), outcome.provider()));
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second == null ? "" : second;
    }

    private static ResponseEntity<Object> error(HttpStatus status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", status.getReasonPhrase());
        body.put("message", message);
        body.put("status", status.value());
        return ResponseEntity.status(status).body(body);
    }
}
