package com.example.ylysh.security.token;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 登录响应令牌装配：兼容期内把新格式令牌与原令牌一起下发（设计文档 §12 阶段 2「双写」）。
 * <p>
 * 开关 {@code app.token.dual-write} 默认关闭 —— 关闭时登录响应与改造前完全一致，
 * 前端不切换即无行为变化，可随时回滚。
 */
@Component
@RequiredArgsConstructor
public class LoginTokenAssembler {

    private final TokenProperties properties;
    private final TokenIssuer tokenIssuer;
    private final RefreshTokenService refreshTokenService;

    /**
     * 按开关向登录响应追加 {@code accessToken} / {@code refreshToken} / {@code expiresIn}。
     *
     * @param data      登录响应数据体（已含旧字段 {@code token}）
     * @param audience  family / elder / community / admin
     * @param subjectId 主体 ID
     * @param username  账号名
     */
    public void append(Map<String, Object> data, String audience, long subjectId, String username) {
        if (!properties.isDualWrite() || data == null) {
            return;
        }
        TokenIssuer.AccessToken access = tokenIssuer.issueAccess(audience, subjectId, username);
        data.put("accessToken", access.value());
        data.put("expiresIn", access.expiresInSeconds());
        if (properties.isRefreshEnabled()) {
            data.put("refreshToken",
                    refreshTokenService.issue(audience, subjectId, username, access.version()));
        }
    }
}
