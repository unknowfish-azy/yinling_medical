package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.ElderCheckinRequest;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyCareService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 老人端：一键报平安、查看家属绑定码。
 * <p>
 * 老人身份取自老人端 token，不接受前端传入 elderId。
 */
@RestController
@RequestMapping("/api/elder")
@RequiredArgsConstructor
public class ElderCheckinController {

    private final FamilyCareService familyCareService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;

    /** 一键报平安：body: { mood: good/normal/unwell, note? } */
    @PostMapping("/checkin")
    public Result<Map<String, Object>> checkin(
            @RequestBody(required = false) @Valid ElderCheckinRequest body) {
        Long elderId = UserContext.getUserId();
        String mood = body == null ? null : body.mood();
        String note = body == null ? null : body.note();
        Map<String, Object> data = familyCareService.checkin(elderId, mood, note);
        if (data == null) {
            return Result.fail("未找到老人信息");
        }
        auditLogService.record("elder.checkin", "elder_checkin", data.get("id"),
                "老人报平安：" + data.get("moodText"), elderId);
        return Result.ok(data);
    }

    /** 老人查看自己的家属绑定码，可念给子女完成绑定 */
    @GetMapping("/bind-code")
    public Result<Map<String, Object>> bindCode() {
        Elder elder = elderService.getById(UserContext.getUserId());
        if (elder == null) {
            return Result.fail("未找到老人信息");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bindCode", elder.getBindCode());
        data.put("elderName", elder.getName());
        return Result.ok(data);
    }

    /** 老人端查看今日是否已报平安 */
    @GetMapping("/checkin/latest")
    public Result<Map<String, Object>> latest() {
        Long elderId = UserContext.getUserId();
        Map<String, Object> item = familyCareService.checkinViews(elderId, 1).stream().findFirst().orElse(null);
        return Result.ok(item == null ? Map.of() : item);
    }
}
