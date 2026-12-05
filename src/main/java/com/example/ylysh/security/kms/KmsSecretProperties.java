package com.example.ylysh.security.kms;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * KMS 接入配置。默认关闭，生产切换时通过环境变量或配置中心开启。
 */
@ConfigurationProperties(prefix = "security.kms")
public class KmsSecretProperties {

    /** 是否启用 KMS Provider；关闭时沿用现有环境变量注入 */
    private boolean enabled = false;
    /** KMS 网关地址，例如 https://kms-gateway.internal */
    private String endpoint;
    /** 网关访问令牌；为空时不发送 Authorization */
    private String token;
    /** 单次请求超时 */
    private Duration timeout = Duration.ofSeconds(3);
    /** 密钥缓存时间；轮换后需失效缓存 */
    private Duration cacheTtl = Duration.ofMinutes(10);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }

    public Duration getCacheTtl() {
        return cacheTtl;
    }

    public void setCacheTtl(Duration cacheTtl) {
        this.cacheTtl = cacheTtl;
    }
}