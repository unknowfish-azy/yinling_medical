package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.CommunityWorkOrderEvent;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.mapper.CommunityWorkOrderMapper;
import com.example.ylysh.mapper.CommunityWorkOrderSeqMapper;
import com.example.ylysh.service.CommunityNotificationService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.CommunityWorkOrderEventService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EventStreamService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 社区工单实现：建单即派单，SLA 按风险等级自动计算，超时后自动升级重派。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommunityWorkOrderServiceImpl extends ServiceImpl<CommunityWorkOrderMapper, CommunityWorkOrder>
        implements CommunityWorkOrderService {

    /**
     * 列表筛选用查询态：1 小时内临期且尚未超时。
     * 不是工单状态，绝不落库，因此用 QUERY_ 前缀与 STATUS_ 区分开。
     */
    private static final int QUERY_DUE_SOON = 4;

    /** 超时重派后的二次处理时限（分钟） */
    private static final int REDISPATCH_MINUTES = 30;

    /**
     * 自动升级重派的最大层级：normal → street → emergency。
     * <p>
     * P0-3：巡检每 60 秒跑一次，原实现只要工单仍未完成就会每 30 分钟重派一次并给全社区发消息，
     * 单张工单一天可产生上百条重复站内信。到达 emergency 后不再自动重派，交由人工介入。
     */
    private static final String ESCALATE_NORMAL = "normal";
    private static final String ESCALATE_STREET = "street";
    private static final String ESCALATE_EMERGENCY = "emergency";

    private static final DateTimeFormatter DAY_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;

    private final CommunityUserService communityUserService;
    private final ElderService elderService;
    private final EventStreamService eventStreamService;
    private final CommunityWorkOrderEventService eventService;
    private final CommunityNotificationService notificationService;
    private final CommunityWorkOrderSeqMapper seqMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CommunityWorkOrder createOrder(Long elderId, String elderName, String elderPhone,
                                          String source, String title, String content, String riskLevel) {
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setOrderNo(nextOrderNo());
        order.setElderId(elderId);
        order.setElderName(elderName);
        order.setElderPhone(elderPhone);
        order.setSource(source == null ? "manual" : source);
        order.setTitle(title);
        order.setContent(content);
        String risk = normalizeRisk(riskLevel);
        order.setRiskLevel(risk);

        int sla = slaMinutes(risk);
        LocalDateTime now = LocalDateTime.now();
        order.setSlaMinutes(sla);
        order.setCreateTime(now);
        order.setDeadline(now.plusMinutes(sla));
        order.setStatus(CommunityWorkOrder.STATUS_PENDING);

        CommunityUser assignee = pickAssignee(order.getSource(), null, communityOf(elderId));
        if (assignee != null) {
            fillAssignee(order, assignee);
        }
        save(order);
        eventService.record(order.getId(), "created", "工单创建", null, "系统", "system",
                "来源：" + sourceLabel(order.getSource()) + "，SLA " + order.getSlaMinutes() + " 分钟");
        log.info("社区工单已创建并派单：{}，老人={}，处理人={}", order.getOrderNo(), elderName,
                assignee == null ? "待抢单" : assignee.getRealName());
        notifyCommunity(order, "created");
        return order;
    }

    @Override
    public List<Map<String, Object>> listVo(Integer status, boolean onlyMine, Long viewerId,
                                            List<Long> elderIds) {
        if (elderIds == null || elderIds.isEmpty()) {
            return List.of();
        }
        LocalDateTime now = LocalDateTime.now();
        boolean dueSoon = status != null && status == QUERY_DUE_SOON;
        List<CommunityWorkOrder> orders = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getElderId, elderIds)
                .eq(status != null && !dueSoon && status != CommunityWorkOrder.STATUS_OVERDUE, CommunityWorkOrder::getStatus, status)
                .ne(status != null && (status == CommunityWorkOrder.STATUS_OVERDUE || dueSoon),
                        CommunityWorkOrder::getStatus, CommunityWorkOrder.STATUS_DONE)
                // P0-5：筛选口径与看板分项一致——超时 = 状态已超时或已过 SLA；待接单/处理中不含已超时
                .and(status != null && status == CommunityWorkOrder.STATUS_OVERDUE, w -> w
                        .eq(CommunityWorkOrder::getStatus, CommunityWorkOrder.STATUS_OVERDUE)
                        .or().lt(CommunityWorkOrder::getDeadline, now))
                .and(status != null && (status == CommunityWorkOrder.STATUS_PENDING
                        || status == CommunityWorkOrder.STATUS_PROCESSING), w -> w
                        .isNull(CommunityWorkOrder::getDeadline)
                        .or().ge(CommunityWorkOrder::getDeadline, now))
                // 临期：尚未超时但 1 小时内到期，与今日工作台「1 小时内临期」口径一致
                .gt(dueSoon, CommunityWorkOrder::getDeadline, now)
                .le(dueSoon, CommunityWorkOrder::getDeadline, now.plusHours(1))
                .eq(onlyMine && viewerId != null, CommunityWorkOrder::getAssigneeId, viewerId)
                .orderByDesc(CommunityWorkOrder::getCreateTime)
                .last("LIMIT 300"));
        List<Map<String, Object>> data = new ArrayList<>(orders.size());
        boolean viewerAdmin = isAdminUser(viewerId);
        for (CommunityWorkOrder order : orders) {
            data.add(toVo(order, viewerId, viewerAdmin, now));
        }
        return data;
    }

    @Override
    public Map<String, Object> pageOrders(Integer status, boolean onlyMine, Long viewerId, List<Long> elderIds,
                                          String keyword, String source, String from, String to,
                                          int page, int size) {
        Map<String, Object> result = new LinkedHashMap<>();
        int current = Math.max(page, 1);
        int pageSize = Math.min(Math.max(size, 1), 100);
        result.put("page", current);
        result.put("size", pageSize);
        if (elderIds == null || elderIds.isEmpty()) {
            result.put("records", List.of());
            result.put("total", 0);
            result.put("pages", 0);
            return result;
        }
        LocalDateTime fromTime = parseDayStart(from);
        LocalDateTime toTime = parseDayStart(to);
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        String trimmedSource = source == null ? "" : source.trim();

        Page<CommunityWorkOrder> query = new Page<>(current, pageSize);
        LocalDateTime queryNow = LocalDateTime.now();
        boolean dueSoon = status != null && status == QUERY_DUE_SOON;
        Page<CommunityWorkOrder> pageData = page(query, Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getElderId, elderIds)
                .eq(status != null && !dueSoon && status != CommunityWorkOrder.STATUS_OVERDUE, CommunityWorkOrder::getStatus, status)
                .ne(status != null && (status == CommunityWorkOrder.STATUS_OVERDUE || dueSoon),
                        CommunityWorkOrder::getStatus, CommunityWorkOrder.STATUS_DONE)
                // P0-5：与列表、看板共用同一套互斥口径
                .and(status != null && status == CommunityWorkOrder.STATUS_OVERDUE, w -> w
                        .eq(CommunityWorkOrder::getStatus, CommunityWorkOrder.STATUS_OVERDUE)
                        .or().lt(CommunityWorkOrder::getDeadline, queryNow))
                .and(status != null && (status == CommunityWorkOrder.STATUS_PENDING
                        || status == CommunityWorkOrder.STATUS_PROCESSING), w -> w
                        .isNull(CommunityWorkOrder::getDeadline)
                        .or().ge(CommunityWorkOrder::getDeadline, queryNow))
                .gt(dueSoon, CommunityWorkOrder::getDeadline, queryNow)
                .le(dueSoon, CommunityWorkOrder::getDeadline, queryNow.plusHours(1))
                .eq(onlyMine && viewerId != null, CommunityWorkOrder::getAssigneeId, viewerId)
                .eq(!trimmedSource.isEmpty(), CommunityWorkOrder::getSource, trimmedSource)
                .ge(fromTime != null, CommunityWorkOrder::getCreateTime, fromTime)
                .lt(toTime != null, CommunityWorkOrder::getCreateTime,
                        toTime == null ? null : toTime.plusDays(1))
                .and(!trimmedKeyword.isEmpty(), wrapper -> wrapper
                        .like(CommunityWorkOrder::getOrderNo, trimmedKeyword)
                        .or().like(CommunityWorkOrder::getElderName, trimmedKeyword)
                        .or().like(CommunityWorkOrder::getTitle, trimmedKeyword))
                .orderByDesc(CommunityWorkOrder::getCreateTime)
                .orderByDesc(CommunityWorkOrder::getId));

        List<CommunityWorkOrder> records = pageData.getRecords();
        List<Long> orderIds = records.stream().map(CommunityWorkOrder::getId).collect(Collectors.toList());
        Map<Long, CommunityWorkOrderEvent> latestEvents = eventService.latestByOrderIds(orderIds).stream()
                .collect(Collectors.toMap(CommunityWorkOrderEvent::getOrderId, event -> event, (a, b) -> b));
        LocalDateTime now = LocalDateTime.now();
        boolean viewerAdmin = isAdminUser(viewerId);
        List<Map<String, Object>> data = new ArrayList<>(records.size());
        for (CommunityWorkOrder order : records) {
            Map<String, Object> vo = toVo(order, viewerId, viewerAdmin, now);
            CommunityWorkOrderEvent latest = latestEvents.get(order.getId());
            if (latest != null) {
                vo.put("latestAction", latest.getActionLabel());
                vo.put("latestRemark", latest.getRemark());
                vo.put("latestTime", latest.getCreatedAt());
            }
            data.add(vo);
        }
        result.put("records", data);
        result.put("total", pageData.getTotal());
        result.put("pages", pageData.getPages());
        return result;
    }

    @Override
    public List<Map<String, Object>> listForFamily(List<Long> elderIds, int limit) {
        if (elderIds == null || elderIds.isEmpty()) {
            return List.of();
        }
        int size = Math.min(Math.max(limit, 1), 200);
        List<CommunityWorkOrder> orders = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getElderId, elderIds)
                .orderByDesc(CommunityWorkOrder::getCreateTime)
                .last("LIMIT " + size));
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> data = new ArrayList<>(orders.size());
        for (CommunityWorkOrder order : orders) {
            Map<String, Object> vo = toVo(order, null, false, now);
            // 家属端只读，不暴露任何社区操作能力
            vo.put("canAccept", false);
            vo.put("canFinish", false);
            vo.put("canEscalate", false);
            vo.put("canConfirm", Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus())
                    && Integer.valueOf(0).equals(order.getConfirmStatus()));
            data.add(vo);
        }
        return data;
    }

    @Override
    public boolean escalate(Long id, Long operatorId, String level, String reason, boolean visitRequired) {
        CommunityWorkOrder order = getById(id);
        if (order == null || Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus())) {
            return false;
        }
        // 与本社区其他处置动作同一口径：未派单、当前处理人、社区管理员才可升级
        if (!canOperate(order, operatorId)) {
            return false;
        }
        String escalateLevel = switch (level == null ? "" : level) {
            case "street" -> "street";
            case "emergency" -> "emergency";
            default -> "street";
        };
        CommunityUser operator = operatorId == null ? null : communityUserService.getById(operatorId);
        CommunityWorkOrder patch = new CommunityWorkOrder();
        patch.setEscalateLevel(escalateLevel);
        patch.setEscalateReason(reason == null || reason.isBlank() ? "工单需升级协同处置" : reason.trim());
        patch.setEscalateTime(LocalDateTime.now());
        patch.setEscalateBy(operatorId);
        patch.setVisitRequired(visitRequired ? 1 : 0);
        boolean ok = updateIfUnchanged(order, patch);
        if (ok) {
            CommunityWorkOrder fresh = getById(id);
            if (fresh != null) {
                order = fresh;
            }
            eventService.record(order.getId(), "escalated", "升级上报", operatorId,
                    operator == null ? "社区工作人员" : operator.getRealName(),
                    operator == null ? "system" : operator.getRole(),
                    (visitRequired ? "需上门｜" : "") + "升级至" + escalateLabel(escalateLevel)
                            + "：" + order.getEscalateReason());
            notifyCommunity(order, "escalated");
        }
        return ok;
    }

    @Override
    public boolean confirm(Long id, Long familyUserId, String familyName, int confirmStatus, String remark) {
        if (familyUserId == null) {
            return false;
        }
        return applyConfirm(id, familyUserId, familyName, "family", confirmStatus, remark);
    }

    @Override
    public boolean confirmByStaff(Long id, Long staffId, String staffName, String role,
                                  int confirmStatus, String remark) {
        if (staffId == null) {
            return false;
        }
        // 代登记沿用与完成/转派一致的归属校验，避免任意同事改写他人闭环记录
        CommunityWorkOrder order = getById(id);
        if (order == null || !canOperate(order, staffId)) {
            return false;
        }
        return applyConfirm(id, staffId, staffName, role == null ? "grid" : role, confirmStatus, remark);
    }

    /**
     * 回访确认的唯一实现：家属自证与社区代登记走同一条路径，
     * 只在事件流里用 role 区分来源，避免两套逻辑各写一遍确认时间与通知。
     */
    private boolean applyConfirm(Long id, Long operatorId, String operatorName, String role,
                                 int confirmStatus, String remark) {
        CommunityWorkOrder order = getById(id);
        if (order == null || !Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus())) {
            return false;
        }
        if (confirmStatus != CommunityWorkOrder.CONFIRM_STATUS_CONFIRMED
                && confirmStatus != CommunityWorkOrder.CONFIRM_STATUS_DISPUTED) {
            return false;
        }
        CommunityWorkOrder patch = new CommunityWorkOrder();
        patch.setConfirmStatus(confirmStatus);
        patch.setConfirmRemark(remark == null ? null : remark.trim());
        patch.setConfirmTime(LocalDateTime.now());
        patch.setConfirmBy(operatorId);
        boolean ok = updateIfUnchanged(order, patch);
        if (ok) {
            String fallbackName = "family".equals(role) ? "家属" : "社区人员";
            String content = confirmStatus == CommunityWorkOrder.CONFIRM_STATUS_CONFIRMED
                    ? ("family".equals(role) ? "家属确认" : "社区代登记：家属已确认")
                    : ("family".equals(role) ? "家属提出异议" : "社区代登记：家属提出异议");
            eventService.record(order.getId(), "confirmed", content,
                    operatorId, operatorName == null ? fallbackName : operatorName, role,
                    remark == null || remark.isBlank() ? null : remark.trim());
            notifyCommunity(order, "confirmed");
        }
        return ok;
    }

    @Override
    public boolean accept(Long id, Long userId) {
        CommunityWorkOrder order = getById(id);
        if (order == null || Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus())) {
            return false;
        }
        if (!canOperate(order, userId)) {
            return false;
        }
        CommunityUser user = communityUserService.getById(userId);
        if (user == null) {
            return false;
        }
        CommunityWorkOrder.assertCanTransit(order.getStatus(), CommunityWorkOrder.STATUS_PROCESSING);
        CommunityWorkOrder patch = new CommunityWorkOrder();
        patch.setStatus(CommunityWorkOrder.STATUS_PROCESSING);
        if (order.getAcceptTime() == null) {
            patch.setAcceptTime(LocalDateTime.now());
        }
        patch.setAssigneeId(user.getId());
        patch.setAssigneeName(user.getRealName());
        patch.setAssigneeRole(user.getRole());
        // 两个网格员同时接单时只有第一个能成功；后到者 updatedAt 已变，条件更新落空
        boolean ok = updateIfUnchanged(order, patch);
        if (ok) {
            CommunityWorkOrder fresh = getById(id);
            if (fresh != null) {
                order = fresh;
            }
            eventService.record(order.getId(), "accepted", "工单接单", user.getId(), user.getRealName(),
                    user.getRole(), "已接单，开始跟进");
            notifyCommunity(order, "accepted");
        }
        return ok;
    }

    @Override
    public boolean finish(Long id, Long userId, String remark) {
        CommunityWorkOrder order = getById(id);
        if (order == null || Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus())) {
            return false;
        }
        if (!canOperate(order, userId)) {
            return false;
        }
        CommunityUser user = communityUserService.getById(userId);
        LocalDateTime now = LocalDateTime.now();
        CommunityWorkOrder.assertCanTransit(order.getStatus(), CommunityWorkOrder.STATUS_DONE);
        CommunityWorkOrder patch = new CommunityWorkOrder();
        patch.setStatus(CommunityWorkOrder.STATUS_DONE);
        patch.setFinishTime(now);
        patch.setFinishRemark(remark == null || remark.isBlank() ? "已联系老人并确认情况" : remark.trim());
        if (order.getAcceptTime() == null) {
            patch.setAcceptTime(now);
        }
        if (order.getAssigneeId() == null && user != null) {
            patch.setAssigneeId(user.getId());
            patch.setAssigneeName(user.getRealName());
            patch.setAssigneeRole(user.getRole());
        }
        // 只写本次变更字段：整实体回写会把别人刚转派/刚填的完成时间冲掉
        boolean ok = updateIfUnchanged(order, patch);
        if (ok) {
            CommunityWorkOrder fresh = getById(id);
            if (fresh != null) {
                order = fresh;
            }
            eventService.record(order.getId(), "finished", "处置完成",
                    user == null ? null : user.getId(), user == null ? null : user.getRealName(),
                    user == null ? "system" : user.getRole(), order.getFinishRemark());
            notifyCommunity(order, "finished");
        }
        return ok;
    }

    @Override
    public boolean transfer(Long id, Long operatorId, Long targetUserId) {
        CommunityWorkOrder order = getById(id);
        if (order == null || Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus())) {
            return false;
        }
        if (!canOperate(order, operatorId)) {
            return false;
        }
        CommunityUser target = targetUserId == null ? null : communityUserService.getById(targetUserId);
        if (target == null || !Integer.valueOf(1).equals(target.getStatus())) {
            return false;
        }
        String community = communityOf(order.getElderId());
        if (community == null || community.isBlank()
                || target.getCommunity() == null || !community.equals(target.getCommunity())) {
            return false;
        }
        // 转派给当前处理人时直接视为成功，避免无意义的重写
        if (targetUserId.equals(order.getAssigneeId())) {
            return true;
        }
        CommunityWorkOrder patch = new CommunityWorkOrder();
        patch.setAssigneeId(target.getId());
        patch.setAssigneeName(target.getRealName());
        patch.setAssigneeRole(target.getRole());
        // 已完成排除在外；已超时工单保留超时标记，由巡检继续跟进
        if (!Integer.valueOf(CommunityWorkOrder.STATUS_OVERDUE).equals(order.getStatus())) {
            int nextStatus = order.getAcceptTime() == null
                    ? CommunityWorkOrder.STATUS_PENDING : CommunityWorkOrder.STATUS_PROCESSING;
            CommunityWorkOrder.assertCanTransit(order.getStatus(), nextStatus);
            patch.setStatus(nextStatus);
        }
        boolean ok = updateIfUnchanged(order, patch);
        if (ok) {
            CommunityWorkOrder fresh = getById(id);
            if (fresh != null) {
                order = fresh;
            }
            CommunityUser operator = communityUserService.getById(operatorId);
            eventService.record(order.getId(), "transferred", "工单转派", operatorId,
                    operator == null ? null : operator.getRealName(),
                    operator == null ? "system" : operator.getRole(),
                    "转派给 " + target.getRealName() + "（" + ("doctor".equals(target.getRole()) ? "社区医生" : "网格员") + "）");
            log.info("工单 {} 已转派给 {}（{}）", order.getOrderNo(), target.getRealName(), target.getRole());
            notifyCommunity(order, "transferred");
        }
        return ok;
    }

    @Override
    public int reassignUnfinished(Long fromUserId, Long toUserId) {
        if (fromUserId == null || toUserId == null) {
            return 0;
        }
        CommunityUser target = communityUserService.getById(toUserId);
        if (target == null || !Integer.valueOf(1).equals(target.getStatus())) {
            return 0;
        }
        List<CommunityWorkOrder> orders = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .eq(CommunityWorkOrder::getAssigneeId, fromUserId)
                .in(CommunityWorkOrder::getStatus, CommunityWorkOrder.STATUS_PENDING, CommunityWorkOrder.STATUS_PROCESSING));
        int moved = 0;
        for (CommunityWorkOrder order : orders) {
            CommunityWorkOrder patch = new CommunityWorkOrder();
            patch.setAssigneeId(target.getId());
            patch.setAssigneeName(target.getRealName());
            patch.setAssigneeRole(target.getRole());
            // 条件更新：交接期间若工单已被本人接单/完成，updated_at 已变则跳过，不覆盖别人刚做的处置
            if (updateIfUnchanged(order, patch)) {
                moved++;
                eventService.record(order.getId(), "transferred", "离职交接",
                        null, "系统", "system",
                        "原处理人离职，工单自动转派给 " + target.getRealName());
                notifyCommunity(order, "transferred");
            }
        }
        return moved;
    }

    @Override
    public boolean canOperate(Long orderId, Long userId) {
        CommunityWorkOrder order = orderId == null ? null : getById(orderId);
        return order != null && canOperate(order, userId);
    }

    @Override
    public Map<String, Object> dashboard(Long viewerId, List<Long> elderIds) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        List<CommunityWorkOrder> orders = elderIds == null || elderIds.isEmpty()
                ? List.of()
                : list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                        .in(CommunityWorkOrder::getElderId, elderIds));

        // P0-5：四个分项必须互斥，否则「全部」与分项之和会对不上（曾出现 33 单但分项合计 36）。
        // 口径：已超时 = 未完成且（状态已是超时 或 已过 SLA 时限），其余按状态归入待接单/处理中/已完成。
        long overdue = orders.stream().filter(o -> isOverdue(o, now)).count();
        long pending = orders.stream()
                .filter(o -> Integer.valueOf(CommunityWorkOrder.STATUS_PENDING).equals(o.getStatus()))
                .filter(o -> !isOverdue(o, now))
                .count();
        long processing = orders.stream()
                .filter(o -> Integer.valueOf(CommunityWorkOrder.STATUS_PROCESSING).equals(o.getStatus()))
                .filter(o -> !isOverdue(o, now))
                .count();
        long done = orders.stream().filter(o -> Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(o.getStatus())).count();
        long todayNew = orders.stream()
                .filter(o -> o.getCreateTime() != null && !o.getCreateTime().isBefore(todayStart)).count();
        long todayDone = orders.stream()
                .filter(o -> o.getFinishTime() != null && !o.getFinishTime().isBefore(todayStart)).count();
        long mineOpen = viewerId == null ? 0 : orders.stream()
                .filter(o -> viewerId.equals(o.getAssigneeId()))
                .filter(o -> !Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(o.getStatus()))
                .count();

        Double avgAccept = avgMinutes(orders, true);
        Double avgFinish = avgMinutes(orders, false);

        // 近 7 天每日接单/完成，用于工作台趋势
        List<Map<String, Object>> trend = new ArrayList<>();
        for (int i = 6; i >= 0; i--) {
            LocalDate day = LocalDate.now().minusDays(i);
            LocalDateTime start = day.atStartOfDay();
            LocalDateTime end = start.plusDays(1);
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.format(DateTimeFormatter.ofPattern("MM-dd")));
            point.put("created", orders.stream()
                    .filter(o -> o.getCreateTime() != null && !o.getCreateTime().isBefore(start)
                            && o.getCreateTime().isBefore(end)).count());
            point.put("finished", orders.stream()
                    .filter(o -> o.getFinishTime() != null && !o.getFinishTime().isBefore(start)
                            && o.getFinishTime().isBefore(end)).count());
            trend.add(point);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("pending", pending);
        data.put("processing", processing);
        data.put("done", done);
        data.put("overdue", overdue);
        data.put("todayNew", todayNew);
        data.put("todayDone", todayDone);
        data.put("mineOpen", mineOpen);
        data.put("total", orders.size());
        data.put("avgAcceptMinutes", avgAccept);
        data.put("avgFinishMinutes", avgFinish);
        data.put("completionRate", orders.isEmpty() ? null
                : round(done * 100.0 / orders.size()));
        data.put("trend", trend);
        return data;
    }

    @Override
    public Map<String, Object> performance(List<Long> elderIds, int days, List<CommunityUser> staff) {
        int span = days <= 7 ? 7 : 30;
        LocalDateTime start = LocalDate.now().minusDays(span - 1L).atStartOfDay();
        LocalDateTime now = LocalDateTime.now();
        List<CommunityWorkOrder> orders = elderIds == null || elderIds.isEmpty()
                ? List.of()
                : list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                        .in(CommunityWorkOrder::getElderId, elderIds)
                        .ge(CommunityWorkOrder::getCreateTime, start));
        List<CommunityUser> users = staff == null ? List.of() : staff;

        List<Map<String, Object>> members = new ArrayList<>(users.size());
        for (CommunityUser user : users) {
            List<CommunityWorkOrder> mine = orders.stream()
                    .filter(order -> user.getId().equals(order.getAssigneeId()))
                    .collect(Collectors.toList());
            members.add(memberMetrics(user, mine, now));
        }
        members.sort((left, right) -> Double.compare(numberValue(right.get("score")), numberValue(left.get("score"))));

        long assigned = orders.stream().filter(order -> order.getAssigneeId() != null).count();
        long done = orders.stream().filter(order -> Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus())).count();
        long overdue = orders.stream()
                .filter(order -> !Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus()))
                .filter(order -> order.getDeadline() != null && order.getDeadline().isBefore(now))
                .count();
        Map<String, Object> team = new LinkedHashMap<>();
        team.put("assigned", assigned);
        team.put("done", done);
        team.put("open", assigned - done);
        team.put("overdue", overdue);
        team.put("avgAcceptMinutes", avgMinutes(orders, true));
        team.put("avgFinishMinutes", avgMinutes(orders, false));
        team.put("completionRate", assigned == 0 ? null : round(done * 100.0 / assigned));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", span);
        data.put("start", start.toLocalDate().toString());
        data.put("team", team);
        data.put("members", members);
        return data;
    }

    /** 单人考核指标：完成率 70% + 准时率 30%，用于名单排序 */
    private Map<String, Object> memberMetrics(CommunityUser user, List<CommunityWorkOrder> mine, LocalDateTime now) {
        long assigned = mine.size();
        long done = mine.stream().filter(order -> Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus())).count();
        long overdue = mine.stream()
                .filter(order -> !Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus()))
                .filter(order -> order.getDeadline() != null && order.getDeadline().isBefore(now))
                .count();
        long onTime = mine.stream()
                .filter(order -> Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus()))
                .filter(order -> order.getDeadline() == null
                        || (order.getFinishTime() != null && !order.getFinishTime().isAfter(order.getDeadline())))
                .count();
        // 没被派到单的人不是「完成率 100%」的标兵，是样本不足；给满分会让他稳居考核榜第一
        Double completionRate = assigned == 0 ? null : round(done * 100.0 / assigned);
        Double punctuality = done == 0 ? null : round(onTime * 100.0 / done);
        // 有派单但一单没结时，准时率没有样本可算：不补满分，只按完成率给保守分
        Double score = assigned == 0 ? null
                : round(completionRate * 0.7 + (punctuality == null ? 0 : punctuality * 0.3));

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", user.getId());
        item.put("realName", user.getRealName());
        item.put("role", user.getRole());
        item.put("roleLabel", "doctor".equals(user.getRole()) ? "社区医生" : "网格员");
        item.put("assigned", assigned);
        item.put("done", done);
        item.put("open", assigned - done);
        item.put("overdue", overdue);
        item.put("avgAcceptMinutes", avgMinutes(mine, true));
        item.put("avgFinishMinutes", avgMinutes(mine, false));
        item.put("completionRate", completionRate);
        item.put("punctuality", punctuality);
        item.put("score", score);
        return item;
    }

    private double numberValue(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    @Override
    public int redispatchOverdue() {
        LocalDateTime now = LocalDateTime.now();
        List<CommunityWorkOrder> orders = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getStatus, CommunityWorkOrder.STATUS_PENDING, CommunityWorkOrder.STATUS_OVERDUE)
                .lt(CommunityWorkOrder::getDeadline, now));
        // 人员、在办负荷、老人社区都按批取：巡检每分钟跑一次，逐单查会把数据库拖成瓶颈
        List<CommunityUser> onDuty = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getStatus, 1));
        Map<Long, Long> load = openLoadByUser();
        List<Long> involved = orders.stream().map(CommunityWorkOrder::getElderId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> communityByElder = involved.isEmpty() ? Map.of()
                : elderService.listByIds(involved).stream()
                        .filter(elder -> elder.getId() != null)
                        .collect(Collectors.toMap(Elder::getId, Elder::getCommunity, (a, b) -> a));

        int count = 0;
        for (CommunityWorkOrder order : orders) {
            // 已升级到最高层级仍无人处置：停止自动重派，避免无限循环刷屏与消息堆积
            if (ESCALATE_EMERGENCY.equals(order.getEscalateLevel())) {
                continue;
            }
            CommunityUser assignee = pickAssignee(order.getSource(), order.getAssigneeId(),
                    communityByElder.get(order.getElderId()), onDuty, load);
            if (assignee == null) {
                continue;
            }
            CommunityWorkOrder.assertCanTransit(order.getStatus(), CommunityWorkOrder.STATUS_OVERDUE);
            CommunityWorkOrder patch = new CommunityWorkOrder();
            patch.setStatus(CommunityWorkOrder.STATUS_OVERDUE);
            patch.setDeadline(now.plusMinutes(REDISPATCH_MINUTES));
            patch.setSlaMinutes(REDISPATCH_MINUTES);
            if (order.getContent() == null || !order.getContent().contains("SLA超时")) {
                patch.setContent((order.getContent() == null ? "" : order.getContent())
                        + "｜SLA超时，已自动升级重派");
            }
            // P0-5：重派同时推进升级状态，否则工单列表永远显示「常规处理」
            String nextLevel = ESCALATE_STREET.equals(order.getEscalateLevel())
                    ? ESCALATE_EMERGENCY : ESCALATE_STREET;
            patch.setEscalateLevel(nextLevel);
            patch.setEscalateReason("SLA 超时未接单，系统自动升级重派");
            patch.setEscalateTime(now);
            patch.setAssigneeId(assignee.getId());
            patch.setAssigneeName(assignee.getRealName());
            patch.setAssigneeRole(assignee.getRole());
            // 条件更新：巡检读单后如果处理人刚好接单/完成，本轮重派直接落空，不能把别人的结果冲掉
            if (updateIfUnchanged(order, patch)) {
                if (patch.getContent() != null) {
                    order.setContent(patch.getContent());
                }
                order.setStatus(CommunityWorkOrder.STATUS_OVERDUE);
                order.setDeadline(patch.getDeadline());
                order.setSlaMinutes(REDISPATCH_MINUTES);
                fillAssignee(order, assignee);
                count++;
                // 同一轮重派里也要把刚分出去的单算进负荷，否则几十单会全压给同一个空闲人
                load.merge(assignee.getId(), 1L, Long::sum);
                eventService.record(order.getId(), "overdue", "SLA 超时重派", null, "系统", "system",
                        "超过 SLA 时限，已自动升级重派给 " + assignee.getRealName());
                log.warn("工单 {} SLA 超时，已自动重派给 {}（{}）", order.getOrderNo(),
                        assignee.getRealName(), assignee.getRole());
                notifyCommunity(order, "overdue");
            }
        }
        return count;
    }

    @Override
    public Map<String, Object> periodMetrics(LocalDateTime start, LocalDateTime end) {
        List<CommunityWorkOrder> created = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .ge(CommunityWorkOrder::getCreateTime, start)
                .lt(CommunityWorkOrder::getCreateTime, end));
        List<CommunityWorkOrder> finished = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .ge(CommunityWorkOrder::getFinishTime, start)
                .lt(CommunityWorkOrder::getFinishTime, end));
        LocalDateTime now = LocalDateTime.now();
        long overdue = created.stream()
                .filter(o -> !Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(o.getStatus()))
                .filter(o -> o.getDeadline() != null && o.getDeadline().isBefore(now))
                .count();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("created", created.size());
        data.put("finished", finished.size());
        data.put("overdue", overdue);
        data.put("avgAcceptMinutes", avgMinutes(created, true));
        data.put("avgFinishMinutes", avgMinutes(finished, false));
        data.put("completionRate", created.isEmpty() ? null
                : round(finished.size() * 100.0 / created.size()));
        return data;
    }

    @Override
    public long countBySource(String source) {
        if (source == null || source.isBlank()) {
            return 0L;
        }
        return baseMapper.selectCount(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .eq(CommunityWorkOrder::getSource, source));
    }

    private Map<String, Object> toVo(CommunityWorkOrder order, Long viewerId, boolean viewerAdmin,
                                     LocalDateTime now) {
        long remainingSeconds = order.getDeadline() == null ? 0
                : Duration.between(now, order.getDeadline()).getSeconds();
        boolean finished = Integer.valueOf(CommunityWorkOrder.STATUS_DONE).equals(order.getStatus());
        // P0-5：与看板统计同一口径，避免「统计 3 条超时、列表却 5 条标红」的自相矛盾
        boolean overdue = isOverdue(order, now);
        boolean mine = viewerId != null && viewerId.equals(order.getAssigneeId());
        // 处置能力与后端 canOperate 保持同一口径：未派单、本人、社区管理员
        boolean operable = !finished && (order.getAssigneeId() == null || mine || viewerAdmin);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", order.getId());
        item.put("orderNo", order.getOrderNo());
        item.put("elderId", order.getElderId());
        item.put("elderName", order.getElderName());
        item.put("elderPhone", order.getElderPhone());
        item.put("source", order.getSource());
        item.put("sourceLabel", sourceLabel(order.getSource()));
        item.put("title", order.getTitle());
        item.put("content", order.getContent());
        item.put("riskLevel", order.getRiskLevel());
        item.put("riskLabel", riskLabel(order.getRiskLevel()));
        item.put("assigneeId", order.getAssigneeId());
        item.put("assigneeName", order.getAssigneeName());
        item.put("assigneeRole", order.getAssigneeRole());
        item.put("status", order.getStatus());
        item.put("statusLabel", statusLabel(order.getStatus()));
        item.put("slaMinutes", order.getSlaMinutes());
        item.put("deadline", order.getDeadline());
        item.put("acceptTime", order.getAcceptTime());
        item.put("finishTime", order.getFinishTime());
        item.put("finishRemark", order.getFinishRemark());
        item.put("escalateLevel", order.getEscalateLevel() == null ? "normal" : order.getEscalateLevel());
        item.put("escalateLevelLabel", escalateLabel(order.getEscalateLevel()));
        item.put("escalateReason", order.getEscalateReason());
        item.put("escalateTime", order.getEscalateTime());
        item.put("visitRequired", Integer.valueOf(1).equals(order.getVisitRequired()));
        item.put("confirmStatus", order.getConfirmStatus() == null ? 0 : order.getConfirmStatus());
        item.put("confirmStatusLabel", confirmLabel(order.getConfirmStatus()));
        item.put("confirmRemark", order.getConfirmRemark());
        item.put("confirmTime", order.getConfirmTime());
        item.put("createTime", order.getCreateTime());
        item.put("remainingSeconds", remainingSeconds);
        item.put("overdue", overdue);
        item.put("mine", mine);
        // P0-5：已经接过的工单不再出现「接单」按钮，避免超时列表里重复接单
        item.put("canAccept", operable && order.getAcceptTime() == null
                && !Integer.valueOf(CommunityWorkOrder.STATUS_PROCESSING).equals(order.getStatus()));
        item.put("canFinish", operable);
        item.put("canEscalate", operable);
        item.put("canTransfer", operable);
        item.put("canConfirm", finished && (order.getConfirmStatus() == null || order.getConfirmStatus() == 0)
                && (order.getAssigneeId() == null || mine || viewerAdmin));
        return item;
    }

    /**
     * 条件更新：以读到的 updatedAt 作为版本号。
     * <p>
     * 工单接单/完成/转派常被两个客服同时点。原来先 getById 再 updateById(整实体)，
     * 后写的人会把先写的人刚填的完成时间、处理人冲掉，还各自记一条事件。
     * {@code updated_at} 由数据库在每次更新时自动改写，用它做 CAS 不需要加字段；
     * 失败只返回 false，让调用方提示「已被他人处理」。
     */
    private boolean updateIfUnchanged(CommunityWorkOrder snapshot, CommunityWorkOrder patch) {
        return update(patch, Wrappers.<CommunityWorkOrder>lambdaUpdate()
                .eq(CommunityWorkOrder::getId, snapshot.getId())
                .eq(CommunityWorkOrder::getUpdatedAt, snapshot.getUpdatedAt()));
    }

    private void fillAssignee(CommunityWorkOrder order, CommunityUser user) {
        order.setAssigneeId(user.getId());
        order.setAssigneeName(user.getRealName());
        order.setAssigneeRole(user.getRole());
    }

    /**
     * 操作权限：当前处理人本人、未派单工单，或社区管理员兜底处置。
     */
    private boolean canOperate(CommunityWorkOrder order, Long userId) {
        if (userId == null) {
            return false;
        }
        if (order.getAssigneeId() == null || order.getAssigneeId().equals(userId)) {
            return true;
        }
        CommunityUser user = communityUserService.getById(userId);
        return user != null && "admin".equals(user.getRole());
    }

    /** 列表/分页一次查出观看者是否为社区管理员，避免逐条查库 */
    private boolean isAdminUser(Long userId) {
        if (userId == null) {
            return false;
        }
        CommunityUser user = communityUserService.getById(userId);
        return user != null && "admin".equals(user.getRole());
    }

    /**
     * 将工单变更实时推送给同社区在线工作人员，社区工作台无需等待轮询。
     * 推送失败不影响主业务，仅记录日志。
     */
    private void notifyCommunity(CommunityWorkOrder order, String action) {
        try {
            String community = communityOf(order.getElderId());
            if (community == null || community.isBlank()) {
                return;
            }
            List<Long> userIds = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                            .eq(CommunityUser::getCommunity, community)
                            .eq(CommunityUser::getStatus, 1))
                    .stream()
                    .map(CommunityUser::getId)
                    .collect(Collectors.toList());
            if (userIds.isEmpty()) {
                return;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("action", action);
            payload.put("eventLabel", eventLabel(action));
            payload.put("orderId", order.getId());
            payload.put("orderNo", order.getOrderNo());
            payload.put("title", order.getTitle());
            payload.put("elderName", order.getElderName());
            payload.put("source", order.getSource());
            payload.put("riskLevel", order.getRiskLevel());
            payload.put("status", order.getStatus());
            payload.put("slaMinutes", order.getSlaMinutes());
            payload.put("assigneeName", order.getAssigneeName());
            payload.put("createTime", order.getCreateTime() == null ? null : order.getCreateTime());
            eventStreamService.publishToCommunityUsers(userIds, "work_order", payload);
            // 同步落站内消息，保证离线或刷新后仍能看到待办
            notificationService.notifyUsers(userIds, community, "work_order",
                    eventLabel(action) + "：" + safe(order.getElderName()) + "｜" + safe(order.getTitle()),
                    "工单 " + order.getOrderNo() + "，" + eventLabel(action)
                            + (order.getAssigneeName() == null ? "" : "，处理人 " + order.getAssigneeName()),
                    order.getId(), order.getElderId());
        } catch (Exception e) {
            log.warn("社区工单事件推送失败：{}，原因：{}", order.getOrderNo(), e.getMessage());
        }
    }

    private String eventLabel(String action) {
        return switch (action) {
            case "created" -> "新工单待处理";
            case "accepted" -> "工单已被接单";
            case "finished" -> "工单已完成";
            case "transferred" -> "工单已转派";
            case "overdue" -> "工单 SLA 超时已重派";
            case "escalated" -> "工单已升级上报";
            case "confirmed" -> "家属已回访确认";
            default -> "工单状态更新";
        };
    }

    private String safe(String text) {
        return text == null ? "" : text;
    }

    /**
     * 按来源选择处理人：该角色在线人员中未完成工单最少者；无对应角色时退回同社区全部人员。
     * 传入社区时只在同社区人员中派单，避免跨社区流转。
     */
    private CommunityUser pickAssignee(String source, Long excludeUserId, String community) {
        List<CommunityUser> users = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getStatus, 1)
                .eq(community != null && !community.isBlank(), CommunityUser::getCommunity, community));
        return pickAssignee(source, excludeUserId, community, users, openLoadByUser());
    }

    /** 当前在办工单数，按处理人分组。SLA 巡检会对每张超时单派单，这份数据只查一次 */
    private Map<Long, Long> openLoadByUser() {
        return list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getStatus, CommunityWorkOrder.STATUS_PENDING, CommunityWorkOrder.STATUS_PROCESSING, CommunityWorkOrder.STATUS_OVERDUE))
                .stream()
                .map(CommunityWorkOrder::getAssigneeId)
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(id -> id, Collectors.counting()));
    }

    /** 用已取好的人员与负荷挑人；社区为空时不限制社区 */
    private CommunityUser pickAssignee(String source, Long excludeUserId, String community,
                                       List<CommunityUser> allUsers, Map<Long, Long> load) {
        List<CommunityUser> users = community == null || community.isBlank()
                ? allUsers
                : allUsers.stream().filter(user -> community.equals(user.getCommunity())).toList();
        if (users.isEmpty()) {
            return null;
        }
        String preferRole = "heart".equals(source) || "missed".equals(source) ? "doctor" : "grid";
        List<CommunityUser> candidates = users.stream()
                .filter(user -> preferRole.equals(user.getRole()))
                .filter(user -> excludeUserId == null || !excludeUserId.equals(user.getId()))
                .collect(Collectors.toList());
        if (candidates.isEmpty()) {
            candidates = users.stream()
                    .filter(user -> excludeUserId == null || !excludeUserId.equals(user.getId()))
                    .collect(Collectors.toList());
        }
        if (candidates.isEmpty()) {
            candidates = users;
        }

        return candidates.stream()
                .min(Comparator.comparingLong(user -> load.getOrDefault(user.getId(), 0L)))
                .orElse(candidates.get(0));
    }

    private String communityOf(Long elderId) {
        if (elderId == null) {
            return null;
        }
        Elder elder = elderService.getById(elderId);
        return elder == null ? null : elder.getCommunity();
    }

    /**
     * 单号生成：先对当日序列做原子自增，再读取本事务内的序号。
     * 依赖 createOrder 上的事务与行锁，保证并发建单不会生成重复单号。
     */
    private String nextOrderNo() {
        String day = LocalDate.now().format(DAY_FORMATTER);
        // 全程加锁读：普通 currentSeq 会固定事务快照，第一单并发时两个事务都当自己拿到 0001
        if (seqMapper.currentSeqForUpdate(day) == null) {
            long todayCount = count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                    .ge(CommunityWorkOrder::getCreateTime, LocalDate.now().atStartOfDay()));
            seqMapper.seed(day, (int) todayCount);
        }
        seqMapper.increase(day);
        Integer seq = seqMapper.currentSeqForUpdate(day);
        return "WO" + day + "-" + String.format("%04d", seq == null ? 1 : seq);
    }

    /** 解析 yyyy-MM-dd 为当日零点，格式非法时返回 null（忽略该筛选条件） */
    private LocalDateTime parseDayStart(String day) {
        if (day == null || day.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(day.trim()).atStartOfDay();
        } catch (Exception e) {
            return null;
        }
    }

    private String escalateLabel(String level) {
        if ("emergency".equals(level)) {
            return "联动急救";
        }
        if ("street".equals(level)) {
            return "上报街道";
        }
        return "常规处理";
    }

    private String confirmLabel(Integer status) {
        if (status == null || status == 0) {
            return "待家属确认";
        }
        return status == 2 ? "家属有异议" : "家属已确认";
    }

    private int slaMinutes(String risk) {
        return switch (risk) {
            case "high" -> 15;
            case "low" -> 240;
            default -> 60;
        };
    }

    private String normalizeRisk(String risk) {
        if ("high".equals(risk) || "low".equals(risk)) {
            return risk;
        }
        return "medium";
    }

    /**
     * 平均接单/办结时长。没有样本时返回 null：0 分钟会被前端显示成「秒接」，
     * 而实际上只是这扇窗口里没人接单。
     */
    private Double avgMinutes(List<CommunityWorkOrder> orders, boolean accept) {
        List<Long> values = orders.stream()
                .filter(order -> order.getCreateTime() != null)
                .filter(order -> (accept ? order.getAcceptTime() : order.getFinishTime()) != null)
                .map(order -> Math.max(0, Duration.between(order.getCreateTime(),
                        accept ? order.getAcceptTime() : order.getFinishTime()).toMinutes()))
                .collect(Collectors.toList());
        if (values.isEmpty()) {
            return null;
        }
        double avg = values.stream().mapToLong(Long::longValue).average().orElse(0);
        return round(avg);
    }

    private double round(double value) {
        return Math.round(value * 10) / 10.0;
    }

    /**
     * 统一的「已超时」判定：未完成，且状态已是超时或已过 SLA 时限。
     * 看板统计、列表徽标、状态筛选三处必须共用，否则同一张单会同时出现在两个分项里。
     */
    private boolean isOverdue(CommunityWorkOrder order, LocalDateTime now) {
        if (order == null || CommunityWorkOrder.isTerminal(order.getStatus())) {
            return false;
        }
        if (Integer.valueOf(CommunityWorkOrder.STATUS_OVERDUE).equals(order.getStatus())) {
            return true;
        }
        return order.getDeadline() != null && order.getDeadline().isBefore(now);
    }

    private String statusLabel(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case CommunityWorkOrder.STATUS_PENDING -> "待接单";
            case CommunityWorkOrder.STATUS_PROCESSING -> "处理中";
            case CommunityWorkOrder.STATUS_DONE -> "已完成";
            case CommunityWorkOrder.STATUS_OVERDUE -> "已超时";
            default -> "未知";
        };
    }

    private String sourceLabel(String source) {
        if (source == null) {
            return "其他";
        }
        return switch (source) {
            case "sos" -> "紧急呼救";
            case "missed" -> "漏服干预";
            case "heart" -> "心率异常";
            case "device" -> "设备异常";
            case "location" -> "走失预警";
            case "visit" -> "上门关怀";
            default -> "人工创建";
        };
    }

    private String riskLabel(String risk) {
        if ("high".equals(risk)) {
            return "高风险";
        }
        if ("low".equals(risk)) {
            return "低风险";
        }
        return "中风险";
    }
}
