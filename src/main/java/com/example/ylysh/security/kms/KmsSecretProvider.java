package com.example.ylysh.security.kms;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 通过 KMS 网关读取密钥。
 * <p>
 * 约定接口：{@code GET {endpoint}/v1/secrets/{name}}，返回 {@code {"value":"..."}}。
 * 只缓存密钥值，不记录密钥值与响应体；异常信息只包含名称与状态码。
 */
public class KmsSecretProvider implements SecretProvider {

    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9_./-]{1,128}");

    private final KmsSecretProperties properties;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public KmsSecretProvider(KmsSecretProperties properties) {
        this(properties, buildClient(properties), new ObjectMapper());
    }

    private static HttpClient buildClient(KmsSecretProperties properties) {
        if (properties == null) {
            throw new IllegalArgumentException("KMS 配置不能为空");
        }
        if (properties.getTimeout() == null || properties.getTimeout().isNegative()
                || properties.getTimeout().isZero()) {
            throw new IllegalArgumentException("KMS timeout 必须大于 0");
        }
        return HttpClient.newBuilder()
                .connectTimeout(properties.getTimeout())
                .build();
    }

    KmsSecretProvider(KmsSecretProperties properties, HttpClient httpClient, ObjectMapper objectMapper) {
        if (properties == null) {
            throw new IllegalArgumentException("KMS 配置不能为空");
        }
        if (properties.getEndpoint() == null || properties.getEndpoint().isBlank()) {
            throw new IllegalArgumentException("KMS endpoint 不能为空");
        }
        if (properties.getTimeout() == null || properties.getTimeout().isNegative()
                || properties.getTimeout().isZero()) {
            throw new IllegalArgumentException("KMS timeout 必须大于 0");
        }
        if (properties.getCacheTtl() == null || properties.getCacheTtl().isNegative()) {
            throw new IllegalArgumentException("KMS cacheTtl 不能为负数");
        }
        this.properties = properties;
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getSecret(String name) {
        if (name == null || !NAME_PATTERN.matcher(name).matches()
                || name.contains("..") || name.contains("?") || name.contains("#")) {
            throw new KmsSecretException(name, -1, "非法的 KMS 密钥名称");
        }
        long now = System.currentTimeMillis();
        CacheEntry cached = cache.get(name);
        if (cached != null && cached.expiresAt() > now) {
            return cached.value();
        }
        String value = fetch(name);
        long ttl = properties.getCacheTtl().toMillis();
        if (ttl > 0) {
            cache.put(name, new CacheEntry(value, now + ttl));
        }
        return value;
    }

    /** 轮换后调用，强制下一次读取走 KMS */
    public void invalidate(String name) {
        cache.remove(name);
    }

    public void invalidateAll() {
        cache.clear();
    }

    private String fetch(String name) {
        URI uri = URI.create(trimTrailingSlash(properties.getEndpoint()) + "/v1/secrets/" + name);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(properties.getTimeout())
                .header("Accept", "application/json")
                .GET();
        if (properties.getToken() != null && !properties.getToken().isBlank()) {
            builder.header("Authorization", "Bearer " + properties.getToken());
        }

        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KmsSecretException(name, "KMS 请求被中断", e);
        } catch (IOException e) {
            throw new KmsSecretException(name, "KMS 请求失败", e);
        }

        if (response.statusCode() != 200) {
            throw new KmsSecretException(name, response.statusCode(),
                    "KMS 读取失败：name=" + name + "，status=" + response.statusCode());
        }
        try {
            JsonNode root = objectMapper.readTree(response.body());
            String value = root.path("value").asText("");
            if (value.isBlank()) {
                throw new KmsSecretException(name, 200, "KMS 返回的密钥为空：" + name);
            }
            return value;
        } catch (IOException e) {
            throw new KmsSecretException(name, 200, "KMS 返回不是合法 JSON：" + name, e);
        }
    }

    private static String trimTrailingSlash(String endpoint) {
        String trimmed = endpoint.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private record CacheEntry(String value, long expiresAt) {
    }
}