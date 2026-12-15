package com.example.ylysh.security.token;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 统一令牌配置（前缀 {@code app.token}），设计文档 §4.3 / §4.4 / §4.5。
 * <p>
 * 阶段 1 全部保持默认值：{@code mode=v1} 时拦截器仍走现有逻辑，本配置不改变任何线上行为。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.token")
public class TokenProperties {

    /**
     * 校验模式：v1=现有逻辑（默认），v2=统一校验器。
     */
    private String mode = "v1";

    /**
     * 当前签发使用的密钥标识，对应 {@link #keys} 的键；为空时使用默认密钥（jwt.secret）。
     */
    private String activeKid;

    /**
     * kid → 密钥明文映射，用于新旧密钥并存轮换。
     */
    private Map<String, String> keys = new HashMap<>();

    /**
     * 令牌签发方，校验时与 iss 比对。
     */
    private String issuer = "ylysh-medguard";

    /**
     * 允许的时钟偏移（秒），与设备通道的 ±5 分钟窗口相互独立。
     */
    private long clockSkewSeconds = 60;

    /**
     * 是否校验主体令牌版本号（ver）。关闭时不查版本，仅校验签名与有效期。
     */
    private boolean verifyVersion = false;

    /**
     * 旧令牌（无 aud）是否按 role 推断受众。兼容期开启，阶段 3 关闭。
     */
    private boolean legacyAudienceInference = true;

    /**
     * 吊销记录最大保留时长（秒），与现有黑名单配置保持一致。
     */
    private long blacklistTtlSeconds = 43200;

    /**
     * 令牌版本号的进程内缓存时长（秒），0 表示不缓存、每次查库。
     * <p>
     * 设计文档 §4.7：最坏 60 秒内生效，换取「校验不访问数据库」。
     */
    private long verCacheTtlSeconds = 60;

    /**
     * 登录响应是否同时下发新格式令牌（{@code accessToken}/{@code refreshToken}）。
     * <p>
     * 默认关闭：旧字段 {@code token} 照常返回，前端不切换即无行为变化。
     */
    private boolean dualWrite = false;

    /**
     * 是否开放刷新接口 {@code POST /api/auth/token/refresh}。默认关闭。
     */
    private boolean refreshEnabled = false;

    /**
     * 各端访问令牌有效期（分钟）；未配置的端按 {@link #DEFAULT_ACCESS_MINUTES} 兜底。
     */
    private Map<String, Long> accessTtlMinutes = new HashMap<>();

    /**
     * 各端刷新令牌有效期（小时）；未配置的端按 {@link #DEFAULT_REFRESH_HOURS} 兜底。
     */
    private Map<String, Long> refreshTtlHours = new HashMap<>();

    /** 访问令牌默认有效期（分钟）：管理员更短，老人端更长 */
    public static final Map<String, Long> DEFAULT_ACCESS_MINUTES =
            Map.of("family", 120L, "community", 120L, "admin", 60L, "elder", 240L, "service", 1440L);

    /** 刷新令牌默认有效期（小时） */
    public static final Map<String, Long> DEFAULT_REFRESH_HOURS =
            Map.of("family", 168L, "community", 168L, "admin", 12L, "elder", 720L);

    /** 取访问令牌有效期（分钟） */
    public long accessTtlMinutes(String audience) {
        Long configured = accessTtlMinutes.get(audience);
        if (configured != null && configured > 0) {
            return configured;
        }
        return DEFAULT_ACCESS_MINUTES.getOrDefault(audience, 120L);
    }

    /** 取刷新令牌有效期（小时） */
    public long refreshTtlHours(String audience) {
        Long configured = refreshTtlHours.get(audience);
        if (configured != null && configured > 0) {
            return configured;
        }
        return DEFAULT_REFRESH_HOURS.getOrDefault(audience, 168L);
    }
}
