package com.example.ylysh.config;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 2：动态刷新性能压测。
 * <p>
 * 以 200 个 {@code @Value} 字段（略多于项目实际字段注入总量 131）为基数，
 * 连续刷新 100 轮，验证：
 * <ul>
 *   <li>单次全量刷新耗时可控（&lt; 500 ms）；</li>
 *   <li>反复刷新后注册数量不增长（无内存泄漏）；</li>
 *   <li>最终字段值与最后一次刷新一致（最终一致）。</li>
 * </ul>
 */
class DynamicRefreshPerformanceTest {

    /** 字段数，略大于项目实际 @Value 字段注入总量（131） */
    private static final int FIELD_COUNT = 200;

    /** 刷新轮次 */
    private static final int ROUNDS = 100;

    @Configuration
    static class PerfConfig {

        @Bean
        ManyValues manyValues() {
            return new ManyValues();
        }
    }

    @Test
    @DisplayName("性能压测：200 字段反复刷新，单次耗时可控且注册表不增长")
    void refreshCostIsBoundedAndRegistryStable() {
        Map<String, Object> props = new HashMap<>();
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(RefreshableValueBeanPostProcessor.class, PerfConfig.class);
            context.refresh();
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("perf", props));

            RefreshableValueBeanPostProcessor bpp = context.getBean(RefreshableValueBeanPostProcessor.class);
            assertEquals(FIELD_COUNT, bpp.registrationCount());

            String[] keys = new String[FIELD_COUNT];
            for (int i = 0; i < FIELD_COUNT; i++) {
                keys[i] = "test.many.f" + i;
            }

            long start = System.nanoTime();
            for (int round = 0; round < ROUNDS; round++) {
                for (int i = 0; i < FIELD_COUNT; i++) {
                    props.put(keys[i], String.valueOf(round));
                }
                context.publishEvent(new EnvironmentChangeEvent(Set.of(keys)));
            }
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;

            ManyValues values = context.getBean(ManyValues.class);
            assertEquals(ROUNDS - 1, values.f0, "最终值应与最后一次刷新一致");
            assertEquals(ROUNDS - 1, values.f199, "最终值应与最后一次刷新一致");

            long perRefreshMs = elapsedMs / ROUNDS;
            assertTrue(perRefreshMs < 500, "单次全量刷新耗时应在 500ms 以内，实际 " + perRefreshMs + " ms");
            assertEquals(FIELD_COUNT, bpp.registrationCount(), "反复刷新不应造成注册累积（无内存泄漏）");
        }
    }
}
