package com.example.ylysh.agent;

import java.util.Map;
import java.util.function.Function;

/**
 * 智能体可调用的工具定义。
 * <p>
 * 每个工具都只做一件事，入参统一是包含 elderId / elderName 的上下文，
 * 出参统一是 {@code summary + data}，便于前端展示调用轨迹与后续审计。
 *
 * @param name        工具名，用于前端展示与审计
 * @param title       中文名称
 * @param description 能力说明
 * @param mutating    是否写操作；写操作必须由用户二次确认后才执行
 * @param handler     执行逻辑
 */
public record AgentTool(String name,
                        String title,
                        String description,
                        boolean mutating,
                        Function<Map<String, Object>, Map<String, Object>> handler) {
}
