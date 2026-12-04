package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.DoseLedger;
import com.example.ylysh.service.ElderNurseService;
import com.example.ylysh.service.EffectAnalysisService;
import com.example.ylysh.service.UpliftService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationMetrics;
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

    /** 趋势统计天数 */
    private static final int TREND_DAYS = 7;

    private static final DateTimeFormatter DAY_FORMATTER = DateTimeFormatter.ofPattern("MM-dd");

    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final EmergencyEventService emergencyEventService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final ElderNurseService elderNurseService;
    private final EffectAnalysisService effectAnalysisService;
    private final UpliftService upliftService;
    private final com.example.ylysh.service.DoseTaskService doseTaskService;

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
        // 今日 + 近 7 天的应服一次算齐：逐人逐天查是 N×7 次往返
        Map<LocalDate, Long> dueByDayMap = dueByDay(elderIds,
                today.minusDays(TREND_DAYS - 1L), today.plusDays(1));

        // 1. 今日用药情况
        // 漏服只认"已经被标记为漏服"的记录；total - taken 那套反推等于替老人下结论：
        // 早上刚发提醒就算出"今日漏服 6 次"，家属看到就会去质问老人。
        long todayTotal = dueByDayMap.getOrDefault(today, 0L);
        List<VoiceRecord> todayRecords = recordsOn(elderIds, today);
        long todayTaken = todayRecords.stream()
                .filter(record -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(record.getStatus())).count();
        long todayMissed = todayRecords.stream()
                .filter(record -> Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(record.getStatus())
                        || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(record.getStatus())).count();
        long todayPending = Math.max(0, todayTotal - todayTaken - todayMissed);
        MedicationMetrics.Snapshot todaySnapshot = MedicationMetrics.of(todayRecords, (int) todayTotal);

        Map<String, Object> todayData = new LinkedHashMap<>();
        todayData.put("total", todayTotal);
        todayData.put("taken", todayTaken);
        todayData.put("missed", todayMissed);
        // 「应服 - 已知结果」是还没收到确认的剂次（含未到点），不是漏服
        todayData.put("pending", todayPending);
        // 结果未知的记录条数（待确认/转写/失败），与 pending 的「剂次」不是一回事
        todayData.put("pendingRecords", todaySnapshot.unknown());
        // 依从率只由 MedicationMetrics 算；没有明确结果时 rate 键不出现，界面显示「—」
        todayData.put("rate", todaySnapshot.rateOrNull());
        todayData.put("rateAvailable", todaySnapshot.hasEvidence());

        // 2. 近 7 天服药趋势：逐日走 MedicationMetrics，避免这里再算一套分母
        List<Map<String, Object>> trend = new ArrayList<>(TREND_DAYS);
        long alertTotal = 0;
        List<Map<String, Object>> alertTrend = new ArrayList<>(TREND_DAYS);

        for (int i = TREND_DAYS - 1; i >= 0; i--) {
            LocalDate day = today.minusDays(i);
            LocalDateTime dayStart = day.atStartOfDay();
            List<VoiceRecord> dayRecords = elderIds.isEmpty() ? List.of()
                    : voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                            .in(VoiceRecord::getElderId, elderIds)
                            .ge(VoiceRecord::getCreatedAt, dayStart)
                            .lt(VoiceRecord::getCreatedAt, dayStart.plusDays(1)));

            long due = dueByDayMap.getOrDefault(day, 0L);
            MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(dayRecords, (int) due);

            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.format(DAY_FORMATTER));
            // 没有明确结果的那天返回 null：折线断开，不画成 0%
            point.put("rate", snapshot.rateOrNull());
            point.put("due", snapshot.due());
            point.put("known", snapshot.known());
            trend.add(point);

            long alertCount = dayRecords.stream()
                    .filter(r -> Integer.valueOf(VoiceRecord.STATUS_ALERT).equals(r.getStatus()))
                    .count();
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
        // 本期 7 天 + 对照期 7 天 + 今天，一次批量算完（原来 15 次 × 每位老人 2 条 SQL）
        Map<LocalDate, Long> dueByDayMap = dueByDay(elderIds,
                today.minusDays(2L * TREND_DAYS - 1), today.plusDays(1));

        long todayDue = dueByDayMap.getOrDefault(today, 0L);
        long todayTaken = countRecordsOn(elderIds, today, VoiceRecord.STATUS_CONFIRMED);
        long todayMissed = countRecordsOn(elderIds, today, VoiceRecord.STATUS_SUSPECTED)
                + countRecordsOn(elderIds, today, VoiceRecord.STATUS_SEVERE);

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
            long due = dueByDayMap.getOrDefault(day, 0L);
            List<VoiceRecord> dayRecords = weekByDay.getOrDefault(day, List.of());
            long taken = dayRecords.stream()
                    .filter(r -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(r.getStatus())).count();
            due7 += due;
            taken7 += taken;

            confirmed7 += taken;
            pending7 += dayRecords.stream().filter(r -> Integer.valueOf(0).equals(r.getStatus())).count();
            alert7 += dayRecords.stream().filter(r -> Integer.valueOf(VoiceRecord.STATUS_ALERT).equals(r.getStatus())).count();
            suspected7 += dayRecords.stream().filter(r -> Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(r.getStatus())).count();
            severe7 += dayRecords.stream().filter(r -> Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(r.getStatus())).count();

            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.format(DAY_FORMATTER));
            MedicationMetrics.Snapshot daySnapshot = MedicationMetrics.of(dayRecords, (int) due);
            point.put("due", due);
            point.put("taken", taken);
            // 当天没有任何明确结果时为 null：大屏不应把"没确认"画成 0%
            point.put("rate", daySnapshot.rateOrNull());
            trend.add(point);
        }

        // KPI 环比：前 7 天（today-13 ~ today-7）作为对照期
        long duePrev = 0;
        long takenPrev = 0;
        long severePrev = 0;
        for (int i = 2 * TREND_DAYS - 1; i >= TREND_DAYS; i--) {
            LocalDate day = today.minusDays(i);
            duePrev += dueByDayMap.getOrDefault(day, 0L);
            List<VoiceRecord> dayRecords = weekByDay.getOrDefault(day, List.of());
            takenPrev += dayRecords.stream()
                    .filter(r -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(r.getStatus())).count();
            severePrev += dayRecords.stream()
                    .filter(r -> Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(r.getStatus())).count();
        }
        // 区间依从率同样走统一口径：没有明确结果时返回 null（大屏显示「—」），不显示 0%
        LocalDateTime last7Start = today.minusDays(TREND_DAYS - 1L).atStartOfDay();
        LocalDateTime prev7Start = today.minusDays(2L * TREND_DAYS - 1).atStartOfDay();
        LocalDateTime prev7End = today.minusDays(TREND_DAYS - 1L).atStartOfDay();
        List<VoiceRecord> last7Records = recentRecords.stream()
                .filter(r -> r.getCreatedAt() != null && !r.getCreatedAt().isBefore(last7Start))
                .toList();
        List<VoiceRecord> prev7Records = recentRecords.stream()
                .filter(r -> r.getCreatedAt() != null
                        && !r.getCreatedAt().isBefore(prev7Start)
                        && r.getCreatedAt().isBefore(prev7End))
                .toList();
        Double rate7d = MedicationMetrics.of(last7Records, (int) due7).rateOrNull();
        Double ratePrev = MedicationMetrics.of(prev7Records, (int) duePrev).rateOrNull();
        long yesterdayTaken = countRecordsOn(elderIds, today.minusDays(1), VoiceRecord.STATUS_CONFIRMED);

        // 近 14 天漏服排行，复用上面的一次查询
        List<VoiceRecord> rankRecords = recentRecords;
        Map<Long, String> elderNames = elderIds.isEmpty() ? Map.of()
                : elderService.listByIds(elderIds).stream()
                        .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));

        // 排行也按人批量取数：原来一人两条 SQL，全量老人时大屏会在这里再卡一次
        Map<Long, List<VoiceRecord>> rankByElder = rankRecords.stream()
                .filter(r -> r.getElderId() != null)
                .collect(Collectors.groupingBy(VoiceRecord::getElderId));
        Map<Long, List<MedicationPlan>> rankPlans = elderIds.isEmpty() ? Map.of()
                : medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                        .in(MedicationPlan::getElderId, elderIds)
                        .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED))
                .stream().collect(Collectors.groupingBy(MedicationPlan::getElderId));
        Map<Long, MedicationMetrics.Snapshot> rankSnapshots = doseTaskService.snapshotPerElder(elderIds,
                id -> rankPlans.getOrDefault(id, List.of()),
                windowStart.toLocalDate(), today.plusDays(1),
                id -> rankByElder.getOrDefault(id, List.of()));

        List<Map<String, Object>> ranking = new ArrayList<>();
        for (Long elderId : elderIds) {
            List<VoiceRecord> records = rankByElder.getOrDefault(elderId, List.of());
            long missed = records.stream()
                    .filter(r -> Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(r.getStatus())
                            || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(r.getStatus()))
                    .count();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", elderId);
            item.put("elderName", elderNames.getOrDefault(elderId, "老人" + elderId));
            item.put("missed", missed);
            item.put("total", records.size());
            // 排行里的依从率同样不能说谎：用记录条数做分母会把「待确认」当成「没吃」，
            // 一条记录都没有时还会算出 100%。改走统一口径，无证据给 null。
            MedicationMetrics.Snapshot snapshot = rankSnapshots.getOrDefault(elderId,
                    MedicationMetrics.of(records, 0));
            item.put("adherence", snapshot.hasEvidence() ? snapshot.roundedRate() : null);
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
        compare.put("rate7dDelta", rate7d == null || ratePrev == null
                ? null : Math.round((rate7d - ratePrev) * 10) / 10.0);
        compare.put("severe7dDelta", severe7 - severePrev);
        compare.put("pendingSosDelta", todaySos - yesterdaySos);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("elders", elderIds.size());
        summary.put("todayDue", todayDue);
        summary.put("todayTaken", todayTaken);
        summary.put("todayMissed", todayMissed);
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
     * 效果评估中心：近 N 天与上一个 N 天对比，量化系统带来的改善。
     * <p>
     * 指标包括依从率、漏服次数、SOS 次数与平均响应时长、干预成功率、
     * 社区工单完成率，以及近 6 个月的长期趋势，供比赛演示与效果复盘使用。
     * <p>
     * 窗口由前端传入：窗口越短越贴近当下状态，越长样本越稳，
     * 两个周期始终等长，否则环比差值没有可比性。
     *
     * @param windowDays 单个周期天数，默认 30，限定 7~90
     */
    @GetMapping("/effect")
    public Result<Map<String, Object>> effect(
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "30") Integer windowDays) {
        int window = windowDays == null ? 30 : Math.min(90, Math.max(7, windowDays));
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        List<Elder> elders = elderIds.isEmpty() ? List.of() : elderService.listByIds(elderIds);
        Map<Long, String> elderNames = elders.stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));

        LocalDate today = LocalDate.now();
        LocalDate currentStart = today.minusDays(window - 1L);
        LocalDate previousStart = currentStart.minusDays(window);

        Map<String, Object> current = periodStats(elderIds, elderNames, currentStart, today.plusDays(1));
        Map<String, Object> previous = periodStats(elderIds, elderNames, previousStart, currentStart);

        Double currentRate = rateOf(current.get("adherence"));
        Double previousRate = rateOf(previous.get("adherence"));
        long currentMissed = longValue(current.get("missed"));
        long previousMissed = longValue(previous.get("missed"));
        long currentSos = longValue(current.get("sos"));
        long previousSos = longValue(previous.get("sos"));
        Double currentResponse = rateOf(current.get("avgResponseMinutes"));
        Double previousResponse = rateOf(previous.get("avgResponseMinutes"));

        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("adherence", currentRate == null || previousRate == null
                ? null : roundOne(currentRate - previousRate));
        delta.put("missed", currentMissed - previousMissed);
        delta.put("sos", currentSos - previousSos);
        delta.put("avgResponseMinutes", currentResponse == null || previousResponse == null
                ? null : roundOne(currentResponse - previousResponse));
        Double currentIntervention = rateOf(current.get("interventionRate"));
        Double previousIntervention = rateOf(previous.get("interventionRate"));
        delta.put("interventionRate", currentIntervention == null || previousIntervention == null
                ? null : roundOne(currentIntervention - previousIntervention));
        Double currentWorkOrder = rateOf(current.get("workOrderCompletionRate"));
        Double previousWorkOrder = rateOf(previous.get("workOrderCompletionRate"));
        delta.put("workOrderRate", currentWorkOrder == null || previousWorkOrder == null
                ? null : roundOne(currentWorkOrder - previousWorkOrder));

        List<String> highlights = new ArrayList<>();
        if (currentRate == null || previousRate == null) {
            highlights.add("用药依从率：这两个周期里有一侧没有足够的服药结果，暂不做前后对比。");
        } else {
            highlights.add(deltaLine("用药依从率", currentRate, previousRate, "%", true));
        }
        highlights.add(deltaLine("漏服次数", currentMissed, previousMissed, " 次", false));
        highlights.add(deltaLine("紧急呼救次数", currentSos, previousSos, " 次", false));
        if (currentResponse == null || previousResponse == null) {
            highlights.add("平均响应时长：本期或上期没有已处置呼救，暂不比较。");
        } else {
            highlights.add(deltaLine("平均响应时长", currentResponse, previousResponse, " 分钟", false));
        }
        if (currentWorkOrder == null || currentIntervention == null) {
            highlights.add("本期没有工单或呼救记录，工单完成率与干预成功率无从判断。");
        } else {
            highlights.add("社区工单完成率 " + roundOne(currentWorkOrder)
                    + "%，干预成功率 " + roundOne(currentIntervention) + "%。");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> period = new LinkedHashMap<>();
        period.put("current", current);
        period.put("previous", previous);
        period.put("currentRange", currentStart + " ~ " + today);
        period.put("previousRange", previousStart + " ~ " + currentStart.minusDays(1));
        data.put("period", period);
        data.put("delta", delta);
        data.put("monthly", monthlyTrend(elderIds, elderNames));
        // 双重差分：用"转工单 vs 被忽略"的预警做对照，回答"是不是系统起的作用"
        data.put("did", effectAnalysisService.did(elderIds, window));
        // 从"效果有多大"落到"先联系谁"：预期提升 = min(自身缺口, 群体净效应)
        data.put("uplift", upliftService.priorityList(elderIds, 14));
        data.put("highlights", highlights);
        data.put("windowDays", window);
        data.put("generatedAt", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        return Result.ok(data);
    }

    /**
     * 数字护士服务数据：对话量、意图分布、升级次数、满意度、延后/跳过次数。
     * 用于证明老人端智能助手"真的被使用、真的解决问题"，而不是摆设。
     */
    @GetMapping("/nurse")
    public Result<Map<String, Object>> nurse(
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "30") Integer days) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        int window = Math.min(Math.max(days == null ? 30 : days, 7), 90);
        return Result.ok(elderNurseService.stats(elderIds, window));
    }

    /**
     * 干预前后闭环对比：以已完成的社区工单为干预点，
     * 对比同一老人干预前 7 天与干预后 7 天的已知结果依从率，
     * 用于说明「发现-处置-改善」链路是否真正有效，而不只是统计工单数量。
     */
    @GetMapping("/intervention")
    public Result<Map<String, Object>> intervention() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", 7);
        data.put("strategy", "以工单完成时间为干预点，对比该老人前 7 天与后 7 天的已知结果依从率");

        if (elderIds.isEmpty()) {
            data.put("samples", List.of());
            data.put("summary", Map.of("count", 0));
            data.put("message", "尚未绑定老人，暂无干预数据");
            return Result.ok(data);
        }
        Map<Long, String> elderNames = elderService.listByIds(elderIds).stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        LocalDateTime from = LocalDate.now().minusDays(90).atStartOfDay();
        List<CommunityWorkOrder> orders = communityWorkOrderService.list(
                Wrappers.<CommunityWorkOrder>lambdaQuery()
                        .in(CommunityWorkOrder::getElderId, elderIds)
                        .eq(CommunityWorkOrder::getStatus, 2)
                        .ge(CommunityWorkOrder::getCreateTime, from)
                        .orderByDesc(CommunityWorkOrder::getCreateTime)
                        .last("LIMIT 20"));
        if (orders.isEmpty()) {
            data.put("samples", List.of());
            data.put("summary", Map.of("count", 0));
            data.put("message", "近 90 天暂无已完成的社区关怀工单，完成工单后这里会自动生成干预前后对比");
            return Result.ok(data);
        }
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .ge(VoiceRecord::getCreatedAt, from));
        Map<Long, List<VoiceRecord>> byElder = records.stream()
                .filter(record -> record.getElderId() != null && record.getCreatedAt() != null)
                .collect(Collectors.groupingBy(VoiceRecord::getElderId));

        List<Map<String, Object>> samples = new ArrayList<>();
        double beforeSum = 0;
        double afterSum = 0;
        int valid = 0;
        int improved = 0;
        int worsened = 0;
        for (CommunityWorkOrder order : orders) {
            LocalDateTime anchor = order.getFinishTime() != null ? order.getFinishTime()
                    : order.getUpdatedAt() != null ? order.getUpdatedAt() : order.getCreateTime();
            if (anchor == null || order.getElderId() == null) {
                continue;
            }
            List<VoiceRecord> elderRecords = byElder.getOrDefault(order.getElderId(), List.of());
            double before = knownAdherence(elderRecords, anchor.minusDays(7), anchor);
            double after = knownAdherence(elderRecords, anchor, anchor.plusDays(7).plusSeconds(1));
            // 前后任一侧没有已知结果时无法对比，避免把"没有数据"当成 0% 或 100%
            if (before < 0 || after < 0) {
                continue;
            }
            double diff = roundOne(after - before);
            if (diff > 0) {
                improved++;
            } else if (diff < 0) {
                worsened++;
            }
            valid++;
            beforeSum += before;
            afterSum += after;

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orderId", order.getId());
            item.put("orderNo", order.getOrderNo());
            item.put("title", order.getTitle());
            item.put("elderId", order.getElderId());
            item.put("elderName", elderNames.getOrDefault(order.getElderId(), order.getElderName()));
            item.put("finishTime", anchor.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
            item.put("beforeRate", roundOne(before));
            item.put("afterRate", roundOne(after));
            item.put("delta", diff);
            samples.add(item);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", valid);
        summary.put("avgBefore", valid == 0 ? null : roundOne(beforeSum / valid));
        summary.put("avgAfter", valid == 0 ? null : roundOne(afterSum / valid));
        summary.put("avgDelta", valid == 0 ? null : roundOne(afterSum / valid - beforeSum / valid));
        summary.put("improved", improved);
        summary.put("worsened", worsened);
        summary.put("flat", valid - improved - worsened);
        data.put("samples", samples);
        data.put("summary", summary);
        data.put("message", valid == 0
                ? "已完成工单前后缺少可对比的用药记录，继续使用后会自动累积样本"
                : "共 " + valid + " 个可对比工单，其中 " + improved + " 个干预后依从率提升");
        return Result.ok(data);
    }

    /**
     * 指定时间窗内的已知结果依从率：已确认 / (已确认 + 疑似漏服 + 严重漏服)。
     * 待确认、需关注等"结果未知"的记录不参与，避免把未确认误判为漏服。
     *
     * @return 窗口内没有已知结果时返回 -1
     */
    private double knownAdherence(List<VoiceRecord> records, LocalDateTime from, LocalDateTime to) {
        // 干预前后对比拿不到"逐日应服剂次"（计划可能已改），分母用已知结果，
        // 但算法仍交给 MedicationMetrics：无已知结果时返回 -1，调用方据此跳过该样本
        List<VoiceRecord> window = records.stream()
                .filter(record -> record.getCreatedAt() != null
                        && !record.getCreatedAt().isBefore(from)
                        && record.getCreatedAt().isBefore(to))
                .toList();
        return MedicationMetrics.of(window, 0).rate();
    }

    /**
     * 统计一个时间区间的核心指标（结束日期不含）。
     */
    private Map<String, Object> periodStats(List<Long> elderIds, Map<Long, String> elderNames,
                                            LocalDate start, LocalDate endExclusive) {
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = endExclusive.atStartOfDay();

        List<VoiceRecord> records = elderIds.isEmpty() ? List.of()
                : voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                        .in(VoiceRecord::getElderId, elderIds)
                        .ge(VoiceRecord::getCreatedAt, from)
                        .lt(VoiceRecord::getCreatedAt, to));
        Map<LocalDate, List<VoiceRecord>> byDay = records.stream()
                .filter(record -> record.getCreatedAt() != null)
                .collect(Collectors.groupingBy(record -> record.getCreatedAt().toLocalDate()));

        // 应服剂次批量取台账后按日切：台账缺失的日期由 DoseLedger 回退到计划推算
        long due = dueByDay(elderIds, start, endExclusive).values().stream()
                .mapToLong(Long::longValue).sum();
        long taken = 0;
        long missed = 0;
        long alert = 0;
        for (LocalDate day = start; day.isBefore(endExclusive); day = day.plusDays(1)) {
            List<VoiceRecord> dayRecords = byDay.getOrDefault(day, List.of());
            taken += countStatus(dayRecords, VoiceRecord.STATUS_CONFIRMED);
            missed += countStatus(dayRecords, VoiceRecord.STATUS_SUSPECTED) + countStatus(dayRecords, VoiceRecord.STATUS_SEVERE);
            alert += countStatus(dayRecords, VoiceRecord.STATUS_ALERT);
        }
        long totalRecords = records.size();
        // 依从率只从 MedicationMetrics 出：区间内没有任何明确结果时返回 null，
        // 不用「记录条数」当分母，也不默认 100%
        MedicationMetrics.Snapshot windowSnapshot = MedicationMetrics.of(records, (int) due);
        Double windowRate = windowSnapshot.rateOrNull();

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
        Double avgResponse = responseMinutes.isEmpty() ? null
                : roundOne(responseMinutes.stream().mapToLong(Long::longValue).average().orElse(0));

        List<CommunityWorkOrder> orders = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .ge(CommunityWorkOrder::getCreateTime, from)
                                .lt(CommunityWorkOrder::getCreateTime, to))
                .stream()
                .filter(order -> order.getElderId() == null || elderIds.contains(order.getElderId()))
                .collect(Collectors.toList());
        long ordersDone = orders.stream().filter(order -> Integer.valueOf(2).equals(order.getStatus())).count();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("adherence", windowRate == null ? null : roundOne(windowRate));
        data.put("adherenceAvailable", windowRate != null);
        data.put("due", due);
        data.put("taken", taken);
        data.put("missed", missed);
        data.put("alert", alert);
        data.put("records", totalRecords);
        data.put("sos", sosEvents.size());
        data.put("handledSos", handled);
        // 空集返回 null：写成 100% 会让「没有任何呼救/工单」看起来像处置完美
        data.put("ackRate", sosEvents.isEmpty() ? null : roundOne(acked * 100.0 / sosEvents.size()));
        data.put("interventionRate", sosEvents.isEmpty() ? null
                : roundOne(handled * 100.0 / sosEvents.size()));
        data.put("avgResponseMinutes", avgResponse);
        data.put("workOrders", orders.size());
        data.put("workOrdersDone", ordersDone);
        data.put("workOrderCompletionRate", orders.isEmpty() ? null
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
            long missed = countStatus(monthRecords, VoiceRecord.STATUS_SUSPECTED) + countStatus(monthRecords, VoiceRecord.STATUS_SEVERE);
            long sos = events.stream()
                    .filter(event -> event.getCreateTime() != null
                            && !event.getCreateTime().isBefore(monthStart)
                            && event.getCreateTime().isBefore(monthEnd))
                    .count();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("month", month.toString());
            // 当月只统计到今天：把下半月还没到时间的剂次算进分母，会让当月依从率凭空下降。
            LocalDate monthStartDay = month.atDay(1);
            LocalDate monthEndDay = month.plusMonths(1).atDay(1);
            LocalDate cappedEnd = monthEndDay.isAfter(LocalDate.now())
                    ? LocalDate.now().plusDays(1) : monthEndDay;
            // 原来每月每位老人各查一次计划+台账（6 个月 × N × 2），这里按月批量取
            long monthDue = dueByDay(elderIds, monthStartDay, cappedEnd).values().stream()
                    .mapToLong(Long::longValue).sum();
            MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(monthRecords, (int) monthDue);
            point.put("adherence", snapshot.hasEvidence() ? snapshot.roundedRate() : null);
            point.put("records", monthRecords.size());
            point.put("missed", missed);
            point.put("sos", sos);
            monthly.add(point);
        }
        return monthly;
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

    /** 可空的数值：区分「真的没有数据」与「数据为 0」 */
    private Double rateOf(Object value) {
        return value instanceof Number number ? number.doubleValue() : null;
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
    /**
     * 某天应服剂次：走台账（台账优先、缺失回退计划推算），不再直接数计划条数。
     * <p>
     * 之前这里 {@code count(medication_plan)} 是第二套应服实现：停用计划后历史剂次消失、
     * 改过服药时间的老人被按今天的计划重算，于是看板的「应服」和首页/报告的「应服」对不上。
     * 应服剂次只有一个入口（{@link com.example.ylysh.service.DoseLedger}），
     * 这里只负责把多老人逐个累加。
     */
    private long countPlansDueOn(List<Long> elderIds, LocalDate day) {
        if (day == null) {
            return 0;
        }
        Map<LocalDate, Long> byDay = dueByDay(elderIds, day, day.plusDays(1));
        return byDay.getOrDefault(day, 0L);
    }

    /**
     * 区间内逐日应服剂次，计划和台账各只查一次。
     * <p>
     * 原来是「老人 × 天」循环，每格两条 SQL：100 位老人看 15 天就是 3000 次往返。
     * 这里把并集范围里的计划与台账一次捞齐，再在内存里按 {@link DoseLedger} 逐日切，
     * 口径不变，只是不再让数据库替循环跑腿。
     */
    private Map<LocalDate, Long> dueByDay(List<Long> elderIds, LocalDate from, LocalDate toExclusive) {
        Map<LocalDate, Long> result = new LinkedHashMap<>();
        if (from == null || toExclusive == null || !from.isBefore(toExclusive)) {
            return result;
        }
        for (LocalDate day = from; day.isBefore(toExclusive); day = day.plusDays(1)) {
            result.put(day, 0L);
        }
        if (elderIds.isEmpty()) {
            return result;
        }
        Map<Long, List<MedicationPlan>> plansByElder = medicationPlanService.list(
                        Wrappers.<MedicationPlan>lambdaQuery()
                                .in(MedicationPlan::getElderId, elderIds)
                                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED))
                .stream().collect(Collectors.groupingBy(MedicationPlan::getElderId));
        Map<Long, List<DoseTask>> tasksByElder = doseTaskService.tasksPerElder(elderIds, from, toExclusive);
        for (LocalDate day = from; day.isBefore(toExclusive); day = day.plusDays(1)) {
            long total = 0;
            for (Long elderId : elderIds) {
                total += DoseLedger.dueBetween(plansByElder.getOrDefault(elderId, List.of()),
                        tasksByElder.getOrDefault(elderId, List.of()), day, day.plusDays(1)).count();
            }
            result.put(day, total);
        }
        return result;
    }

    /** 该老人启用中的用药计划（台账回退推算用） */
    private List<MedicationPlan> enabledPlansOf(Long elderId) {
        return medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
    }

    /**
     * 统计某天指定状态的语音记录数量。
     */
    /** 某天的全部服药记录，一次取出后按状态分类，避免每天每状态各查一次 */
    private List<VoiceRecord> recordsOn(List<Long> elderIds, LocalDate day) {
        if (elderIds.isEmpty()) {
            return List.of();
        }
        LocalDateTime dayStart = day.atStartOfDay();
        return voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .ge(VoiceRecord::getCreatedAt, dayStart)
                .lt(VoiceRecord::getCreatedAt, dayStart.plusDays(1)));
    }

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
