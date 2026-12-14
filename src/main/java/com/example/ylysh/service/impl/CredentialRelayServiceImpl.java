package com.example.ylysh.service.impl;

import com.example.ylysh.security.vault.KeyVaultCrypto;
import com.example.ylysh.service.ApiCredentialService;
import com.example.ylysh.service.ApiCredentialService.ResolvedCredential;
import com.example.ylysh.service.CredentialRelayService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 密钥中转实现：解密只在内存中进行，转发前注入 Authorization，响应不回传密钥。
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
public class CredentialRelayServiceImpl implements CredentialRelayService {

    private final ApiCredentialService credentialService;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Override
    public RelayResponse relay(Long credentialId, String path, String method, String body) {
        ResolvedCredential credential = credentialService.resolve(credentialId);
        if (credential.endpoint() == null || credential.endpoint().isBlank()) {
            throw new IllegalStateException("凭证未配置接口地址，无法中转：" + credentialId);
        }
        String url = joinUrl(credential.endpoint(), path);
        String safeMethod = method == null || method.isBlank() ? "POST" : method.toUpperCase();
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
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
            credentialService.recordRelay(credentialId);
            String contentType = response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(null);
            return new RelayResponse(response.statusCode(), contentType, response.body());
        } catch (Exception e) {
            throw new IllegalStateException("中转调用失败：" + e.getMessage(), e);
        }
    }

    private static String joinUrl(String endpoint, String path) {
        String normalizedPath = path.startsWith("/") ? path : "/" + path;
        return endpoint.endsWith("/")
                ? endpoint.substring(0, endpoint.length() - 1) + normalizedPath
                : endpoint + normalizedPath;
    }
}
