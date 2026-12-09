package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.JwtUtil;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.SubscriptionTicketService;
import com.example.ylysh.service.TokenBlacklistService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/**
 * 家属端实时事件流：GET /api/events/subscribe?ticket=xxx。
 * <p>
 * EventSource 不能自定义请求头，因此不再把长时效 JWT 放进 URL：
 * 先调用 {@code GET /api/events/ticket} 用 Authorization 头换取 60 秒有效的一次性票据，
 * 再用票据建立 SSE 连接。
 */
@RestController
@RequestMapping("/api/events")
@RequiredArgsConstructor
public class EventController {

    private final JwtUtil jwtUtil;
    private final EventStreamService eventStreamService;
    private final SubscriptionTicketService ticketService;
    private final TokenBlacklistService tokenBlacklistService;

    /** 用登录态换取一次性订阅票据（家庭端） */
    @GetMapping("/ticket")
    public Result<Map<String, String>> ticket(HttpServletRequest request) {
        Claims claims = parseBearer(request);
        String role = roleOf(claims);
        if (!UserContext.ROLE_FAMILY.equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该接口仅家属端可访问");
        }
        String ticket = ticketService.issue(Long.valueOf(claims.getSubject()), role);
        return Result.ok(Map.of("ticket", ticket));
    }

    @GetMapping("/subscribe")
    public SseEmitter subscribe(@RequestParam(value = "ticket", required = false) String ticket) {
        SubscriptionTicketService.Claims claims = consumeTicket(ticket);
        if (!UserContext.ROLE_FAMILY.equals(claims.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该接口仅家属端可访问");
        }
        return eventStreamService.subscribe(claims.getUserId());
    }

    /**
     * 社区工作台实时事件流：工单新建、转派、超时重派等事件秒级下发。
     */
    @GetMapping("/community/subscribe")
    public SseEmitter subscribeCommunity(@RequestParam(value = "ticket", required = false) String ticket) {
        SubscriptionTicketService.Claims claims = consumeTicket(ticket);
        if (!UserContext.ROLE_COMMUNITY.equals(claims.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该接口仅社区工作台可访问");
        }
        return eventStreamService.subscribeCommunity(claims.getUserId());
    }

    private SubscriptionTicketService.Claims consumeTicket(String ticket) {
        SubscriptionTicketService.Claims claims = ticketService.consume(ticket);
        if (claims == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "订阅票据无效或已过期，请重新获取");
        }
        return claims;
    }

    private Claims parseBearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录，请先登录");
        }
        try {
            Claims claims = jwtUtil.parse(header.substring("Bearer ".length()).trim());
            if (tokenBlacklistService.isRevoked(claims.getId())) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录状态已失效，请重新登录");
            }
            return claims;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录状态已过期，请重新登录");
        }
    }

    private String roleOf(Claims claims) {
        String role = claims.get("role", String.class);
        return role == null ? UserContext.ROLE_FAMILY : role;
    }
}
