package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.JwtUtil;
import com.example.ylysh.service.EventStreamService;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 家属端实时事件流：GET /api/events/subscribe?token=xxx。
 * <p>
 * EventSource 不能自定义请求头，因此 token 走 query 参数，在接口内手动解析校验。
 */
@RestController
@RequestMapping("/api/events")
@RequiredArgsConstructor
public class EventController {

    private final JwtUtil jwtUtil;
    private final EventStreamService eventStreamService;

    @GetMapping("/subscribe")
    public SseEmitter subscribe(@RequestParam(value = "token", required = false) String token) {
        Claims claims = parse(token);
        String role = claims.get("role", String.class);
        if (role == null) {
            role = UserContext.ROLE_FAMILY;
        }
        if (!UserContext.ROLE_FAMILY.equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该接口仅家属端可访问");
        }
        return eventStreamService.subscribe(Long.valueOf(claims.getSubject()));
    }

    /**
     * 社区工作台实时事件流：工单新建、转派、超时重派等事件秒级下发。
     */
    @GetMapping("/community/subscribe")
    public SseEmitter subscribeCommunity(@RequestParam(value = "token", required = false) String token) {
        Claims claims = parse(token);
        String role = claims.get("role", String.class);
        if (!UserContext.ROLE_COMMUNITY.equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该接口仅社区工作台可访问");
        }
        return eventStreamService.subscribeCommunity(Long.valueOf(claims.getSubject()));
    }

    private Claims parse(String token) {
        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录，请先登录");
        }
        try {
            return jwtUtil.parse(token);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录状态已过期，请重新登录");
        }
    }
}
