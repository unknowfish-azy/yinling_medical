package com.example.ylysh.config;

import com.example.ylysh.agent.AgentArtsHandshakeInterceptor;
import com.example.ylysh.agent.AgentArtsWebSocketHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 注册 AgentArts 运行时的 WebSocket 通道 {@code WS /ws}。
 * <p>
 * 只注册这一条路径，不开放 STOMP 等其它协议；握手阶段由
 * {@link AgentArtsHandshakeInterceptor} 用运行时 API Key 鉴权。
 * 允许任意 Origin：平台侧是服务间连接，通常不带浏览器 Origin。
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class AgentArtsWebSocketConfig implements WebSocketConfigurer {

    private final AgentArtsWebSocketHandler handler;
    private final AgentArtsHandshakeInterceptor handshakeInterceptor;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws")
                .addInterceptors(handshakeInterceptor)
                .setAllowedOriginPatterns("*");
    }
}
