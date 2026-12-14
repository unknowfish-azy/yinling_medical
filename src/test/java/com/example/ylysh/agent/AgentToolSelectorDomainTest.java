package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 同域工具补齐：意图只点名一个工具时，同能力的其它工具也要一并下发，
 * 否则模型即使知道该查库存，候选集里也没有库存工具可用。
 */
class AgentToolSelectorDomainTest {

    private static AgentTool read(String name) {
        return new AgentTool(name, name, name, false, Map.of(),
                context -> Map.of("summary", name), -1);
    }

    @Test
    @DisplayName("命中用药计划工具时应补齐库存、剂次等同域工具")
    void shouldExpandMedicationDomain() {
        List<AgentTool> candidates = List.of(
                read("plan.list"), read("stock.query"), read("dose.board"),
                read("record.adherence"), read("location.track"),
                read("notify.inbox"));

        List<String> peers = AgentToolSelector.withDomainPeers(List.of("plan.list"), candidates);

        assertTrue(peers.contains("stock.query"), "同域未补齐库存工具：" + peers);
        assertTrue(peers.contains("dose.board"), "同域未补齐剂次工具：" + peers);
        assertTrue(peers.contains("record.adherence"), "同域未补齐依从工具：" + peers);
        assertEquals(false, peers.contains("location.track"));
        assertEquals(false, peers.contains("notify.inbox"));
    }

    @Test
    @DisplayName("不同能力域互不扩散，避免一次问药带出位置与通知工具")
    void shouldNotCrossDomains() {
        List<AgentTool> candidates = List.of(
                read("device.status"), read("location.track"), read("geofence.list"),
                read("plan.list"), read("stock.query"));

        List<String> peers = AgentToolSelector.withDomainPeers(List.of("device.status"), candidates);

        assertTrue(peers.contains("location.track"));
        assertTrue(peers.contains("geofence.list"));
        assertEquals(false, peers.contains("stock.query"));
    }

    @Test
    @DisplayName("种子为空时不做任何扩散")
    void shouldReturnEmptyWithoutSeeds() {
        assertTrue(AgentToolSelector.withDomainPeers(List.of(), List.of(read("plan.list"))).isEmpty());
    }
}