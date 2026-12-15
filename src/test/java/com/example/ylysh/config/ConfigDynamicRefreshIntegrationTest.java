package com.example.ylysh.config;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 2：配置动态刷新集成测试（依赖本机 Nacos，未启动时跳过）。
 * <p>
 * 验证完整链路：Nacos 推送 → Spring 上下文刷新 → {@code @Value} 字段重注入、
 * {@code @ConfigurationProperties} rebind、{@link ConfigChangeEvent} 发布。
 * 同时覆盖非法值容错：推送非法类型时保留旧值，上下文保持可用并能在后续正常刷新。
 */
class ConfigDynamicRefreshIntegrationTest {

    private static final String GROUP = "DEFAULT_GROUP";

    /**
     * 每个测试用例使用独立 dataId，避免同一 JVM 内前一用例留在 Nacos 服务端的值
     * 污染后一用例的初始状态（nacos-client 还会写本地快照，故一并清理）。
     */
    private String dataId;

    @BeforeAll
    static void requireNacos() {
        Assumptions.assumeTrue(NacosTestServer.available(), "Nacos 未启动，跳过动态刷新集成测试");
    }

    @BeforeEach
    void prepareDataId() {
        dataId = "yinling-medguard-dyn-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                + ".yml";
        NacosTestServer.clearClientSnapshots();
    }

    /** 集成测试用配置类。 */
    @Configuration
    @EnableAutoConfiguration
    @EnableConfigurationProperties(DynProperties.class)
    static class DynApp {

        @Bean
        DynValueHolder valueHolder() {
            return new DynValueHolder();
        }

        @Bean
        static RefreshableValueBeanPostProcessor refreshableValueBeanPostProcessor() {
            return new RefreshableValueBeanPostProcessor();
        }

        @Bean
        ConfigChangePublisher configChangePublisher(ApplicationEventPublisher publisher,
                ObjectProvider<ConfigChangeListener> listeners) {
            return new ConfigChangePublisher(publisher, listeners);
        }

        @Bean
        RecordingListener recordingListener() {
            return new RecordingListener();
        }
    }

    /** {@code @ConfigurationProperties} 样本，验证自动 rebind。 */
    @ConfigurationProperties(prefix = "poc.dyn")
    static class DynProperties {

        private String value = "prop-default";
        private int threshold = 1;

        public String getValue() {
            return value;
        }

        public void setValue(String value) {
            this.value = value;
        }

        public int getThreshold() {
            return threshold;
        }

        public void setThreshold(int threshold) {
            this.threshold = threshold;
        }
    }

    /** {@code @Value} 字段样本，验证注册器重注入。 */
    static class DynValueHolder {

        @Value("${poc.dyn.value:}")
        String value;

        @Value("${poc.dyn.threshold:1}")
        int threshold;
    }

    /** 记录 {@link ConfigChangeEvent} 回调。 */
    static class RecordingListener implements ConfigChangeListener {

        final List<Set<String>> events = new CopyOnWriteArrayList<>();

        @Override
        public void onChange(ConfigChangeEvent event) {
            events.add(event.getKeys());
        }
    }

    private SpringApplication newApplication() {
        SpringApplication application = new SpringApplication(DynApp.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(org.springframework.boot.Banner.Mode.OFF);
        application.setDefaultProperties(Map.of(
                "spring.config.import", "nacos:" + dataId,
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
        return application;
    }

    /**
     * 以命令行参数（最高优先级）传入 Nacos 连接信息。
     * <p>
     * 项目 {@code application.yml} 中 {@code server-addr} 等采用
     * {@code ${NACOS_SERVER_ADDR:}} 形式且默认为<b>空串</b>，其优先级高于
     * {@code setDefaultProperties}；若不用命令行参数覆盖，测试上下文会因
     * {@code endpoint is blank} 连接失败。
     */
    private String[] connectArgs() {
        return new String[] {
                "--spring.config.import=nacos:" + dataId,
                // 命令行动态导入在 ConfigData 的 profile 阶段解析，该阶段先于
                // application-dev.yml 加载，不能依赖 profile 里的开关与连接参数；
                // 用命令行（最高优先级）显式开启，避免基线/prod 的 enabled:false 干扰。
                "--spring.cloud.nacos.config.enabled=true",
                "--spring.cloud.nacos.config.server-addr=" + NacosTestServer.SERVER_ADDR,
                "--spring.cloud.nacos.config.username=nacos",
                "--spring.cloud.nacos.config.password=nacos",
                "--spring.cloud.nacos.config.refresh-enabled=true",
                "--spring.cloud.nacos.config.import-check.enabled=false"
        };
    }

    private static String yaml(String value, int threshold) {
        return "poc:\n  dyn:\n    value: " + value + "\n    threshold: " + threshold + "\n";
    }

    @Test
    @DisplayName("端到端：Nacos 推送后 @Value 字段与 @ConfigurationProperties 同步更新")
    void atValueAndConfigurationPropertiesFollowServerChange() {
        assertTrue(NacosTestServer.publish(dataId, GROUP, yaml("v1", 1)));

        try (ConfigurableApplicationContext context = newApplication().run(connectArgs())) {
            DynValueHolder holder = context.getBean(DynValueHolder.class);
            DynProperties properties = context.getBean(DynProperties.class);
            RecordingListener listener = context.getBean(RecordingListener.class);

            assertEquals("v1", holder.value);
            assertEquals(1, holder.threshold);
            assertEquals("v1", properties.getValue());
            assertEquals(1, properties.getThreshold());

            assertTrue(NacosTestServer.publish(dataId, GROUP, yaml("v2", 9)));

            long deadline = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < deadline
                    && (!"v2".equals(holder.value) || properties.getThreshold() != 9)) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }

            assertEquals("v2", holder.value, "@Value 字段应跟随 Nacos 变更");
            assertEquals(9, holder.threshold, "@Value 数值字段应跟随 Nacos 变更");
            assertEquals("v2", properties.getValue(), "@ConfigurationProperties 应自动 rebind");
            assertEquals(9, properties.getThreshold(), "@ConfigurationProperties 数值应自动 rebind");
            assertFalse(listener.events.isEmpty(), "应收到 ConfigChangeEvent 回调");
            assertTrue(listener.events.get(listener.events.size() - 1).contains("poc.dyn.value"),
                    "变更事件应包含 poc.dyn.value");
        }
    }

    @Test
    @DisplayName("异常容错：推送非法数值时保留旧值，上下文保持可用并可恢复")
    void invalidValueKeepsOldValueAndRecovers() {
        assertTrue(NacosTestServer.publish(dataId, GROUP, yaml("v1", 1)));

        try (ConfigurableApplicationContext context = newApplication().run(connectArgs())) {
            DynValueHolder holder = context.getBean(DynValueHolder.class);
            DynProperties properties = context.getBean(DynProperties.class);

            assertEquals(1, holder.threshold);

            // 推送非法数值：阈值字段无法转换，应保留旧值
            assertTrue(NacosTestServer.publish(dataId, GROUP,
                    "poc:\n  dyn:\n    value: v2\n    threshold: not-an-int\n"));

            // Nacos 推送与刷新是异步的，固定 sleep 会偶发在刷新完成前断言。
            // 轮询等待同批次的字符串字段先完成刷新，再校验坏值没有覆盖旧值。
            long badValueDeadline = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < badValueDeadline
                    && !"v2".equals(context.getEnvironment().getProperty("poc.dyn.value"))) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }

            assertEquals(1, holder.threshold, "非法值不应覆盖旧值");
            assertEquals(1, properties.getThreshold(), "非法值不应覆盖 @ConfigurationProperties 旧值");
            assertEquals("v2", context.getEnvironment().getProperty("poc.dyn.value"),
                    "上下文应保持可用并反映新值");
            // 注册器与事件发布器优先级高于 ConfigurationPropertiesRebinder，
            // 因此即使阈值绑定失败，同批次的字符串字段仍应完成刷新
            assertEquals("v2", holder.value, "坏值不应中断同批次其他字段的刷新");
            assertFalse(context.getBean(RecordingListener.class).events.isEmpty(),
                    "坏值不应中断配置变更事件发布");

            // 后续正常推送仍可刷新，证明刷新链路未被破坏
            assertTrue(NacosTestServer.publish(dataId, GROUP, yaml("v3", 5)));
            long deadline = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < deadline && properties.getThreshold() != 5) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }
            assertEquals(5, properties.getThreshold(), "后续正常刷新应恢复");
            assertEquals("v3", holder.value);
        }
    }
}
