package com.example.ylysh.security.token;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collection;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 访问令牌签发用例：声明完整性、有效期与密钥标识。
 */
class TokenIssuerTest {

    private static final String DEFAULT_SECRET = "test-default-secret-key-32-bytes-min!!";
    private static final String ROTATED_SECRET = "test-rotated-secret-key-32-bytes-min!!";

    private TokenProperties properties;
    private TokenVersionProvider versionProvider;
    private TokenIssuer issuer;

    @BeforeEach
    void setUp() {
        properties = new TokenProperties();
        versionProvider = mock(TokenVersionProvider.class);
        when(versionProvider.currentVersion("family", 7L)).thenReturn(2);
        when(versionProvider.currentVersion("elder", 11L)).thenReturn(0);
        issuer = new TokenIssuer(properties, versionProvider, DEFAULT_SECRET);
    }

    @Test
    @DisplayName("新令牌包含 iss/aud/role/typ/ver/scope/jti/nbf")
    void issueAccess_containsUnifiedClaims() {
        TokenIssuer.AccessToken access = issuer.issueAccess("family", 7L, "zhang");
        Claims claims = parse(access.value(), DEFAULT_SECRET);

        assertThat(claims.getIssuer()).isEqualTo("ylysh-medguard");
        assertThat(claims.getAudience()).containsExactly("family");
        assertThat(claims.get("role", String.class)).isEqualTo("family");
        assertThat(claims.get("typ", String.class)).isEqualTo("access");
        assertThat(claims.get("ver", Integer.class)).isEqualTo(2);
        assertThat(claims.getSubject()).isEqualTo("7");
        assertThat(claims.getId()).isNotBlank();
        assertThat(claims.getNotBefore()).isNotNull();
        assertThat((Collection<?>) claims.get("scope")).isNotEmpty();
    }

    @Test
    @DisplayName("有效期按端区分：家属 2 小时、老人 4 小时")
    void issueAccess_ttlByAudience() {
        assertThat(issuer.issueAccess("family", 7L, "zhang").expiresInSeconds()).isEqualTo(7200);
        assertThat(issuer.issueAccess("elder", 11L, "elder4").expiresInSeconds()).isEqualTo(14400);
        assertThat(issuer.issueAccess("admin", 1L, "admin").expiresInSeconds()).isEqualTo(3600);
    }

    @Test
    @DisplayName("配置 active-kid 时写入头部并轮换密钥签名")
    void issueAccess_withKid_signsWithRotatedKey() {
        properties.setActiveKid("k-2026-12");
        properties.setKeys(Map.of("k-2026-12", ROTATED_SECRET));

        TokenIssuer.AccessToken access = issuer.issueAccess("family", 7L, "zhang");

        assertThat(headerKid(access.value())).isEqualTo("k-2026-12");
        assertThat(parse(access.value(), ROTATED_SECRET).getSubject()).isEqualTo("7");
    }

    private Claims parse(String token, String secret) {
        return Jwts.parser()
                .verifyWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)))
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    private String headerKid(String token) {
        String header = new String(Base64.getUrlDecoder().decode(token.substring(0, token.indexOf('.'))),
                StandardCharsets.UTF_8);
        return header.replaceAll(".*\"kid\":\"([^\"]+)\".*", "$1");
    }
}
