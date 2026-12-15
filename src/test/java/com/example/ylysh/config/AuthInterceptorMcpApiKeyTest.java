package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.TokenBlacklistService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * MCP 平台直连鉴权测试：AgentArts 等平台用 API Key 调用工具，不携带家属登录态。
 * 必须保证「未配置即关闭」「错误密钥拒绝」「通过后仍绑定到固定家属身份」。
 */
@DisplayName("MCP 平台直连鉴权")
class AuthInterceptorMcpApiKeyTest {

    private final AuthInterceptor interceptor = new AuthInterceptor(
            mock(JwtUtil.class), mock(CommunityUserService.class),
            mock(AdminUserService.class), mock(TokenBlacklistService.class),
            mock(com.example.ylysh.security.token.TokenVerifier.class),
            new com.example.ylysh.security.token.TokenProperties(),
            mock(com.example.ylysh.security.vault.KeyVaultProperties.class));

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private void configure(String apiKey, Long userId) {
        ReflectionTestUtils.setField(interceptor, "mcpApiKey", apiKey);
        ReflectionTestUtils.setField(interceptor, "mcpRuntimeUserId", userId);
    }

    @Test
    @DisplayName("正确密钥：放行并绑定到配置的家属身份")
    void correctKeyBindsRuntimeUser() throws Exception {
        configure("mcp-secret", 7L);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/agent/mcp");
        request.addHeader("X-Mcp-Api-Key", "mcp-secret");

        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(UserContext.getUserId()).isEqualTo(7L);
        assertThat(UserContext.getRole()).isEqualTo(UserContext.ROLE_FAMILY);
    }

    @Test
    @DisplayName("错误密钥：401，不进入 MCP 业务层")
    void wrongKeyRejected() throws Exception {
        configure("mcp-secret", 7L);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/agent/mcp");
        request.addHeader("X-Mcp-Api-Key", "guess");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(UserContext.getUserId()).isNull();
    }

    @Test
    @DisplayName("未配置密钥：即使带任意 Key 也拒绝，避免少配一项变成匿名入口")
    void unconfiguredRejects() throws Exception {
        configure("", 7L);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/agent/mcp");
        request.addHeader("X-Mcp-Api-Key", "anything");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("未配置运行账号：密钥再对也不放行，避免数据范围缺失")
    void missingRuntimeUserRejects() throws Exception {
        configure("mcp-secret", 0L);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/agent/mcp");
        request.addHeader("X-Mcp-Api-Key", "mcp-secret");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("不带平台密钥：回落到原有 JWT 校验，匿名请求仍 401")
    void fallsBackToJwtWhenNoPlatformKey() throws Exception {
        configure("mcp-secret", 7L);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/agent/mcp");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }
}
