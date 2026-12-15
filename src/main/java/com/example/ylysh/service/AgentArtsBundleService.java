package com.example.ylysh.service;

import com.example.ylysh.agent.AgentArtsProtocol;
import com.example.ylysh.agent.AgentPrompt;
import com.example.ylysh.agent.AgentToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AgentArts 应用导入导出包。
 * <p>
 * 平台支持应用导入导出，评审也需要一个「能拿走、能核对」的交付物。
 * 这里只做纯数据打包：agent card + 提示词版本 + 接入地址 + 工具 schema，
 * 附带 SHA-256 校验和；导入侧只做校验、不落库，避免把别人的包直接改成线上配置。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentArtsBundleService {

    /** 包内提示词文件相对路径：评审按这个路径能在仓库里找到全文 */
    private static final String PROMPT_FILE = "docs/prompts/01-production-system-prompt.md";

    private final AgentToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;

    /** 生成可下载/可提交的应用包 */
    public Map<String, Object> exportBundle(Map<String, String> endpoints) {
        String promptVersion = AgentPrompt.versionLabel();
        Map<String, Object> agent = AgentArtsProtocol.agentCard(toolRegistry.describe(), promptVersion, endpoints);

        Map<String, Object> prompt = new LinkedHashMap<>();
        prompt.put("version", promptVersion);
        prompt.put("file", PROMPT_FILE);
        prompt.put("language", "zh-CN");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schemaVersion", AgentArtsProtocol.CARD_SCHEMA);
        body.put("generatedAt", Instant.now().toString());
        body.put("agent", agent);
        body.put("prompt", prompt);
        body.put("endpoints", endpoints == null ? Map.of() : endpoints);
        body.put("checksum", sha256(body));
        return body;
    }

    /**
     * 校验导入包。
     * <p>
     * 三类问题分开报：结构不对（schemaVersion）、内容被改过（checksum）、
     * 引用了本服务不存在的工具（unknownTools）。提示词版本不一致只算警告，
     * 因为跨版本对比本来就是导入场景之一。
     */
    public Map<String, Object> validate(Map<String, Object> bundle) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (bundle == null || bundle.isEmpty()) {
            errors.add("包内容为空");
            return result(false, errors, warnings, List.of(), "");
        }

        String schema = bundle.get("schemaVersion") == null ? "" : String.valueOf(bundle.get("schemaVersion"));
        boolean schemaOk = AgentArtsProtocol.CARD_SCHEMA.equals(schema);
        if (!schemaOk) {
            errors.add("schemaVersion 不匹配：期望 " + AgentArtsProtocol.CARD_SCHEMA + "，实际 " + schema);
        }

        String expected = bundle.get("checksum") == null ? "" : String.valueOf(bundle.get("checksum"));
        Map<String, Object> withoutChecksum = new LinkedHashMap<>(bundle);
        withoutChecksum.remove("checksum");
        boolean checksumOk = !expected.isBlank() && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                sha256(withoutChecksum).getBytes(StandardCharsets.UTF_8));
        if (!checksumOk) {
            errors.add("checksum 校验失败：包内容与导出时不一致，可能被修改或传输损坏");
        }

        List<String> bundleTools = toolNames(bundle);
        Set<String> registered = new LinkedHashSet<>();
        toolRegistry.describe().forEach(tool -> registered.add(String.valueOf(tool.get("name"))));
        List<String> unknown = bundleTools.stream().filter(name -> !registered.contains(name)).toList();
        if (!unknown.isEmpty()) {
            errors.add("包内引用了 " + unknown.size() + " 个本服务不存在的工具：" + String.join("、", unknown));
        }

        String bundlePrompt = promptVersion(bundle);
        String currentPrompt = AgentPrompt.versionLabel();
        if (!bundlePrompt.isBlank() && !bundlePrompt.equals(currentPrompt)) {
            warnings.add("提示词版本不一致：包内 " + bundlePrompt + "，当前 " + currentPrompt + "；导入后需重新评测");
        }

        return result(errors.isEmpty(), errors, warnings, unknown, bundlePrompt);
    }

    private Map<String, Object> result(boolean valid, List<String> errors, List<String> warnings,
                                       List<String> unknownTools, String promptVersion) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("valid", valid);
        body.put("errors", errors);
        body.put("warnings", warnings);
        body.put("unknownTools", unknownTools);
        body.put("bundlePromptVersion", promptVersion);
        body.put("currentPromptVersion", AgentPrompt.versionLabel());
        return body;
    }

    /** 取包内工具名：结构不认识时返回空列表，由 schema 校验负责报错 */
    private List<String> toolNames(Map<String, Object> bundle) {
        List<String> names = new ArrayList<>();
        Object agent = bundle.get("agent");
        if (!(agent instanceof Map<?, ?> agentMap)) {
            return names;
        }
        Object tools = agentMap.get("tools");
        if (!(tools instanceof List<?> list)) {
            return names;
        }
        for (Object item : list) {
            if (item instanceof Map<?, ?> tool && tool.get("name") != null) {
                names.add(String.valueOf(tool.get("name")));
            }
        }
        return names;
    }

    private String promptVersion(Map<String, Object> bundle) {
        Object prompt = bundle.get("prompt");
        if (prompt instanceof Map<?, ?> map && map.get("version") != null) {
            return String.valueOf(map.get("version"));
        }
        return "";
    }

    /** 校验和：对包体（不含 checksum）序列化后取 SHA-256，任何字段变化都会导致不一致 */
    String sha256(Map<String, Object> body) {
        try {
            byte[] json = objectMapper.writeValueAsBytes(body);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(json);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            log.warn("生成包校验和失败：{}", e.getMessage());
            return "";
        }
    }
}
