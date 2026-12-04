package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.FamilyCareService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 家属端家庭协作：成员与审批、紧急联系人、交班备注、老人报平安记录。
 */
@RestController
@RequestMapping("/api/family/care")
@RequiredArgsConstructor
public class FamilyCareController {

    private final FamilyCareService familyCareService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;

    @GetMapping("/overview")
    public Result<Map<String, Object>> overview(@RequestParam Long elderId) {
        if (!familyCareService.accessible(UserContext.getUserId(), elderId)) {
            return Result.fail("无权查看该老人的家庭协作信息");
        }
        Map<String, Object> data = familyCareService.overview(UserContext.getUserId(), elderId);
        return data == null ? Result.fail("老人不存在") : Result.ok(data);
    }

    @PostMapping("/notes")
    public Result<Void> addNote(@RequestBody Map<String, Object> body) {
        Long elderId = toLong(body.get("elderId"));
        String content = body.get("content") == null ? "" : String.valueOf(body.get("content"));
        String type = body.get("type") == null ? null : String.valueOf(body.get("type"));
        if (elderId == null || !familyCareService.accessible(UserContext.getUserId(), elderId)) {
            return Result.fail("只能为已绑定的老人记录交班信息");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), elderId)) {
            return Result.fail("只读成员不能新增交班备注");
        }
        if (content.isBlank()) {
            return Result.fail("请填写交班内容");
        }
        if (!familyCareService.addNote(UserContext.getUserId(), elderId, content, type)) {
            return Result.fail("交班备注保存失败");
        }
        auditLogService.record("family.care.note", "elder", elderId, "新增交班备注", elderId);
        return Result.ok();
    }

    @GetMapping("/checkins")
    public Result<List<Map<String, Object>>> checkins(@RequestParam Long elderId,
                                                      @RequestParam(defaultValue = "7") int days) {
        if (!familyCareService.accessible(UserContext.getUserId(), elderId)) {
            return Result.fail("无权查看该老人的报平安记录");
        }
        return Result.ok(familyCareService.checkinViews(elderId, Math.min(30, Math.max(1, days))));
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
