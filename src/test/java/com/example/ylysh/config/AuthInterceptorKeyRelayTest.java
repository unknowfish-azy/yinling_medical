package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.TokenBlacklistService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 密钥中转鉴权测试：只认内部令牌，匿名、错误令牌与未配置一律拒绝。
 */
class AuthInterceptorKeyRelayTest {

    private final AuthInterceptor interceptor = new AuthInterceptor(
            mock(JwtUtil.class), mock(CommunityUserService.class),
            mock(AdminUserService.class), mock(TokenBlacklistService.class));

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void correctTokenPassesAsServiceRole() throws Exception {
        ReflectionTestUtils.setField(interceptor, "keyRelayToken", "relay-secret");

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/keyrelay/v1/proxy");
        request.addHeader("X-Key-Relay-Token", "relay-secret");

        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(UserContext.getRole()).isEqualTo(UserContext.ROLE_SERVICE);
    }

    @Test
    void missingOrWrongTokenRejected() throws Exception {
        ReflectionTestUtils.setField(interceptor, "keyRelayToken", "relay-secret");

        MockHttpServletRequest missing = new MockHttpServletRequest("POST", "/keyrelay/v1/proxy");
        MockHttpServletResponse missingResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(missing, missingResponse, new Object())).isFalse();
        assertThat(missingResponse.getStatus()).isEqualTo(401);

        MockHttpServletRequest wrong = new MockHttpServletRequest("POST", "/keyrelay/v1/proxy");
        wrong.addHeader("X-Key-Relay-Token", "guess");
        MockHttpServletResponse wrongResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(wrong, wrongResponse, new Object())).isFalse();
        assertThat(wrongResponse.getStatus()).isEqualTo(401);
    }

    @Test
    void userBearerTokenCannotUseRelay() throws Exception {
        ReflectionTestUtils.setField(interceptor, "keyRelayToken", "relay-secret");

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/keyrelay/v1/proxy");
        request.addHeader("Authorization", "Bearer user-token");

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void relayTokenNotConfiguredRejected() throws Exception {
        ReflectionTestUtils.setField(interceptor, "keyRelayToken", "");

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/keyrelay/v1/proxy");
        request.addHeader("X-Key-Relay-Token", "anything");

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }
}
