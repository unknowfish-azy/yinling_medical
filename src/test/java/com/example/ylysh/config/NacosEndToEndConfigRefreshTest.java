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
import org.springframework.core.env.MapPropertySource;

import java.util.LinkedHashMap;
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

    private static final String GROUP = "DEFAULT_GROUP";

    /**
     * 每个用例使用独立 dataId：固定 dataId 会让上一用例留在服务端的值成为下一用例的初始状态，
     * 产生顺序依赖；用例结束删除自己的 dataId 才能互不干扰。
     */
    private String dataId;
    private String importDataId;

    @BeforeAll
    static void requireNacos() {
        Assumptions.assumeTrue(NacosTestServer.available(), "Nacos 未启动，跳过端到端测试");
    }

    @org.junit.jupiter.api.BeforeEach
    void prepareDataId() {
        dataId = NacosTestServer.uniqueDataId("e2e");
        importDataId = NacosTestServer.uniqueDataId("e2e-import");
        // 测试通过 Open API 发布配置，nacos-client 本地快照不会同步更新；
        // 不清理则客户端启动时可能读到旧值，造成用例间污染。
        NacosTestServer.clearClientSnapshots();
    }

    @org.junit.jupiter.api.AfterEach
    void cleanServerConfig() {
        NacosTestServer.remove(dataId, GROUP);
        NacosTestServer.remove(importDataId, GROUP);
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
        assertTrue(NacosTestServer.publish(dataId, GROUP, "poc:\n  e2e:\n    value: push-v1"));

        Properties properties = new Properties();
        properties.setProperty("serverAddr", NacosTestServer.SERVER_ADDR);
        properties.setProperty("username", "nacos");
        properties.setProperty("password", "nacos");
        ConfigService configService = NacosFactory.createConfigService(properties);
        try {
            assertTrue(configService.getConfig(dataId, GROUP, 3000).contains("push-v1"),
                    "ConfigService 应能读到已发布的配置");

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> received = new AtomicReference<>();
            configService.addListener(dataId, GROUP, new Listener() {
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

            assertTrue(NacosTestServer.publish(dataId, GROUP, "poc:\n  e2e:\n    value: push-v2"));
            assertTrue(latch.await(15, TimeUnit.SECONDS), "监听器应在 15 秒内收到推送");
            assertTrue(received.get().contains("push-v2"), "监听内容应为新值");
        } finally {
            configService.shutDown();
        }
    }

    @Test
    @DisplayName("Nacos→Environment：导入的配置对 Spring 环境可见")
    void importedConfigVisibleInSpringEnvironment() {
        assertTrue(NacosTestServer.publish(importDataId, GROUP, "poc:\n  e2e:\n    value: import-v1"));

        // config data 导入属性必须放在最高优先级才会被 ConfigDataImporter 采用；
        // 且必须早于 ConfigDataApplicationContextInitializer 注入到 Environment 最前。
        new ApplicationContextRunner()
                .withInitializer(context -> {
                    Map<String, Object> commandLineArgs = new LinkedHashMap<>();
                    commandLineArgs.put("spring.config.import", "nacos:" + importDataId);
                    commandLineArgs.put("spring.cloud.nacos.config.server-addr", NacosTestServer.SERVER_ADDR);
                    commandLineArgs.put("spring.cloud.nacos.config.username", "nacos");
                    commandLineArgs.put("spring.cloud.nacos.config.password", "nacos");
                    commandLineArgs.put("spring.cloud.nacos.config.import-check.enabled", "false");
                    context.getEnvironment().getPropertySources()
                            .addFirst(new MapPropertySource("commandLineArgs", commandLineArgs));
                })
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .run(context -> assertEquals("import-v1",
                        context.getEnvironment().getProperty("poc.e2e.value")));
    }

    @Test
    @DisplayName("端到端：服务端变更后 @RefreshScope Bean 自动读到新值")
    void refreshScopeBeanFollowsServerChange() {
        assertTrue(NacosTestServer.publish(dataId, GROUP, "poc:\n  e2e:\n    value: e2e-v1"));

        SpringApplication application = new SpringApplication(E2EApp.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(org.springframework.boot.Banner.Mode.OFF);
        // 与真实应用一致：server-addr 等在 application.yml 中为 ${NACOS_SERVER_ADDR:}（默认空串），
        // 其优先级高于 setDefaultProperties，因此必须用命令行参数覆盖，否则连接失败。
        String[] args = {
                "--spring.config.import=nacos:" + dataId,
                "--spring.cloud.nacos.config.server-addr=" + NacosTestServer.SERVER_ADDR,
                "--spring.cloud.nacos.config.username=nacos",
                "--spring.cloud.nacos.config.password=nacos",
                "--spring.cloud.nacos.config.refresh-enabled=true",
                "--spring.cloud.nacos.config.import-check.enabled=false",
                "--spring.autoconfigure.exclude",
                "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration"
        };

        try (ConfigurableApplicationContext context = application.run(args)) {
            assertEquals("e2e-v1", context.getBean(E2EValue.class).value());

            assertTrue(NacosTestServer.publish(dataId, GROUP, "poc:\n  e2e:\n    value: e2e-v2"));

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
