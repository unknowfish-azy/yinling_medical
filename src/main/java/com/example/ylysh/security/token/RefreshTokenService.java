package com.example.ylysh.security.token;

import com.example.ylysh.common.SharedStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 刷新令牌服务（设计文档 §4.1 / §4.6 / §4.7）。
 * <p>
 * 刷新令牌是**不透明随机串**而非 JWT：服务端可即时失效、可单次使用、可检测重放。
 * 存储只落 {@code SHA-256(令牌)}，存储泄露也无法直接使用；
 * 键值复用 {@link SharedStateService}，多副本部署（Redis）时天然共享。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefreshTokenService {

    /** 未使用的刷新令牌：值为主体信息 */
    private static final String KEY_PREFIX = "ylysh:token:refresh:";
    /** 已使用的刷新令牌：保留到自然过期，用于识别「同一令牌被二次使用」的泄露场景 */
    private static final String USED_PREFIX = "ylysh:token:refresh:used:";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final SharedStateService sharedState;
    private final TokenProperties properties;
    private final TokenIssuer tokenIssuer;
    private final CachedTokenVersionProvider versionProvider;
    private final ObjectMapper objectMapper;

    /**
     * 签发刷新令牌。
     *
     * @param audience  主体受众
     * @param subjectId 主体 ID
     * @param username  账号名，用于续期后的令牌展示
     * @param version   签发时的 {@code ver}，续期时以库中最新版本为准
     * @return 不透明刷新令牌
     */
    public String issue(String audience, long subjectId, String username, int version) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = "rt_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        RefreshRecord record = new RefreshRecord(audience, subjectId, username, version);
        long ttlMillis = properties.refreshTtlHours(audience) * 3600_000L;
        sharedState.put(KEY_PREFIX + hash(token), writeRecord(record), ttlMillis);
        return token;
    }

    /**
     * 轮换：旧刷新令牌立即作废，返回新的访问令牌与刷新令牌。
     *
     * @throws TokenVerificationException 令牌不存在、已过期或检测到复用
     */
    public Rotation rotate(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_REFRESH_INVALID);
        }
        String hashed = hash(refreshToken);
        String raw = sharedState.get(KEY_PREFIX + hashed);
        if (raw == null) {
            handleReuse(hashed);
            throw new TokenVerificationException(TokenErrorCode.TOKEN_REFRESH_INVALID);
        }
        RefreshRecord record = readRecord(raw);
        long ttlMillis = properties.refreshTtlHours(record.audience()) * 3600_000L;
        sharedState.delete(KEY_PREFIX + hashed);
        // 保留「已使用」标记：同一令牌再次出现即说明被复制/重放
        sharedState.put(USED_PREFIX + hashed, raw, ttlMillis);

        TokenIssuer.AccessToken access =
                tokenIssuer.issueAccess(record.audience(), record.subjectId(), record.username());
        // 刷新时以库中最新版本号为准，权限收回可在下一次续期生效
        int version = versionProvider.currentVersion(record.audience(), record.subjectId());
        RefreshRecord next = new RefreshRecord(record.audience(), record.subjectId(), record.username(), version);
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String newToken = "rt_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sharedState.put(KEY_PREFIX + hash(newToken), writeRecord(next), ttlMillis);
        return new Rotation(access.value(), newToken, access.expiresInSeconds());
    }

    /**
     * 复用检测：令牌已被消费过仍再次使用，判定为泄露 —— 递增主体版本号，吊销该账号全部令牌。
     */
    private void handleReuse(String hashed) {
        String used = sharedState.get(USED_PREFIX + hashed);
        if (used == null) {
            return;
        }
        try {
            RefreshRecord record = readRecord(used);
            int next = versionProvider.bump(record.audience(), record.subjectId());
            if (next > 0) {
                log.warn("检测到刷新令牌复用，已吊销该主体全部令牌：audience={} subjectId={} ver={}",
                        record.audience(), record.subjectId(), next);
            }
        } catch (Exception e) {
            log.warn("刷新令牌复用处理失败：{}", e.getMessage());
        }
    }

    private String writeRecord(RefreshRecord record) {
        try {
            return objectMapper.writeValueAsString(record);
        } catch (Exception e) {
            throw new IllegalStateException("刷新令牌记录序列化失败", e);
        }
    }

    private RefreshRecord readRecord(String raw) {
        try {
            return objectMapper.readValue(raw, RefreshRecord.class);
        } catch (Exception e) {
            throw new TokenVerificationException(TokenErrorCode.TOKEN_REFRESH_INVALID);
        }
    }

    /** 存储键用 SHA-256 摘要，避免明文刷新令牌落存储 */
    private String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("刷新令牌摘要计算失败", e);
        }
    }

    /**
     * 刷新令牌记录。
     *
     * @param audience  受众
     * @param subjectId 主体 ID
     * @param username  账号名
     * @param version   签发时的版本号
     */
    public record RefreshRecord(String audience, long subjectId, String username, int version) {
    }

    /**
     * 轮换结果。
     *
     * @param accessToken      新的访问令牌
     * @param refreshToken     新的刷新令牌
     * @param expiresInSeconds 访问令牌有效期（秒）
     */
    public record Rotation(String accessToken, String refreshToken, long expiresInSeconds) {
    }
}
