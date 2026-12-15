package com.example.ylysh.security.token;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.TokenBlacklistService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.PrematureJwtException;
import io.jsonwebtoken.UnsupportedJwtException;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 统一令牌校验器（设计文档 §6.1 的 1~8 步）。
 * <p>
 * 校验顺序固定为：存在性 → 结构 → kid → 签名 → 时间 → 吊销 → 版本 → 声明自洽。
 * 第 9~11 步（受众、路径隔离、数据域）属于拦截器职责，不在本类内完成。
 * <p>
 * 阶段 1 只提供能力，拦截器是否切换到本校验器由 {@code app.token.mode} 控制（默认 v1 不切换）。
 */
@Slf4j
@Component
public class TokenVerifier {

    private final TokenProperties properties;
    private final TokenBlacklistService blacklistService;
    private final TokenVersionProvider versionProvider;
    private final ObjectMapper objectMapper;
    private final String secret;

    public TokenVerifier(TokenProperties properties,
                         TokenBlacklistService blacklistService,
                         TokenVersionProvider versionProvider,
                         ObjectMapper objectMapper,
                         @Value("${jwt.secret}") String secret) {
        this.properties = properties;
        this.blacklistService = blacklistService;
        this.versionProvider = versionProvider;
        this.objectMapper = objectMapper;
        this.secret = secret;
    }

    /**
     * 校验令牌并返回业务可用字段。
     *
     * @param token 不带 Bearer 前缀的原始令牌
     * @throws TokenVerificationException 校验失败，携带统一错误码
     */
    public TokenVerificationResult verify(String token) {
        // 1. 存在性
        if (token == null || token.isBlank()) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_MISSING);
        }

        // 2~4. 结构、kid 与密钥选择
        String kid = readKid(token);
        SecretKey key = resolveKey(kid);

        Claims claims = parseClaims(token, key);

        // 5. 吊销：jti 黑名单（最旧格式无 jti，跳过）
        String jti = claims.getId();
        if (jti != null && !jti.isBlank() && blacklistService.isRevoked(jti)) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_REVOKED);
        }

        // 6. 签发方与令牌类型（旧令牌无该声明时跳过）
        String issuer = claims.getIssuer();
        if (issuer != null && !properties.getIssuer().equals(issuer)) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }
        String type = claims.get("typ", String.class);
        if (type != null && !"access".equals(type) && !"service".equals(type)) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }

        // 7. 角色与受众：新令牌要求二者一致，旧令牌按 role 推断
        String role = claims.get("role", String.class);
        Set<String> audiences = claims.getAudience();
        String audience = resolveAudience(role, audiences);
        if (role == null) {
            role = audience;
        }
        if (!isKnownRole(role)) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }

        // 8. 主体与版本号
        long subjectId = parseSubject(claims, audience);
        int version = readVersion(claims);
        if (properties.isVerifyVersion() && versionProvider.currentVersion(audience, subjectId) != version) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_REVOKED);
        }

        boolean legacy = audiences == null || audiences.isEmpty() || jti == null || jti.isBlank();
        if (legacy) {
            log.debug("校验到兼容期旧令牌：audience={} sub={} 无 jti={}", audience, subjectId, jti == null);
        }
        return new TokenVerificationResult(
                subjectId,
                role,
                audience,
                readScopes(claims),
                version,
                jti,
                kid,
                legacy,
                claims);
    }

    /** 读取 JWT 头部 kid；结构损坏直接判定为无效令牌 */
    private String readKid(String token) {
        int dot = token.indexOf('.');
        if (dot <= 0 || dot >= token.length() - 1) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }
        try {
            byte[] header = Base64.getUrlDecoder().decode(token.substring(0, dot));
            JsonNode node = objectMapper.readTree(header);
            JsonNode kid = node.get("kid");
            return kid == null || kid.isNull() ? null : kid.asText();
        } catch (Exception e) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }
    }

    /**
     * 按 kid 选择校验密钥；未声明 kid 时回退默认密钥，保证改造前签发的令牌继续可用。
     */
    private SecretKey resolveKey(String kid) {
        if (kid != null && !kid.isBlank()) {
            String keyText = properties.getKeys().get(kid);
            if (keyText == null || keyText.isBlank()) {
                throw new TokenVerificationException(TokenErrorCode.TOKEN_KEY_UNKNOWN);
            }
            return Keys.hmacShaKeyFor(keyText.getBytes(StandardCharsets.UTF_8));
        }
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    private Claims parseClaims(String token, SecretKey key) {
        try {
            return Jwts.parser()
                    .verifyWith(key)
                    .clockSkewSeconds(properties.getClockSkewSeconds())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
        } catch (ExpiredJwtException e) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_EXPIRED);
        } catch (PrematureJwtException e) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_NOT_YET_VALID);
        } catch (io.jsonwebtoken.security.SignatureException e) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_SIGNATURE_INVALID);
        } catch (MalformedJwtException | UnsupportedJwtException | IllegalArgumentException e) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        } catch (JwtException e) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }
    }

    private String resolveAudience(String role, Set<String> audiences) {
        if (audiences == null || audiences.isEmpty()) {
            if (!properties.isLegacyAudienceInference()) {
                throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
            }
            if (role == null) {
                return UserContext.ROLE_FAMILY;
            }
            return role;
        }
        if (role != null && !audiences.contains(role)) {
            // 令牌自身不自洽：role 与 aud 不一致，视为伪造或拼接错误
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }
        return role != null ? role : audiences.iterator().next();
    }

    private long parseSubject(Claims claims, String audience) {
        String subject = claims.getSubject();
        if (subject == null || subject.isBlank()) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }
        try {
            return Long.parseLong(subject);
        } catch (NumberFormatException e) {
            // 服务令牌允许非数字主体（服务标识），其余角色必须是数字 ID
            if (UserContext.ROLE_SERVICE.equals(audience)) {
                return -1L;
            }
            throw new TokenVerificationException(TokenErrorCode.TOKEN_INVALID);
        }
    }

    private int readVersion(Claims claims) {
        Integer version = claims.get("ver", Integer.class);
        return version == null ? 0 : version;
    }

    private Set<String> readScopes(Claims claims) {
        Set<String> scopes = new LinkedHashSet<>();
        Object raw = claims.get("scope");
        if (raw instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    scopes.add(String.valueOf(item));
                }
            }
        } else if (raw instanceof String text && !text.isBlank()) {
            scopes.addAll(Arrays.asList(text.trim().split("\\s+")));
        }
        return scopes;
    }

    private boolean isKnownRole(String role) {
        return UserContext.ROLE_FAMILY.equals(role)
                || UserContext.ROLE_ELDER.equals(role)
                || UserContext.ROLE_COMMUNITY.equals(role)
                || UserContext.ROLE_ADMIN.equals(role)
                || UserContext.ROLE_SERVICE.equals(role);
    }
}
