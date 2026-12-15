package com.example.ylysh.security.token;

import com.example.ylysh.service.TokenBlacklistService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 统一令牌校验器用例：逐条覆盖设计文档 §6.1 的校验顺序与兼容分支。
 */
class TokenVerifierTest {

    /** 默认密钥（对应 jwt.secret），长度需满足 HS256 的 256 位要求 */
    private static final String DEFAULT_SECRET = "test-default-secret-key-32-bytes-min!!";
    /** 轮换密钥，用于 kid 场景 */
    private static final String ROTATED_SECRET = "test-rotated-secret-key-32-bytes-min!!";
    private static final String OTHER_SECRET = "test-other-secret-key-32-bytes-min!!!!";

    private TokenProperties properties;
    private TokenBlacklistService blacklistService;
    private TokenVersionProvider versionProvider;
    private TokenVerifier verifier;

    @BeforeEach
    void setUp() {
        properties = new TokenProperties();
        properties.setClockSkewSeconds(0);
        blacklistService = mock(TokenBlacklistService.class);
        versionProvider = mock(TokenVersionProvider.class);
        verifier = new TokenVerifier(properties, blacklistService, versionProvider, new ObjectMapper(),
                DEFAULT_SECRET);
    }

    @Test
    @DisplayName("空令牌：返回 TOKEN_MISSING")
    void verify_missingToken_throwsTokenMissing() {
        assertThat(codeOf("   ")).isEqualTo(TokenErrorCode.TOKEN_MISSING);
    }

    @Test
    @DisplayName("结构损坏：返回 TOKEN_INVALID")
    void verify_malformedToken_throwsTokenInvalid() {
        assertThat(codeOf("not-a-jwt")).isEqualTo(TokenErrorCode.TOKEN_INVALID);
    }

    @Test
    @DisplayName("头部声明了未配置的 kid：返回 TOKEN_KEY_UNKNOWN")
    void verify_unknownKid_throwsTokenKeyUnknown() {
        properties.setKeys(Map.of("k-2026-12", ROTATED_SECRET));
        String token = buildToken(DEFAULT_SECRET, "k-2027-01", "7", "family", 60_000L, true);

        assertThat(codeOf(token)).isEqualTo(TokenErrorCode.TOKEN_KEY_UNKNOWN);
    }

    @Test
    @DisplayName("签名不匹配：返回 TOKEN_SIGNATURE_INVALID")
    void verify_badSignature_throwsSignatureInvalid() {
        String token = buildToken(OTHER_SECRET, null, "7", "family", 60_000L, true);

        assertThat(codeOf(token)).isEqualTo(TokenErrorCode.TOKEN_SIGNATURE_INVALID);
    }

    @Test
    @DisplayName("已过期：返回 TOKEN_EXPIRED")
    void verify_expiredToken_throwsTokenExpired() {
        String token = buildToken(DEFAULT_SECRET, null, "7", "family", -60_000L, true);

        assertThat(codeOf(token)).isEqualTo(TokenErrorCode.TOKEN_EXPIRED);
    }

    @Test
    @DisplayName("尚未生效（nbf 在未来）：返回 TOKEN_NOT_YET_VALID")
    void verify_notYetValid_throwsNotYetValid() {
        Date now = new Date();
        String token = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject("7")
                .claim("role", "family")
                .audience().add("family").and()
                .issuedAt(now)
                .notBefore(new Date(now.getTime() + 120_000L))
                .expiration(new Date(now.getTime() + 600_000L))
                .signWith(Keys.hmacShaKeyFor(DEFAULT_SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();

        assertThat(codeOf(token)).isEqualTo(TokenErrorCode.TOKEN_NOT_YET_VALID);
    }

    @Test
    @DisplayName("jti 命中黑名单：返回 TOKEN_REVOKED")
    void verify_revokedJti_throwsTokenRevoked() {
        String token = buildToken(DEFAULT_SECRET, null, "7", "family", 60_000L, true);
        when(blacklistService.isRevoked(anyString())).thenReturn(true);

        TokenErrorCode code = codeOf(token);

        assertThat(code).isEqualTo(TokenErrorCode.TOKEN_REVOKED);
        verify(blacklistService).isRevoked(anyString());
    }

    @Test
    @DisplayName("版本号落后：开启版本校验时返回 TOKEN_REVOKED")
    void verify_versionMismatch_throwsTokenRevoked() {
        properties.setVerifyVersion(true);
        String token = buildToken(DEFAULT_SECRET, null, "7", "family", 60_000L, true);
        when(versionProvider.currentVersion("family", 7L)).thenReturn(3);

        assertThat(codeOf(token)).isEqualTo(TokenErrorCode.TOKEN_REVOKED);
    }

    @Test
    @DisplayName("旧令牌无 aud：按 role 推断受众并标记为兼容令牌")
    void verify_legacyTokenWithoutAudience_infersFamily() {
        String token = buildToken(DEFAULT_SECRET, null, "7", "family", 60_000L, true, false);

        TokenVerificationResult result = verifier.verify(token);

        assertThat(result.audience()).isEqualTo("family");
        assertThat(result.role()).isEqualTo("family");
        assertThat(result.legacy()).isTrue();
        assertThat(result.subjectId()).isEqualTo(7L);
    }

    @Test
    @DisplayName("最旧令牌无 jti：跳过黑名单查询")
    void verify_legacyTokenWithoutJti_skipsBlacklist() {
        Date now = new Date();
        String token = Jwts.builder()
                .subject("7")
                .claim("role", "elder")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + 600_000L))
                .signWith(Keys.hmacShaKeyFor(DEFAULT_SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();

        TokenVerificationResult result = verifier.verify(token);

        assertThat(result.legacy()).isTrue();
        assertThat(result.jti()).isNull();
        verify(blacklistService, never()).isRevoked(anyString());
    }

    @Test
    @DisplayName("新令牌：解析出受众、角色、能力集与版本号")
    void verify_validToken_returnsParsedClaims() {
        Date now = new Date();
        String token = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject("12")
                .claim("role", "community")
                .claim("scope", List.of("medication:write", "alert:read"))
                .claim("ver", 2)
                .claim("typ", "access")
                .claim("iss", "ylysh-medguard")
                .audience().add("community").and()
                .issuedAt(now)
                .expiration(new Date(now.getTime() + 600_000L))
                .signWith(Keys.hmacShaKeyFor(DEFAULT_SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();

        TokenVerificationResult result = verifier.verify(token);

        assertThat(result.subjectId()).isEqualTo(12L);
        assertThat(result.role()).isEqualTo("community");
        assertThat(result.audience()).isEqualTo("community");
        assertThat(result.scopes()).containsExactly("medication:write", "alert:read");
        assertThat(result.version()).isEqualTo(2);
        assertThat(result.legacy()).isFalse();
    }

    @Test
    @DisplayName("scope 以空格分隔的字符串形式给出时也能解析")
    void verify_scopeAsString_parsed() {
        Date now = new Date();
        String token = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject("12")
                .claim("role", "family")
                .claim("scope", "medication:write alert:read")
                .audience().add("family").and()
                .issuedAt(now)
                .expiration(new Date(now.getTime() + 600_000L))
                .signWith(Keys.hmacShaKeyFor(DEFAULT_SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();

        assertThat(verifier.verify(token).scopes()).containsExactly("medication:write", "alert:read");
    }

    @Test
    @DisplayName("角色非法：返回 TOKEN_INVALID")
    void verify_unknownRole_throwsTokenInvalid() {
        String token = buildToken(DEFAULT_SECRET, null, "7", "guest", 60_000L, true);

        assertThat(codeOf(token)).isEqualTo(TokenErrorCode.TOKEN_INVALID);
    }

    @Test
    @DisplayName("签发方不符：返回 TOKEN_INVALID")
    void verify_issuerMismatch_throwsTokenInvalid() {
        Date now = new Date();
        String token = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject("7")
                .claim("role", "family")
                .claim("iss", "another-system")
                .audience().add("family").and()
                .issuedAt(now)
                .expiration(new Date(now.getTime() + 600_000L))
                .signWith(Keys.hmacShaKeyFor(DEFAULT_SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();

        assertThat(codeOf(token)).isEqualTo(TokenErrorCode.TOKEN_INVALID);
    }

    @Test
    @DisplayName("kid 命中轮换密钥：校验通过")
    void verify_rotatedKid_passes() {
        properties.setKeys(Map.of("k-2026-12", ROTATED_SECRET));
        String token = buildToken(ROTATED_SECRET, "k-2026-12", "7", "family", 60_000L, true);

        assertThat(verifier.verify(token).kid()).isEqualTo("k-2026-12");
    }

    @Test
    @DisplayName("异常对象自带统一错误码与 HTTP 状态")
    void exception_carriesErrorCode() {
        assertThatThrownBy(() -> verifier.verify(null))
                .isInstanceOf(TokenVerificationException.class)
                .satisfies(e -> assertThat(((TokenVerificationException) e).getErrorCode())
                        .isEqualTo(TokenErrorCode.TOKEN_MISSING));
        assertThat(TokenErrorCode.TOKEN_MISSING.httpStatus()).isEqualTo(401);
        assertThat(TokenErrorCode.AUDIENCE_MISMATCH.httpStatus()).isEqualTo(403);
        assertThat(TokenErrorCode.RATE_LIMITED.httpStatus()).isEqualTo(429);
    }

    /** 取校验结果的错误码；未抛异常时直接判定用例失败 */
    private TokenErrorCode codeOf(String token) {
        try {
            verifier.verify(token);
            throw new AssertionError("预期校验失败，但令牌通过了");
        } catch (TokenVerificationException e) {
            return e.getErrorCode();
        }
    }

    /**
     * 构造测试令牌。
     *
     * @param withJti  是否包含 jti（false 用于模拟最旧格式）
     * @param withAud  是否包含 aud（false 用于模拟旧家属令牌）
     */
    private String buildToken(String secret, String kid, String subject, String role,
                              long ttlMillis, boolean withJti) {
        return buildToken(secret, kid, subject, role, ttlMillis, withJti, true);
    }

    private String buildToken(String secret, String kid, String subject, String role,
                              long ttlMillis, boolean withJti, boolean withAud) {
        Date now = new Date();
        JwtBuilder builder = Jwts.builder()
                .subject(subject)
                .claim("role", role)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + ttlMillis))
                .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)));
        if (withJti) {
            builder.id(UUID.randomUUID().toString());
        }
        if (withAud) {
            builder.audience().add(role).and();
        }
        if (kid != null) {
            builder.header().keyId(kid).and();
        }
        return builder.compact();
    }
}
