package com.example.ylysh.security.token;

import com.example.ylysh.common.UserContext;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * 统一访问令牌签发器（设计文档 §4.2 / §4.3 / §4.4）。
 * <p>
 * 与旧的 {@code JwtUtil} 相比，新令牌补齐 {@code iss}/{@code aud}/{@code scope}/{@code typ}/{@code ver}/{@code nbf}
 * 与 {@code kid}；旧令牌字段（{@code role}/{@code username}/{@code jti}）保持不变，
 * 因此新旧令牌在兼容期内可以并存，下游读取 {@code role} 的代码无需改造。
 */
@Slf4j
@Component
public class TokenIssuer {

    private final TokenProperties properties;
    private final TokenVersionProvider versionProvider;
    private final String defaultSecret;

    public TokenIssuer(TokenProperties properties,
                       TokenVersionProvider versionProvider,
                       @Value("${jwt.secret}") String defaultSecret) {
        this.properties = properties;
        this.versionProvider = versionProvider;
        this.defaultSecret = defaultSecret;
    }

    /**
     * 签发访问令牌。
     *
     * @param audience  family / elder / community / admin / service
     * @param subjectId 主体 ID（服务令牌允许负数或 0，表示非账号主体）
     * @param username  展示用账号名，可为空
     */
    public AccessToken issueAccess(String audience, long subjectId, String username) {
        long ttlMinutes = properties.accessTtlMinutes(audience);
        int version = versionProvider.currentVersion(audience, subjectId);
        Instant now = Instant.now();
        Date issuedAt = Date.from(now);
        Date expiration = Date.from(now.plusSeconds(ttlMinutes * 60L));

        var builder = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .issuer(properties.getIssuer())
                .subject(String.valueOf(subjectId))
                .audience().add(audience).and()
                .claim("role", audience)
                .claim("scope", scopesOf(audience))
                .claim("typ", "access")
                .claim("ver", version)
                .issuedAt(issuedAt)
                .notBefore(issuedAt)
                .expiration(expiration);
        if (username != null && !username.isBlank()) {
            builder.claim("username", username);
        }
        String kid = properties.getActiveKid();
        SecretKey key = resolveKey(kid);
        if (kid != null && !kid.isBlank()) {
            builder.header().keyId(kid).and();
        }
        return new AccessToken(builder.signWith(key).compact(), ttlMinutes * 60L, version);
    }

    /**
     * 角色默认能力集（§4.2 约定：只放粗粒度能力，数据范围仍由 AuthorizationService 实时判定）。
     */
    public static List<String> scopesOf(String audience) {
        if (UserContext.ROLE_ELDER.equals(audience)) {
            return List.of("medication:read", "medication:confirm", "alert:read", "alert:sos", "voice:use");
        }
        if (UserContext.ROLE_COMMUNITY.equals(audience)) {
            return List.of("elder:read", "medication:read", "visit:write", "alert:read", "model:read");
        }
        if (UserContext.ROLE_ADMIN.equals(audience)) {
            return List.of("account:manage", "audit:read", "platform:read", "model:write");
        }
        if (UserContext.ROLE_SERVICE.equals(audience)) {
            return List.of("acceptance:notify", "keyrelay:proxy");
        }
        return List.of("medication:read", "medication:write", "elder:read", "alert:read", "alert:write", "agent:chat");
    }

    /** 按 kid 选择签名密钥；未配置 kid 时回退默认密钥（{@code jwt.secret}） */
    private SecretKey resolveKey(String kid) {
        if (kid != null && !kid.isBlank()) {
            String keyText = properties.getKeys().get(kid);
            if (keyText != null && !keyText.isBlank()) {
                return Keys.hmacShaKeyFor(keyText.getBytes(StandardCharsets.UTF_8));
            }
            log.warn("app.token.active-kid={} 未在 app.token.keys 中配置密钥，回退默认密钥签发", kid);
        }
        return Keys.hmacShaKeyFor(defaultSecret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 签发结果。
     *
     * @param value            令牌字符串
     * @param expiresInSeconds 有效期（秒），供前端计算续期时机
     * @param version          {@code ver} 声明值
     */
    public record AccessToken(String value, long expiresInSeconds, int version) {
    }
}
