package com.example.ylysh.controller;

import com.example.ylysh.agent.McpProtocol;
import com.example.ylysh.agent.McpServerService;
import com.example.ylysh.dto.request.McpRpcRequest;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP Server 端点（JSON-RPC 2.0 over HTTP POST）。
 * <p>
 * 这是真正的 {@code tools/call} 服务端，而不是只导出清单的「仿 MCP」：
 * 平台把 {@code tools/list} 拿到的工具挂到自己的编排里，再由它发起 {@code tools/call}，
 * 执行、鉴权、审计都在本服务内完成。
 * <p>
 * 鉴权沿用 {@code AuthInterceptor} 的 Bearer 令牌；因此 MCP 客户端需要配置
 * {@code Authorization: Bearer <token>} 请求头，数据范围即该令牌所属家属绑定的老人。
 * <p>
 * 不提供 SSE 流：本服务全部方法都是短请求，{@code GET} 返回 405 是正确的答复。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class McpController {

    /** 单帧报文长度上限：防止超长 JSON 占用内存与日志 */
    private static final int MAX_FRAME_LENGTH = 256 * 1024;

    private final McpServerService mcpServerService;
    private final ObjectMapper objectMapper;

    /**
     * 单个请求与批量请求共用一个端点，按请求体是对象还是数组区分。
     * JSON-RPC 通知（无 id）返回 202 空体，符合「不响应通知」的约定。
     * <p>
     * 入口统一走结构化 {@link McpRpcRequest}：未知字段拒绝、method 白名单、
     * 长度与 params 规模受限，不再把任意 {@code Object} 直接交给业务层。
     */
    @PostMapping(value = "/mcp", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> rpc(@RequestBody(required = false) JsonNode body) {
        if (body == null || body.isNull()) {
            return json(McpProtocol.error(null, McpProtocol.INVALID_REQUEST, "请求体不能为空"));
        }
        if (body.toString().length() > MAX_FRAME_LENGTH) {
            return json(McpProtocol.error(null, McpProtocol.INVALID_REQUEST, "请求体超过长度上限"));
        }
        if (body.isArray()) {
            return batch(body);
        }
        if (!body.isObject()) {
            return json(McpProtocol.error(null, McpProtocol.INVALID_REQUEST,
                    "请求体必须是 JSON 对象或对象数组"));
        }
        McpRpcRequest request = convert(body, McpRpcRequest.class);
        if (request == null) {
            return json(McpProtocol.error(null, McpProtocol.INVALID_REQUEST, "请求体字段类型不合法"));
        }
        String error = request.validate();
        if (error != null) {
            return json(McpProtocol.error(request.id(),
                    request.protocolError() ? McpProtocol.METHOD_NOT_FOUND : McpProtocol.INVALID_REQUEST,
                    error));
        }

        Map<String, Object> response = mcpServerService.handle(toMap(request));
        if (response == null) {
            return ResponseEntity.accepted().build();
        }
        return json(response);
    }

    /** 批量请求：逐条结构校验后处理；非法元素单独回一条协议错误 */
    private ResponseEntity<Object> batch(JsonNode array) {
        List<McpRpcRequest> requests = convert(array, new TypeReference<List<McpRpcRequest>>() {
        });
        if (requests == null) {
            return json(McpProtocol.error(null, McpProtocol.INVALID_REQUEST, "批量请求格式不合法"));
        }
        List<Map<String, Object>> responses = new ArrayList<>();
        for (McpRpcRequest request : requests) {
            if (request == null) {
                responses.add(McpProtocol.error(null, McpProtocol.INVALID_REQUEST,
                        "批量请求的元素必须是对象"));
                continue;
            }
            String error = request.validate();
            if (error != null) {
                responses.add(McpProtocol.error(request.id(),
                        request.protocolError() ? McpProtocol.METHOD_NOT_FOUND : McpProtocol.INVALID_REQUEST,
                        error));
                continue;
            }
            Map<String, Object> response = mcpServerService.handle(toMap(request));
            if (response != null) {
                responses.add(response);
            }
        }
        // 批量请求全是通知：没有可返回的内容
        return responses.isEmpty() ? ResponseEntity.accepted().build() : json(responses);
    }

    private <T> T convert(JsonNode node, Class<T> type) {
        try {
            return objectMapper.convertValue(node, type);
        } catch (IllegalArgumentException e) {
            log.warn("MCP 请求体反序列化失败：{}", e.getMessage());
            return null;
        }
    }

    private <T> T convert(JsonNode node, TypeReference<T> type) {
        try {
            return objectMapper.convertValue(node, type);
        } catch (IllegalArgumentException e) {
            log.warn("MCP 批量请求体反序列化失败：{}", e.getMessage());
            return null;
        }
    }

    /** DTO 转回 Map，保持 JSON-RPC 字段语义交给编排层 */
    private Map<String, Object> toMap(McpRpcRequest request) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("jsonrpc", request.jsonrpc());
        map.put("id", request.id());
        map.put("method", request.method());
        map.put("params", request.params() == null ? Map.of() : request.params());
        return map;
    }

    private ResponseEntity<Object> json(Object payload) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload);
    }

    /**
     * 请求体不是合法 JSON：MCP 要求回 -32700，而不是业务层的 {@code {code:1}}。
     * <p>
     * 全局异常处理会把所有异常转成 200 + Result，对 MCP 客户端来说那是「连上了但看不懂」，
     * 所以这里在本控制器内单独接管。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Object> onUnreadableBody(HttpMessageNotReadableException exception) {
        log.warn("MCP 请求体解析失败：{}", exception.getMessage());
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(McpProtocol.error(null, McpProtocol.PARSE_ERROR, "请求体不是合法的 JSON-RPC 报文"));
    }

    /**
     * 本服务不提供 SSE 长连接，GET 是被明确拒绝的。
     * <p>
     * 不显式处理的话会落到全局兜底，返回 200 + 业务错误体，
     * 客户端会误以为「服务在线、只是没数据」。这里回 405 并带上 Allow，语义才准确。
     */
    @GetMapping("/mcp")
    public ResponseEntity<Object> notStreamable() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .header(HttpHeaders.ALLOW, "POST")
                .contentType(MediaType.APPLICATION_JSON)
                .body(McpProtocol.error(null, McpProtocol.INVALID_REQUEST,
                        "本服务只接受 POST；不提供 SSE 流式通道"));
    }
}
