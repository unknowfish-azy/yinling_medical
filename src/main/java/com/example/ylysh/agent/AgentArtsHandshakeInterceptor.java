package com.example.ylysh.agent;

import com.example.ylysh.service.AgentArtsInvocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * WebSocket 握手鉴权。
 * <p>
 * 平台侧连接不带家属 JWT，只带运行时 API Key。密钥从三个位置依次取：
 * {@code X-AgentArts-Api-Key} 请求头、{@code Authorization: Bearer}、{@code ?apiKey=} 查询参数
 * （部分 WS 客户端无法自定义请求头，因此保留查询参数兜底）。
 * <p>
 * 握手阶段就拒绝，避免「连上了才发现没权限」占用服务端连接。
 */
@Component
@RequiredArgsConstructor
public class AgentArtsHandshakeInterceptor implements HandshakeInterceptor {

    /** 会话ID属性名：平台可通过查询参数传会话，用于串联 WS 与后续轨迹查询 */
    static final String SESSION_ID_ATTR = "agentarts.sessionId";

    private final AgentArtsInvocationService invocationService;

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String apiKey = header(request, "X-AgentArts-Api-Key");
        String authorization = header(request, "Authorization");
        if (!invocationService.authorized(apiKey, authorization, null)) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        String sessionId = queryParam(request, "sessionId");
        if (sessionId != null && !sessionId.isBlank()) {
            attributes.put(SESSION_ID_ATTR, sessionId);
        }
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 握手完成无需处理
    }

    private static String header(ServerHttpRequest request, String name) {
        String value = request.getHeaders().getFirst(name);
        return value == null || value.isBlank() ? null : value;
    }

    private static String queryParam(ServerHttpRequest request, String name) {
        String query = request.getURI().getQuery();
        if (query == null || query.isBlank()) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = pair.substring(0, eq);
            if (!name.equals(key)) {
                continue;
            }
            try {
                return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name());
            } catch (UnsupportedEncodingException e) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }
}
