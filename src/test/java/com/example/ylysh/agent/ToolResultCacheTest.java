package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工具结果缓存：既要命中，也不能把过期或写操作后的旧结果喂给模型。
 */
class ToolResultCacheTest {

    @Test
    @DisplayName("同样的工具与入参命中同一条缓存，与 Map 遍历顺序无关")
    void keyIsOrderIndependent() {
        ToolResultCache cache = new ToolResultCache(8);
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("elderId", 1L);
        first.put("days", 7);
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("days", 7);
        second.put("elderId", 1L);

        assertEquals(cache.key("record.adherence", first), cache.key("record.adherence", second));
        assertTrue(!cache.key("record.adherence", first).equals(cache.key("record.alerts", first)),
                "不同工具不能共用缓存");
    }

    @Test
    @DisplayName("有效期内命中，超过有效期视为未命中")
    void expiresAfterTtl() {
        ToolResultCache cache = new ToolResultCache(8);
        Map<String, Object> result = Map.of("summary", "近 7 天依从率 86%");
        cache.put("k", result, 1000L);

        assertEquals("近 7 天依从率 86%", cache.get("k", 60, 1000L + 30_000).get("summary"));
        assertNull(cache.get("k", 60, 1000L + 61_000), "超过 60 秒不应再命中");
    }

    @Test
    @DisplayName("ttl 配置为 0 时缓存不生效，便于出问题时一键关掉")
    void disabledWhenTtlZero() {
        ToolResultCache cache = new ToolResultCache(8);
        cache.put("k", Map.of("summary", "x"), 1000L);
        assertNull(cache.get("k", 0, 1000L));
        assertNull(cache.get("k", -5, 1000L));
    }

    @Test
    @DisplayName("返回副本：调用方改动缓存结果不会污染后续请求")
    void returnsCopy() {
        ToolResultCache cache = new ToolResultCache(8);
        cache.put("k", Map.of("summary", "原始"), 1000L);
        Map<String, Object> first = cache.get("k", 60, 1000L);
        first.put("tool", "record.adherence");
        Map<String, Object> second = cache.get("k", 60, 1000L);
        assertNotSame(first, second);
        assertNull(second.get("tool"), "缓存条目不应被上一次调用污染");
    }

    @Test
    @DisplayName("写操作后整体失效，超出容量时整体清空")
    void clearAndCapacity() {
        ToolResultCache cache = new ToolResultCache(2);
        cache.put("a", Map.of("summary", "a"), 1000L);
        cache.put("b", Map.of("summary", "b"), 1000L);
        cache.put("c", Map.of("summary", "c"), 1000L);
        assertTrue(cache.size() <= 2, "容量上限必须生效");

        cache.put("d", Map.of("summary", "d"), 1000L);
        cache.clear();
        assertEquals(0, cache.size());
        assertNull(cache.get("d", 60, 1000L));
    }
}
