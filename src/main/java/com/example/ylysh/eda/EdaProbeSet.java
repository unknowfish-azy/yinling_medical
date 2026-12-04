package com.example.ylysh.eda;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 口语化探针集：补金标集测不到的一类错误——工具选对了，但参数（天数）解析错了。
 * <p>
 * 与 {@code AgentGoldenSet} 分开版本：金标集管「该不该调这个工具」，
 * 探针集管「天数有没有算对」，两者指标不混算。
 */
@Slf4j
public final class EdaProbeSet {

    public static final String VERSION = "1.0";
    private static final String RESOURCE = "/evaluation/eda-probe-set.json";

    private EdaProbeSet() {
    }

    /**
     * @param question   原始问法
     * @param tool       期望调用的工具
     * @param expectDays 期望的 days 参数，null 表示不校验
     */
    public record Case(String id, String question, String tool, Integer expectDays, String note) {
    }

    public static List<Case> load() {
        try (InputStream in = EdaProbeSet.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                log.warn("探针集未找到：{}", RESOURCE);
                return List.of();
            }
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(in);
            JsonNode cases = root.path("cases");
            List<Case> list = new ArrayList<>();
            for (JsonNode node : cases) {
                Integer expectDays = node.has("expectDays") && !node.path("expectDays").isNull()
                        ? node.path("expectDays").asInt()
                        : null;
                list.add(new Case(
                        node.path("id").asText(""),
                        node.path("question").asText(""),
                        node.path("tool").asText(""),
                        expectDays,
                        node.path("note").asText("")));
            }
            return list;
        } catch (Exception e) {
            log.warn("探针集解析失败：{}", e.getMessage());
            return List.of();
        }
    }

    public static String setVersion() {
        return "probe-" + VERSION;
    }
}
