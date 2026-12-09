package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Set;
import java.util.UUID;

/**
 * 登录令牌（JWT，HS256 签名）。家属端与老人端使用同一套签名，通过 role 声明区分身份。
 */
@Slf4j
@Component
public class JwtUtil {

    /** 仓库内置的开发密钥，仅允许非生产环境使用 */
    private static final String DEV_DEFAULT_SECRET = "yinling-medguard-dev-secret-key-change-me-please";

    /**
     * 仓库里出现过的全部占位密钥（含 docker-compose 的默认值）。
     * 它们已经公开在源码里，任何人拿到仓库都能自签管理员令牌，
     * 所以只按"长度 ≥ 32"判断强度是不够的——占位值同样满足长度要求。
     */
    private static final Set<String> KNOWN_WEAK_SECRETS = Set.of(
            DEV_DEFAULT_SECRET,
            "change-me-in-production-please-32-bytes-min");

    @Value("${jwt.secret}")
    private String secret;

    @Value("${jwt.expire-hours:12}")
    private long expireHours;

    private final Environment environment;

    public JwtUtil(Environment environment) {
        this.environment = environment;
    }

    /**
     * 生产环境禁止使用仓库里的默认密钥，避免令牌被任意伪造。
     */
    @PostConstruct
    public void validateSecret() {
        boolean prod = false;
        for (String profile : environment.getActiveProfiles()) {
            if ("prod".equalsIgnoreCase(profile) || "production".equalsIgnoreCase(profile)) {
                prod = true;
                break;
            }
        }
        boolean weak = secret == null || secret.isBlank()
                || KNOWN_WEAK_SECRETS.contains(secret)
                || secret.length() < 32;
        if (!prod) {
            if (weak) {
                // 不阻断本地演示，但必须在日志里留痕：线上照这个配置起来就是可被伪造的
                log.warn("当前使用仓库内置的 JWT 占位密钥，仅限本地演示；"
                        + "任何对外部署都必须设置 JWT_SECRET 为至少 32 位随机值");
            }
            return;
        }
        if (weak) {
            throw new IllegalStateException(
                    "生产环境必须通过 JWT_SECRET 配置至少 32 位的随机密钥，禁止使用仓库内置占位值");
        }
    }

    private SecretKey key() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /** 家属端令牌，subject 为家属账号ID。 */
    public String generateFamily(Long userId, String username) {
        return build(userId, username, UserContext.ROLE_FAMILY);
    }

    /** 老人端令牌，subject 为老人ID。 */
    public String generateElder(Long elderId, String username) {
        return build(elderId, username, UserContext.ROLE_ELDER);
    }

    /** 社区端令牌，subject 为社区工作人员ID。 */
    public String generateCommunity(Long userId, String username) {
        return build(userId, username, UserContext.ROLE_COMMUNITY);
    }

    /** 管理员令牌，subject 为管理员ID。 */
    public String generateAdmin(Long adminId, String username) {
        return build(adminId, username, UserContext.ROLE_ADMIN);
    }

    private String build(Long subjectId, String username, String role) {
        Date now = new Date();
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(String.valueOf(subjectId))
                .claim("username", username)
                .claim("role", role)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expireHours * 3600_000L))
                .signWith(key())
                .compact();
    }

    /**
     * 解析并校验令牌，签名错误或过期都会抛出 JwtException。
     */
    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(key())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
