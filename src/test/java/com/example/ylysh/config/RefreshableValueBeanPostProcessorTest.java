package com.example.ylysh.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.core.env.MapPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 2：{@link RefreshableValueBeanPostProcessor} 单元测试。
 * <p>
 * 覆盖：默认值、类型转换、嵌套默认值、刷新重注入、非法值容错、
 * 静态字段跳过、原型 Bean 不注册、并发读 + 刷新、事件发布与监听器回调。
 */
class RefreshableValueBeanPostProcessorTest {

    @Configuration
    static class TestConfig {

        @Bean
        Sample sample() {
            return new Sample();
        }

        @Bean
        @Scope("prototype")
        PrototypeSample prototypeSample() {
            return new PrototypeSample();
        }

        @Bean
        ConfigChangeRecorder configChangeRecorder() {
            return new ConfigChangeRecorder();
        }

        @Bean
        FinalSample finalSample() {
            return new FinalSample();
        }

        @Bean
        ChildSample childSample() {
            return new ChildSample();
        }
    }

    /** 覆盖多种类型与默认值形态的样本 Bean。 */
    static class Sample {

        @Value("${test.alpha:1}")
        int alpha;

        @Value("${test.beta:0.5}")
        double beta;

        @Value("${test.gamma:true}")
        boolean gamma;

        @Value("${test.name:default}")
        String name;

        /** 嵌套默认值：优先取环境变量 TEST_NESTED，未配置时用 nested-default */
        @Value("${test.nested:${TEST_NESTED:nested-default}}")
        String nested;

        /** 用于验证非法值容错 */
        @Value("${test.bad:0}")
        int bad;

        @Value("${test.static:1}")
        static int staticField;
    }

    static class PrototypeSample {

        @Value("${test.prototype:1}")
        int value;
    }

    /** 含 final 字段的样本：final 字段无法回写，注册器应跳过。 */
    static class FinalSample {

        @Value("${test.final:1}")
        final int value = 0;
    }

    /** 父类样本：验证注册器会沿继承链扫描 {@code @Value} 字段。 */
    static class BaseSample {

        @Value("${test.base:1}")
        int base;
    }

    /** 子类样本：自身不声明字段，仅继承父类的 {@code @Value} 字段。 */
    static class ChildSample extends BaseSample {
    }

    /** 记录 {@link ConfigChangeEvent} 与监听器回调。 */
    static class ConfigChangeRecorder implements ConfigChangeListener, ApplicationListener<ConfigChangeEvent> {
        final List<Set<String>> events = new CopyOnWriteArrayList<>();
        final List<Set<String>> callbacks = new CopyOnWriteArrayList<>();

        @Override
        public void onChange(ConfigChangeEvent event) {
            callbacks.add(event.getKeys());
        }

        @Override
        public void onApplicationEvent(ConfigChangeEvent event) {
            events.add(event.getKeys());
        }
    }

    private static AnnotationConfigApplicationContext newContext(Map<String, Object> props) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.register(RefreshableValueBeanPostProcessor.class, ConfigChangePublisher.class, TestConfig.class);
        context.refresh();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        return context;
    }

    private static void fireRefresh(AnnotationConfigApplicationContext context, String... keys) {
        context.publishEvent(new EnvironmentChangeEvent(Set.of(keys)));
    }

    @Test
    @DisplayName("初始注入沿用 @Value 默认值，注册器不改变启动行为")
    void initialValuesFollowAtValueDefaults() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            Sample sample = context.getBean(Sample.class);
            assertEquals(1, sample.alpha);
            assertEquals(0.5, sample.beta);
            assertTrue(sample.gamma);
            assertEquals("default", sample.name);
            assertEquals("nested-default", sample.nested);
            assertEquals(0, sample.bad);
            // 静态字段由 Spring 原生注入跳过，保持默认 0
            assertEquals(0, Sample.staticField);
        }
    }

    @Test
    @DisplayName("配置变更后 @Value 字段实时更新（int/double/boolean/String）")
    void refreshUpdatesFieldValues() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            Sample sample = context.getBean(Sample.class);

            props.put("test.alpha", "99");
            props.put("test.beta", "2.25");
            props.put("test.gamma", "false");
            props.put("test.name", "updated");
            fireRefresh(context, "test.alpha", "test.beta", "test.gamma", "test.name");

            assertEquals(99, sample.alpha);
            assertEquals(2.25, sample.beta);
            assertTrue(!sample.gamma);
            assertEquals("updated", sample.name);
        }
    }

    @Test
    @DisplayName("嵌套默认值按环境变量解析")
    void nestedDefaultResolvesFromEnvironment() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            Sample sample = context.getBean(Sample.class);
            assertEquals("nested-default", sample.nested);

            props.put("TEST_NESTED", "from-env");
            fireRefresh(context, "test.nested");
            assertEquals("from-env", sample.nested);
        }
    }

    @Test
    @DisplayName("异常容错：刷新值为非法类型时保留旧值，上下文保持可用")
    void invalidValueKeepsOldValue() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            Sample sample = context.getBean(Sample.class);
            props.put("test.bad", "7");
            fireRefresh(context, "test.bad");
            assertEquals(7, sample.bad);

            props.put("test.bad", "not-an-int");
            fireRefresh(context, "test.bad");
            assertEquals(7, sample.bad, "非法值不应覆盖旧值");

            // 上下文仍可用，后续正常刷新依旧生效
            props.put("test.alpha", "5");
            fireRefresh(context, "test.alpha");
            assertEquals(5, sample.alpha);
        }
    }

    @Test
    @DisplayName("静态字段与原型 Bean 字段不参与动态刷新注册")
    void staticAndPrototypeFieldsAreNotRegistered() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            int before = context.getBean(RefreshableValueBeanPostProcessor.class).registrationCount();
            context.getBean(PrototypeSample.class);
            int after = context.getBean(RefreshableValueBeanPostProcessor.class).registrationCount();
            assertEquals(before, after, "原型 Bean 字段不应被注册");

            props.put("test.static", "42");
            fireRefresh(context, "test.static");
            assertEquals(0, Sample.staticField, "静态字段不应被刷新");
        }
    }

    @Test
    @DisplayName("配置变更事件被发布，监听器与 @EventListener 均收到回调")
    void configChangeEventIsPublishedAndDelivered() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            ConfigChangeRecorder recorder = context.getBean(ConfigChangeRecorder.class);
            props.put("test.alpha", "3");
            fireRefresh(context, "test.alpha");

            assertEquals(1, recorder.events.size(), "@EventListener 应收到 ConfigChangeEvent");
            assertEquals(1, recorder.callbacks.size(), "ConfigChangeListener 应收到回调");
            assertEquals(Set.of("test.alpha"), recorder.events.get(0));
            assertEquals(Set.of("test.alpha"), recorder.callbacks.get(0));
        }
    }

    @Test
    @DisplayName("并发读 + 反复刷新：无异常，最终值与最后一次刷新一致")
    void concurrentReadsDuringRefreshAreSafe() throws Exception {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            Sample sample = context.getBean(Sample.class);
            AtomicBoolean running = new AtomicBoolean(true);
            CountDownLatch started = new CountDownLatch(1);
            ExecutorService readers = Executors.newFixedThreadPool(4);
            List<Future<?>> futures = new CopyOnWriteArrayList<>();
            try {
                for (int i = 0; i < 4; i++) {
                    futures.add(readers.submit(() -> {
                        started.countDown();
                        while (running.get()) {
                            int value = sample.alpha;
                            assertTrue(value == 1 || value == 2, "读取到非法中间值: " + value);
                        }
                        return null;
                    }));
                }
                started.await(5, TimeUnit.SECONDS);

                for (int i = 0; i < 100; i++) {
                    props.put("test.alpha", i % 2 == 0 ? "1" : "2");
                    fireRefresh(context, "test.alpha");
                }
                props.put("test.alpha", "2");
                fireRefresh(context, "test.alpha");
                running.set(false);

                for (Future<?> future : futures) {
                    future.get(5, TimeUnit.SECONDS);
                }
                assertEquals(2, sample.alpha);
            } finally {
                running.set(false);
                readers.shutdownNow();
            }
        }
    }

    @Test
    @DisplayName("边界：final 字段不可回写，不参与动态刷新注册")
    void finalFieldsAreNotRegistered() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            int before = context.getBean(RefreshableValueBeanPostProcessor.class).registrationCount();
            FinalSample sample = context.getBean(FinalSample.class);
            int after = context.getBean(RefreshableValueBeanPostProcessor.class).registrationCount();
            assertEquals(before, after, "final 字段不应被注册");

            int initial = sample.value;
            props.put("test.final", "7");
            fireRefresh(context, "test.final");
            assertEquals(initial, sample.value, "final 字段不应被动态刷新改写");
        }
    }

    @Test
    @DisplayName("边界：继承自父类的 @Value 字段同样注册并随刷新更新")
    void inheritedFieldsAreRegisteredAndRefreshed() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = newContext(props)) {
            ChildSample sample = context.getBean(ChildSample.class);
            assertEquals(1, sample.base, "父类字段初始值应来自 @Value 默认值");

            props.put("test.base", "7");
            fireRefresh(context, "test.base");
            assertEquals(7, sample.base, "父类字段应随刷新更新");
        }
    }
}
