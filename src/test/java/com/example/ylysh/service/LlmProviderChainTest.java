package com.example.ylysh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("大模型端点链：健康优先、冷却跳过、全冷却仍重试")
class LlmProviderChainTest {

    private static final AtomicLong CLOCK = new AtomicLong(1_000_000L);

    private LlmProviderChain.Endpoint endpoint(String name) {
        return new LlmProviderChain.Endpoint(name, "https://" + name + ".example.com/v1",
                "sk-" + name, name + "-model", 10, 500, "");
    }

    private LlmProviderChain chain() {
        return new LlmProviderChain(List.of(endpoint("primary"), endpoint("backup")), 2, 60,
                CLOCK::get);
    }

    @Test
    @DisplayName("全部健康时按配置顺序，主端点排第一")
    void healthyOrder() {
        LlmProviderChain chain = chain();
        assertEquals(List.of("primary", "backup"),
                chain.candidates().stream().map(LlmProviderChain.Endpoint::label).toList());
    }

    @Test
    @DisplayName("连续失败达到阈值后进入冷却，候选里不再出现")
    void coolingAfterThreshold() {
        LlmProviderChain chain = chain();
        LlmProviderChain.Endpoint primary = chain.primary();

        chain.recordFailure(primary, "HTTP 503");
        assertFalse(chain.isCooling(primary));
        assertEquals(2, chain.candidates().size());

        chain.recordFailure(primary, "HTTP 503");
        assertTrue(chain.isCooling(primary));
        assertEquals(List.of("backup"),
                chain.candidates().stream().map(LlmProviderChain.Endpoint::label).toList());
    }

    @Test
    @DisplayName("成功一次即清零失败计数，不必等冷却结束")
    void successResetsFailures() {
        LlmProviderChain chain = chain();
        LlmProviderChain.Endpoint primary = chain.primary();
        chain.recordFailure(primary, "timeout");
        chain.recordSuccess(primary);
        chain.recordFailure(primary, "timeout");
        assertFalse(chain.isCooling(primary));
        assertEquals(2, chain.candidates().size());
    }

    @Test
    @DisplayName("冷却到期后自动恢复为主选")
    void cooldownExpires() {
        LlmProviderChain chain = chain();
        LlmProviderChain.Endpoint primary = chain.primary();
        chain.recordFailure(primary, "HTTP 500");
        chain.recordFailure(primary, "HTTP 500");
        assertTrue(chain.isCooling(primary));

        CLOCK.addAndGet(61_000L);
        assertFalse(chain.isCooling(primary));
        assertEquals("primary", chain.candidates().get(0).label());
    }

    @Test
    @DisplayName("全部在冷却时仍然全试一遍，避免熔断把服务判死")
    void allCoolingStillTriesAll() {
        LlmProviderChain chain = chain();
        for (LlmProviderChain.Endpoint endpoint : chain.all()) {
            chain.recordFailure(endpoint, "HTTP 503");
            chain.recordFailure(endpoint, "HTTP 503");
        }
        assertTrue(chain.candidates().stream().allMatch(chain::isCooling));
        assertEquals(2, chain.candidates().size());
        assertEquals("primary", chain.candidates().get(0).label());
    }

    @Test
    @DisplayName("地址或模型缺失的端点直接过滤，不参与路由")
    void unusableEndpointsFiltered() {
        LlmProviderChain chain = new LlmProviderChain(List.of(
                new LlmProviderChain.Endpoint("empty", "", "", "m", 10, 100, ""),
                endpoint("backup")), 2, 60, CLOCK::get);
        assertEquals(1, chain.all().size());
        assertEquals("backup", chain.primary().label());
    }

    @Test
    @DisplayName("状态快照带冷却剩余秒数，便于前端展示")
    void snapshotReportsCooldown() {
        LlmProviderChain chain = chain();
        LlmProviderChain.Endpoint primary = chain.primary();
        chain.recordFailure(primary, "HTTP 503");
        chain.recordFailure(primary, "HTTP 503");

        List<java.util.Map<String, Object>> rows = chain.snapshot();
        assertEquals(2, rows.size());
        assertEquals(true, rows.get(0).get("cooling"));
        assertEquals(60L, rows.get(0).get("cooldownRemainSeconds"));
        assertEquals("HTTP 503", rows.get(0).get("lastError"));
        assertEquals(false, rows.get(1).get("cooling"));
    }
}
