package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.FamilyCommunityOrderConfirmRequest;
import com.example.ylysh.dto.request.FamilyCommunityOrderConfirmVisitRequest;
import com.example.ylysh.dto.request.FamilyCommunityOrderRateOrderRequest;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.CommunityWorkOrderEvent;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityWorkOrderEventService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 家属端社区关怀：查看社区为绑定老人创建的关怀工单、处置进度，并对已完成工单进行回访确认。
 * 所有数据按家属绑定关系隔离，只能访问自己绑定老人的工单。
 */
@RestController
@RequestMapping("/api/family/community-orders")
@RequiredArgsConstructor
public class FamilyCommunityOrderController {

    private final CommunityWorkOrderService communityWorkOrderService;
    private final CommunityWorkOrderEventService eventService;
    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final AuditLogService auditLogService;
    private final JdbcTemplate jdbcTemplate;

    /** 绑定老人的社区工单列表（只读） */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(defaultValue = "30") int limit) {
        return Result.ok(communityWorkOrderService.listForFamily(
                familyElderService.elderIdsOf(UserContext.getUserId()), limit));
    }

    /** 工单处理时间线，用于家属端查看社区处置全过程 */
    @GetMapping("/{id}/timeline")
    public Result<List<CommunityWorkOrderEvent>> timeline(@PathVariable Long id) {
        CommunityWorkOrder order = accessibleOrder(id);
        if (order == null) {
            return Result.fail("无权查看该工单");
        }
        return Result.ok(eventService.timeline(id));
    }

    /** 回访确认：1-确认已收到处置，2-有异议 */
    @PostMapping("/{id}/confirm")
    public Result<Void> confirm(@PathVariable Long id, @RequestBody(required = false) @Valid FamilyCommunityOrderConfirmRequest body) {
        CommunityWorkOrder order = accessibleOrder(id);
        if (order == null) {
            return Result.fail("无权操作该工单");
        }
        int confirmStatus = body != null && Integer.valueOf(2).equals(body.confirmStatus()) ? 2 : 1;
        String remark = body == null ? null : body.remark();
        if (confirmStatus == 2 && (remark == null || remark.isBlank())) {
            return Result.fail("请填写异议说明，便于社区跟进");
        }
        FamilyUser user = familyUserService.getById(UserContext.getUserId());
        String familyName = user == null ? "家属"
                : (user.getNickname() == null || user.getNickname().isBlank() ? user.getUsername() : user.getNickname());
        boolean ok = communityWorkOrderService.confirm(id, UserContext.getUserId(), familyName, confirmStatus, remark);
        if (!ok) {
            return Result.fail("确认失败：仅已完成的工单可确认");
        }
        auditLogService.record("family.order.confirm", "community_work_order", id,
                "家属" + (confirmStatus == 1 ? "确认" : "提出异议") + "：" + order.getOrderNo()
                        + (remark == null ? "" : "｜" + remark), order.getElderId());
        return Result.ok();
    }

    /** 上门走访任务：家属只能看到绑定老人的服务安排与确认状态 */
    @GetMapping("/visits")
    public Result<List<Map<String, Object>>> visits() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            return Result.ok(List.of());
        }
        String placeholders = String.join(",", Collections.nCopies(elderIds.size(), "?"));
        return Result.ok(jdbcTemplate.queryForList("""
                SELECT id, elder_id AS elderId, elder_name AS elderName, title, service_items AS serviceItems,
                       scheduled_date AS scheduledDate, time_slot AS timeSlot, assignee_name AS assigneeName,
                       status, checkin_time AS checkinTime, finish_time AS finishTime, finish_note AS finishNote,
                       family_confirm AS familyConfirm, family_rating AS familyRating, family_comment AS familyComment
                FROM elder_visit_task WHERE elder_id IN (%s) ORDER BY scheduled_date DESC, id DESC LIMIT 50
                """.formatted(placeholders), elderIds.toArray()));
    }

    /** 家属确认上门服务：1-已确认，2-有异议；可同时提交评分与评价 */
    @PostMapping("/visits/{id}/confirm")
    public Result<Void> confirmVisit(@PathVariable Long id, @RequestBody(required = false) @Valid FamilyCommunityOrderConfirmVisitRequest body) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            return Result.fail("暂无绑定老人");
        }
        String placeholders = String.join(",", Collections.nCopies(elderIds.size(), "?"));
        List<Object> args = new java.util.ArrayList<>(elderIds);
        args.add(id);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, status FROM elder_visit_task WHERE elder_id IN (" + placeholders + ") AND id = ?",
                args.toArray());
        if (rows.isEmpty()) {
            return Result.fail("无权操作该走访任务");
        }
        if (!Integer.valueOf(2).equals(rows.get(0).get("status"))) {
            return Result.fail("走访完成后才能确认");
        }
        int confirm = body != null && Integer.valueOf(2).equals(body.confirmStatus()) ? 2 : 1;
        Integer rating = body == null ? null : body.rating();
        String comment = body == null ? null : body.comment();
        jdbcTemplate.update("""
                        UPDATE elder_visit_task SET family_confirm = ?, family_rating = COALESCE(?, family_rating),
                        family_comment = COALESCE(?, family_comment) WHERE id = ?
                        """,
                confirm, rating, comment, id);
        auditLogService.record("family.visit.confirm", "elder_visit_task", id,
                "家属" + (confirm == 1 ? "确认" : "提出异议") + "上门服务"
                        + (rating == null ? "" : "，评分 " + rating));
        return Result.ok();
    }

    /** 家属对已完成工单评分：同一工单重复提交时覆盖为最新一次 */
    @PostMapping("/{id}/rating")
    public Result<Void> rateOrder(@PathVariable Long id,
                                  @Valid @RequestBody FamilyCommunityOrderRateOrderRequest body) {
        CommunityWorkOrder order = accessibleOrder(id);
        if (order == null) {
            return Result.fail("无权评价该工单");
        }
        Integer rating = body.rating();
        if (rating == null || rating < 1 || rating > 5) {
            return Result.fail("评分需在 1-5 星之间");
        }
        String comment = body.comment();
        String community = jdbcTemplate.queryForObject(
                "SELECT community FROM elder WHERE id = ?", String.class, order.getElderId());
        jdbcTemplate.update("""
                        INSERT INTO order_followup (order_id, elder_id, community, rating, comment, family_user_id, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        ON DUPLICATE KEY UPDATE rating = VALUES(rating), comment = VALUES(comment),
                        family_user_id = VALUES(family_user_id), created_at = VALUES(created_at)
                        """,
                id, order.getElderId(), community, rating, comment, UserContext.getUserId(), LocalDateTime.now());
        auditLogService.record("family.order.rating", "community_work_order", id,
                "家属评分 " + rating + " 星" + (comment == null ? "" : "｜" + comment), order.getElderId());
        return Result.ok();
    }

    private Integer intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private CommunityWorkOrder accessibleOrder(Long id) {
        CommunityWorkOrder order = id == null ? null : communityWorkOrderService.getById(id);
        if (order == null || order.getElderId() == null) {
            return null;
        }
        return familyElderService.elderIdsOf(UserContext.getUserId()).contains(order.getElderId())
                ? order : null;
    }
}
