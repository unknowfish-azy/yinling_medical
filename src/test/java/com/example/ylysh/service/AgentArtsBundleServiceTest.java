package com.example.ylysh.service;

import com.example.ylysh.agent.AgentPrompt;
import com.example.ylysh.agent.AgentToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 应用包导入导出测试：导出结构、校验和防篡改、未知工具与提示词版本提示。
 * 导入侧只校验不落库，所以每条都要能说清「为什么不合法」。
 */
@DisplayName("AgentArts 应用导入导出包")
class AgentArtsBundleServiceTest {

    private final AgentToolRegistry toolRegistry = mock(AgentToolRegistry.class);
    private final AgentArtsBundleService service =
            new AgentArtsBundleService(toolRegistry, new ObjectMapper());

    @BeforeEach
    void setUp() {
        when(toolRegistry.describe()).thenReturn(List.of(
                Map.of("name", "risk.score", "title", "风险评分", "mutating", false),
                Map.of("name", "workorder.create", "title", "转工单", "mutating", true)));
    }

    @Test
    @DisplayName("导出：包含卡片、提示词版本与校验和")
    void exportContainsCardPromptAndChecksum() {
        Map<String, Object> bundle = service.exportBundle(Map.of("mcp", "POST /api/agent/mcp"));

        assertThat(bundle.get("schemaVersion")).isEqualTo("agentarts/agent-card/v1");
        assertThat(bundle.get("generatedAt")).isNotNull();
        assertThat(String.valueOf(bundle.get("checksum"))).hasSize(64);

        @SuppressWarnings("unchecked")
        Map<String, Object> agent = (Map<String, Object>) bundle.get("agent");
        assertThat(agent.get("name")).isEqualTo("ylysh-care-agent");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) agent.get("tools");
        assertThat(tools).hasSize(2);

        @SuppressWarnings("unchecked")
        Map<String, Object> prompt = (Map<String, Object>) bundle.get("prompt");
        assertThat(prompt.get("version")).isEqualTo(AgentPrompt.versionLabel());
    }

    @Test
    @DisplayName("校验：原样导出的包应通过")
    void exportedBundlePassesValidation() {
        Map<String, Object> report = service.validate(service.exportBundle(Map.of()));

        assertThat(report.get("valid")).isEqualTo(true);
        assertThat((List<?>) report.get("errors")).isEmpty();
        assertThat((List<?>) report.get("warnings")).isEmpty();
    }

    @Test
    @DisplayName("防篡改：改任意字段后校验和不匹配")
    void tamperedBundleFailsChecksum() {
        Map<String, Object> bundle = service.exportBundle(Map.of());
        bundle.put("generatedAt", "2020-01-01T00:00:00Z");

        Map<String, Object> report = service.validate(bundle);

        assertThat(report.get("valid")).isEqualTo(false);
        assertThat(String.join("；", (List<String>) report.get("errors"))).contains("checksum");
    }

    @Test
    @DisplayName("未知工具：校验和正确但要报出包内引用不存在的工具")
    void unknownToolReported() {
        Map<String, Object> bundle = new LinkedHashMap<>(service.exportBundle(Map.of()));
        @SuppressWarnings("unchecked")
        Map<String, Object> agent = new LinkedHashMap<>((Map<String, Object>) bundle.get("agent"));
        agent.put("tools", List.of(Map.of("name", "nope.tool", "mutating", false)));
        bundle.put("agent", agent);
        bundle.put("checksum", service.sha256(withoutChecksum(bundle)));

        Map<String, Object> report = service.validate(bundle);

        assertThat(report.get("valid")).isEqualTo(false);
        assertThat((List<String>) report.get("unknownTools")).containsExactly("nope.tool");
    }

    @Test
    @DisplayName("提示词版本不一致：只给警告，不判为非法")
    void promptVersionMismatchIsWarning() {
        Map<String, Object> bundle = new LinkedHashMap<>(service.exportBundle(Map.of()));
        bundle.put("prompt", Map.of("version", "p-old", "file", "docs/prompts/01-production-system-prompt.md"));
        bundle.put("checksum", service.sha256(withoutChecksum(bundle)));

        Map<String, Object> report = service.validate(bundle);

        assertThat(report.get("valid")).isEqualTo(true);
        assertThat(String.join("；", (List<String>) report.get("warnings"))).contains("提示词版本不一致");
    }

    @Test
    @DisplayName("空包：直接判非法，不抛异常")
    void emptyBundleInvalid() {
        Map<String, Object> report = service.validate(null);

        assertThat(report.get("valid")).isEqualTo(false);
        assertThat((List<?>) report.get("errors")).isNotEmpty();
    }

    private Map<String, Object> withoutChecksum(Map<String, Object> bundle) {
        Map<String, Object> copy = new LinkedHashMap<>(bundle);
        copy.remove("checksum");
        return copy;
    }
}
