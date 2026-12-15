package com.example.ylysh.service.impl;

import com.example.ylysh.security.vault.KeyVaultEndpoints;
import com.example.ylysh.service.ApiCredentialService;
import com.example.ylysh.service.ApiCredentialService.ResolvedCredential;
import com.example.ylysh.service.CredentialRelayService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;

/**
 * 密钥中转实现：解密只在内存中进行，转发前注入 Authorization，响应不回传密钥。
 * <p>
 * 安全约束：
 * <ul>
 *   <li>端点由 {@link ApiCredentialService#resolve} 强制 https 且非内网，转发路径再由
 *       {@link KeyVaultEndpoints#joinPath} 复核，防止 path 夹带绝对地址绕过校验；</li>
 *   <li>HTTP 客户端禁止自动重定向，避免重定向把密钥带往内网；</li>
 *   <li>仅允许 GET/POST/PUT/DELETE，避免非常规方法触发上游非预期行为。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
public class CredentialRelayServiceImpl implements CredentialRelayService {

    private static final Set<String> ALLOWED_METHODS = Set.of("GET", "POST", "PUT", "DELETE");

    private final ApiCredentialService credentialService;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Override
    public RelayResponse relay(Long credentialId, String caller, String path, String method, String body,
                               String sourceIp) {
        ResolvedCredential credential = credentialService.resolve(credentialId, caller);
        if (credential.endpoint() == null || credential.endpoint().isBlank()) {
            throw new IllegalStateException("凭证未配置接口地址，无法中转：" + credentialId);
        }
        String url = KeyVaultEndpoints.joinPath(credential.endpoint(), path);
        String safeMethod = method == null || method.isBlank() ? "POST" : method.toUpperCase();
        if (!ALLOWED_METHODS.contains(safeMethod)) {
            throw new IllegalArgumentException("不支持的中转方法：" + safeMethod);
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(java.net.URI.create(url))
                .timeout(Duration.ofSeconds(60))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + credential.secret());
        if (body != null && !body.isBlank()) {
            builder.header(HttpHeaders.CONTENT_TYPE, "application/json");
        }
        builder.method(safeMethod, body == null || body.isBlank()
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            credentialService.recordRelay(credentialId, caller, path, sourceIp);
            String contentType = response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(null);
            return new RelayResponse(response.statusCode(), contentType, response.body());
        } catch (Exception e) {
            throw new IllegalStateException("中转调用失败：" + e.getMessage(), e);
        }
    }
}
