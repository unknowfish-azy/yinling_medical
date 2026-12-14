package com.example.ylysh.config;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.config.listener.Listener;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 1：Nacos 端到端配置刷新验证。
 * <p>
 * 三个层次：
 * 1）服务端→客户端推送（Nacos ConfigService 监听器收到变更）；
 * 2）Nacos 配置→Spring Environment 导入（config data 导入可见）；
 * 3）服务端变更→Spring 上下文自动刷新→@RefreshScope Bean 读到新值。
 * <p>
 * 依赖本机 Nacos（127.0.0.1:8848）；未启动时跳过，不影响离线构建。
 */
class NacosEndToEndConfigRefreshTest {

    private static final String DATA_ID = "yinling-medguard-e2e.yml";
    private static final String IMPORT_DATA_ID = "yinling-medguard-e2e-import.yml";
    private static final String GROUP = "DEFAULT_GROUP";

    @BeforeAll
    static void requireNacos() {
        Assumptions.assumeTrue(NacosTestServer.available(), "Nacos 未启动，跳过端到端测试");
    }

    /** 每个用例前清理 nacos-client 本地快照，避免读到其他用例遗留的旧值。 */
    @org.junit.jupiter.api.BeforeEach
    void clearClientSnapshots() {
        NacosTestServer.clearClientSnapshots();
    }

    @Configuration
    @EnableAutoConfiguration
    static class E2EApp {

        @Bean
        @RefreshScope
        E2EValue e2eValue(@Value("${poc.e2e.value:}") String value) {
            return new E2EValue(value);
        }
    }

    /** 被 @RefreshScope 包裹的取值对象。 */
    static class E2EValue {
        private final String value;

        E2EValue(String value) {
            this.value = value;
        }

        String value() {
            return value;
        }
    }

    @Test
    @DisplayName("服务端→客户端：ConfigService 监听器收到 Nacos 配置变更")
    void nacosClientReceivesConfigPush() throws Exception {
        assertTrue(NacosTestServer.publish(DATA_ID, GROUP, "poc:\n  e2e:\n    value: push-v1"));

        Properties properties = new Properties();
        properties.setProperty("serverAddr", NacosTestServer.SERVER_ADDR);
        properties.setProperty("username", "nacos");
        properties.setProperty("password", "nacos");
        ConfigService configService = NacosFactory.createConfigService(properties);
        try {
            assertTrue(configService.getConfig(DATA_ID, GROUP, 3000).contains("push-v1"),
                    "ConfigService 应能读到已发布的配置");

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> received = new AtomicReference<>();
            configService.addListener(DATA_ID, GROUP, new Listener() {
                @Override
                public void receiveConfigInfo(String configInfo) {
                    received.set(configInfo);
                    latch.countDown();
                }

                @Override
                public Executor getExecutor() {
                    return Runnable::run;
                }
            });

            assertTrue(NacosTestServer.publish(DATA_ID, GROUP, "poc:\n  e2e:\n    value: push-v2"));
            assertTrue(latch.await(15, TimeUnit.SECONDS), "监听器应在 15 秒内收到推送");
            assertTrue(received.get().contains("push-v2"), "监听内容应为新值");
        } finally {
            configService.shutDown();
        }
    }

    @Test
    @DisplayName("Nacos→Environment：导入的配置对 Spring 环境可见")
    void importedConfigVisibleInSpringEnvironment() {
        // 使用独立 dataId，避免与其他用例共享同一配置而产生顺序依赖
        assertTrue(NacosTestServer.publish(IMPORT_DATA_ID, GROUP, "poc:\n  e2e:\n    value: import-v1"));

        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(
                        "spring.config.import=nacos:" + IMPORT_DATA_ID,
                        "spring.cloud.nacos.config.server-addr=" + NacosTestServer.SERVER_ADDR,
                        "spring.cloud.nacos.config.username=nacos",
                        "spring.cloud.nacos.config.password=nacos",
                        "spring.cloud.nacos.config.import-check.enabled=false")
                .run(context -> assertEquals("import-v1",
                        context.getEnvironment().getProperty("poc.e2e.value")));
    }

    @Test
    @DisplayName("端到端：服务端变更后 @RefreshScope Bean 自动读到新值")
    void refreshScopeBeanFollowsServerChange() {
        assertTrue(NacosTestServer.publish(DATA_ID, GROUP, "poc:\n  e2e:\n    value: e2e-v1"));

        SpringApplication application = new SpringApplication(E2EApp.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(org.springframework.boot.Banner.Mode.OFF);
        application.setDefaultProperties(Map.of(
                "spring.config.import", "nacos:" + DATA_ID,
                "spring.cloud.nacos.config.server-addr", NacosTestServer.SERVER_ADDR,
                "spring.cloud.nacos.config.username", "nacos",
                "spring.cloud.nacos.config.password", "nacos",
                "spring.cloud.nacos.config.refresh-enabled", "true",
                "spring.cloud.nacos.config.import-check.enabled", "false",
                "spring.autoconfigure.exclude",
                "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration"));

        try (ConfigurableApplicationContext context = application.run()) {
            assertEquals("e2e-v1", context.getBean(E2EValue.class).value());

            assertTrue(NacosTestServer.publish(DATA_ID, GROUP, "poc:\n  e2e:\n    value: e2e-v2"));

            long deadline = System.currentTimeMillis() + 20_000;
            String current = context.getBean(E2EValue.class).value();
            while (!"e2e-v2".equals(current) && System.currentTimeMillis() < deadline) {
                Thread.sleep(500);
                current = context.getBean(E2EValue.class).value();
            }
            assertEquals("e2e-v2", current, "Nacos 变更应在 20 秒内自动刷新到 Bean");
            assertEquals("e2e-v2", context.getEnvironment().getProperty("poc.e2e.value"),
                    "Environment 也应反映新值");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
