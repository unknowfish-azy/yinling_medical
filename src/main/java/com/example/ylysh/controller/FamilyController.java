package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.FamilyElder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyElderService.BindOutcome;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 家属端：绑定老人、家庭组成员管理与解绑。
 * <p>
 * 绑定必须凭老人出示的绑定码；已有家属时需主联系人确认，
 * 避免任何注册账号都能遍历全量老人并查看其用药与录音。
 */
@RestController
@RequestMapping("/api/family")
@RequiredArgsConstructor
public class FamilyController {

    private static final int MAX_BIND_CODE_LENGTH = 8;

    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final NotificationService notificationService;
    private final EventStreamService eventStreamService;
    private final AuditLogService auditLogService;
    private final MedicationPlanService medicationPlanService;
    private final EmergencyEventService emergencyEventService;
    private final VoiceRecordService voiceRecordService;

    /** 当前家属已绑定的老人（附带我的角色与解绑冷静期状态） */
    @GetMapping("/elders")
    public Result<List<Map<String, Object>>> myElders() {
        Long userId = UserContext.getUserId();
        List<Map<String, Object>> data = new java.util.ArrayList<>();
        for (Elder elder : familyElderService.eldersOf(userId)) {
            FamilyElder binding = familyElderService.bindingOf(userId, elder.getId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", elder.getId());
            item.put("name", elder.getName());
            item.put("age", elder.getAge());
            item.put("phone", elder.getPhone());
            item.put("community", elder.getCommunity());
            item.put("relation", binding == null ? null : binding.getRelation());
            item.put("role", binding == null ? null : binding.getRole());
            item.put("priority", binding == null ? null : binding.getPriority());
            item.put("unbindEffectiveAt", binding == null ? null : binding.getUnbindEffectiveAt());
            data.add(item);
        }
        return Result.ok(data);
    }

    /** 凭绑定码申请绑定老人 */
    @PostMapping("/elders/bind-by-code")
    public Result<Map<String, Object>> bindByCode(@RequestBody Map<String, Object> body) {
        String code = body.get("bindCode") == null ? "" : String.valueOf(body.get("bindCode")).trim();
        if (code.length() > MAX_BIND_CODE_LENGTH) {
            return Result.fail("绑定码格式不正确");
        }
        String relation = body.get("relation") == null ? "家属" : String.valueOf(body.get("relation"));
        BindOutcome outcome = familyElderService.bindByCode(UserContext.getUserId(), code, relation);

        if (outcome.elderId() != null) {
            auditLogService.record("family.bind." + outcome.status().toLowerCase(),
                    "elder", outcome.elderId(), outcome.message(), outcome.elderId());
        }
        if ("PENDING".equals(outcome.status())) {
            notifyPrimary(outcome);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", outcome.status());
        data.put("message", outcome.message());
        data.put("elderId", outcome.elderId());
        data.put("elderName", outcome.elderName());
        // 无效绑定码属于错误；其余状态（待确认/已绑定/已撤销）都返回成功，由前端按 status 提示
        return "INVALID".equals(outcome.status()) ? Result.fail(outcome.message()) : Result.ok(data);
    }

    /** 老人当前的主联系人（用于确认绑定申请与紧急联系） */
    @GetMapping("/elders/{elderId}/members")
    public Result<List<Map<String, Object>>> members(@PathVariable Long elderId) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("无权查看该老人的家庭成员");
        }
        return Result.ok(familyElderService.memberViews(elderId));
    }

    /**
     * 老人档案编辑：联系电话、家庭住址与住址经纬度。
     * <p>
     * 只更新请求里出现的字段，避免前端漏传把已有信息覆盖成空；
     * 只读成员不可修改，全部改动写审计。
     */
    @PutMapping("/elders/{elderId}/profile")
    public Result<Map<String, Object>> updateProfile(@PathVariable Long elderId,
                                                     @RequestBody Map<String, Object> body) {
        Long userId = UserContext.getUserId();
        if (!familyElderService.elderIdsOf(userId).contains(elderId)) {
            auditLogService.record("elder.profile.update.denied", "elder", elderId,
                    "越权修改未绑定老人档案", elderId);
            return Result.fail("只能修改自己绑定老人的档案");
        }
        if (!familyElderService.canWrite(userId, elderId)) {
            return Result.fail("只读成员不能修改老人档案，请联系主联系人操作");
        }
        if (elderService.getById(elderId) == null) {
            return Result.fail("老人档案不存在");
        }

        Elder update = new Elder();
        update.setId(elderId);
        Map<String, Object> changes = new LinkedHashMap<>();
        if (body.get("phone") != null) {
            String phone = text(body.get("phone"));
            if (phone != null && !phone.isBlank() && !phone.matches("[+\\-0-9]{6,20}")) {
                return Result.fail("联系电话格式不正确，请输入 6~20 位数字");
            }
            update.setPhone(phone);
            changes.put("phone", phone);
        }
        if (body.get("homeAddress") != null) {
            String address = text(body.get("homeAddress"));
            if (address != null && address.length() > 200) {
                return Result.fail("家庭住址不能超过 200 字");
            }
            update.setHomeAddress(address);
            changes.put("homeAddress", address);
        }
        if (body.containsKey("homeLng")) {
            BigDecimal lng = decimal(body.get("homeLng"));
            if (lng == null || lng.abs().compareTo(BigDecimal.valueOf(180)) > 0) {
                return Result.fail("经度应在 -180~180 之间");
            }
            update.setHomeLng(lng);
            changes.put("homeLng", lng);
        }
        if (body.containsKey("homeLat")) {
            BigDecimal lat = decimal(body.get("homeLat"));
            if (lat == null || lat.abs().compareTo(BigDecimal.valueOf(90)) > 0) {
                return Result.fail("纬度应在 -90~90 之间");
            }
            update.setHomeLat(lat);
            changes.put("homeLat", lat);
        }
        if (changes.isEmpty()) {
            return Result.fail("没有需要修改的内容");
        }
        elderService.updateById(update);
        auditLogService.record("elder.profile.update", "elder", elderId,
                "修改老人档案：" + String.join("、", changes.keySet()), elderId);

        Elder latest = elderService.getById(elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("name", latest == null ? null : latest.getName());
        data.put("phone", latest == null ? null : latest.getPhone());
        data.put("homeAddress", latest == null ? null : latest.getHomeAddress());
        data.put("homeLng", latest == null ? null : latest.getHomeLng());
        data.put("homeLat", latest == null ? null : latest.getHomeLat());
        data.put("changed", changes.keySet());
        return Result.ok(data);
    }

    /** 待主联系人确认的绑定申请 */
    @GetMapping("/elders/{elderId}/pending")
    public Result<List<Map<String, Object>>> pending(@PathVariable Long elderId) {
        if (!familyElderService.isPrimary(UserContext.getUserId(), elderId)) {
            return Result.fail("仅主联系人可查看待确认申请");
        }
        return Result.ok(familyElderService.pendingViews(elderId));
    }

    /** 主联系人审批通过 */
    @PostMapping("/elders/{elderId}/pending/{userId}/approve")
    public Result<Void> approve(@PathVariable Long elderId, @PathVariable Long userId) {
        if (!familyElderService.approve(UserContext.getUserId(), elderId, userId)) {
            return Result.fail("审批失败：仅主联系人可确认，且申请需处于待确认状态");
        }
        auditLogService.record("family.binding.approve", "elder", elderId,
                "主联系人确认了家属 " + userId + " 的绑定申请", elderId);
        pushToUser(userId, "family-member", "绑定申请已通过，现在可以查看老人数据");
        return Result.ok();
    }

    /** 主联系人驳回申请 */
    @DeleteMapping("/elders/{elderId}/pending/{userId}")
    public Result<Void> reject(@PathVariable Long elderId, @PathVariable Long userId) {
        if (!familyElderService.reject(UserContext.getUserId(), elderId, userId)) {
            return Result.fail("驳回失败：仅主联系人可操作");
        }
        auditLogService.record("family.binding.reject", "elder", elderId,
                "主联系人驳回了家属 " + userId + " 的绑定申请", elderId);
        return Result.ok();
    }

    /** 主联系人调整成员角色、紧急联系人优先级与值班状态 */
    @PutMapping("/elders/{elderId}/members/{userId}")
    public Result<Void> updateMember(@PathVariable Long elderId, @PathVariable Long userId,
                                     @RequestBody Map<String, Object> body) {
        String role = body.get("role") == null ? null : String.valueOf(body.get("role"));
        Integer priority = toInt(body.get("priority"));
        Boolean onDuty = body.get("onDuty") == null ? null : Boolean.valueOf(String.valueOf(body.get("onDuty")));
        if (!familyElderService.updateMember(UserContext.getUserId(), elderId, userId, role, priority, onDuty)) {
            return Result.fail("设置失败：仅主联系人可调整成员");
        }
        auditLogService.record("family.member.update", "elder", elderId,
                "调整成员 " + userId + " 的角色/优先级/值班", elderId);
        return Result.ok();
    }

    /** 主联系人把成员移出家庭组 */
    @DeleteMapping("/elders/{elderId}/members/{userId}")
    public Result<Void> removeMember(@PathVariable Long elderId, @PathVariable Long userId) {
        if (!familyElderService.removeMember(UserContext.getUserId(), elderId, userId)) {
            return Result.fail("移除失败：仅主联系人可移除其他成员");
        }
        auditLogService.record("family.member.remove", "elder", elderId,
                "主联系人移除了成员 " + userId, elderId);
        return Result.ok();
    }

    /** 转让主联系人 */
    @PostMapping("/elders/{elderId}/transfer-primary")
    public Result<Void> transferPrimary(@PathVariable Long elderId, @RequestBody Map<String, Object> body) {
        Long target = toLong(body.get("userId"));
        if (target == null || !familyElderService.transferPrimary(UserContext.getUserId(), elderId, target)) {
            return Result.fail("转让失败：仅主联系人可转让给生效中的成员");
        }
        auditLogService.record("family.primary.transfer", "elder", elderId,
                "主联系人转让给家属 " + target, elderId);
        return Result.ok();
    }

    /** 申请解绑：进入 24 小时冷静期，期间可撤销 */
    @PostMapping("/elders/{elderId}/unbind-request")
    public Result<Void> requestUnbind(@PathVariable Long elderId) {
        if (!familyElderService.requestUnbind(UserContext.getUserId(), elderId)) {
            return Result.fail("无法解绑：主联系人需先把主联系人转给其他成员");
        }
        auditLogService.record("family.unbind.request", "elder", elderId,
                "申请解绑，进入 24 小时冷静期", elderId);
        return Result.ok();
    }

    /** 撤销解绑申请 */
    @DeleteMapping("/elders/{elderId}/unbind-request")
    public Result<Void> cancelUnbind(@PathVariable Long elderId) {
        if (!familyElderService.cancelUnbind(UserContext.getUserId(), elderId)) {
            return Result.fail("当前没有可撤销的解绑申请");
        }
        auditLogService.record("family.unbind.cancel", "elder", elderId,
                "撤销了解绑申请", elderId);
        return Result.ok();
    }

    /** 主联系人查看老人绑定码，用于邀请其他家属 */
    @GetMapping("/elders/{elderId}/bind-code")
    public Result<Map<String, Object>> bindCode(@PathVariable Long elderId) {
        if (!familyElderService.isPrimary(UserContext.getUserId(), elderId)) {
            return Result.fail("仅主联系人可查看绑定码");
        }
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return Result.fail("老人不存在");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("elderName", elder.getName());
        data.put("bindCode", elder.getBindCode());
        return Result.ok(data);
    }

    /** 待我确认的申请总数，供消息中心提示 */
    @GetMapping("/elders/pending-count")
    public Result<Map<String, Object>> pendingCount() {
        int total = 0;
        for (Long elderId : familyElderService.elderIdsOf(UserContext.getUserId())) {
            if (familyElderService.isPrimary(UserContext.getUserId(), elderId)) {
                total += familyElderService.pendingViews(elderId).size();
            }
        }
        return Result.ok(Map.of("count", total));
    }

    /**
     * 家属端上下文聚合：右侧上下文栏与顶栏一次取齐计划 / 呼救 / 漏服 / 待审批，
     * 把原来 4 个并行轮询请求合并成 1 个，减少弱网下的抖动。
     * 只返回当前家属绑定范围内的数据，elderId 越权时直接拒绝。
     */
    @GetMapping("/context")
    public Result<Map<String, Object>> context(@RequestParam(required = false) Long elderId) {
        List<Long> boundIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderId != null && !boundIds.contains(elderId)) {
            return Result.fail("无权查看该老人的数据");
        }
        List<Long> scopeIds = elderId == null ? boundIds : List.of(elderId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        if (scopeIds.isEmpty()) {
            data.put("plans", List.of());
            data.put("sosCount", 0);
            data.put("severeCount", 0);
            data.put("pendingCount", 0);
            return Result.ok(data);
        }

        List<MedicationPlan> plans = scopeIds.size() == 1
                ? medicationPlanService.listByElderId(scopeIds.get(0))
                : medicationPlanService.listByElderIds(scopeIds);
        data.put("plans", plans.stream()
                .filter(plan -> Integer.valueOf(1).equals(plan.getStatus()))
                .toList());

        long sos = emergencyEventService.count(Wrappers.<EmergencyEvent>lambdaQuery()
                .in(EmergencyEvent::getElderId, scopeIds)
                .eq(EmergencyEvent::getStatus, 0));
        data.put("sosCount", sos);

        long severe = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, scopeIds)
                .eq(VoiceRecord::getStatus, 7));
        data.put("severeCount", severe);

        int pending = 0;
        for (Long id : scopeIds) {
            if (familyElderService.isPrimary(UserContext.getUserId(), id)) {
                pending += familyElderService.pendingViews(id).size();
            }
        }
        data.put("pendingCount", pending);
        return Result.ok(data);
    }

    /** 通知该老人的主联系人：有新的家属申请加入 */
    private void notifyPrimary(BindOutcome outcome) {
        List<Long> primaries = familyElderService.contactUserIds(outcome.elderId(), 1);
        String content = "有家属凭绑定码申请查看「" + outcome.elderName() + "」的数据，请确认是否同意。";
        for (Long primaryId : primaries) {
            notificationService.notifyUsers(List.of(primaryId), outcome.elderId(),
                    NotificationService.SEVERITY_WARNING,
                    "family-bind:" + outcome.elderId() + ":" + System.currentTimeMillis(),
                    "新的家属绑定申请", content);
            pushToUser(primaryId, "family-bind", content);
        }
    }

    private void pushToUser(Long userId, String type, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("message", message);
        eventStreamService.publishToUsers(List.of(userId), "family", payload);
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer toInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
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
