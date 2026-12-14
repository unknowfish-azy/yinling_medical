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

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 application.yml 的 Nacos 导入回归测试。
 * <p>
 * 与 {@code NacosConfigPriorityTest} 的区别：那个用例自带临时 application.yml，
 * 只验证导入机制本身；本用例直接使用工程真实的 application.yml / application-dev.yml，
 * 验证默认 profile 下配置中心是否被正确接线，避免“测试能跑、真实启动却失败”的回归。
 * <p>
 * 依赖本机 Nacos（127.0.0.1:8848）；未启动时跳过。
 */
class NacosRealConfigImportTest {

    private static final String GROUP = "DEFAULT_GROUP";
    private static final String PROBE_KEY = "poc.real-import.probe";
    private static final String PROBE_VALUE = "from-nacos";

    /**
     * 每个用例使用独立 dataId：真实 application.yml / application-dev.yml 的
     * {@code spring.config.import} 通过 {@code NACOS_DATA_ID} 占位符指定 dataId，
     * 命令行参数可提供该占位符值。独立 dataId 避免与阶段 1 共享
     * {@code yinling-medguard-noncored.yml} 时累积重复 YAML 键导致解析失败。
     */
    private String dataId;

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
        Assumptions.assumeTrue(NacosTestServer.available(), "Nacos 未启动，跳过真实配置导入测试");
    }

    @org.junit.jupiter.api.BeforeEach
    void prepareDataId() {
        dataId = "yinling-medguard-real-" + java.util.UUID.randomUUID().toString().replace("-", "")
                .substring(0, 12) + ".yml";
        NacosTestServer.clearClientSnapshots();
    }

    @Configuration
    @EnableAutoConfiguration
    static class RealConfigApp {
    }

    @Test
    @DisplayName("真实 application.yml：dev profile 从 Nacos 拉取 noncored 配置并覆盖本地")
    void importsNacosConfigWithRealApplicationYaml() {
        assertTrue(publishProbe(), "探测键发布失败");

        try (ConfigurableApplicationContext context = startRealApp("dev", "--NACOS_DATA_ID=" + dataId)) {
            assertEquals(PROBE_VALUE, context.getEnvironment().getProperty(PROBE_KEY),
                    "Nacos 导入值应进入 Environment");
            assertEquals("yinling-medguard", context.getEnvironment().getProperty("spring.application.name"),
                    "探针：本地 application.yml 应同时被加载");
        }
    }

    @Test
    @DisplayName("真实 application.yml：prod profile 未声明导入时不连接 Nacos，正常启动")
    void startsWithoutConfigCenterImport() {
        try (ConfigurableApplicationContext context = startRealApp("prod")) {
            assertNull(context.getEnvironment().getProperty(PROBE_KEY),
                    "未声明 spring.config.import 时不应读到 Nacos 值");
            assertEquals("yinling-medguard", context.getEnvironment().getProperty("spring.application.name"),
                    "本地 application.yml 仍应加载");
        }
    }

    @Test
    @DisplayName("真实 application.yml：Nacos 不可达时 optional 导入降级，启动不失败")
    void fallsBackWhenNacosUnreachable() {
        try (ConfigurableApplicationContext context = startRealApp("dev",
                "--NACOS_DATA_ID=" + dataId,
                "--spring.cloud.nacos.config.server-addr=127.0.0.1:18848")) {
            assertFalse(context.getEnvironment().containsProperty(PROBE_KEY),
                    "Nacos 不可达时不应读到探测键");
        }
    }

    private boolean publishProbe() {
        return NacosTestServer.publish(dataId, GROUP,
                "poc:\n  real-import:\n    probe: " + PROBE_VALUE + "\n");
    }

    private ConfigurableApplicationContext startRealApp(String profile, String... args) {
        Map<String, Object> defaults = new java.util.HashMap<>(Map.of(
                "spring.cloud.nacos.config.timeout", "3000",
                "spring.autoconfigure.exclude", AUTOCONFIG_EXCLUDE));
        String[] runArgs = new String[args.length + 1];
        runArgs[0] = "--spring.profiles.active=" + profile;
        System.arraycopy(args, 0, runArgs, 1, args.length);

        SpringApplication application = new SpringApplication(RealConfigApp.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setDefaultProperties(defaults);
        return application.run(runArgs);
    }
}
