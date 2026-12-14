package com.example.ylysh.config;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.yaml.snakeyaml.Yaml;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 1：非核心配置迁移验证。
 * <p>
 * 1）防漂移：Nacos 上 {@code yinling-medguard-noncored.yml} 的关键项必须与
 *    application.yml 的默认值一致（当前为零行为变化迁移）；
 * 2）可导入：该 dataId 能被 Spring 上下文导入并反映到 Environment；
 * 3）可覆盖：Nacos 值高于本地 application.yml 同名声明（迁移后改 Nacos 即可生效）。
 * <p>
 * 依赖本机 Nacos（127.0.0.1:8848）；未启动时跳过。
 */
class NacosNonCoreConfigMigrationTest {

    private static final String DATA_ID = "yinling-medguard-noncored.yml";
    private static final String GROUP = "DEFAULT_GROUP";
    private static final String PROBE_DATA_ID = "yinling-medguard-noncored-probe.yml";

    private static final String AUTOCONFIG_EXCLUDE = "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration,"
            + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration";

    private static Map<String, Object> nacosConfig;

    @BeforeAll
    static void requireNacos() {
        Assumptions.assumeTrue(NacosTestServer.available(), "Nacos 未启动，跳过迁移验证");
        String content = NacosTestServer.get(DATA_ID, GROUP);
        Assumptions.assumeTrue(content != null, "Nacos 上不存在 " + DATA_ID + "，请先执行发布脚本");
        nacosConfig = new Yaml().load(content);
    }

    /** 每个用例前清理 nacos-client 本地快照，避免读到其他用例遗留的旧值。 */
    @org.junit.jupiter.api.BeforeEach
    void clearClientSnapshots() {
        NacosTestServer.clearClientSnapshots();
    }

    @Test
    @DisplayName("防漂移：Nacos 迁移项与 application.yml 默认值一致")
    void nacosValuesMatchLocalDefaults() {
        // key -> application.yml 中的默认值（占位符冒号后内容）
        assertEquals("8", value("eda.worker.threads"));
        assertEquals("120", value("eda.worker.lease-seconds"));
        assertEquals("5000", value("eda.budget.max-tasks-per-day"));
        assertEquals("1.0", value("eda.tool.default-version"));
        assertEquals("", value("eda.tool.versions"));
        assertEquals("true", value("eda.eval.execute-tools"));
        assertEquals("0.03", value("eda.evolution.benefit-threshold"));
        assertEquals("0.35", value("care.knowledge.semantic-min"));
        assertEquals("true", value("care.multimodal.enabled"));
        assertEquals("4", value("care.rag.top-n"));
        assertEquals("low-recall", value("care.rag.hyde.trigger-mode"));
        assertEquals("48", value("care.rag.graph.enrich.max-calls"));
        assertEquals("vector", value("care.sag2.channel"));
        assertEquals("30", value("care.sag2.adaptive.large-top-n"));
        assertEquals("false", value("huawei.cloud.sms.enabled"));
        assertEquals("false", value("ylysh.acceptance.feishu.enabled"));
        assertEquals("http://localhost:8080/acceptance/", value("ylysh.acceptance.feishu.entry-base-url"));
    }

    @Test
    @DisplayName("可导入：迁移 dataId 导入后反映到 Environment")
    void migratedConfigVisibleInEnvironment() throws Exception {
        // 用与本地默认值不同的取值，确保断言真正来自 Nacos 而非本地兜底
        assertTrue(NacosTestServer.publish(PROBE_DATA_ID, GROUP, "eda:\n  worker:\n    threads: 99"));
        try (ConfigurableApplicationContext context = startImporting(PROBE_DATA_ID, NacosTestServer.SERVER_ADDR)) {
            assertEquals("99", context.getEnvironment().getProperty("eda.worker.threads"),
                    "Nacos 导入值应进入 Environment");
        }
    }

    @Test
    @DisplayName("可覆盖：Nacos 值高于本地 application.yml 同名声明")
    void nacosValueOverridesLocalDeclaration() throws Exception {
        assertTrue(NacosTestServer.publish(PROBE_DATA_ID, GROUP, "eda:\n  worker:\n    threads: 99"));

        PathHolder local = PathHolder.withLocalDeclaration("eda:\n  worker:\n    threads: 8\n");
        try (local; ConfigurableApplicationContext context = startImporting(PROBE_DATA_ID,
                NacosTestServer.SERVER_ADDR, local.path)) {
            assertEquals("99", context.getEnvironment().getProperty("eda.worker.threads"),
                    "迁移后 Nacos 值应覆盖本地默认声明");
        }
    }

    /** 按点路径从 Nacos 配置中取值并转为字符串。 */
    private static String value(String key) {
        Object current = nacosConfig;
        for (String part : key.split("\\.")) {
            assertTrue(current instanceof Map, "配置缺少路径段：" + key);
            current = ((Map<?, ?>) current).get(part);
            assertNotNull(current, "配置缺少 key：" + key);
        }
        return String.valueOf(current);
    }

    private ConfigurableApplicationContext startImporting(String dataId, String serverAddr) {
        return startImporting(dataId, serverAddr, null);
    }

    private ConfigurableApplicationContext startImporting(String dataId, String serverAddr, String localFile) {
        SpringApplication application = new SpringApplication(EmptyApp.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setDefaultProperties(Map.of(
                "spring.cloud.nacos.config.username", "nacos",
                "spring.cloud.nacos.config.password", "nacos",
                "spring.cloud.nacos.config.import-check.enabled", "false",
                "spring.cloud.nacos.config.timeout", "3000",
                "spring.autoconfigure.exclude", AUTOCONFIG_EXCLUDE));
        // 命令行动态导入在 ConfigData 的 profile 阶段解析，该阶段先于 application-dev.yml
        // 加载，不能依赖 profile 里的开关与连接参数；用命令行（最高优先级）显式开启，
        // 避免基线/prod 的 enabled:false 干扰导入。
        String[] args = (localFile != null)
                ? new String[]{"--spring.config.location=" + localFile,
                        "--spring.config.import=optional:nacos:" + dataId,
                        "--spring.cloud.nacos.config.enabled=true",
                        "--spring.cloud.nacos.config.server-addr=" + serverAddr}
                : new String[]{"--spring.config.import=optional:nacos:" + dataId,
                        "--spring.cloud.nacos.config.enabled=true",
                        "--spring.cloud.nacos.config.server-addr=" + serverAddr};
        return application.run(args);
    }

    @Configuration
    @EnableAutoConfiguration
    static class EmptyApp {
    }

    /** 临时本地配置文件持有者，测试结束自动清理。 */
    static class PathHolder implements AutoCloseable {
        final String path;

        private PathHolder(String path) {
            this.path = path;
        }

        static PathHolder withLocalDeclaration(String yaml) {
            try {
                java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("migrate-local-");
                java.nio.file.Files.writeString(dir.resolve("application.yml"), yaml);
                return new PathHolder(dir.toUri().toString());
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
        }

        @Override
        public void close() {
            try {
                java.nio.file.Files.walk(java.nio.file.Path.of(java.net.URI.create(path)))
                        .sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> {
                            try {
                                java.nio.file.Files.deleteIfExists(p);
                            } catch (Exception ignored) {
                                // 临时文件清理失败不影响测试结果
                            }
                        });
            } catch (Exception ignored) {
                // 临时文件清理失败不影响测试结果
            }
        }
    }
}
