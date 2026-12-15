package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.dto.ApiCredentialTestResult;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.entity.ApiCredentialAudit;
import com.example.ylysh.mapper.ApiCredentialAuditMapper;
import com.example.ylysh.mapper.ApiCredentialMapper;
import com.example.ylysh.security.vault.KeyVaultCrypto;
import com.example.ylysh.security.vault.KeyVaultEndpoints;
import com.example.ylysh.service.ApiCredentialService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 凭证管理实现：密文落库、生命周期状态机、连接测试与中转解析。
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
public class ApiCredentialServiceImpl implements ApiCredentialService {

    private static final Set<String> ALLOWED_STATUS = Set.of(
            ApiCredential.STATUS_ACTIVE, ApiCredential.STATUS_DISABLED);

    private final ApiCredentialMapper mapper;
    private final ApiCredentialAuditMapper auditMapper;
    private final KeyVaultCrypto crypto;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Override
    @Transactional
    public ApiCredential create(ApiCredentialRequest request, String operator) {
        requireText(request.getName(), "凭证名称");
        requireText(request.getSecret(), "密钥");
        ApiCredential entity = new ApiCredential();
        entity.setName(request.getName().trim());
        entity.setProvider(blankToDefault(request.getProvider(), ApiCredential.PROVIDER_CUSTOM));
        entity.setChannel(blankToDefault(request.getChannel(), "llm"));
        entity.setEndpoint(requireHttpsOrNull(request.getEndpoint()));
        entity.setModel(trimToNull(request.getModel()));
        entity.setAllowedCallers(trimToEmpty(request.getAllowedCallers()));
        entity.setRemark(trimToEmpty(request.getRemark()));
        entity.setCreatedBy(operator);
        entity.setStatus(ApiCredential.STATUS_DISABLED);
        entity.setKeyVersion(1);
        entity.setConsecutiveFailures(0);
        KeyVaultCrypto.CipherPair pair = crypto.encrypt(request.getSecret());
        entity.setDekCipher(pair.dekCipher());
        entity.setSecretCipher(pair.secretCipher());
        entity.setSecretMask(crypto.mask(request.getSecret()));
        mapper.insert(entity);
        audit(entity.getId(), ApiCredentialAudit.ACTION_CREATE, operator,
                ApiCredentialAudit.RESULT_SUCCESS,
                "provider=" + entity.getProvider() + ",channel=" + entity.getChannel()
                        + ",mask=" + entity.getSecretMask());
        return entity;
    }

    @Override
    @Transactional
    public ApiCredential update(Long id, ApiCredentialRequest request, String operator) {
        ApiCredential entity = getExisting(id);
        if (!request.getName().isBlank()) {
            entity.setName(request.getName().trim());
        }
        if (request.getProvider() != null && !request.getProvider().isBlank()) {
            entity.setProvider(request.getProvider());
        }
        if (request.getChannel() != null && !request.getChannel().isBlank()) {
            entity.setChannel(request.getChannel());
        }
        if (request.getEndpoint() != null) {
            entity.setEndpoint(requireHttpsOrNull(request.getEndpoint()));
        }
        if (request.getModel() != null) {
            entity.setModel(trimToNull(request.getModel()));
        }
        if (request.getAllowedCallers() != null) {
            entity.setAllowedCallers(trimToEmpty(request.getAllowedCallers()));
        }
        if (request.getRemark() != null) {
            entity.setRemark(trimToEmpty(request.getRemark()));
        }
        // 传入新密钥才轮换；否则沿用原密钥，避免误清空
        if (request.getSecret() != null && !request.getSecret().isBlank()) {
            KeyVaultCrypto.CipherPair pair = crypto.encrypt(request.getSecret());
            entity.setDekCipher(pair.dekCipher());
            entity.setSecretCipher(pair.secretCipher());
            entity.setSecretMask(crypto.mask(request.getSecret()));
            entity.setKeyVersion(entity.getKeyVersion() == null ? 1 : entity.getKeyVersion() + 1);
        }
        mapper.updateById(entity);
        audit(id, ApiCredentialAudit.ACTION_UPDATE, operator, ApiCredentialAudit.RESULT_SUCCESS,
                "keyRotated=" + (request.getSecret() != null && !request.getSecret().isBlank())
                        + ",keyVersion=" + entity.getKeyVersion());
        return entity;
    }

    @Override
    @Transactional
    public ApiCredential changeStatus(Long id, String status, String operator) {
        if (!ALLOWED_STATUS.contains(status)) {
            throw new IllegalArgumentException("非法的凭证状态：" + status + "，仅支持 ACTIVE/DISABLED");
        }
        ApiCredential entity = getExisting(id);
        entity.setStatus(status);
        mapper.updateById(entity);
        String action = ApiCredential.STATUS_ACTIVE.equals(status)
                ? ApiCredentialAudit.ACTION_ENABLE : ApiCredentialAudit.ACTION_DISABLE;
        audit(id, action, operator, ApiCredentialAudit.RESULT_SUCCESS, "status=" + status);
        return entity;
    }

    @Override
    @Transactional
    public void delete(Long id, String operator) {
        ApiCredential entity = getExisting(id);
        // 先禁用再擦除：清空两段密文，密文不可解即等同于彻底删除
        entity.setStatus(ApiCredential.STATUS_DELETED);
        entity.setDekCipher("");
        entity.setSecretCipher("");
        entity.setSecretMask("");
        mapper.updateById(entity);
        audit(id, ApiCredentialAudit.ACTION_DELETE, operator, ApiCredentialAudit.RESULT_SUCCESS,
                "cipher-erased,status=DELETED");
    }

    @Override
    public List<ApiCredential> list(String channel) {
        return mapper.selectList(Wrappers.<ApiCredential>lambdaQuery()
                .ne(ApiCredential::getStatus, ApiCredential.STATUS_DELETED)
                .eq(channel != null && !channel.isBlank(), ApiCredential::getChannel, channel)
                .orderByDesc(ApiCredential::getUpdatedAt));
    }

    @Override
    public ApiCredential getMeta(Long id) {
        return getExisting(id);
    }

    @Override
    public ApiCredentialTestResult test(Long id, String operator) {
        ResolvedCredential resolved = resolve(id, "admin-test");
        ApiCredentialTestResult result = probe(resolved);
        audit(id, ApiCredentialAudit.ACTION_TEST, operator,
                result.isSuccess() ? ApiCredentialAudit.RESULT_SUCCESS : ApiCredentialAudit.RESULT_FAIL,
                "httpStatus=" + result.getHttpStatus() + ",costMs=" + result.getCostMs()
                        + ",endpoint=" + resolved.endpoint());
        return result;
    }

    @Override
    public ResolvedCredential resolve(Long id, String caller) {
        ApiCredential entity = mapper.selectById(id);
        if (entity == null || ApiCredential.STATUS_DELETED.equals(entity.getStatus())) {
            throw new IllegalArgumentException("凭证不存在或已删除：" + id);
        }
        if (!ApiCredential.STATUS_ACTIVE.equals(entity.getStatus())) {
            throw new IllegalStateException("凭证已禁用，无法用于中转：" + id);
        }
        requireAllowedCaller(entity.getAllowedCallers(), caller);
        String secret = crypto.decrypt(entity.getDekCipher(), entity.getSecretCipher());
        return new ResolvedCredential(entity.getId(), entity.getEndpoint(), entity.getModel(), secret);
    }

    @Override
    public void recordRelay(Long id, String caller, String path, String sourceIp) {
        ApiCredential touch = new ApiCredential();
        touch.setId(id);
        touch.setLastUsedAt(LocalDateTime.now());
        mapper.updateById(touch);
        String operator = "relay:" + (caller == null || caller.isBlank() ? "unknown" : caller.trim());
        audit(id, ApiCredentialAudit.ACTION_RELAY, operator, ApiCredentialAudit.RESULT_SUCCESS,
                "path=" + (path == null ? "" : path), sourceIp, path);
    }

    @Override
    @Transactional
    public int registerProbeResult(Long id, boolean success) {
        ApiCredential entity = getExisting(id);
        int failures = success ? 0
                : (entity.getConsecutiveFailures() == null ? 1 : entity.getConsecutiveFailures() + 1);
        entity.setConsecutiveFailures(failures);
        mapper.updateById(entity);
        return failures;
    }

    @Override
    public boolean existsAny() {
        return mapper.selectCount(Wrappers.<ApiCredential>lambdaQuery()) > 0;
    }

    /** 调用方白名单校验：白名单非空时 caller 必须命中，避免内部令牌泄露后被任意调用方滥用 */
    private void requireAllowedCaller(String allowedCallers, String caller) {
        if (allowedCallers == null || allowedCallers.isBlank()) {
            return;
        }
        if (caller == null || caller.isBlank()) {
            throw new IllegalStateException("该凭证限制调用方，请求未携带调用方标识");
        }
        for (String allowed : allowedCallers.split(",")) {
            if (allowed.trim().equals(caller.trim())) {
                return;
            }
        }
        throw new IllegalStateException("调用方不在该凭证的允许列表中");
    }

    /**
     * 连接测试：优先按 OpenAI 兼容协议探测 /chat/completions，
     * 端点返回 404 时改按 Anthropic 协议探测 /messages。
     */
    private ApiCredentialTestResult probe(ResolvedCredential resolved) {
        String endpoint = resolved.endpoint();
        if (endpoint == null || endpoint.isBlank()) {
            return new ApiCredentialTestResult(false, 0, 0, "未配置接口地址，无法测试");
        }
        long start = System.currentTimeMillis();
        String url = joinUrl(endpoint, "/chat/completions");
        String body = "{\"model\":\"" + escapeJson(resolved.model())
                + "\",\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}],\"max_tokens\":1}";
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + resolved.secret())
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            long cost = System.currentTimeMillis() - start;
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            String message = ok ? "chat/completions 连通" : "chat/completions 返回 " + response.statusCode();
            if (response.statusCode() == 404) {
                ApiCredentialTestResult fallback = probeAnthropic(resolved);
                if (fallback.isSuccess()) {
                    return fallback;
                }
            }
            return new ApiCredentialTestResult(ok, response.statusCode(), cost, message);
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - start;
            return new ApiCredentialTestResult(false, 0, cost, "连接失败：" + e.getMessage());
        }
    }

    private ApiCredentialTestResult probeAnthropic(ResolvedCredential resolved) {
        long start = System.currentTimeMillis();
        String url = joinUrl(resolved.endpoint(), "/messages");
        String body = "{\"model\":\"" + escapeJson(resolved.model())
                + "\",\"max_tokens\":1,\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}]}";
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("x-api-key", resolved.secret())
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            long cost = System.currentTimeMillis() - start;
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            return new ApiCredentialTestResult(ok, response.statusCode(), cost,
                    ok ? "messages 连通" : "messages 返回 " + response.statusCode());
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - start;
            return new ApiCredentialTestResult(false, 0, cost, "连接失败：" + e.getMessage());
        }
    }

    private ApiCredential getExisting(Long id) {
        ApiCredential entity = mapper.selectById(id);
        if (entity == null || ApiCredential.STATUS_DELETED.equals(entity.getStatus())) {
            throw new IllegalArgumentException("凭证不存在或已删除：" + id);
        }
        return entity;
    }

    private void audit(Long credentialId, String action, String operator, String result, String detail) {
        audit(credentialId, action, operator, result, detail, null, null);
    }

    private void audit(Long credentialId, String action, String operator, String result, String detail,
                       String sourceIp, String requestPath) {
        ApiCredentialAudit audit = new ApiCredentialAudit();
        audit.setCredentialId(credentialId);
        audit.setAction(action);
        audit.setOperator(operator);
        audit.setResult(result);
        audit.setDetail(detail == null ? "" : detail);
        audit.setSourceIp(sourceIp == null ? "" : sourceIp);
        audit.setRequestPath(requestPath == null ? "" : requestPath);
        auditMapper.insert(audit);
    }

    /** 端点可选，但一旦填写必须 https 且非内网 */
    private static String requireHttpsOrNull(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return null;
        }
        return KeyVaultEndpoints.requireHttps(endpoint);
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
    }

    private static String blankToDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String joinUrl(String endpoint, String path) {
        return endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) + path : endpoint + path;
    }

    private static String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
