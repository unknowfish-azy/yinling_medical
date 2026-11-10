package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AgentAlert;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.AgentAlertMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 主动巡检智能体：每天扫描老人风险，超过阈值即生成待确认预警。
 * <p>
 * 与问答式智能体的区别在于"主动发现"：不需要家属提问，
 * 系统自己拉取记录、计算风险、给出建议，家属只需确认是否转社区工单。
 * 同一老人同一天只会产生一条预警（数据库唯一键 + 前置查重双保险）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProactiveCareService {

    private static final int ALERT_PENDING = 0;
    private static final int ALERT_CONVERTED = 1;
    private static final int ALERT_DISMISSED = 2;

    /** 风险分达到该值即预警 */
    private static final int SCORE_THRESHOLD = 40;
    /** 近 14 天漏服次数达到该值也预警（依从性异常波动） */
    private static final int MISSED_THRESHOLD = 3;
    private static final int PLAN_ENABLED = 1;

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final AgentAlertMapper agentAlertMapper;
    private final ElderService elderService;
    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final RiskScoringService riskScoringService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;
    private final NotificationService notificationService;

    /**
     * 家属手动触发巡检：只扫描自己绑定的老人。
     */
    public Map<String, Object> scanForFamily() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        return scan(elderIds);
    }

    /**
     * 定时任务入口：扫描全部老人。
     */
    public Map<String, Object> scanAll() {
        List<Long> elderIds = elderService.list().stream().map(Elder::getId).collect(Collectors.toList());
        return scan(elderIds);
    }

    private Map<String, Object> scan(List<Long> elderIds) {
        int created = 0;
        int skipped = 0;
        List<Map<String, Object>> alerts = new ArrayList<>();
        LocalDate today = LocalDate.now();

        for (Long elderId : elderIds) {
            Elder elder = elderService.getById(elderId);
            if (elder == null) {
                continue;
            }
            List<VoiceRecord> records = recentRecords(elderId);
            long missed = records.stream()
                    .filter(record -> Integer.valueOf(6).equals(record.getStatus())
                            || Integer.valueOf(7).equals(record.getStatus()))
                    .count();
            Map<String, Object> risk = riskScoringService.analyze(elderId, elder.getName(), records,
                    enabledPlans(elderId));
            int score = ((Number) risk.get("score")).intValue();

            if (score < SCORE_THRESHOLD && missed < MISSED_THRESHOLD) {
                continue;
            }
            long exists = agentAlertMapper.selectCount(Wrappers.<AgentAlert>lambdaQuery()
                    .eq(AgentAlert::getElderId, elderId)
                    .eq(AgentAlert::getScanDate, today));
            if (exists > 0) {
                skipped++;
                continue;
            }

            AgentAlert alert = new AgentAlert();
            alert.setElderId(elderId);
            alert.setElderName(elder.getName());
            alert.setRiskScore(score);
            alert.setRiskLevel(score >= 60 ? "high" : "medium");
            alert.setFactors(join(risk.get("factors")));
            alert.setSuggestion(join(risk.get("suggestions")));
            alert.setStatus(ALERT_PENDING);
            alert.setScanDate(today);
            alert.setCreatedAt(LocalDateTime.now());
            try {
                agentAlertMapper.insert(alert);
                created++;
                alerts.add(toVo(alert));
                // 主动巡检结果同步触达家属，避免只停留在站内面板
                notificationService.notifyElderFamily(elderId,
                        score >= 60 ? NotificationService.SEVERITY_CRITICAL : NotificationService.SEVERITY_WARNING,
                        "agent-alert:" + alert.getId(),
                        "主动巡检预警",
                        elder.getName() + " 风险分 " + score + "，" + alert.getSuggestion());
                log.info("主动巡检发现风险老人：{}，风险分 {}，漏服 {} 次", elder.getName(), score, missed);
            } catch (DuplicateKeyException e) {
                skipped++;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scanned", elderIds.size());
        result.put("created", created);
        result.put("skipped", skipped);
        result.put("alerts", alerts);
        return result;
    }

    /**
     * 家属端预警列表：只返回自己绑定老人的最近记录，待确认优先。
     */
    public List<Map<String, Object>> listForFamily() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            return List.of();
        }
        return agentAlertMapper.selectList(Wrappers.<AgentAlert>lambdaQuery()
                        .in(AgentAlert::getElderId, elderIds)
                        .ge(AgentAlert::getScanDate, LocalDate.now().minusDays(7))
                        .orderByAsc(AgentAlert::getStatus)
                        .orderByDesc(AgentAlert::getCreatedAt)
                        .last("LIMIT 20"))
                .stream()
                .map(this::toVo)
                .collect(Collectors.toList());
    }

    /**
     * 确认转社区工单：校验归属与状态，幂等防止重复点击。
     */
    public Map<String, Object> confirm(Long alertId) {
        AgentAlert alert = requireOwnedPending(alertId);
        Elder elder = elderService.getById(alert.getElderId());
        String riskLevel = alert.getRiskScore() >= 60 ? "high" : "medium";
        String content = "主动巡检发现风险分 " + alert.getRiskScore() + "。主要因素："
                + blankTo(alert.getFactors(), "无明显异常") + "。建议：" + blankTo(alert.getSuggestion(), "电话核实并关注用药情况") + "。";

        CommunityWorkOrder order = communityWorkOrderService.createOrder(alert.getElderId(),
                alert.getElderName(), elder == null ? null : elder.getPhone(), "agent",
                "AI 巡检预警：" + alert.getElderName() + " 风险分 " + alert.getRiskScore(),
                content, riskLevel);

        alert.setStatus(ALERT_CONVERTED);
        alert.setWorkOrderId(order.getId());
        alert.setHandledAt(LocalDateTime.now());
        alert.setHandledBy(UserContext.getUserId());
        agentAlertMapper.updateById(alert);
        auditLogService.record("agent.alert.confirm", "agent_alert", alert.getId(),
                "确认巡检预警并转工单 " + order.getOrderNo(), alert.getElderId());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("alertId", alert.getId());
        data.put("orderId", order.getId());
        data.put("orderNo", order.getOrderNo());
        data.put("slaMinutes", order.getSlaMinutes());
        data.put("assigneeName", order.getAssigneeName());
        return data;
    }

    /**
     * 忽略预警：保留记录用于复盘，不删除数据。
     */
    public void dismiss(Long alertId) {
        AgentAlert alert = requireOwnedPending(alertId);
        alert.setStatus(ALERT_DISMISSED);
        alert.setHandledAt(LocalDateTime.now());
        alert.setHandledBy(UserContext.getUserId());
        agentAlertMapper.updateById(alert);
        auditLogService.record("agent.alert.dismiss", "agent_alert", alert.getId(),
                "忽略巡检预警", alert.getElderId());
    }

    private AgentAlert requireOwnedPending(Long alertId) {
        AgentAlert alert = alertId == null ? null : agentAlertMapper.selectById(alertId);
        if (alert == null) {
            throw new IllegalStateException("预警记录不存在");
        }
        if (!Integer.valueOf(ALERT_PENDING).equals(alert.getStatus())) {
            throw new IllegalStateException("该预警已处理，请刷新列表");
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(alert.getElderId())) {
            auditLogService.record("agent.alert.denied", "agent_alert", alertId,
                    "越权处理未绑定老人的巡检预警", alert.getElderId());
            throw new IllegalStateException("无权处理该预警");
        }
        return alert;
    }

    private List<VoiceRecord> recentRecords(Long elderId) {
        return voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS)));
    }

    private List<MedicationPlan> enabledPlans(Long elderId) {
        return medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, PLAN_ENABLED));
    }

    private Map<String, Object> toVo(AgentAlert alert) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", alert.getId());
        item.put("elderId", alert.getElderId());
        item.put("elderName", alert.getElderName());
        item.put("riskScore", alert.getRiskScore());
        item.put("riskLevel", alert.getRiskLevel());
        item.put("factors", alert.getFactors());
        item.put("suggestion", alert.getSuggestion());
        item.put("status", alert.getStatus());
        item.put("createdAt", alert.getCreatedAt() == null ? null : alert.getCreatedAt().format(TIME_FORMATTER));
        item.put("canConfirm", Integer.valueOf(ALERT_PENDING).equals(alert.getStatus()));
        return item;
    }

    private String join(Object value) {
        if (!(value instanceof List<?> list)) {
            return null;
        }
        String text = list.stream().filter(Objects::nonNull).map(String::valueOf)
                .collect(Collectors.joining("、"));
        return text.isBlank() ? null : text;
    }

    private String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
