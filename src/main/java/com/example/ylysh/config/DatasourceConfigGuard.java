package com.example.ylysh.config;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/**
 * 生产环境数据源启动校验。
 * <p>
 * prod 下连接串、账号、密码都要求由环境变量注入。变量名存在但值为空时
 * （例如 compose 里写了 {@code DB_PASSWORD: ${DB_PASSWORD}}，而 .env 漏配或值是空串），
 * Spring 仍能正常启动，直到首次连库才报 1045，故障点被推迟到运行期且日志难以定位。
 * 这里在启动阶段直接失败，提示缺少哪一项。
 */
@Component
@RequiredArgsConstructor
public class DatasourceConfigGuard {

    /** 视作生产环境的 profile 名 */
    private static final Set<String> PROD_PROFILES = Set.of("prod", "production");

    private static final String URL_PROPERTY = "spring.datasource.url";
    private static final String USERNAME_PROPERTY = "spring.datasource.username";
    private static final String PASSWORD_PROPERTY = "spring.datasource.password";

    private final Environment environment;

    @PostConstruct
    public void verifyProdDatasource() {
        if (!isProd()) {
            // dev/eval 允许空密码连本机演示库，不阻断本地联调
            return;
        }
        requireValue("DB_URL", URL_PROPERTY);
        requireValue("DB_USERNAME", USERNAME_PROPERTY);
        requireValue("DB_PASSWORD", PASSWORD_PROPERTY);
    }

    private boolean isProd() {
        return Arrays.stream(environment.getActiveProfiles())
                .anyMatch(profile -> PROD_PROFILES.contains(profile.toLowerCase(Locale.ROOT)));
    }

    private void requireValue(String envName, String property) {
        String value = environment.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "生产环境必须通过 " + envName + " 配置 " + property + "，当前为空或未注入");
        }
    }
}