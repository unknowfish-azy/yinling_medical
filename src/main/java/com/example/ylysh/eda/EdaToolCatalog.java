package com.example.ylysh.eda;

import com.example.ylysh.agent.AgentTool;
import com.example.ylysh.agent.AgentToolRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 工具注册表（运行期视图）。
 * <p>
 * 不重复实现工具，只在既有 {@link AgentToolRegistry} 外面加三件事：
 * <b>版本</b>、<b>风险等级</b>、<b>参数与返回校验</b>。
 * 风险等级由本类判定，而不是由工具自述——写操作一律 HIGH，必须人工确认。
 */
@Slf4j
@Component
public class EdaToolCatalog {

    /** 读取临床/证据数据的工具，泄露成本高，审计要留痕 */
    private static final Set<String> SENSITIVE_TOOLS = Set.of(
            "medical.record", "dose.check", "photo.verify", "record.adherence", "risk.score");

    private final AgentToolRegistry registry;
    private final String defaultVersion;
    private final int defaultTimeoutMs;
    private final Map<String, String> versionOverrides;

    public EdaToolCatalog(AgentToolRegistry registry,
                          @Value("${eda.tool.default-version:1.0}") String defaultVersion,
                          @Value("${eda.tool.timeout-ms:8000}") int defaultTimeoutMs,
                          @Value("${eda.tool.versions:}") String versions) {
        this.registry = registry;
        this.defaultVersion = defaultVersion;
        this.defaultTimeoutMs = Math.max(500, defaultTimeoutMs);
        this.versionOverrides = parseVersions(versions);
    }

    private static Map<String, String> parseVersions(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return map;
        }
        for (String pair : raw.split(",")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && !kv[0].isBlank() && !kv[1].isBlank()) {
                map.put(kv[0].trim(), kv[1].trim());
            }
        }
        return map;
    }

    public Optional<EdaToolSpec> find(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return registry.find(name.trim()).map(this::spec);
    }

    public Collection<EdaToolSpec> all() {
        List<EdaToolSpec> specs = new ArrayList<>();
        registry.all().forEach(tool -> specs.add(spec(tool)));
        return specs;
    }

    private EdaToolSpec spec(AgentTool tool) {
        return new EdaToolSpec(tool,
                versionOverrides.getOrDefault(tool.name(), defaultVersion),
                riskOf(tool),
                defaultTimeoutMs);
    }

    public static EdaRiskLevel riskOf(AgentTool tool) {
        if (tool.mutating()) {
            return EdaRiskLevel.HIGH;
        }
        return SENSITIVE_TOOLS.contains(tool.name()) ? EdaRiskLevel.MEDIUM : EdaRiskLevel.LOW;
    }

    public Map<String, Object> sanitize(EdaToolSpec spec, Map<String, Object> params) {
        return EdaParamValidator.sanitize(spec, params);
    }

    public void validateResult(EdaToolSpec spec, Map<String, Object> result) {
        EdaParamValidator.validateResult(spec, result);
    }

    /** 供管理端/接口文档展示的工具清单，字段与 MCP 工具列表保持同一口径 */
    public List<Map<String, Object>> describe() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (EdaToolSpec spec : all()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", spec.name());
            item.put("title", spec.title());
            item.put("version", spec.version());
            item.put("risk", spec.risk().name());
            item.put("mutating", spec.mutating());
            item.put("timeoutMs", spec.timeoutMs());
            item.put("parameters", new LinkedHashSet<>(spec.parameters().keySet()));
            list.add(item);
        }
        return list;
    }
}
