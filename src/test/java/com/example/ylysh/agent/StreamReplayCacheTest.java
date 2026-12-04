package com.example.ylysh.agent;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 流式结果回放缓存：覆盖写入、读取与主动清理。
 */
class StreamReplayCacheTest {

    @Test
    void shouldReplaySavedResult() {
        StreamReplayCache cache = new StreamReplayCache();
        cache.save("1:session", "答复内容", Map.of("reply", "答复内容"));
        StreamReplayCache.Entry entry = cache.get("1:session");
        assertNotNull(entry);
        assertEquals("答复内容", entry.text());
        assertEquals("答复内容", entry.data().get("reply"));
    }

    @Test
    void shouldIgnoreBlankTextAndClear() {
        StreamReplayCache cache = new StreamReplayCache();
        cache.save("2:session", " ", Map.of());
        assertNull(cache.get("2:session"));
        cache.save("2:session", "有效", Map.of());
        cache.clear("2:session");
        assertNull(cache.get("2:session"));
    }
}
