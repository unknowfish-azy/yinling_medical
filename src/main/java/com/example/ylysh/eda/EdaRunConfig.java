package com.example.ylysh.eda;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次运行实际生效的进化配置。
 * <p>
 * 由 {@code EdaConfigResolver} 在任务开始前解析一次并写入任务行，
 * 事后归因时能回答"这条任务跑的是哪版提示词/路由"。
 *
 * @param version         生效配置版本，baseline 表示未启用任何候选
 * @param plannerMode     rule / llm
 * @param promptAppendix  追加给大模型的约束段（仅 llm 模式生效）
 * @param rewrites        口语词归一化表（旧词 -> 标准词），规则与大模型模式都生效
 */
public record EdaRunConfig(String version, String plannerMode, String promptAppendix,
                           Map<String, String> rewrites) {

    public EdaRunConfig {
        // 必须保留插入顺序：短词先替换（小半个月 -> 10天）必须早于长词包含的片段（半个月 -> 15天），
        // 用 Map.copyOf 会丢掉顺序，导致"小半个月"被拆成"小15天"。
        rewrites = rewrites == null || rewrites.isEmpty()
                ? Map.of()
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(rewrites));
    }

    public EdaRunConfig(String version, String plannerMode, String promptAppendix) {
        this(version, plannerMode, promptAppendix, Map.of());
    }

    public static EdaRunConfig baseline() {
        return new EdaRunConfig("baseline", "rule", "", Map.of());
    }

    /** 应用归一化表；没有配置时原样返回，不做无意义的替换 */
    public String rewrite(String question) {
        if (question == null || rewrites.isEmpty()) {
            return question;
        }
        String text = question;
        for (Map.Entry<String, String> entry : rewrites.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank()) {
                text = text.replace(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
            }
        }
        return text;
    }
}
