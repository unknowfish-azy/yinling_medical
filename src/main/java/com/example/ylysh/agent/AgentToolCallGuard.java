package com.example.ylysh.agent;

import java.util.Map;
import java.util.TreeMap;

/**
 * 工具调用的两个小护栏：重复调用识别与观察结果截断。
 * <p>
 * 背景：ReAct 多轮里模型经常把同一工具、同一参数再问一遍。工具缓存能避免重复查库，
 * 但重复的 tool 消息仍会占满上下文，还会让模型误以为"有新结果"，原地打转。
 * 这里给每次调用生成稳定签名，同一请求内命中就复用上次结果并明确告诉模型"别重复调"。
 * <p>
 * 另一个问题是工具返回的 JSON 可能很长（照片核验、周报、知识库条目），原样塞回上下文
 * 既费 token 又容易挤掉前面的关键事实。超过上限时截断并标注，完整数据仍保存在
 * 响应体的 steps/evidence 中，前端与审计不受影响。
 */
public final class AgentToolCallGuard {

    /** 单条工具观察结果进入模型上下文的最大字符数 */
    public static final int MAX_OBSERVATION_CHARS = 6000;

    private AgentToolCallGuard() {
    }

    /**
     * 生成稳定调用签名：工具名 + 入参（按键排序）。
     * 入参里的 query 已被补成用户原问题，因此不同问题不会被误判成重复调用。
     */
    public static String signature(String toolName, Map<String, Object> args) {
        if (toolName == null || toolName.isBlank()) {
            return "";
        }
        String canonical = args == null || args.isEmpty()
                ? "{}" : new TreeMap<>(args).toString();
        return toolName + "|" + canonical;
    }

    /** 截断过长的工具结果，保留前 {@link #MAX_OBSERVATION_CHARS} 个字符 */
    public static String truncate(String content) {
        if (content == null) {
            return "";
        }
        if (content.length() <= MAX_OBSERVATION_CHARS) {
            return content;
        }
        return content.substring(0, MAX_OBSERVATION_CHARS) + "…（工具返回过长，已截断）";
    }
}
