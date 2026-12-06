package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderRiskIndex;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.RiskModelService;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 家属端 AI 用药风险预测。
 * <p>
 * 本控制器只负责取数与聚合，评分模型由 {@link RiskScoringService} 提供，
 * 后续可整体替换为华为云 ModelArts 在线推理服务，接口协议保持不变。
 */
@RestController
@RequestMapping("/api/risk")
@RequiredArgsConstructor
public class RiskController {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final RiskScoringService riskScoringService;
    private final RiskModelService riskModelService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final AuditLogService auditLogService;

    /**
     * 风险预测结果：overall 为当前账号下风险最高的老人，elders 为逐人明细。
     */
    @GetMapping("/prediction")
    public Result<Map<String, Object>> prediction() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", riskModelService.summary());
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));

        if (elderIds.isEmpty()) {
            data.put("elders", List.of());
            data.put("overall", null);
            return Result.ok(data);
        }

        Map<Long, String> elderNames = elderService.listByIds(elderIds).stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        LocalDateTime windowStart = LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS);
        Map<Long, List<VoiceRecord>> recordsByElder = voiceRecordService.list(
                        Wrappers.<VoiceRecord>lambdaQuery()
                                .in(VoiceRecord::getElderId, elderIds)
                                .ge(VoiceRecord::getCreatedAt, windowStart))
                .stream()
                .collect(Collectors.groupingBy(VoiceRecord::getElderId));

        Map<Long, List<MedicationPlan>> plansByElder = medicationPlanService.list(
                        Wrappers.<MedicationPlan>lambdaQuery()
                                .in(MedicationPlan::getElderId, elderIds)
                                .eq(MedicationPlan::getStatus, 1))
                .stream()
                .collect(Collectors.groupingBy(MedicationPlan::getElderId));

        Map<Long, CommunityWorkOrder> openOrders = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .in(CommunityWorkOrder::getElderId, elderIds)
                                .ne(CommunityWorkOrder::getStatus, 2)
                                .and(scope -> scope.eq(CommunityWorkOrder::getSource, "risk")
                                        .or().likeRight(CommunityWorkOrder::getTitle, "AI 风险预警")))
                .stream()
                .sorted(Comparator.comparing(CommunityWorkOrder::getCreateTime,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .collect(Collectors.toMap(CommunityWorkOrder::getElderId, order -> order, (a, b) -> a));

        // OPT-02：循环外一次性预取全体老人的融合信号（心率异常/跌倒/夜间外出），
        // 原实现每位老人 3 次 DB 查询，N 位老人即 3N 次往返
        Map<Long, RiskScoringService.Fusion> fusionByElder =
                riskScoringService.prefetchFusion(elderIds, LocalDateTime.now());

        List<Map<String, Object>> elders = new ArrayList<>();
        for (Long elderId : elderIds) {
            List<VoiceRecord> records = recordsByElder.getOrDefault(elderId, List.of());
            Map<String, Object> item = riskScoringService.analyze(elderId,
                    elderNames.getOrDefault(elderId, "老人" + elderId),
                    records, plansByElder.getOrDefault(elderId, List.of()),
                    fusionByElder.get(elderId));
            item.put("openWorkOrder", openWorkOrderVo(openOrders.get(elderId)));
            elders.add(item);
        }
        elders.sort(Comparator.comparingInt(item -> -((Number) item.get("score")).intValue()));

        data.put("elders", elders);
        data.put("overall", elders.get(0));
        return Result.ok(data);
    }

    /**
     * 高风险老人一键转社区工单：按当前风险分与 24 小时预测生成工单内容，
     * 复用社区侧的自动派单与 SLA 机制，形成“预测 → 干预 → 闭环”。
     */
    @PostMapping("/elder/{elderId}/work-order")
    public Result<Map<String, Object>> createWorkOrder(@PathVariable Long elderId) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (!elderIds.contains(elderId)) {
            return Result.fail("无权操作该老人");
        }
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return Result.fail("老人不存在");
        }

        LocalDateTime windowStart = LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, windowStart));
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, 1));
        Map<String, Object> risk = riskScoringService.analyze(elderId, elder.getName(), records, plans);

        int score = ((Number) risk.get("score")).intValue();
        String riskLevel = ElderRiskIndex.riskLevelCode(score);
        List<String> factors = ((List<?>) risk.get("factors")).stream()
                .map(String::valueOf)
                .collect(Collectors.toList());
        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = (Map<String, Object>) risk.get("forecast");
        String content = "AI 风险分 " + score + "（" + risk.get("level") + "）。主要因素："
                + String.join("、", factors)
                + "。未来 24 小时预计漏服 " + forecast.get("expectedMissed")
                + " 次，重点时段 " + forecast.get("peakAt")
                + "（" + forecast.get("peakMedicine") + "）。";

        CommunityWorkOrder existing = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .eq(CommunityWorkOrder::getElderId, elderId)
                                .ne(CommunityWorkOrder::getStatus, 2)
                                .and(scope -> scope.eq(CommunityWorkOrder::getSource, "risk")
                                        .or().likeRight(CommunityWorkOrder::getTitle, "AI 风险预警"))
                                .orderByDesc(CommunityWorkOrder::getCreateTime)
                                .last("LIMIT 1"))
                .stream()
                .findFirst()
                .orElse(null);
        if (existing != null) {
            return Result.ok(workOrderData(existing, score, String.valueOf(risk.get("level")), true));
        }

        CommunityWorkOrder order = communityWorkOrderService.createOrder(elderId, elder.getName(),
                elder.getPhone(), "risk", "AI 风险预警：" + elder.getName() + " 风险分 " + score,
                content, riskLevel);
        auditLogService.record("risk.work_order.create", "community_work_order", order.getId(),
                "AI 风险一键转社区工单，老人 " + elder.getName() + "，风险分 " + score + "，等级 " + riskLevel,
                elderId);
        return Result.ok(workOrderData(order, score, String.valueOf(risk.get("level")), false));
    }

    /** 已有未完成的风险工单时返回该工单，前端据此把按钮显示为「已转单」 */
    private Map<String, Object> workOrderData(CommunityWorkOrder order, int score, String level,
                                              boolean alreadyCreated) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", order.getId());
        data.put("orderNo", order.getOrderNo());
        data.put("riskLevel", order.getRiskLevel());
        data.put("slaMinutes", order.getSlaMinutes());
        data.put("deadline", order.getDeadline() == null ? null : order.getDeadline().format(TIME_FORMATTER));
        data.put("assigneeName", order.getAssigneeName());
        data.put("assigneeRole", order.getAssigneeRole());
        data.put("score", score);
        data.put("level", level);
        data.put("alreadyCreated", alreadyCreated);
        return data;
    }

    /** 风险预测里每个老人的未完成风险工单摘要，没有则返回 null */
    private Map<String, Object> openWorkOrderVo(CommunityWorkOrder order) {
        if (order == null) {
            return null;
        }
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", order.getId());
        vo.put("orderNo", order.getOrderNo());
        vo.put("status", order.getStatus());
        vo.put("createTime", order.getCreateTime() == null ? null
                : order.getCreateTime().format(TIME_FORMATTER));
        return vo;
    }
}
