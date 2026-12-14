package com.example.ylysh.security.vault;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 密钥相关临时文件定期清理配置。
 * <p>
 * 仅允许清理显式配置的目录（白名单），避免误删业务数据；
 * 未配置时使用 {@code java.io.tmpdir} 下的 ylysh 临时目录。
 */
@Data
@ConfigurationProperties(prefix = "security.key-vault.cleanup")
public class KeyVaultCleanupProperties {

    /** 是否开启定期清理；默认开启（密钥中台启用时） */
    private boolean enabled = true;

    /** 清理 cron 表达式，默认每天 04:20 */
    private String cron = "0 20 4 * * ?";

    /** 临时文件保留天数，超过即删除 */
    private int retentionDays = 7;

    /** 需要清理的目录白名单；为空时使用 tmpdir 下的 ylysh 临时目录 */
    private List<String> directories = new ArrayList<>();
}
