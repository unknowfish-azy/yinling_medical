package com.example.ylysh.security.vault;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 凭证有效性周期探测配置。
 * <p>
 * 探测失败会自动禁用凭证并写审计，避免任务层持续使用失效密钥。
 */
@Data
@ConfigurationProperties(prefix = "security.key-vault.health")
public class KeyVaultHealthProperties {

    /** 是否开启周期探测；默认开启（密钥中台启用时） */
    private boolean enabled = true;

    /** 探测 cron 表达式，默认每天 04:10 */
    private String cron = "0 10 4 * * ?";

    /** 连续失败达到该阈值才自动禁用，避免单次网络抖动误禁；最小 1 */
    private int failureThreshold = 3;
}
