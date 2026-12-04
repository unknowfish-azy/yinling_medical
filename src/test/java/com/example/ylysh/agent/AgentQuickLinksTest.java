package com.example.ylysh.agent;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 应用调取入口的规则校验：只认已执行工具、按优先级排序、同页面去重、数量有上限。
 */
class AgentQuickLinksTest {

    @Test
    void emptyInputReturnsNoLinks() {
        assertTrue(AgentQuickLinks.resolve(null).isEmpty());
        assertTrue(AgentQuickLinks.resolve(List.of()).isEmpty());
        assertTrue(AgentQuickLinks.toMaps(List.of()).isEmpty());
    }

    @Test
    void unknownToolsAreIgnored() {
        assertTrue(AgentQuickLinks.resolve(List.of("memory.list", "some.unknown")).isEmpty());
    }

    @Test
    void emergencyAndAlertsComeBeforePlan() {
        List<AgentQuickLinks.QuickLink> links = AgentQuickLinks.resolve(
                List.of("plan.list", "sos.pending", "record.alerts"));
        assertEquals(3, links.size());
        assertEquals("/emergency", links.get(0).path());
        assertEquals("/alerts", links.get(1).path());
        assertEquals("/plan", links.get(2).path());
    }

    @Test
    void samePageOnlyAppearsOnce() {
        // 依从率与记录明细都指向「用药记录」，只保留一个按钮
        List<AgentQuickLinks.QuickLink> links = AgentQuickLinks.resolve(
                List.of("record.adherence", "record.list", "record.detail"));
        assertEquals(1, links.size());
        assertEquals("/records", links.get(0).path());
        assertEquals("查看用药记录", links.get(0).label());
    }

    @Test
    void linksAreCapped() {
        List<AgentQuickLinks.QuickLink> links = AgentQuickLinks.resolve(List.of(
                "sos.pending", "record.alerts", "risk.score", "plan.list",
                "record.adherence", "location.track", "device.status", "knowledge.search"));
        assertEquals(4, links.size());
        assertEquals("/emergency", links.get(0).path());
    }

    @Test
    void toMapsCarriesFieldsFrontendNeeds() {
        List<Map<String, Object>> maps = AgentQuickLinks.toMaps(List.of("risk.score"));
        assertEquals(1, maps.size());
        Map<String, Object> item = maps.get(0);
        assertEquals("risk.score", item.get("tool"));
        assertEquals("查看风险详情", item.get("label"));
        assertEquals("/dashboard", item.get("path"));
        assertTrue(String.valueOf(item.get("description")).length() > 0);
    }

    @Test
    void writeToolsMapToTheirPage() {
        assertEquals("/community-care",
                AgentQuickLinks.resolve(List.of("workorder.create")).get(0).path());
        assertEquals("/plan", AgentQuickLinks.resolve(List.of("plan.update")).get(0).path());
        assertEquals("/remind", AgentQuickLinks.resolve(List.of("reminder.send")).get(0).path());
    }
}
