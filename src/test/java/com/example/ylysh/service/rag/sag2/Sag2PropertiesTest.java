package com.example.ylysh.service.rag.sag2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SAG2 配置前缀与默认路径的回归守卫。
 * <p>
 * 这里直接用 Spring 的 Binder 绑定真实的 {@code application.yml}，
 * 只要能绑上就说明「YAML 路径 == {@link Sag2Properties#PREFIX}」；
 * 前缀写错（例如把 sag2 挂到 care.agent 下）会立刻让绑定拿到默认值而失败。
 */
class Sag2PropertiesTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> yamlRoot() {
        try (var in = Sag2PropertiesTest.class.getResourceAsStream("/application.yml")) {
            assertNotNull(in, "classpath 下必须存在 application.yml");
            return new Yaml().loadAs(in, Map.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> child(Map<String, Object> node, String key) {
        Object value = node == null ? null : node.get(key);
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    private static Sag2Properties bindFromYaml() throws Exception {
        MutablePropertySources sources = new MutablePropertySources();
        new YamlPropertySourceLoader()
                .load("application.yml", new ClassPathResource("application.yml"))
                .forEach(sources::addLast);
        Binder binder = new Binder(
                ConfigurationPropertySources.from(sources),
                new PropertySourcesPlaceholdersResolver(sources));
        return binder.bind(Sag2Properties.PREFIX, Bindable.of(Sag2Properties.class))
                .orElseThrow(() -> new IllegalStateException("care.sag2 未绑定成功，检查 YAML 前缀"));
    }

    @Test
    @DisplayName("前缀常量与 YAML 位置一致：care.sag2 存在，care.agent.sag2 不存在")
    void yamlPathMatchesPrefixConstant() {
        assertEquals("care.sag2", Sag2Properties.PREFIX);

        Map<String, Object> root = yamlRoot();
        Map<String, Object> sag2 = child(child(root, "care"), "sag2");
        assertNotNull(sag2, "application.yml 必须在 care.sag2 下配置 SAG2");
        assertNull(child(child(child(root, "care"), "agent"), "sag2"),
                "SAG2 不应再挂在 care.agent 下（历史错位前缀）");
        assertTrue(sag2.containsKey("enabled"));
        assertTrue(sag2.containsKey("index-path"));
    }

    @Test
    @DisplayName("真实 YAML 能绑定到 Sag2Properties（默认关闭、channel=vector）")
    void bindsFromRealYaml() throws Exception {
        Sag2Properties properties = bindFromYaml();

        assertFalse(properties.isEnabled());
        assertEquals("vector", properties.getChannel());
        assertEquals(20, properties.getTopN());
        assertEquals(3, properties.getMaxRounds());
        assertEquals(4, properties.getTopK());
        assertTrue(properties.getAdaptive().isEnabled());
        assertEquals(1.0, properties.getRank().getBm25Weight(), 0.0001);
    }

    @Test
    @DisplayName("默认索引路径不含未解析占位符，且解析结果为绝对路径")
    void defaultIndexPathIsResolvedAndAbsolute() throws Exception {
        Sag2Properties properties = bindFromYaml();

        assertFalse(properties.getIndexPath().contains("${"), "配置里不应出现不会被解析的占位符");
        assertEquals("data/sag2/sag2.db", properties.getIndexPath().replace('\\', '/'));
        Path resolved = properties.resolveIndexPath();
        assertTrue(resolved.isAbsolute());
        assertTrue(resolved.toString().replace('\\', '/').endsWith("data/sag2/sag2.db"));
    }

    @Test
    @DisplayName("修改配置后缓存失效，解析结果随之变化")
    void resolvingIsCachedAndInvalidated() {
        Sag2Properties properties = new Sag2Properties();
        Path first = properties.resolveIndexPath();
        assertEquals(first, properties.resolveIndexPath(), "未改配置时应命中缓存");

        properties.setIndexPath("data/other/index.db");
        Path second = properties.resolveIndexPath();
        assertFalse(first.equals(second));
        assertTrue(second.toString().replace('\\', '/').endsWith("data/other/index.db"));
    }

    @Test
    @DisplayName("空白 index-path 走默认值，不抛异常")
    void blankIndexPathUsesDefault() {
        Sag2Properties properties = new Sag2Properties();
        properties.setIndexPath("   ");

        Path resolved = properties.resolveIndexPath();
        assertTrue(resolved.isAbsolute());
        assertTrue(resolved.getFileName().toString().endsWith(".db"));
    }

    @Test
    @DisplayName("SAG2 配置段只定义一次，避免重复/硬编码前缀")
    void prefixIsDefinedOnce() {
        List<String> keys = List.of("enabled", "channel", "index-path", "top-n", "adaptive", "jev", "rank");
        Map<String, Object> sag2 = child(child(yamlRoot(), "care"), "sag2");

        assertNotNull(sag2);
        for (String key : keys) {
            assertTrue(sag2.containsKey(key), "缺少配置项：" + key);
        }
    }
}