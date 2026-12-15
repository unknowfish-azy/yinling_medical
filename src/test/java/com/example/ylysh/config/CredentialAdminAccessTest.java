package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.TokenBlacklistService;
import com.example.ylysh.security.vault.KeyVaultProperties;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 密钥管理端点权限隔离测试：仅管理员可达，匿名 401、其他角色 403。
 */
class CredentialAdminAccessTest {

    private final JwtUtil jwtUtil = mock(JwtUtil.class);
    private final CommunityUserService communityUserService = mock(CommunityUserService.class);
    private final AdminUserService adminUserService = mock(AdminUserService.class);
    private final TokenBlacklistService tokenBlacklistService = mock(TokenBlacklistService.class);
    private final KeyVaultProperties keyVaultProperties = mock(KeyVaultProperties.class);
    private final AuthInterceptor interceptor =
            new AuthInterceptor(jwtUtil, communityUserService, adminUserService, tokenBlacklistService,
                    mock(com.example.ylysh.security.token.TokenVerifier.class),
                    new com.example.ylysh.security.token.TokenProperties(), keyVaultProperties);

    @BeforeEach
    void setUp() {
        AdminUser admin = new AdminUser();
        admin.setId(1L);
        admin.setStatus(1);
        when(adminUserService.getById(1L)).thenReturn(admin);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("匿名访问凭证管理端点：401")
    void anonymousRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(
                new MockHttpServletRequest("GET", "/api/admin/credentials"), response, new Object()))
                .isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("家属令牌访问凭证管理端点：403")
    void familyTokenRejected() throws Exception {
        Claims claims = claims("9", UserContext.ROLE_FAMILY);
        when(jwtUtil.parse("family-token")).thenReturn(claims);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/credentials");
        request.addHeader("Authorization", "Bearer family-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("社区令牌访问凭证管理端点：403")
    void communityTokenRejected() throws Exception {
        Claims claims = claims("11", UserContext.ROLE_COMMUNITY);
        when(jwtUtil.parse("community-token")).thenReturn(claims);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/credentials");
        request.addHeader("Authorization", "Bearer community-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("管理员令牌访问凭证管理端点：放行")
    void adminTokenAllowed() throws Exception {
        Claims claims = claims("1", UserContext.ROLE_ADMIN);
        when(jwtUtil.parse("admin-token")).thenReturn(claims);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/credentials");
        request.addHeader("Authorization", "Bearer admin-token");

        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
    }

    private Claims claims(String subject, String role) {
        Claims claims = mock(Claims.class);
        when(claims.getSubject()).thenReturn(subject);
        when(claims.get("role", String.class)).thenReturn(role);
        return claims;
    }
}
