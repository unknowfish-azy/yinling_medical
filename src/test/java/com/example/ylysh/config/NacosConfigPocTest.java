package com.example.ylysh.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.cloud.autoconfigure.RefreshAutoConfiguration;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 阶段 0 POC：配置中心接入的两条关键链路验证。
 * <p>
 * 1）降级：{@code spring.config.import=optional:nacos:...} 在 Nacos 不可达时
 * 不阻断上下文启动，配置回落本地默认值；
 * 2）热刷新：Spring Cloud 的 {@link ContextRefresher} + {@code @RefreshScope}
 * 能在 Environment 变更后重建 Bean 并读到新值。
 * <p>
 * 本测试不依赖真实 Nacos 服务（POC 阶段仅锁定版本与机制验证）。
 */
class NacosConfigPocTest {

    @Configuration
    @EnableConfigurationProperties
    static class PocConfig {

        @Bean
        @RefreshScope
        PocScopedValue scopedValue(@Value("${poc.value:default}") String value) {
            return new PocScopedValue(value);
        }
    }

    /** 被 {@code @RefreshScope} 包裹的取值对象，用于观察刷新前后值变化。 */
    static class PocScopedValue {
        private final String value;

        PocScopedValue(String value) {
            this.value = value;
        }

        String value() {
            return value;
        }
    }

    @Test
    @DisplayName("降级：Nacos 不可达时 optional 导入不阻断启动，配置回落本地默认")
    void nacosImportDegradesWhenServerUnavailable() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(
                        "spring.config.import=optional:nacos:yinling-medguard.yml",
                        "spring.cloud.nacos.config.server-addr=127.0.0.1:8848",
                        "spring.cloud.nacos.config.timeout=500",
                        "spring.cloud.nacos.config.import-check.enabled=false",
                        "poc.value=local-default")
                .withUserConfiguration(PocConfig.class)
                .run(context -> {
                    assertNull(context.getStartupFailure(), "Nacos 不可达不应导致上下文启动失败");
                    assertEquals("local-default",
                            context.getEnvironment().getProperty("poc.value"),
                            "配置应回落本地默认值");
                });
    }

    @Test
    @DisplayName("热刷新：ContextRefresher 刷新后 @RefreshScope Bean 读到新值")
    void refreshScopeBeanPicksUpEnvironmentChange() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(RefreshAutoConfiguration.class))
                .withUserConfiguration(PocConfig.class)
                .withPropertyValues("poc.value=before")
                .run(context -> {
                    assertEquals("before", context.getBean(PocScopedValue.class).value());

                    Map<String, Object> override = new HashMap<>();
                    override.put("poc.value", "after");
                    ((ConfigurableEnvironment) context.getEnvironment())
                            .getPropertySources()
                            .addFirst(new MapPropertySource("poc-test", override));

                    // ContextRefresher.refresh() 的实质动作之一即清空 RefreshScope 缓存
                    context.getBean(org.springframework.cloud.context.scope.refresh.RefreshScope.class)
                            .refreshAll();

                    assertEquals("after", context.getBean(PocScopedValue.class).value(),
                            "刷新后 @RefreshScope Bean 应重建并读到新值");
                });
    }
}
