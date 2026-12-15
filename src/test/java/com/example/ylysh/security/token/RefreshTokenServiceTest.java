package com.example.ylysh.security.token;

import com.example.ylysh.common.MemorySharedStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 刷新令牌用例：单次使用、轮换、复用检测。
 */
class RefreshTokenServiceTest {

    private MemorySharedStateService sharedState;
    private TokenIssuer tokenIssuer;
    private CachedTokenVersionProvider versionProvider;
    private RefreshTokenService service;

    @BeforeEach
    void setUp() {
        sharedState = new MemorySharedStateService();
        tokenIssuer = mock(TokenIssuer.class);
        versionProvider = mock(CachedTokenVersionProvider.class);
        service = new RefreshTokenService(sharedState, new TokenProperties(), tokenIssuer,
                versionProvider, new ObjectMapper());
        when(tokenIssuer.issueAccess(anyString(), anyLong(), anyString()))
                .thenReturn(new TokenIssuer.AccessToken("access-token", 7200, 0));
        when(versionProvider.currentVersion(anyString(), anyLong())).thenReturn(0);
    }

    @Test
    @DisplayName("轮换：旧刷新令牌作废，返回新的访问令牌与刷新令牌")
    void rotate_returnsNewPairAndInvalidatesOld() {
        String oldToken = service.issue("family", 7L, "zhang", 0);

        RefreshTokenService.Rotation rotation = service.rotate(oldToken);

        assertThat(rotation.accessToken()).isEqualTo("access-token");
        assertThat(rotation.refreshToken()).isNotBlank().isNotEqualTo(oldToken);
        assertThat(rotation.expiresInSeconds()).isEqualTo(7200);
    }

    @Test
    @DisplayName("复用检测：同一刷新令牌第二次使用判定为泄露并递增版本号")
    void rotate_reusedToken_bumpsVersion() {
        String token = service.issue("family", 7L, "zhang", 0);
        service.rotate(token);

        assertThatThrownBy(() -> service.rotate(token))
                .isInstanceOf(TokenVerificationException.class)
                .satisfies(e -> assertThat(((TokenVerificationException) e).getErrorCode())
                        .isEqualTo(TokenErrorCode.TOKEN_REFRESH_INVALID));
        verify(versionProvider, times(1)).bump("family", 7L);
    }

    @Test
    @DisplayName("空令牌或未签发的令牌：直接判定无效")
    void rotate_unknownToken_throwsInvalid() {
        assertThatThrownBy(() -> service.rotate(" "))
                .isInstanceOf(TokenVerificationException.class);
        assertThatThrownBy(() -> service.rotate("rt_not-exists"))
                .isInstanceOf(TokenVerificationException.class);
        verify(versionProvider, times(0)).bump(anyString(), anyLong());
    }

    @Test
    @DisplayName("刷新时以库中最新版本号签发，权限收回可在下次续期生效")
    void rotate_usesLatestVersion() {
        when(versionProvider.currentVersion(eq("elder"), eq(11L))).thenReturn(4);
        String token = service.issue("elder", 11L, "elder4", 1);

        service.rotate(token);

        verify(versionProvider).currentVersion("elder", 11L);
    }
}
