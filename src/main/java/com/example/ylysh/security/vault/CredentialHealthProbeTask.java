package com.example.ylysh.security.vault;

import com.example.ylysh.dto.ApiCredentialTestResult;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.service.ApiCredentialService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 凭证有效性周期探测：遍历启用中的凭证，失败即自动禁用并写审计。
 * <p>
 * 只探测已配置接口地址的凭证；未配置地址的凭证无法连通，跳过以免误禁用。
 * 探测与禁用操作人均记为 {@code system:health-check}，便于审计区分。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
public class CredentialHealthProbeTask {

    private static final String OPERATOR = "system:health-check";

    private final ApiCredentialService credentialService;
    private final KeyVaultHealthProperties properties;

    @Scheduled(cron = "${security.key-vault.health.cron}")
    public void probe() {
        if (!properties.isEnabled()) {
            return;
        }
        List<ApiCredential> actives = credentialService.list(null).stream()
                .filter(c -> ApiCredential.STATUS_ACTIVE.equals(c.getStatus()))
                .filter(c -> c.getEndpoint() != null && !c.getEndpoint().isBlank())
                .toList();
        int disabled = 0;
        for (ApiCredential credential : actives) {
            try {
                ApiCredentialTestResult result = credentialService.test(credential.getId(), OPERATOR);
                if (result.isSuccess()) {
                    continue;
                }
                credentialService.changeStatus(credential.getId(),
                        ApiCredential.STATUS_DISABLED, OPERATOR);
                disabled++;
                log.warn("凭证健康探测失败，已自动禁用：id={}, name={}, httpStatus={}, message={}",
                        credential.getId(), credential.getName(),
                        result.getHttpStatus(), result.getMessage());
            } catch (Exception e) {
                // 单个凭证异常不影响其余凭证探测
                log.warn("凭证健康探测异常：id={}, name={}", credential.getId(), credential.getName(), e);
            }
        }
        if (!actives.isEmpty()) {
            log.info("凭证健康探测完成：探测 {} 个，自动禁用 {} 个", actives.size(), disabled);
        }
    }
}
