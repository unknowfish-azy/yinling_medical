package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.config.TraceIdFilter;
import com.example.ylysh.security.token.RefreshTokenService;
import com.example.ylysh.security.token.TokenErrorCode;
import com.example.ylysh.security.token.TokenProperties;
import com.example.ylysh.security.token.TokenVerificationException;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一令牌续期入口（设计文档 §4.6 / §5.1）。
 * <p>
 * refresh 令牌走请求体而非 Header：避免被网关/访问日志采集；
 * 接口本身在 {@code WebMvcConfig} 放行，因为它携带的正是「用来换令牌」的凭证。
 */
@RestController
@RequestMapping("/api/auth/token")
@RequiredArgsConstructor
public class AuthTokenController {

    private final TokenProperties properties;
    private final RefreshTokenService refreshTokenService;

    /**
     * 刷新访问令牌：旧刷新令牌立即作废（轮换），同一令牌二次使用会触发吊销。
     */
    @PostMapping("/refresh")
    public ResponseEntity<Object> refresh(@RequestBody(required = false) Map<String, String> body) {
        if (!properties.isRefreshEnabled()) {
            return failure("令牌刷新未启用");
        }
        String refreshToken = body == null ? null : body.get("refreshToken");
        try {
            RefreshTokenService.Rotation rotation = refreshTokenService.rotate(refreshToken);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("accessToken", rotation.accessToken());
            data.put("refreshToken", rotation.refreshToken());
            data.put("expiresIn", rotation.expiresInSeconds());
            data.put("tokenType", "Bearer");
            return ResponseEntity.ok(Result.ok(data));
        } catch (TokenVerificationException e) {
            return failure(e.getMessage());
        }
    }

    /** 统一失败响应体：{@code {code, message, requestId}}，HTTP 401 语义见设计文档 §6.3 */
    private ResponseEntity<Object> failure(String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", TokenErrorCode.TOKEN_REFRESH_INVALID.name());
        error.put("message", message == null ? TokenErrorCode.TOKEN_REFRESH_INVALID.defaultMessage() : message);
        error.put("requestId", MDC.get(TraceIdFilter.TRACE_ID));
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error);
    }
}
