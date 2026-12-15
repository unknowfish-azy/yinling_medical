package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.TokenBlacklistService;
import com.example.ylysh.security.token.TokenProperties;
import com.example.ylysh.security.token.TokenVerifier;
import com.example.ylysh.security.vault.KeyVaultProperties;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 三端令牌隔离测试：社区端、家属端、老人端接口不能互相越权访问。
 */
class AuthInterceptorTest {

    private final JwtUtil jwtUtil = mock(JwtUtil.class);
    private final CommunityUserService communityUserService = mock(CommunityUserService.class);
    private final AdminUserService adminUserService = mock(AdminUserService.class);
    private final TokenBlacklistService tokenBlacklistService = mock(TokenBlacklistService.class);
    private final KeyVaultProperties keyVaultProperties = mock(KeyVaultProperties.class);
    private final AuthInterceptor interceptor =
            new AuthInterceptor(jwtUtil, communityUserService, adminUserService, tokenBlacklistService,
                    mock(TokenVerifier.class), new TokenProperties(), keyVaultProperties);

    {
        CommunityUser active = new CommunityUser();
        active.setId(11L);
        active.setStatus(1);
        when(communityUserService.getById(anyLong())).thenReturn(active);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void communityTokenCanAccessCommunityApiOnly() throws Exception {
        Claims claims = claims("11", UserContext.ROLE_COMMUNITY);
        when(jwtUtil.parse("community-token")).thenReturn(claims);

        MockHttpServletRequest communityRequest = request("GET", "/api/community/orders", "community-token");
        MockHttpServletResponse communityResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(communityRequest, communityResponse, new Object())).isTrue();
        assertThat(UserContext.getUserId()).isEqualTo(11L);

        MockHttpServletRequest familyRequest = request("GET", "/api/statistics/dashboard", "community-token");
        MockHttpServletResponse familyResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(familyRequest, familyResponse, new Object())).isFalse();
        assertThat(familyResponse.getStatus()).isEqualTo(403);
    }

    @Test
    void familyTokenCannotAccessCommunityApi() throws Exception {
        Claims claims = claims("9", UserContext.ROLE_FAMILY);
        when(jwtUtil.parse("family-token")).thenReturn(claims);

        MockHttpServletRequest request = request("GET", "/api/community/orders", "family-token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void deviceReportIsOpenButOtherApisRequireToken() throws Exception {
        MockHttpServletRequest report = request("POST", "/api/iot/report", null);
        assertThat(interceptor.preHandle(report, new MockHttpServletResponse(), new Object())).isTrue();

        MockHttpServletRequest plan = request("GET", "/api/plan/list", null);
        MockHttpServletResponse planResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(plan, planResponse, new Object())).isFalse();
        assertThat(planResponse.getStatus()).isEqualTo(401);
    }

    @Test
    void adminCanReadAgentOpsViewButNotBusinessChat() throws Exception {
        com.example.ylysh.entity.AdminUser admin = new com.example.ylysh.entity.AdminUser();
        admin.setId(1L);
        admin.setStatus(1);
        // 先构造 claims（内部含 stubbing），再做外层 when，避免 Mockito 的 UnfinishedStubbing
        Claims adminClaims = claims("1", UserContext.ROLE_ADMIN);
        when(adminUserService.getById(1L)).thenReturn(admin);
        when(jwtUtil.parse("admin-token")).thenReturn(adminClaims);

        // 评测报告与差评样本属于平台观测，管理员只读可见
        MockHttpServletRequest evaluation = request("GET", "/api/agent/evaluation", "admin-token");
        assertThat(interceptor.preHandle(evaluation, new MockHttpServletResponse(), new Object())).isTrue();

        // 但管理员仍然不能替家属发起问答：那是业务端行为
        MockHttpServletRequest chat = request("POST", "/api/agent/chat", "admin-token");
        MockHttpServletResponse chatResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(chat, chatResponse, new Object())).isFalse();
        assertThat(chatResponse.getStatus()).isEqualTo(403);
    }

    private MockHttpServletRequest request(String method, String uri, String token) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        if (token != null) {
            request.addHeader("Authorization", "Bearer " + token);
        }
        return request;
    }

    private Claims claims(String subject, String role) {
        Claims claims = mock(Claims.class);
        when(claims.getSubject()).thenReturn(subject);
        when(claims.get("role", String.class)).thenReturn(role);
        return claims;
    }
}
