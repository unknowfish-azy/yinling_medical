package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.security.token.RefreshTokenService;
import com.example.ylysh.security.token.TokenErrorCode;
import com.example.ylysh.security.token.TokenProperties;
import com.example.ylysh.security.token.TokenVerificationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 令牌续期接口用例：开关关闭时拒绝、轮换成功下发新令牌、失效令牌统一错误码。
 */
class AuthTokenControllerTest {

    private TokenProperties properties;
    private RefreshTokenService refreshTokenService;
    private AuthTokenController controller;

    @BeforeEach
    void setUp() {
        properties = new TokenProperties();
        refreshTokenService = mock(RefreshTokenService.class);
        controller = new AuthTokenController(properties, refreshTokenService);
    }

    @Test
    @DisplayName("开关关闭：401 TOKEN_REFRESH_INVALID，不触达刷新服务")
    void refresh_disabled_returnsUnauthorized() {
        ResponseEntity<Object> response = controller.refresh(Map.of("refreshToken", "rt_x"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(errorBody(response)).containsEntry("code", TokenErrorCode.TOKEN_REFRESH_INVALID.name());
    }

    @Test
    @DisplayName("轮换成功：返回新的访问令牌与刷新令牌")
    void refresh_success_returnsNewPair() {
        properties.setRefreshEnabled(true);
        when(refreshTokenService.rotate("rt_x"))
                .thenReturn(new RefreshTokenService.Rotation("access-1", "rt_new", 7200));

        ResponseEntity<Object> response = controller.refresh(Map.of("refreshToken", "rt_x"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isInstanceOf(Result.class);
        Result<?> result = (Result<?>) response.getBody();
        assertThat(result.getData()).isInstanceOf(Map.class);
        Map<?, ?> data = (Map<?, ?>) result.getData();
        assertThat(data.get("accessToken")).isEqualTo("access-1");
        assertThat(data.get("refreshToken")).isEqualTo("rt_new");
        assertThat(data.get("expiresIn")).isEqualTo(7200L);
    }

    @Test
    @DisplayName("令牌无效或已使用：统一 401 错误体")
    void refresh_invalidToken_returnsUnifiedError() {
        properties.setRefreshEnabled(true);
        when(refreshTokenService.rotate("rt_bad"))
                .thenThrow(new TokenVerificationException(TokenErrorCode.TOKEN_REFRESH_INVALID));

        ResponseEntity<Object> response = controller.refresh(Map.of("refreshToken", "rt_bad"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(errorBody(response)).containsEntry("code", TokenErrorCode.TOKEN_REFRESH_INVALID.name())
                .containsKey("requestId");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> errorBody(ResponseEntity<Object> response) {
        assertThat(response.getBody()).isInstanceOf(Map.class);
        return (Map<String, Object>) response.getBody();
    }
}
