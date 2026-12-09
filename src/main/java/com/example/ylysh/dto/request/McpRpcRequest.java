package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;
import java.util.Set;

/**
 * MCP（JSON-RPC 2.0）请求的结构化报文。
 * <p>
 * 入口不再接收任意 {@code Object}：未知字段直接拒绝，method 走白名单，
 * 并限制 method 长度与 params 规模，避免已登录用户借 MCP 通道做提示词/工具探测。
 *
 * @param jsonrpc 协议版本，必须是 {@code 2.0}
 * @param id      请求标识；通知（无 id）不产生响应
 * @param method  方法名，仅允许 initialize / ping / tools/list / tools/call 与 notifications/*
 * @param params  入参，必须是 JSON 对象
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record McpRpcRequest(String jsonrpc, Object id, String method, Map<String, Object> params) {

    /** method 名最大长度，防止超长串进入日志与协议解析 */
    public static final int MAX_METHOD_LENGTH = 64;
    /** params 字段数上限，防止超大入参占用内存 */
    public static final int MAX_PARAMS_KEYS = 64;

    private static final Set<String> ALLOWED_METHODS =
            Set.of("initialize", "ping", "tools/list", "tools/call");

    /** 是否通知：通知没有 id，按 MCP 约定不响应 */
    public boolean isNotification() {
        return id == null;
    }

    /**
     * 结构与方法白名单校验。
     *
     * @return 校验失败原因；{@code null} 表示合法
     */
    public String validate() {
        if (jsonrpc != null && !"2.0".equals(jsonrpc)) {
            return "jsonrpc 必须是 \"2.0\"";
        }
        if (method == null || method.isBlank()) {
            return "缺少 method 字段";
        }
        if (method.length() > MAX_METHOD_LENGTH) {
            return "method 长度超过 " + MAX_METHOD_LENGTH + " 字符";
        }
        if (!ALLOWED_METHODS.contains(method) && !method.startsWith("notifications/")) {
            return "不支持的方法：" + method + "；本服务只提供 initialize / ping / tools/list / tools/call";
        }
        if (id != null && !(id instanceof String) && !(id instanceof Number)) {
            return "id 只能是字符串或数字";
        }
        if (params != null && params.size() > MAX_PARAMS_KEYS) {
            return "params 字段数超过 " + MAX_PARAMS_KEYS + " 个";
        }
        return null;
    }

    /** 是否为协议层错误（区别于工具执行失败） */
    public boolean protocolError() {
        return method != null && !method.isBlank()
                && method.length() <= MAX_METHOD_LENGTH
                && !ALLOWED_METHODS.contains(method)
                && !method.startsWith("notifications/");
    }
}
