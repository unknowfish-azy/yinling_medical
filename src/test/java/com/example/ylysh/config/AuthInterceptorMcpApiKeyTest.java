package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.security.token.TokenProperties;
import com.example.ylysh.security.token.TokenVerifier;
import com.example.ylysh.security.vault.KeyVaultProperties;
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
 * <p>
 * 必须保证四点：未配置即关闭、错误密钥拒绝、通过后仍绑定到固定家属身份、
 * 密钥只作用于 MCP 通道而不越权到普通业务接口。
 */
@DisplayName("MCP 平台直连鉴权")
class AuthInterceptorMcpApiKeyTest {

    private final AuthInterceptor interceptor = new AuthInterceptor(
            mock(JwtUtil.class), mock(CommunityUserService.class),
            mock(AdminUserService.class), mock(TokenBlacklistService.class),
            mock(TokenVerifier.class), new TokenProperties(), mock(KeyVaultProperties.class));

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    /** 注入 {@code @Value} 字段，模拟配置中心下发的密钥与运行账号 */
    private void configure(String apiKey, Long userId) {
        ReflectionTestUtils.setField(interceptor, "mcpApiKey", apiKey);
        ReflectionTestUtils.setField(interceptor, "mcpRuntimeUserId", userId);
    }

    private MockHttpServletRequest mcpRequest(String method, String uri, String apiKey) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        if (apiKey != null) {
            request.addHeader("X-Mcp-Api-Key", apiKey);
        }
        return request;
    }

    @Test
    @DisplayName("正确密钥：放行并绑定到配置的家属身份")
    void correctKeyBindsRuntimeUser() throws Exception {
        configure("mcp-secret", 7L);

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(
                mcpRequest("POST", "/api/agent/mcp", "mcp-secret"), response, new Object())).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(UserContext.getUserId()).isEqualTo(7L);
        assertThat(UserContext.getRole()).isEqualTo(UserContext.ROLE_FAMILY);
    }

    @Test
    @DisplayName("错误密钥：401 且不写入用户上下文")
    void wrongKeyRejected() throws Exception {
        configure("mcp-secret", 7L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(
                mcpRequest("POST", "/api/agent/mcp", "guess"), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("MCP 平台密钥无效");
        assertThat(UserContext.getUserId()).isNull();
        assertThat(UserContext.getRole()).isNull();
    }

    @Test
    @DisplayName("密钥大小写敏感：仅大小写不同也拒绝，避免被猜测或误用")
    void keyIsCaseSensitive() throws Exception {
        configure("Mcp-Secret", 7L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(
                mcpRequest("POST", "/api/agent/mcp", "mcp-secret"), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("未配置密钥：即使带任意 Key 也拒绝，避免少配一项变成匿名入口")
    void unconfiguredRejects() throws Exception {
        configure("", 7L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(
                mcpRequest("POST", "/api/agent/mcp", "anything"), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("MCP 平台密钥无效");
    }

    @Test
    @DisplayName("未配置运行账号：密钥再对也不放行，避免数据范围缺失")
    void missingRuntimeUserRejects() throws Exception {
        configure("mcp-secret", 0L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(
                mcpRequest("POST", "/api/agent/mcp", "mcp-secret"), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("MCP 平台通道未绑定演示账号");
    }

    @Test
    @DisplayName("运行账号为负数：同样视为未绑定，拒绝放行")
    void negativeRuntimeUserRejects() throws Exception {
        configure("mcp-secret", -1L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(
                mcpRequest("POST", "/api/agent/mcp", "mcp-secret"), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(UserContext.getUserId()).isNull();
    }

    @Test
    @DisplayName("空白密钥按未携带处理：回落 JWT，匿名请求仍 401")
    void blankKeyFallsBackToJwt() throws Exception {
        configure("mcp-secret", 7L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(
                mcpRequest("POST", "/api/agent/mcp", "   "), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).doesNotContain("MCP 平台密钥无效");
    }

    @Test
    @DisplayName("不带平台密钥：回落到原有 JWT 校验，匿名请求仍 401")
    void fallsBackToJwtWhenNoPlatformKey() throws Exception {
        configure("mcp-secret", 7L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(
                mcpRequest("POST", "/api/agent/mcp", null), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("平台密钥不越权：非 MCP 路径携带正确 Key 也不生效，仍需 JWT")
    void platformKeyDoesNotApplyToBusinessApi() throws Exception {
        configure("mcp-secret", 7L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        // 普通业务接口不应被 MCP 密钥放行，否则等于给平台密钥开了全局后门
        assertThat(interceptor.preHandle(
                mcpRequest("GET", "/api/statistics/dashboard", "mcp-secret"), response, new Object()))
                .isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(UserContext.getUserId()).isNull();
    }

    @Test
    @DisplayName("OPTIONS 预检直接放行，不校验平台密钥")
    void optionsRequestPassesThrough() throws Exception {
        configure("", 0L);

        assertThat(interceptor.preHandle(
                mcpRequest("OPTIONS", "/api/agent/mcp", null), new MockHttpServletResponse(), new Object()))
                .isTrue();
    }

    @Test
    @DisplayName("请求结束后清理用户上下文，避免线程复用串号")
    void afterCompletionClearsContext() throws Exception {
        configure("mcp-secret", 7L);
        MockHttpServletRequest request = mcpRequest("POST", "/api/agent/mcp", "mcp-secret");
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();

        interceptor.afterCompletion(request, new MockHttpServletResponse(), new Object(), null);
        assertThat(UserContext.getUserId()).isNull();
        assertThat(UserContext.getRole()).isNull();
    }
}
