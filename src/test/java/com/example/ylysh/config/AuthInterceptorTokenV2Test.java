package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.security.token.TokenProperties;
import com.example.ylysh.security.token.TokenVerificationException;
import com.example.ylysh.security.token.TokenVerificationResult;
import com.example.ylysh.security.token.TokenVerifier;
import com.example.ylysh.security.vault.KeyVaultProperties;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.TokenBlacklistService;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 统一令牌校验模式（{@code app.token.mode=v2}）用例：
 * 校验结果写入上下文、失败统一响应体、角色隔离与账号停用语义。
 */
class AuthInterceptorTokenV2Test {

    private final JwtUtil jwtUtil = mock(JwtUtil.class);
    private final CommunityUserService communityUserService = mock(CommunityUserService.class);
    private final AdminUserService adminUserService = mock(AdminUserService.class);
    private final TokenBlacklistService tokenBlacklistService = mock(TokenBlacklistService.class);
    private final TokenVerifier tokenVerifier = mock(TokenVerifier.class);
    private final TokenProperties properties = new TokenProperties();
    private final KeyVaultProperties keyVaultProperties = mock(KeyVaultProperties.class);

    private AuthInterceptor interceptor;

    @BeforeEach
    void setUp() {
        properties.setMode("v2");
        interceptor = new AuthInterceptor(jwtUtil, communityUserService, adminUserService,
                tokenBlacklistService, tokenVerifier, properties, keyVaultProperties);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("校验通过：主体与角色写入上下文")
    void validToken_writesContext() throws Exception {
        when(tokenVerifier.verify("t")).thenReturn(result(9L, "family"));

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/api/statistics/dashboard", "t"), response, new Object()))
                .isTrue();
        assertThat(UserContext.getUserId()).isEqualTo(9L);
        assertThat(UserContext.getRole()).isEqualTo(UserContext.ROLE_FAMILY);
    }

    @Test
    @DisplayName("令牌过期：401 且响应体带 code 与 requestId")
    void expiredToken_unifiedErrorBody() throws Exception {
        when(tokenVerifier.verify("expired"))
                .thenThrow(new TokenVerificationException(
                        com.example.ylysh.security.token.TokenErrorCode.TOKEN_EXPIRED));

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/api/statistics/dashboard", "expired"), response,
                new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("\"code\":\"TOKEN_EXPIRED\"")
                .contains("\"requestId\":");
    }

    @Test
    @DisplayName("缺少令牌：401 TOKEN_MISSING")
    void missingToken_returnsTokenMissing() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/api/statistics/dashboard", null), response,
                new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("TOKEN_MISSING");
    }

    @Test
    @DisplayName("跨端访问：老人令牌调家属接口返回 403 FORBIDDEN")
    void elderTokenOnFamilyApi_forbidden() throws Exception {
        when(tokenVerifier.verify("elder-token")).thenReturn(result(5L, "elder"));

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/api/statistics/dashboard", "elder-token"), response,
                new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("FORBIDDEN");
    }

    @Test
    @DisplayName("服务令牌不允许调用业务接口")
    void serviceToken_rejectedWithAudienceMismatch() throws Exception {
        when(tokenVerifier.verify("service-token")).thenReturn(result(0L, "service"));

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/api/statistics/dashboard", "service-token"), response,
                new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("AUDIENCE_MISMATCH");
    }

    @Test
    @DisplayName("管理员账号停用：输出 ACCOUNT_DISABLED，前端不跳登录页")
    void disabledAdmin_returnsAccountDisabled() throws Exception {
        when(tokenVerifier.verify("admin-token")).thenReturn(result(1L, "admin"));
        AdminUser admin = new AdminUser();
        admin.setId(1L);
        admin.setStatus(0);
        when(adminUserService.getById(1L)).thenReturn(admin);

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/api/admin/overview", "admin-token"), response,
                new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("ACCOUNT_DISABLED");
    }

    private MockHttpServletRequest request(String method, String uri, String token) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        if (token != null) {
            request.addHeader("Authorization", "Bearer " + token);
        }
        return request;
    }

    private TokenVerificationResult result(long subjectId, String role) {
        return new TokenVerificationResult(subjectId, role, role, Set.of(), 0, "jti", null, false,
                mock(Claims.class));
    }
}
