package com.example.ylysh.controller;

import com.example.ylysh.service.CredentialRelayService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 密钥中转接口：任务层持内部令牌 + credentialId 调用，明文密钥不出管理层。
 * <p>
 * 鉴权由 {@code AuthInterceptor} 的 /keyrelay/ 分支完成（X-Key-Relay-Token）。
 * 直接透传第三方响应，避免二次包装破坏模型输出格式。
 */
@RestController
@RequestMapping("/keyrelay/v1")
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
public class CredentialRelayController {

    private final CredentialRelayService relayService;

    @PostMapping("/proxy")
    public ResponseEntity<String> proxy(@RequestBody RelayRequest request) {
        CredentialRelayService.RelayResponse response =
                relayService.relay(request.getCredentialId(), request.getPath(),
                        request.getMethod(), request.getBody());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
        if (response.contentType() != null) {
            try {
                builder.contentType(MediaType.parseMediaType(response.contentType()));
            } catch (Exception ignored) {
                // 第三方返回的 Content-Type 非法时退回默认，不影响正文透传
            }
        }
        return builder.body(response.body());
    }

    @Data
    public static class RelayRequest {
        /** 凭证ID */
        private Long credentialId;
        /** 第三方路径，如 /chat/completions */
        private String path;
        /** HTTP 方法，缺省 POST */
        private String method;
        /** 请求体 */
        private String body;
    }
}
