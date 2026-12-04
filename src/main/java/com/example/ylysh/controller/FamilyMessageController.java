package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderFamilyMessage;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderFamilyMessageService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 家属亲情留言：家属写一句话，老人端数字护士会在合适时机读给老人听。
 * 仅允许给当前家属已绑定的老人留言。
 */
@RestController
@RequestMapping("/api/family/messages")
@RequiredArgsConstructor
public class FamilyMessageController {

    private static final int MAX_LENGTH = 300;
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final ElderFamilyMessageService messageService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;

    @PostMapping
    public Result<Void> leave(@RequestBody Map<String, Object> body) {
        Long elderId = toLong(body.get("elderId"));
        String content = body.get("content") == null ? "" : String.valueOf(body.get("content")).trim();
        if (elderId == null) {
            return Result.fail("请选择要留言的老人");
        }
        if (content.isEmpty()) {
            return Result.fail("留言内容不能为空");
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("未绑定该老人，无法留言");
        }
        ElderFamilyMessage message = new ElderFamilyMessage();
        message.setElderId(elderId);
        message.setFamilyUserId(UserContext.getUserId());
        message.setContent(content.length() > MAX_LENGTH ? content.substring(0, MAX_LENGTH) : content);
        message.setReadFlag(0);
        message.setCreatedAt(LocalDateTime.now());
        messageService.save(message);
        auditLogService.record("family.message.create", "elder_family_message", message.getId(),
                "给老人留言：" + message.getContent(), elderId);
        return Result.ok();
    }

    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long elderId) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            return Result.ok(List.of());
        }
        List<Long> scope = elderId == null ? elderIds
                : elderIds.contains(elderId) ? List.of(elderId) : List.of();
        if (scope.isEmpty()) {
            return Result.ok(List.of());
        }
        Map<Long, String> names = elderService.listByIds(scope).stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        List<ElderFamilyMessage> messages = messageService.list(Wrappers.<ElderFamilyMessage>lambdaQuery()
                .in(ElderFamilyMessage::getElderId, scope)
                .orderByDesc(ElderFamilyMessage::getCreatedAt)
                .last("LIMIT 20"));
        List<Map<String, Object>> data = new ArrayList<>();
        for (ElderFamilyMessage message : messages) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", message.getId());
            item.put("elderId", message.getElderId());
            item.put("elderName", names.getOrDefault(message.getElderId(), "—"));
            item.put("content", message.getContent());
            item.put("read", Objects.equals(message.getReadFlag(), 1));
            item.put("createdAt", message.getCreatedAt() == null ? null
                    : message.getCreatedAt().format(FORMATTER));
            data.add(item);
        }
        return Result.ok(data);
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
