package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.MedicationMetrics;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 家属端健康周报：聚合近 7 天用药记录、风险评分、用药计划与社区干预工单。
 */
@RestController
@RequestMapping("/api/report")
@RequiredArgsConstructor
public class ReportController {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter REMIND_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final RiskScoringService riskScoringService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final DoseTaskService doseTaskService;
    private final EmergencyEventService emergencyEventService;

    /**
     * 就诊报告：家属可打印或另存 PDF 带给医生，包含用药清单、依从率、异常事件与风险提示。
     */
    @GetMapping("/medical")
    public Result<Map<String, Object>> medical(@RequestParam(required = false) Long elderId,
                                               @RequestParam(defaultValue = "30") int days) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            return Result.fail("请先绑定老人");
        }
        Long targetId = elderId != null && elderIds.contains(elderId) ? elderId : elderIds.get(0);
        Elder elder = elderService.getById(targetId);
        if (elder == null) {
            return Result.fail("老人不存在");
        }
        int safeDays = Math.min(90, Math.max(7, days));
        LocalDate today = LocalDate.now();
        LocalDateTime startTime = today.minusDays(safeDays - 1L).atStartOfDay();

        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, targetId)
                .eq(MedicationPlan::getStatus, 1)
                .orderByAsc(MedicationPlan::getRemindTime));
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, targetId)
                .ge(VoiceRecord::getCreatedAt, startTime)
                .orderByDesc(VoiceRecord::getCreatedAt));

        long confirmed = count(records, VoiceRecord.STATUS_CONFIRMED);
        long severe = count(records, VoiceRecord.STATUS_SEVERE);
        long suspected = count(records, VoiceRecord.STATUS_SUSPECTED);
        long alerts = count(records, VoiceRecord.STATUS_ALERT);
        // 与周报、首页、智能体同一口径：口径只在 MedicationMetrics 实现一次
        MedicationMetrics.Snapshot snapshot = doseTaskService.snapshotOf(
                targetId, plans, today.minusDays(safeDays - 1L), today.plusDays(1), records);

        Map<String, Object> risk = riskScoringService.analyze(targetId, elder.getName(), records, plans);

        List<Map<String, Object>> planItems = new ArrayList<>();
        for (MedicationPlan plan : plans) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("medicineName", plan.getMedicineName());
            item.put("dosage", plan.getDosage());
            item.put("remindTime", plan.getRemindTime() == null ? null : plan.getRemindTime().format(REMIND_FORMATTER));
            item.put("remark", plan.getRemark());
            item.put("stockQuantity", plan.getStockQuantity());
            planItems.add(item);
        }

        List<Map<String, Object>> abnormal = new ArrayList<>();
        for (VoiceRecord record : records) {
            if (record.getStatus() == null) {
                continue;
            }
            int status = record.getStatus();
            if (status != VoiceRecord.STATUS_SEVERE && status != VoiceRecord.STATUS_SUSPECTED && status != VoiceRecord.STATUS_ALERT) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("time", record.getCreatedAt() == null ? null
                    : record.getCreatedAt().format(TIME_FORMATTER));
            item.put("status", status);
            item.put("statusText", statusText(status));
            item.put("asrText", record.getAsrText());
            abnormal.add(item);
            if (abnormal.size() >= 10) {
                break;
            }
        }

        List<EmergencyEvent> sosEvents = emergencyEventService.list(
                Wrappers.<EmergencyEvent>lambdaQuery()
                        .eq(EmergencyEvent::getElderId, targetId)
                        .ge(EmergencyEvent::getCreateTime, startTime)
                        .orderByDesc(EmergencyEvent::getCreateTime)
                        .last("LIMIT 5"));
        List<Map<String, Object>> sosItems = new ArrayList<>();
        for (EmergencyEvent event : sosEvents) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("time", event.getCreateTime() == null ? null
                    : event.getCreateTime().format(TIME_FORMATTER));
            item.put("type", event.getEventType());
            item.put("status", event.getStatus());
            item.put("handleRemark", event.getHandleRemark());
            sosItems.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", targetId);
        data.put("elderName", elder.getName());
        data.put("age", elder.getAge());
        data.put("phoneMasked", maskPhone(elder.getPhone()));
        data.put("startDate", today.minusDays(safeDays - 1L).format(DATE_FORMATTER));
        data.put("endDate", today.format(DATE_FORMATTER));
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));
        // 用 LinkedHashMap 而不是 Map.of：无证据时 adherence 为 null，
        // Map.of 遇到 null 会直接抛 NPE，把「暂无数据」变成 500。
        Map<String, Object> medicalStats = new LinkedHashMap<>();
        medicalStats.put("total", records.size());
        medicalStats.put("confirmed", confirmed);
        medicalStats.put("suspected", suspected);
        medicalStats.put("severe", severe);
        medicalStats.put("alerts", alerts);
        putAdherence(medicalStats, snapshot);
        data.put("stats", medicalStats);
        data.put("plans", planItems);
        data.put("abnormal", abnormal);
        data.put("sosEvents", sosItems);
        data.put("risk", Map.of(
                "score", risk.get("score"),
                "level", risk.get("level"),
                "factors", risk.get("factors"),
                "suggestions", risk.get("suggestions")));
        data.put("disclaimer", "本报告由银铃药守根据老人端确认记录自动生成，仅作就诊沟通参考，不替代医生诊断。");
        return Result.ok(data);
    }

    /**
     * 生成指定老人的近 7 天健康周报；未传 elderId 时默认第一位绑定老人。
     */
    @GetMapping("/weekly")
    public Result<Map<String, Object>> weekly(@RequestParam(required = false) Long elderId) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            return emptyReport();
        }
        Long targetId = elderId != null && elderIds.contains(elderId) ? elderId : elderIds.get(0);
        Elder elder = elderService.getById(targetId);
        String elderName = elder == null ? "老人" + targetId : elder.getName();

        LocalDate today = LocalDate.now();
        LocalDate startDate = today.minusDays(6);
        LocalDateTime startTime = startDate.atStartOfDay();
        // 风险引擎的分母固定是 14 天应服剂次，所以必须喂它 14 天记录；
        // 周报自己的 7 天指标再从这份记录里切出来。
        LocalDateTime riskStartTime = today.minusDays(RiskScoringService.WINDOW_DAYS - 1L).atStartOfDay();

        List<VoiceRecord> windowRecords = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, targetId)
                .ge(VoiceRecord::getCreatedAt, riskStartTime));
        List<VoiceRecord> records = windowRecords.stream()
                .filter(record -> record.getCreatedAt() != null
                        && !record.getCreatedAt().isBefore(startTime))
                .toList();
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, targetId)
                .eq(MedicationPlan::getStatus, 1)
                .orderByAsc(MedicationPlan::getRemindTime));

        Map<String, Object> risk = riskScoringService.analyze(targetId, elderName, windowRecords, plans);

        long confirmed = count(records, VoiceRecord.STATUS_CONFIRMED);
        long suspected = count(records, VoiceRecord.STATUS_SUSPECTED);
        long severe = count(records, VoiceRecord.STATUS_SEVERE);
        long alerts = count(records, VoiceRecord.STATUS_ALERT);
        long total = records.size();
        // 依从率一律走 MedicationMetrics：分母是 max(应服剂次, 已知结果)，
        // 待确认/转写失败不进分母，一条结果都没有时返回 null 而不是 100% 或 0%。
        // 这里自己算 confirmed/total 会与首页、智能体对不上（详见 DoseTaskService#snapshotOf）。
        MedicationMetrics.Snapshot snapshot =
                doseTaskService.snapshotOf(targetId, plans, startDate, today.plusDays(1), records);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", total);
        stats.put("confirmed", confirmed);
        stats.put("suspected", suspected);
        stats.put("severe", severe);
        stats.put("alerts", alerts);
        putAdherence(stats, snapshot);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> trend = (List<Map<String, Object>>) risk.get("trend");
        List<Map<String, Object>> daily = trend.size() > 7
                ? new ArrayList<>(trend.subList(trend.size() - 7, trend.size()))
                : trend;

        List<CommunityWorkOrder> orders = communityWorkOrderService.list(
                Wrappers.<CommunityWorkOrder>lambdaQuery()
                        .eq(CommunityWorkOrder::getElderId, targetId)
                        .ge(CommunityWorkOrder::getCreateTime, startTime)
                        .orderByDesc(CommunityWorkOrder::getCreateTime));
        List<Map<String, Object>> orderItems = new ArrayList<>();
        for (CommunityWorkOrder order : orders.subList(0, Math.min(5, orders.size()))) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orderNo", order.getOrderNo());
            item.put("title", order.getTitle());
            item.put("source", order.getSource());
            item.put("status", order.getStatus());
            item.put("createTime", order.getCreateTime() == null ? null
                    : order.getCreateTime().format(TIME_FORMATTER));
            orderItems.add(item);
        }

        List<Map<String, Object>> planItems = new ArrayList<>();
        for (MedicationPlan plan : plans) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("medicineName", plan.getMedicineName());
            item.put("dosage", plan.getDosage());
            item.put("remindTime", plan.getRemindTime() == null ? null
                    : plan.getRemindTime().format(REMIND_FORMATTER));
            item.put("stockQuantity", plan.getStockQuantity());
            item.put("unitsPerDose", plan.getUnitsPerDose());
            planItems.add(item);
        }

        Map<String, Object> riskBrief = new LinkedHashMap<>();
        riskBrief.put("score", risk.get("score"));
        riskBrief.put("level", risk.get("level"));
        riskBrief.put("levelColor", risk.get("levelColor"));
        riskBrief.put("factors", risk.get("factors"));
        riskBrief.put("suggestions", risk.get("suggestions"));
        riskBrief.put("explain", risk.get("explain"));
        riskBrief.put("baseline", risk.get("baseline"));
        riskBrief.put("forecast", risk.get("forecast"));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", targetId);
        data.put("elderName", elderName);
        data.put("startDate", startDate.format(DATE_FORMATTER));
        data.put("endDate", today.format(DATE_FORMATTER));
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));
        data.put("stats", stats);
        data.put("daily", daily);
        data.put("risk", riskBrief);
        data.put("plans", planItems);
        data.put("workOrderCount", orders.size());
        data.put("workOrders", orderItems);
        data.put("model", "MedGuard-RiskEngine v1（可替换华为云 ModelArts）");
        return Result.ok(data);
    }

    private Result<Map<String, Object>> emptyReport() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", null);
        data.put("elderName", null);
        // 没有绑定老人 = 没有任何证据，依从率写 null 而不是 0 或 100：
        // 空报告上出现一个具体百分比，会让家属以为「系统算过了，结果是这样」。
        Map<String, Object> emptyStats = new LinkedHashMap<>();
        emptyStats.put("total", 0);
        emptyStats.put("confirmed", 0);
        emptyStats.put("suspected", 0);
        emptyStats.put("severe", 0);
        emptyStats.put("alerts", 0);
        putAdherence(emptyStats, MedicationMetrics.of(List.of(), 0));
        data.put("stats", emptyStats);
        data.put("daily", List.of());
        data.put("risk", null);
        data.put("plans", List.of());
        data.put("workOrderCount", 0);
        data.put("workOrders", List.of());
        return Result.ok(data);
    }

    /**
     * 依从率的唯一写法：有证据给数字，没证据给 {@code null}。
     * <p>
     * 三个计数与数字一起下发，因为「依从率 41.2%」离开分母就没有意义——
     * 家属看到 41% 会问「为什么这么低」，报告页要能立刻回答
     * 「应服 79 剂里只有 31 剂确认，其余没收到结果」。
     * {@code adherence} 为 null 时前端显示「暂无数据」，不显示 0%，也不显示 100%。
     */
    private void putAdherence(Map<String, Object> stats, MedicationMetrics.Snapshot snapshot) {
        boolean hasEvidence = snapshot.hasEvidence();
        stats.put("adherence", hasEvidence ? snapshot.roundedRate() : null);
        stats.put("adherenceAvailable", hasEvidence);
        stats.put("due", snapshot.due());
        stats.put("known", snapshot.known());
        stats.put("denominator", snapshot.denominator());
        stats.put("adherenceRule", "依从率 = 已确认剂次 ÷ max(应服剂次, 已知结果剂次)；"
                + "待确认/转写中/审核中/失败不计入分母，没有任何结果时不计算");
    }

    private long count(List<VoiceRecord> records, int status) {
        return records.stream().filter(record -> Integer.valueOf(status).equals(record.getStatus())).count();
    }

    private double round(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private String statusText(int status) {
        return switch (status) {
            case VoiceRecord.STATUS_CONFIRMED -> "已确认";
            case VoiceRecord.STATUS_SEVERE -> "严重漏服";
            case VoiceRecord.STATUS_SUSPECTED -> "疑似漏服";
            case VoiceRecord.STATUS_ALERT -> "需关注";
            default -> "其他";
        };
    }

    /** 手机号脱敏：138****8000 */
    private String maskPhone(String phone) {
        if (phone == null || phone.isBlank() || phone.length() < 7) {
            return phone == null ? "" : phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
