package com.example.ylysh.security.vault;

import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.service.ApiCredentialService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 一次性种子凭证初始化：把历史明文配置中的密钥迁入密文库。
 * <p>
 * 仅在 security.key-vault.seed-api-key 非空且凭证表为空时执行一次，避免覆盖已有数据。
 * 迁入后为 DISABLED 状态，需管理员在管理端测试通过后再启用。
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
public class CredentialSeedRunner implements ApplicationRunner {

    private final ApiCredentialService credentialService;
    private final KeyVaultProperties properties;

    @Override
    public void run(ApplicationArguments args) {
        String seed = properties.getSeedApiKey();
        if (seed == null || seed.isBlank()) {
            return;
        }
        // 只要曾经迁入过（含已删除凭证）就不再重复迁入，避免清理后每次启动都重建种子凭证
        if (credentialService.existsAny()) {
            return;
        }
        ApiCredentialRequest request = new ApiCredentialRequest();
        request.setName(properties.getSeedName());
        request.setProvider(ApiCredential.PROVIDER_CUSTOM);
        request.setChannel("llm");
        request.setEndpoint(properties.getSeedEndpoint());
        request.setModel(properties.getSeedModel());
        request.setSecret(seed);
        request.setRemark("由历史明文配置一次性迁入");
        credentialService.create(request, "system");
    }
}
