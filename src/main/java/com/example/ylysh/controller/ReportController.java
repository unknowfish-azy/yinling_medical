package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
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

    private static final int STATUS_CONFIRMED = 3;
    private static final int STATUS_ALERT = 5;
    private static final int STATUS_SUSPECTED = 6;
    private static final int STATUS_SEVERE = 7;

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter REMIND_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final RiskScoringService riskScoringService;
    private final CommunityWorkOrderService communityWorkOrderService;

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

        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, targetId)
                .ge(VoiceRecord::getCreatedAt, startTime));
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, targetId)
                .eq(MedicationPlan::getStatus, 1)
                .orderByAsc(MedicationPlan::getRemindTime));

        Map<String, Object> risk = riskScoringService.analyze(targetId, elderName, records, plans);

        long confirmed = count(records, STATUS_CONFIRMED);
        long suspected = count(records, STATUS_SUSPECTED);
        long severe = count(records, STATUS_SEVERE);
        long alerts = count(records, STATUS_ALERT);
        long total = records.size();
        double adherence = total == 0 ? 100.0 : round(confirmed * 100.0 / total);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", total);
        stats.put("confirmed", confirmed);
        stats.put("suspected", suspected);
        stats.put("severe", severe);
        stats.put("alerts", alerts);
        stats.put("adherence", adherence);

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
        data.put("stats", Map.of("total", 0, "confirmed", 0, "suspected", 0,
                "severe", 0, "alerts", 0, "adherence", 0));
        data.put("daily", List.of());
        data.put("risk", null);
        data.put("plans", List.of());
        data.put("workOrderCount", 0);
        data.put("workOrders", List.of());
        return Result.ok(data);
    }

    private long count(List<VoiceRecord> records, int status) {
        return records.stream().filter(record -> Integer.valueOf(status).equals(record.getStatus())).count();
    }

    private double round(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
