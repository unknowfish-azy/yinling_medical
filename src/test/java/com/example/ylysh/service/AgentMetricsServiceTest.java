package com.example.ylysh.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 工具裁剪与重复调用的指标回归：优化效果要能在 Grafana/Actuator 上看到 */
class AgentMetricsServiceTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AgentMetricsService service = new AgentMetricsService(registry);

    @Test
    void toolExposedShouldRecordCountAndTrimmedFlag() {
        service.toolExposed(12, 94);
        service.toolExposed(12, 94);
        service.toolExposed(4, 4);

        assertEquals(2.0, registry.get("agent.tool.trimmed").counter().count());
        assertEquals(28.0, registry.get("agent.tools.exposed").summary().totalAmount());
        assertEquals(3L, registry.get("agent.tools.exposed").summary().count());
    }

    @Test
    void toolDuplicateShouldBeCounted() {
        service.toolDuplicate();
        service.toolDuplicate();

        assertEquals(2.0, registry.get("agent.tool.duplicate").counter().count());
    }

    @Test
    void inputInjectionShouldBeCounted() {
        service.inputInjection();

        assertEquals(1.0, registry.get("agent.input.injection").counter().count());
    }
}
