package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.SubscriptionTicketService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * 社区工作台 SSE 订阅票据：GET /api/community/events/ticket。
 * <p>
 * 该路径位于 {@code AuthInterceptor} 的 {@code /api/community/**} 社区角色范围内，
 * 仅社区账号可换取票据，随后用于 {@code /api/events/community/subscribe?ticket=xxx}。
 */
@RestController
@RequestMapping("/api/community/events")
@RequiredArgsConstructor
public class CommunityEventTicketController {

    private final SubscriptionTicketService ticketService;

    @GetMapping("/ticket")
    public Result<Map<String, String>> ticket() {
        String role = UserContext.getRole();
        if (!UserContext.ROLE_COMMUNITY.equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该接口仅社区工作台可访问");
        }
        return Result.ok(Map.of("ticket", ticketService.issue(UserContext.getUserId(), role)));
    }
}
