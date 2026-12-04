package com.example.ylysh.eda;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 口语归一化表必须按声明顺序生效，否则短词会被长词拆坏。
 */
class EdaRunConfigTest {

    @Test
    @DisplayName("短词先替换：小半个月不能被半个月规则拆成「小15天」")
    void rewriteOrderMatters() {
        Map<String, String> rewrites = new LinkedHashMap<>();
        rewrites.put("小半个月", "10天");
        rewrites.put("半个月", "15天");
        EdaRunConfig config = new EdaRunConfig("c", "rule", "", rewrites);
        assertEquals("她10天漏服几次", config.rewrite("她小半个月漏服几次"));
        assertEquals("她近15天漏服几次", config.rewrite("她近半个月漏服几次"));
    }

    @Test
    @DisplayName("没有配置时原样返回，不做无意义替换")
    void noRewrite() {
        EdaRunConfig config = EdaRunConfig.baseline();
        assertTrue(config.rewrites().isEmpty());
        assertEquals("她今天吃药了吗", config.rewrite("她今天吃药了吗"));
        assertEquals(null, config.rewrite(null));
    }
}
