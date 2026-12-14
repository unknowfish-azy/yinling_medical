package com.example.ylysh.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 1：配置优先级验证。
 * <p>
 * 待验证的优先级链（从高到低，实测结论）：
 * 系统属性/环境变量 &gt; Nacos 导入 &gt; 本地 application.yml &gt; 代码内默认值。
 * <p>
 * 结论用于确定迁移规范：本地 application.yml 保留的同名默认值不会遮蔽 Nacos 下发值，
 * Nacos 不可达时仍能回落到本地声明，降级安全。
 * <p>
 * 依赖本机 Nacos（127.0.0.1:8848）；未启动时跳过。
 */
class NacosConfigPriorityTest {

    private static final String DATA_ID = "yinling-medguard-priority.yml";
    private static final String GROUP = "DEFAULT_GROUP";

    /** 与真实应用一致的自动配置排除项，避免测试上下文因缺少中间件而启动失败。 */
    private static final String AUTOCONFIG_EXCLUDE = "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration";

    @BeforeAll
    static void requireNacos() {
        Assumptions.assumeTrue(NacosTestServer.available(), "Nacos 未启动，跳过优先级测试");
    }

    /** 每个用例前清理 nacos-client 本地快照，避免读到其他用例遗留的旧值。 */
    @org.junit.jupiter.api.BeforeEach
    void clearClientSnapshots() {
        NacosTestServer.clearClientSnapshots();
    }

    @AfterEach
    void clearSystemProperty() {
        System.clearProperty("poc.pri.value");
    }

    @Configuration
    @EnableAutoConfiguration
    static class PriorityApp {

        @Bean
        String codeDefaultHolder(@Value("${poc.pri.value:code-default}") String value) {
            return value;
        }
    }

    @Test
    @DisplayName("优先级1：Nacos 导入值高于本地 application.yml 同名声明")
    void nacosImportWinsOverLocalDeclaration() throws Exception {
        assertTrue(NacosTestServer.publish(DATA_ID, GROUP, "poc:\n  pri:\n    value: from-nacos"));

        Path localDir = Files.createTempDirectory("pri-local");
        Files.writeString(localDir.resolve("application.yml"),
                "poc:\n  pri:\n    value: from-local\n");

        try (ConfigurableApplicationContext context = startApp(localDir, NacosTestServer.SERVER_ADDR)) {
            assertEquals("from-nacos", context.getEnvironment().getProperty("poc.pri.value"),
                    "实测：Nacos 导入源优先级高于导入方（本地 application.yml）");
        }
    }

    @Test
    @DisplayName("优先级2：系统属性高于 Nacos 导入")
    void systemPropertyWinsOverNacosImport() throws Exception {
        assertTrue(NacosTestServer.publish(DATA_ID, GROUP, "poc:\n  pri:\n    value: from-nacos"));
        System.setProperty("poc.pri.value", "from-sysprop");

        Path localDir = Files.createTempDirectory("pri-sysprop");
        Files.writeString(localDir.resolve("application.yml"), "poc:\n  pri:\n    value: from-local\n");

        try (ConfigurableApplicationContext context = startApp(localDir, NacosTestServer.SERVER_ADDR)) {
            assertEquals("from-sysprop", context.getEnvironment().getProperty("poc.pri.value"),
                    "系统属性（等同环境变量层级）应高于 Nacos 导入");
        }
    }

    @Test
    @DisplayName("优先级3：Nacos 提供值时覆盖代码内默认值")
    void nacosValueOverridesCodeDefault() throws Exception {
        assertTrue(NacosTestServer.publish(DATA_ID, GROUP, "poc:\n  pri:\n    value: from-nacos"));

        Path localDir = Files.createTempDirectory("pri-nacos");
        // 本地文件不声明 poc.pri.value，模拟"已迁移到 Nacos"的 key
        Files.writeString(localDir.resolve("application.yml"), "poc:\n  pri:\n    other: unused\n");

        try (ConfigurableApplicationContext context = startApp(localDir, NacosTestServer.SERVER_ADDR)) {
            assertEquals("from-nacos", context.getEnvironment().getProperty("poc.pri.value"),
                    "本地未声明时应采用 Nacos 值");
            assertEquals("from-nacos", context.getBean("codeDefaultHolder", String.class),
                    "@Value 注入应取 Nacos 值");
            assertEquals("unused", context.getEnvironment().getProperty("poc.pri.other"),
                    "探针：本地 application.yml 应被加载");
        }
    }

    @Test
    @DisplayName("优先级4：Nacos 不可达时回落本地声明，启动不失败")
    void fallsBackToLocalWhenNacosUnavailable() throws Exception {
        Path localDir = Files.createTempDirectory("pri-fallback");
        Files.writeString(localDir.resolve("application.yml"),
                "poc:\n  pri:\n    value: from-local-fallback\n");

        // 使用从未发布过的 dataId，避免 nacos-client 本地磁盘快照把旧值带回来
        try (ConfigurableApplicationContext context = startApp(localDir, "127.0.0.1:18848",
                "yinling-medguard-never-published.yml")) {
            assertEquals("from-local-fallback", context.getEnvironment().getProperty("poc.pri.value"),
                    "Nacos 不可达时应回落本地值");
        }
    }

    @Test
    @DisplayName("优先级5：Nacos 与本地均未提供时代码默认值生效")
    void codeDefaultUsedWhenNothingConfigured() throws Exception {
        Path localDir = Files.createTempDirectory("pri-codedefault");
        Files.writeString(localDir.resolve("application.yml"), "poc:\n  pri:\n    other: unused\n");

        try (ConfigurableApplicationContext context = startApp(localDir, "127.0.0.1:18848",
                "yinling-medguard-never-published.yml")) {
            assertEquals("code-default", context.getBean("codeDefaultHolder", String.class),
                    "无外部配置时 @Value 代码默认值生效");
        }
    }

    private ConfigurableApplicationContext startApp(Path localDir, String serverAddr) {
        return startApp(localDir, serverAddr, DATA_ID);
    }

    private ConfigurableApplicationContext startApp(Path localDir, String serverAddr, String dataId) {
        SpringApplication application = new SpringApplication(PriorityApp.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setDefaultProperties(Map.of(
                "spring.cloud.nacos.config.username", "nacos",
                "spring.cloud.nacos.config.password", "nacos",
                "spring.cloud.nacos.config.import-check.enabled", "false",
                "spring.cloud.nacos.config.timeout", "3000",
                "spring.autoconfigure.exclude", AUTOCONFIG_EXCLUDE));
        String location = localDir.toUri().toString();
        return application.run(
                "--spring.config.location=" + location,
                "--spring.config.import=optional:nacos:" + dataId,
                "--spring.cloud.nacos.config.server-addr=" + serverAddr);
    }
}
