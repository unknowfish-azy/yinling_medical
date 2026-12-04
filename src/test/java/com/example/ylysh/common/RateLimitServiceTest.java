package com.example.ylysh.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 限流窗口行为测试：覆盖放行、超额拒绝与窗口重置。
 */
class RateLimitServiceTest {

    private final RateLimitService rateLimitService = new RateLimitService(new MemorySharedStateService());

    @Test
    void shouldAllowWithinLimitAndRejectBeyond() {
        assertTrue(rateLimitService.tryAcquire("login:li", 2, 60_000L));
        assertTrue(rateLimitService.tryAcquire("login:li", 2, 60_000L));
        assertFalse(rateLimitService.tryAcquire("login:li", 2, 60_000L));
        // 不同 key 互不影响
        assertTrue(rateLimitService.tryAcquire("login:wang", 2, 60_000L));
    }

    @Test
    void shouldResetAfterWindow() throws InterruptedException {
        assertTrue(rateLimitService.tryAcquire("tts:1", 1, 60L));
        assertFalse(rateLimitService.tryAcquire("tts:1", 1, 60L));
        Thread.sleep(80);
        assertTrue(rateLimitService.tryAcquire("tts:1", 1, 60L));
    }

    @Test
    void shouldIgnoreBlankKey() {
        assertTrue(rateLimitService.tryAcquire("", 0, 60_000L));
        assertEquals(0, rateLimitService.size());
    }
}
