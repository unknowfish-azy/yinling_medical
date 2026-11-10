package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.mapper.CommunityWorkOrderMapper;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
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

    /** 0-待接单 */
    private static final int STATUS_PENDING = 0;
    /** 1-处理中 */
    private static final int STATUS_PROCESSING = 1;
    /** 2-已完成 */
    private static final int STATUS_DONE = 2;
    /** 3-已超时（等待重派后接单） */
    private static final int STATUS_OVERDUE = 3;

    /** 超时重派后的二次处理时限（分钟） */
    private static final int REDISPATCH_MINUTES = 30;

    private static final DateTimeFormatter DAY_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;

    private final CommunityUserService communityUserService;
    private final ElderService elderService;

    @Override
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
        order.setStatus(STATUS_PENDING);

        CommunityUser assignee = pickAssignee(order.getSource(), null, communityOf(elderId));
        if (assignee != null) {
            fillAssignee(order, assignee);
        }
        save(order);
        log.info("社区工单已创建并派单：{}，老人={}，处理人={}", order.getOrderNo(), elderName,
                assignee == null ? "待抢单" : assignee.getRealName());
        return order;
    }

    @Override
    public List<Map<String, Object>> listVo(Integer status, boolean onlyMine, Long viewerId,
                                            List<Long> elderIds) {
        if (elderIds == null || elderIds.isEmpty()) {
            return List.of();
        }
        List<CommunityWorkOrder> orders = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getElderId, elderIds)
                .eq(status != null, CommunityWorkOrder::getStatus, status)
                .eq(onlyMine && viewerId != null, CommunityWorkOrder::getAssigneeId, viewerId)
                .orderByDesc(CommunityWorkOrder::getCreateTime));
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> data = new ArrayList<>(orders.size());
        for (CommunityWorkOrder order : orders) {
            data.add(toVo(order, viewerId, now));
        }
        return data;
    }

    @Override
    public boolean accept(Long id, Long userId) {
        CommunityWorkOrder order = getById(id);
        if (order == null || Integer.valueOf(STATUS_DONE).equals(order.getStatus())) {
            return false;
        }
        if (order.getAssigneeId() != null && !order.getAssigneeId().equals(userId)) {
            return false;
        }
        CommunityUser user = communityUserService.getById(userId);
        if (user == null) {
            return false;
        }
        order.setStatus(STATUS_PROCESSING);
        if (order.getAcceptTime() == null) {
            order.setAcceptTime(LocalDateTime.now());
        }
        fillAssignee(order, user);
        return updateById(order);
    }

    @Override
    public boolean finish(Long id, Long userId, String remark) {
        CommunityWorkOrder order = getById(id);
        if (order == null || Integer.valueOf(STATUS_DONE).equals(order.getStatus())) {
            return false;
        }
        if (order.getAssigneeId() != null && !order.getAssigneeId().equals(userId)) {
            return false;
        }
        CommunityUser user = communityUserService.getById(userId);
        LocalDateTime now = LocalDateTime.now();
        order.setStatus(STATUS_DONE);
        order.setFinishTime(now);
        order.setFinishRemark(remark == null || remark.isBlank() ? "已联系老人并确认情况" : remark.trim());
        if (order.getAcceptTime() == null) {
            order.setAcceptTime(now);
        }
        if (order.getAssigneeId() == null && user != null) {
            fillAssignee(order, user);
        }
        return updateById(order);
    }

    @Override
    public Map<String, Object> dashboard(Long viewerId, List<Long> elderIds) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        List<CommunityWorkOrder> orders = elderIds == null || elderIds.isEmpty()
                ? List.of()
                : list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                        .in(CommunityWorkOrder::getElderId, elderIds));

        long pending = orders.stream().filter(o -> Integer.valueOf(STATUS_PENDING).equals(o.getStatus())).count();
        long processing = orders.stream().filter(o -> Integer.valueOf(STATUS_PROCESSING).equals(o.getStatus())).count();
        long done = orders.stream().filter(o -> Integer.valueOf(STATUS_DONE).equals(o.getStatus())).count();
        long overdue = orders.stream()
                .filter(o -> !Integer.valueOf(STATUS_DONE).equals(o.getStatus()))
                .filter(o -> o.getDeadline() != null && o.getDeadline().isBefore(now))
                .count();
        long todayNew = orders.stream()
                .filter(o -> o.getCreateTime() != null && !o.getCreateTime().isBefore(todayStart)).count();
        long todayDone = orders.stream()
                .filter(o -> o.getFinishTime() != null && !o.getFinishTime().isBefore(todayStart)).count();
        long mineOpen = viewerId == null ? 0 : orders.stream()
                .filter(o -> viewerId.equals(o.getAssigneeId()))
                .filter(o -> !Integer.valueOf(STATUS_DONE).equals(o.getStatus()))
                .count();

        double avgAccept = avgMinutes(orders, true);
        double avgFinish = avgMinutes(orders, false);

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
        data.put("completionRate", orders.isEmpty() ? 100.0
                : round(done * 100.0 / orders.size()));
        data.put("trend", trend);
        return data;
    }

    @Override
    public int redispatchOverdue() {
        LocalDateTime now = LocalDateTime.now();
        List<CommunityWorkOrder> orders = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getStatus, STATUS_PENDING, STATUS_OVERDUE)
                .lt(CommunityWorkOrder::getDeadline, now));
        int count = 0;
        for (CommunityWorkOrder order : orders) {
            CommunityUser assignee = pickAssignee(order.getSource(), order.getAssigneeId(),
                    communityOf(order.getElderId()));
            if (assignee == null) {
                continue;
            }
            order.setStatus(STATUS_OVERDUE);
            order.setDeadline(now.plusMinutes(REDISPATCH_MINUTES));
            order.setSlaMinutes(REDISPATCH_MINUTES);
            if (order.getContent() == null || !order.getContent().contains("SLA超时")) {
                order.setContent((order.getContent() == null ? "" : order.getContent())
                        + "｜SLA超时，已自动升级重派");
            }
            fillAssignee(order, assignee);
            if (updateById(order)) {
                count++;
                log.warn("工单 {} SLA 超时，已自动重派给 {}（{}）", order.getOrderNo(),
                        assignee.getRealName(), assignee.getRole());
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
                .filter(o -> !Integer.valueOf(STATUS_DONE).equals(o.getStatus()))
                .filter(o -> o.getDeadline() != null && o.getDeadline().isBefore(now))
                .count();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("created", created.size());
        data.put("finished", finished.size());
        data.put("overdue", overdue);
        data.put("avgAcceptMinutes", avgMinutes(created, true));
        data.put("avgFinishMinutes", avgMinutes(finished, false));
        data.put("completionRate", created.isEmpty() ? 100.0
                : round(finished.size() * 100.0 / created.size()));
        return data;
    }

    private Map<String, Object> toVo(CommunityWorkOrder order, Long viewerId, LocalDateTime now) {
        long remainingSeconds = order.getDeadline() == null ? 0
                : Duration.between(now, order.getDeadline()).getSeconds();
        boolean finished = Integer.valueOf(STATUS_DONE).equals(order.getStatus());
        boolean overdue = !finished && remainingSeconds < 0;
        boolean mine = viewerId != null && viewerId.equals(order.getAssigneeId());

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
        item.put("createTime", order.getCreateTime());
        item.put("remainingSeconds", remainingSeconds);
        item.put("overdue", overdue);
        item.put("mine", mine);
        item.put("canAccept", !finished && (order.getAssigneeId() == null || mine) && !Integer.valueOf(STATUS_PROCESSING).equals(order.getStatus()));
        item.put("canFinish", !finished && (order.getAssigneeId() == null || mine));
        return item;
    }

    private void fillAssignee(CommunityWorkOrder order, CommunityUser user) {
        order.setAssigneeId(user.getId());
        order.setAssigneeName(user.getRealName());
        order.setAssigneeRole(user.getRole());
    }

    /**
     * 按来源选择处理人：该角色在线人员中未完成工单最少者；无对应角色时退回同社区全部人员。
     * 传入社区时只在同社区人员中派单，避免跨社区流转。
     */
    private CommunityUser pickAssignee(String source, Long excludeUserId, String community) {
        List<CommunityUser> users = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getStatus, 1)
                .eq(community != null && !community.isBlank(), CommunityUser::getCommunity, community));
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

        Map<Long, Long> load = list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getStatus, STATUS_PENDING, STATUS_PROCESSING, STATUS_OVERDUE))
                .stream()
                .map(CommunityWorkOrder::getAssigneeId)
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(id -> id, Collectors.counting()));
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

    private String nextOrderNo() {
        String day = LocalDate.now().format(DAY_FORMATTER);
        long todayCount = count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .ge(CommunityWorkOrder::getCreateTime, LocalDate.now().atStartOfDay()));
        int seq = (int) todayCount + 1;
        String orderNo;
        do {
            orderNo = "WO" + day + "-" + String.format("%04d", seq++);
        } while (count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .eq(CommunityWorkOrder::getOrderNo, orderNo)) > 0);
        return orderNo;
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

    private double avgMinutes(List<CommunityWorkOrder> orders, boolean accept) {
        List<Long> values = orders.stream()
                .filter(order -> order.getCreateTime() != null)
                .filter(order -> (accept ? order.getAcceptTime() : order.getFinishTime()) != null)
                .map(order -> Math.max(0, Duration.between(order.getCreateTime(),
                        accept ? order.getAcceptTime() : order.getFinishTime()).toMinutes()))
                .collect(Collectors.toList());
        if (values.isEmpty()) {
            return 0;
        }
        double avg = values.stream().mapToLong(Long::longValue).average().orElse(0);
        return round(avg);
    }

    private double round(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private String statusLabel(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case STATUS_PENDING -> "待接单";
            case STATUS_PROCESSING -> "处理中";
            case STATUS_DONE -> "已完成";
            case STATUS_OVERDUE -> "已超时";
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
