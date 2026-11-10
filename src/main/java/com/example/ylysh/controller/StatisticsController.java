package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 家属端数据可视化看板统计接口。
 * 数据范围按当前家属绑定的老人生效，避免越权查看。
 */
@RestController
@RequestMapping("/api/statistics")
@RequiredArgsConstructor
public class StatisticsController {

    /** 用药计划状态：1-启用 */
    private static final int PLAN_ENABLED = 1;
    /** 语音记录状态：3-已确认（已服药） */
    private static final int STATUS_CONFIRMED = 3;
    /** 语音记录状态：5-需关注 */
    private static final int STATUS_ALERT = 5;
    /** 语音记录状态：6-疑似漏服 */
    private static final int STATUS_SUSPECTED = 6;
    /** 语音记录状态：7-严重漏服 */
    private static final int STATUS_SEVERE = 7;
    /** 趋势统计天数 */
    private static final int TREND_DAYS = 7;

    private static final DateTimeFormatter DAY_FORMATTER = DateTimeFormatter.ofPattern("MM-dd");

    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final EmergencyEventService emergencyEventService;
    private final CommunityWorkOrderService communityWorkOrderService;

    /**
     * 看板聚合数据：
     * today  —— 今日应服药 / 已服药 / 未服药次数（饼图）
     * trend  —— 近 7 天每日依从率（折线图）
     * alert  —— 近 7 天“需关注”记录数量及每日分布（柱状图）
     */
    @GetMapping("/dashboard")
    public Result<Map<String, Object>> dashboard() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        LocalDate today = LocalDate.now();

        // 1. 今日用药情况
        long todayTotal = countPlansDueOn(elderIds, today);
        long todayTaken = countRecordsOn(elderIds, today, STATUS_CONFIRMED);
        long todayMissed = Math.max(0, todayTotal - todayTaken);

        Map<String, Object> todayData = new LinkedHashMap<>();
        todayData.put("total", todayTotal);
        todayData.put("taken", todayTaken);
        todayData.put("missed", todayMissed);

        // 2. 近 7 天服药趋势（无计划的日期依从率按 100% 计）
        List<Map<String, Object>> trend = new ArrayList<>(TREND_DAYS);
        long alertTotal = 0;
        List<Map<String, Object>> alertTrend = new ArrayList<>(TREND_DAYS);

        for (int i = TREND_DAYS - 1; i >= 0; i--) {
            LocalDate day = today.minusDays(i);

            long due = countPlansDueOn(elderIds, day);
            long taken = countRecordsOn(elderIds, day, STATUS_CONFIRMED);
            double rate = due == 0 ? 100.0 : Math.min(100.0, taken * 100.0 / due);

            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.format(DAY_FORMATTER));
            point.put("rate", Math.round(rate * 10) / 10.0);
            trend.add(point);

            long alertCount = countRecordsOn(elderIds, day, STATUS_ALERT);
            alertTotal += alertCount;

            Map<String, Object> alertPoint = new LinkedHashMap<>();
            alertPoint.put("date", day.format(DAY_FORMATTER));
            alertPoint.put("count", alertCount);
            alertTrend.add(alertPoint);
        }

        Map<String, Object> alertData = new LinkedHashMap<>();
        alertData.put("total", alertTotal);
        alertData.put("trend", alertTrend);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("today", todayData);
        data.put("trend", trend);
        data.put("alert", alertData);
        return Result.ok(data);
    }

    /**
     * 大屏驾驶舱：今日概况、7 日趋势、状态分布、漏服排行、实时呼救。
     * 供全屏 ECharts 页面轮询展示。
     */
    @GetMapping("/bigboard")
    public Result<Map<String, Object>> bigboard() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        LocalDate today = LocalDate.now();

        long todayDue = countPlansDueOn(elderIds, today);
        long todayTaken = countRecordsOn(elderIds, today, STATUS_CONFIRMED);

        // 近 14 天记录一次查出：前 7 天用于 KPI 环比，后 7 天用于趋势与分布
        LocalDateTime windowStart = today.minusDays(2L * TREND_DAYS - 1).atStartOfDay();
        List<VoiceRecord> recentRecords = elderIds.isEmpty() ? List.of()
                : voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                        .in(VoiceRecord::getElderId, elderIds)
                        .ge(VoiceRecord::getCreatedAt, windowStart));
        Map<LocalDate, List<VoiceRecord>> weekByDay = recentRecords.stream()
                .filter(r -> r.getCreatedAt() != null)
                .collect(Collectors.groupingBy(r -> r.getCreatedAt().toLocalDate()));

        List<Map<String, Object>> trend = new ArrayList<>(TREND_DAYS);
        long due7 = 0;
        long taken7 = 0;
        long confirmed7 = 0;
        long pending7 = 0;
        long alert7 = 0;
        long suspected7 = 0;
        long severe7 = 0;

        for (int i = TREND_DAYS - 1; i >= 0; i--) {
            LocalDate day = today.minusDays(i);
            long due = countPlansDueOn(elderIds, day);
            List<VoiceRecord> dayRecords = weekByDay.getOrDefault(day, List.of());
            long taken = dayRecords.stream()
                    .filter(r -> Integer.valueOf(STATUS_CONFIRMED).equals(r.getStatus())).count();
            due7 += due;
            taken7 += taken;

            confirmed7 += taken;
            pending7 += dayRecords.stream().filter(r -> Integer.valueOf(0).equals(r.getStatus())).count();
            alert7 += dayRecords.stream().filter(r -> Integer.valueOf(STATUS_ALERT).equals(r.getStatus())).count();
            suspected7 += dayRecords.stream().filter(r -> Integer.valueOf(STATUS_SUSPECTED).equals(r.getStatus())).count();
            severe7 += dayRecords.stream().filter(r -> Integer.valueOf(STATUS_SEVERE).equals(r.getStatus())).count();

            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.format(DAY_FORMATTER));
            point.put("due", due);
            point.put("taken", taken);
            point.put("rate", due == 0 ? 100.0 : Math.round(Math.min(100.0, taken * 100.0 / due) * 10) / 10.0);
            trend.add(point);
        }

        // KPI 环比：前 7 天（today-13 ~ today-7）作为对照期
        long duePrev = 0;
        long takenPrev = 0;
        long severePrev = 0;
        for (int i = 2 * TREND_DAYS - 1; i >= TREND_DAYS; i--) {
            LocalDate day = today.minusDays(i);
            duePrev += countPlansDueOn(elderIds, day);
            List<VoiceRecord> dayRecords = weekByDay.getOrDefault(day, List.of());
            takenPrev += dayRecords.stream()
                    .filter(r -> Integer.valueOf(STATUS_CONFIRMED).equals(r.getStatus())).count();
            severePrev += dayRecords.stream()
                    .filter(r -> Integer.valueOf(STATUS_SEVERE).equals(r.getStatus())).count();
        }
        double rate7d = due7 == 0 ? 100.0 : Math.round(Math.min(100.0, taken7 * 100.0 / due7) * 10) / 10.0;
        double ratePrev = duePrev == 0 ? 100.0 : Math.min(100.0, takenPrev * 100.0 / duePrev);
        long yesterdayTaken = countRecordsOn(elderIds, today.minusDays(1), STATUS_CONFIRMED);

        // 近 14 天漏服排行，复用上面的一次查询
        List<VoiceRecord> rankRecords = recentRecords;
        Map<Long, String> elderNames = elderIds.isEmpty() ? Map.of()
                : elderService.listByIds(elderIds).stream()
                        .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));

        List<Map<String, Object>> ranking = new ArrayList<>();
        for (Long elderId : elderIds) {
            List<VoiceRecord> records = rankRecords.stream()
                    .filter(r -> elderId.equals(r.getElderId()))
                    .collect(Collectors.toList());
            long missed = records.stream()
                    .filter(r -> Integer.valueOf(STATUS_SUSPECTED).equals(r.getStatus())
                            || Integer.valueOf(STATUS_SEVERE).equals(r.getStatus()))
                    .count();
            long confirmed = records.stream()
                    .filter(r -> Integer.valueOf(STATUS_CONFIRMED).equals(r.getStatus()))
                    .count();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", elderId);
            item.put("elderName", elderNames.getOrDefault(elderId, "老人" + elderId));
            item.put("missed", missed);
            item.put("total", records.size());
            item.put("adherence", records.isEmpty() ? 100.0
                    : Math.round(confirmed * 1000.0 / records.size()) / 10.0);
            ranking.add(item);
        }
        ranking.sort(Comparator.comparingLong(item -> -((Number) item.get("missed")).longValue()));
        List<Map<String, Object>> topRanking = ranking.size() > 5 ? ranking.subList(0, 5) : ranking;

        List<EmergencyEvent> recentEvents = emergencyEventService.list(
                        Wrappers.<EmergencyEvent>lambdaQuery()
                                .orderByDesc(EmergencyEvent::getCreateTime)
                                .last("LIMIT 30"))
                .stream()
                .filter(event -> belongsTo(event, elderIds, elderNames))
                .limit(6)
                .collect(Collectors.toList());
        long pendingSos = emergencyEventService.list(
                        Wrappers.<EmergencyEvent>lambdaQuery().eq(EmergencyEvent::getStatus, 0))
                .stream()
                .filter(event -> belongsTo(event, elderIds, elderNames))
                .count();

        List<Map<String, Object>> statusDist = new ArrayList<>();
        statusDist.add(distItem("已按时", confirmed7));
        statusDist.add(distItem("待确认", pending7));
        statusDist.add(distItem("需关注", alert7));
        statusDist.add(distItem("疑似漏服", suspected7));
        statusDist.add(distItem("严重漏服", severe7));

        // 今日 / 昨日新增呼救，用于「待处理呼救」环比
        LocalDateTime todayStart = today.atStartOfDay();
        long todaySos = emergencyEventService.list(Wrappers.<EmergencyEvent>lambdaQuery()
                        .ge(EmergencyEvent::getCreateTime, todayStart)
                        .lt(EmergencyEvent::getCreateTime, todayStart.plusDays(1)))
                .stream()
                .filter(event -> belongsTo(event, elderIds, elderNames))
                .count();
        long yesterdaySos = emergencyEventService.list(Wrappers.<EmergencyEvent>lambdaQuery()
                        .ge(EmergencyEvent::getCreateTime, todayStart.minusDays(1))
                        .lt(EmergencyEvent::getCreateTime, todayStart))
                .stream()
                .filter(event -> belongsTo(event, elderIds, elderNames))
                .count();

        Map<String, Object> compare = new LinkedHashMap<>();
        compare.put("todayTakenDelta", todayTaken - yesterdayTaken);
        compare.put("rate7dDelta", Math.round((rate7d - ratePrev) * 10) / 10.0);
        compare.put("severe7dDelta", severe7 - severePrev);
        compare.put("pendingSosDelta", todaySos - yesterdaySos);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("elders", elderIds.size());
        summary.put("todayDue", todayDue);
        summary.put("todayTaken", todayTaken);
        summary.put("todayMissed", Math.max(0, todayDue - todayTaken));
        summary.put("rate7d", rate7d);
        summary.put("severe7d", severe7);
        summary.put("suspected7d", suspected7);
        summary.put("alert7d", alert7);
        summary.put("pendingConfirm", pending7);
        summary.put("pendingSos", pendingSos);
        summary.put("compare", compare);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("summary", summary);
        data.put("trend", trend);
        data.put("statusDist", statusDist);
        data.put("ranking", topRanking);
        data.put("events", recentEvents);
        data.put("updatedAt", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        return Result.ok(data);
    }

    /**
     * 效果评估中心：近 30 天与上一个 30 天对比，量化系统带来的改善。
     * <p>
     * 指标包括依从率、漏服次数、SOS 次数与平均响应时长、干预成功率、
     * 社区工单完成率，以及近 6 个月的长期趋势，供比赛演示与效果复盘使用。
     */
    @GetMapping("/effect")
    public Result<Map<String, Object>> effect() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        List<Elder> elders = elderIds.isEmpty() ? List.of() : elderService.listByIds(elderIds);
        Map<Long, String> elderNames = elders.stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));

        LocalDate today = LocalDate.now();
        LocalDate currentStart = today.minusDays(29);
        LocalDate previousStart = today.minusDays(59);

        Map<String, Object> current = periodStats(elderIds, elderNames, currentStart, today.plusDays(1));
        Map<String, Object> previous = periodStats(elderIds, elderNames, previousStart, currentStart);

        double currentRate = number(current.get("adherence"));
        double previousRate = number(previous.get("adherence"));
        long currentMissed = longValue(current.get("missed"));
        long previousMissed = longValue(previous.get("missed"));
        long currentSos = longValue(current.get("sos"));
        long previousSos = longValue(previous.get("sos"));
        double currentResponse = number(current.get("avgResponseMinutes"));
        double previousResponse = number(previous.get("avgResponseMinutes"));

        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("adherence", roundOne(currentRate - previousRate));
        delta.put("missed", currentMissed - previousMissed);
        delta.put("sos", currentSos - previousSos);
        delta.put("avgResponseMinutes", roundOne(currentResponse - previousResponse));
        delta.put("interventionRate", roundOne(number(current.get("interventionRate"))
                - number(previous.get("interventionRate"))));
        delta.put("workOrderRate", roundOne(number(current.get("workOrderCompletionRate"))
                - number(previous.get("workOrderCompletionRate"))));

        List<String> highlights = new ArrayList<>();
        highlights.add(deltaLine("用药依从率", currentRate, previousRate, "%", true));
        highlights.add(deltaLine("漏服次数", currentMissed, previousMissed, " 次", false));
        highlights.add(deltaLine("紧急呼救次数", currentSos, previousSos, " 次", false));
        highlights.add(deltaLine("平均响应时长", currentResponse, previousResponse, " 分钟", false));
        highlights.add("社区工单完成率 " + roundOne(number(current.get("workOrderCompletionRate")))
                + "%，干预成功率 " + roundOne(number(current.get("interventionRate"))) + "%。");

        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> period = new LinkedHashMap<>();
        period.put("current", current);
        period.put("previous", previous);
        period.put("currentRange", currentStart + " ~ " + today);
        period.put("previousRange", previousStart + " ~ " + currentStart.minusDays(1));
        data.put("period", period);
        data.put("delta", delta);
        data.put("monthly", monthlyTrend(elderIds, elderNames));
        data.put("highlights", highlights);
        data.put("windowDays", 30);
        data.put("generatedAt", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        return Result.ok(data);
    }

    /**
     * 统计一个时间区间的核心指标（结束日期不含）。
     */
    private Map<String, Object> periodStats(List<Long> elderIds, Map<Long, String> elderNames,
                                            LocalDate start, LocalDate endExclusive) {
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = endExclusive.atStartOfDay();

        List<MedicationPlan> plans = elderIds.isEmpty() ? List.of()
                : medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                        .in(MedicationPlan::getElderId, elderIds)
                        .eq(MedicationPlan::getStatus, PLAN_ENABLED));
        List<VoiceRecord> records = elderIds.isEmpty() ? List.of()
                : voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                        .in(VoiceRecord::getElderId, elderIds)
                        .ge(VoiceRecord::getCreatedAt, from)
                        .lt(VoiceRecord::getCreatedAt, to));
        Map<LocalDate, List<VoiceRecord>> byDay = records.stream()
                .filter(record -> record.getCreatedAt() != null)
                .collect(Collectors.groupingBy(record -> record.getCreatedAt().toLocalDate()));

        long due = 0;
        long taken = 0;
        long missed = 0;
        long alert = 0;
        for (LocalDate day = start; day.isBefore(endExclusive); day = day.plusDays(1)) {
            due += countDuePlans(plans, day);
            List<VoiceRecord> dayRecords = byDay.getOrDefault(day, List.of());
            taken += countStatus(dayRecords, STATUS_CONFIRMED);
            missed += countStatus(dayRecords, STATUS_SUSPECTED) + countStatus(dayRecords, STATUS_SEVERE);
            alert += countStatus(dayRecords, STATUS_ALERT);
        }
        long totalRecords = records.size();
        double adherence = due > 0
                ? Math.min(100.0, taken * 100.0 / due)
                : totalRecords > 0 ? taken * 100.0 / totalRecords : 100.0;

        List<EmergencyEvent> sosEvents = emergencyEventService.list(
                        Wrappers.<EmergencyEvent>lambdaQuery()
                                .ge(EmergencyEvent::getCreateTime, from)
                                .lt(EmergencyEvent::getCreateTime, to))
                .stream()
                .filter(event -> belongsTo(event, elderIds, elderNames))
                .collect(Collectors.toList());
        long handled = sosEvents.stream().filter(event -> Integer.valueOf(1).equals(event.getStatus())).count();
        long acked = sosEvents.stream().filter(event -> event.getAckTime() != null).count();
        List<Long> responseMinutes = new ArrayList<>();
        for (EmergencyEvent event : sosEvents) {
            LocalDateTime responseTime = event.getHandleTime() != null ? event.getHandleTime() : event.getAckTime();
            if (responseTime != null && event.getCreateTime() != null) {
                long minutes = Math.max(0, java.time.Duration.between(event.getCreateTime(), responseTime).toMinutes());
                responseMinutes.add(minutes);
            }
        }
        double avgResponse = responseMinutes.isEmpty() ? 0
                : responseMinutes.stream().mapToLong(Long::longValue).average().orElse(0);

        List<CommunityWorkOrder> orders = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .ge(CommunityWorkOrder::getCreateTime, from)
                                .lt(CommunityWorkOrder::getCreateTime, to))
                .stream()
                .filter(order -> order.getElderId() == null || elderIds.contains(order.getElderId()))
                .collect(Collectors.toList());
        long ordersDone = orders.stream().filter(order -> Integer.valueOf(2).equals(order.getStatus())).count();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("adherence", roundOne(adherence));
        data.put("due", due);
        data.put("taken", taken);
        data.put("missed", missed);
        data.put("alert", alert);
        data.put("records", totalRecords);
        data.put("sos", sosEvents.size());
        data.put("handledSos", handled);
        data.put("ackRate", sosEvents.isEmpty() ? 100.0 : roundOne(acked * 100.0 / sosEvents.size()));
        data.put("interventionRate", sosEvents.isEmpty() ? 100.0
                : roundOne(handled * 100.0 / sosEvents.size()));
        data.put("avgResponseMinutes", roundOne(avgResponse));
        data.put("workOrders", orders.size());
        data.put("workOrdersDone", ordersDone);
        data.put("workOrderCompletionRate", orders.isEmpty() ? 100.0
                : roundOne(ordersDone * 100.0 / orders.size()));
        return data;
    }

    /**
     * 近 6 个月的长期趋势：按自然月统计记录维度依从率、漏服与呼救次数。
     */
    private List<Map<String, Object>> monthlyTrend(List<Long> elderIds, Map<Long, String> elderNames) {
        List<Map<String, Object>> monthly = new ArrayList<>();
        YearMonth now = YearMonth.now();
        LocalDate start = now.minusMonths(5).atDay(1);
        LocalDateTime from = start.atStartOfDay();
        List<VoiceRecord> records = elderIds.isEmpty() ? List.of()
                : voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                        .in(VoiceRecord::getElderId, elderIds)
                        .ge(VoiceRecord::getCreatedAt, from));
        List<EmergencyEvent> events = emergencyEventService.list(Wrappers.<EmergencyEvent>lambdaQuery()
                        .ge(EmergencyEvent::getCreateTime, from))
                .stream()
                .filter(event -> belongsTo(event, elderIds, elderNames))
                .collect(Collectors.toList());

        for (int i = 5; i >= 0; i--) {
            YearMonth month = now.minusMonths(i);
            LocalDateTime monthStart = month.atDay(1).atStartOfDay();
            LocalDateTime monthEnd = month.plusMonths(1).atDay(1).atStartOfDay();
            List<VoiceRecord> monthRecords = records.stream()
                    .filter(record -> record.getCreatedAt() != null
                            && !record.getCreatedAt().isBefore(monthStart)
                            && record.getCreatedAt().isBefore(monthEnd))
                    .collect(Collectors.toList());
            long confirmed = countStatus(monthRecords, STATUS_CONFIRMED);
            long missed = countStatus(monthRecords, STATUS_SUSPECTED) + countStatus(monthRecords, STATUS_SEVERE);
            long sos = events.stream()
                    .filter(event -> event.getCreateTime() != null
                            && !event.getCreateTime().isBefore(monthStart)
                            && event.getCreateTime().isBefore(monthEnd))
                    .count();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("month", month.toString());
            point.put("adherence", monthRecords.isEmpty() ? 100.0
                    : roundOne(confirmed * 100.0 / monthRecords.size()));
            point.put("records", monthRecords.size());
            point.put("missed", missed);
            point.put("sos", sos);
            monthly.add(point);
        }
        return monthly;
    }

    private long countDuePlans(List<MedicationPlan> plans, LocalDate day) {
        if (plans.isEmpty()) {
            return 0;
        }
        boolean isToday = day.equals(LocalDate.now());
        LocalTime limit = isToday ? LocalTime.now() : LocalTime.MAX;
        return plans.stream()
                .filter(plan -> plan.getCreatedAt() == null
                        || plan.getCreatedAt().isBefore(day.plusDays(1).atStartOfDay()))
                .filter(plan -> !isToday
                        || (plan.getRemindTime() != null && !plan.getRemindTime().isAfter(limit)))
                .count();
    }

    private long countStatus(List<VoiceRecord> records, int status) {
        return records.stream().filter(record -> Integer.valueOf(status).equals(record.getStatus())).count();
    }

    private String deltaLine(String label, double current, double previous, String unit, boolean higherBetter) {
        double diff = roundOne(current - previous);
        if (diff == 0) {
            return label + "与上一周期持平（" + roundOne(current) + unit + "）。";
        }
        boolean improved = higherBetter ? diff > 0 : diff < 0;
        String direction = diff > 0 ? "上升 " : "下降 ";
        return label + direction + Math.abs(diff) + unit + "，" + (improved ? "改善明显。" : "需要持续关注。");
    }

    private double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private double roundOne(double value) {
        return Math.round(value * 10) / 10.0;
    }

    /** 判断呼救事件是否属于当前家属绑定的老人（历史数据用姓名兜底） */
    private boolean belongsTo(EmergencyEvent event, List<Long> elderIds, Map<Long, String> elderNames) {
        if (event.getElderId() != null) {
            return elderIds.contains(event.getElderId());
        }
        return event.getElderlyName() != null && elderNames.containsValue(event.getElderlyName());
    }

    private Map<String, Object> distItem(String name, long value) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("value", value);
        return item;
    }

    /**
     * 统计某天应服药的次数：当天结束前已创建且处于启用状态的用药计划数量。
     * 今天只统计提醒时间已到的计划，避免「还没到点」被算成未服。
     */
    private long countPlansDueOn(List<Long> elderIds, LocalDate day) {
        if (elderIds.isEmpty()) {
            return 0;
        }
        boolean isToday = day.equals(LocalDate.now());
        return medicationPlanService.count(Wrappers.<MedicationPlan>lambdaQuery()
                .in(MedicationPlan::getElderId, elderIds)
                .eq(MedicationPlan::getStatus, PLAN_ENABLED)
                .le(isToday, MedicationPlan::getRemindTime, LocalTime.now())
                .lt(MedicationPlan::getCreatedAt, day.plusDays(1).atStartOfDay()));
    }

    /**
     * 统计某天指定状态的语音记录数量。
     */
    private long countRecordsOn(List<Long> elderIds, LocalDate day, int status) {
        if (elderIds.isEmpty()) {
            return 0;
        }
        LocalDateTime dayStart = day.atStartOfDay();
        return voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .eq(VoiceRecord::getStatus, status)
                .ge(VoiceRecord::getCreatedAt, dayStart)
                .lt(VoiceRecord::getCreatedAt, dayStart.plusDays(1)));
    }
}
