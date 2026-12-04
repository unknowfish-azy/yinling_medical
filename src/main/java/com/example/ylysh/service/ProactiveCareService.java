package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AgentAlert;
import com.example.ylysh.entity.AgentProactiveDialog;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderFollowUp;
import com.example.ylysh.entity.ElderVital;
import com.example.ylysh.entity.IotDevice;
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

    /** 风险分达到该值即预警（可在 care.alert.score-threshold 配置） */
    private static final int DEFAULT_SCORE_THRESHOLD = 40;
    /** 近 14 天漏服次数达到该值也预警（可在 care.alert.missed-threshold 配置） */
    private static final int DEFAULT_MISSED_THRESHOLD = 3;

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
    private final ProactiveDialogService proactiveDialogService;
    private final IotDeviceService iotDeviceService;
    private final MedicationStockService medicationStockService;
    private final ElderVitalService elderVitalService;
    private final ElderFollowUpService elderFollowUpService;
    private final com.example.ylysh.config.CareThresholds thresholds;

    /**
     * 家属手动触发巡检：只扫描自己绑定的老人。
     *
     * @param elderId 指定老人，为空时扫描全部已绑定老人；传入未绑定老人会被拒绝
     */
    public Map<String, Object> scanForFamily(Long elderId) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderId != null) {
            if (!elderIds.contains(elderId)) {
                auditLogService.record("agent.scan.denied", "elder", elderId,
                        "越权巡检未绑定老人", elderId);
                throw new IllegalStateException("无权访问该老人的数据");
            }
            elderIds = List.of(elderId);
        }
        return scan(elderIds, AgentProactiveDialog.TRIGGER_MANUAL);
    }

    /**
     * 定时任务入口：扫描全部老人。
     */
    public Map<String, Object> scanAll() {
        return scanAll(AgentProactiveDialog.TRIGGER_MORNING_REVIEW);
    }

    /**
     * 指定触发类型的全量巡检：晨间全量 + 日间增量共用同一套去重与处置卡逻辑。
     * 同一老人同一天已有预警时直接跳过，不会重复出卡或重复通知。
     */
    public Map<String, Object> scanAll(String triggerType) {
        List<Long> elderIds = elderService.list().stream().map(Elder::getId).collect(Collectors.toList());
        return scan(elderIds, triggerType);
    }

    private Map<String, Object> scan(List<Long> elderIds, String triggerType) {
        int created = 0;
        int skipped = 0;
        int dialogs = 0;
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

            // 除风险分与漏服次数外，补齐四类可直接观测的巡检信号：
            // 连续漏服、设备离线、库存不足、血压/血糖连续偏高。
            // 复诊临近只作为建议写进已有预警，不单独触发，避免把日程提醒变成风险预警。
            List<String> extraFactors = new ArrayList<>();
            List<String> extraSuggestions = new ArrayList<>();
            boolean signal = score >= scoreThreshold() || missed >= missedThreshold();

            long missedDays = missedDays(records);
            if (missedDays >= missedDaysThreshold()) {
                signal = true;
                extraFactors.add("近 7 天有 " + missedDays + " 天出现漏服");
                extraSuggestions.add("重点核对漏服日是否按时服药");
            }
            List<String> offlineDevices = offlineDeviceFactors(elderId);
            if (alertDeviceOffline() && !offlineDevices.isEmpty()) {
                signal = true;
                extraFactors.addAll(offlineDevices);
                extraSuggestions.add("检查设备网络与电量，必要时远程重启");
            }
            List<String> lowStock = lowStockFactors(elderId);
            if (!lowStock.isEmpty()) {
                signal = true;
                extraFactors.addAll(lowStock);
                extraSuggestions.add("尽快补药，避免断药");
            }
            int highVitalDays = highVitalDays(elderId);
            if (highVitalDays >= vitalHighDays()) {
                signal = true;
                extraFactors.add("连续 " + highVitalDays + " 天血压或血糖偏高");
                extraSuggestions.add("复测体征并咨询医生是否需要调整方案");
            }
            extraSuggestions.addAll(followupSuggestions(elderId));

            if (!signal) {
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
            // 风险等级必须走唯一入口：二档压缩会让低风险永远显示为中风险，
            // 工单 SLA 也会从 240 分钟被误压成 60 分钟
            alert.setRiskLevel(ElderRiskIndex.riskLevelCode((int) score));
            alert.setFactors(mergeJoin(risk.get("factors"), extraFactors));
            alert.setSuggestion(mergeJoin(risk.get("suggestions"), extraSuggestions));
            alert.setStatus(ALERT_PENDING);
            alert.setScanDate(today);
            alert.setCreatedAt(LocalDateTime.now());
            int opened = 0;
            try {
                agentAlertMapper.insert(alert);
                created++;
                alerts.add(toVo(alert));
                // 预警之后要有人接话：给每位绑定家属开一段主动对话，开场白带依据
                opened = proactiveDialogService.openForElder(elder, risk, missed, triggerType, alert.getId());
                dialogs += opened;
                // 主动巡检结果同步触达家属，避免只停留在站内面板
                notificationService.notifyElderFamily(elderId,
                        ElderRiskIndex.band((int) score) == ElderRiskIndex.CRITICAL
                                ? NotificationService.SEVERITY_CRITICAL : NotificationService.SEVERITY_WARNING,
                        "agent-alert:" + alert.getId(),
                        "主动巡检预警",
                        elder.getName() + " 风险分 " + score + "，" + alert.getSuggestion());
                log.info("主动巡检发现风险老人：{}，风险分 {}，漏服 {} 次，发起主动对话 {} 段",
                        elder.getName(), score, missed, opened);
            } catch (DuplicateKeyException e) {
                skipped++;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scanned", elderIds.size());
        result.put("created", created);
        result.put("skipped", skipped);
        result.put("dialogs", dialogs);
        result.put("alerts", alerts);
        return result;
    }

    /**
     * 家属端预警列表：只返回自己绑定老人的最近记录，待确认优先。
     *
     * @param elderId 指定老人，为空时返回全部绑定老人的预警
     */
    public List<Map<String, Object>> listForFamily(Long elderId) {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderId != null) {
            if (!elderIds.contains(elderId)) {
                auditLogService.record("agent.alert.list.denied", "elder", elderId,
                        "越权查看未绑定老人的巡检预警", elderId);
                throw new IllegalStateException("无权访问该老人的数据");
            }
            elderIds = List.of(elderId);
        }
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
        String riskLevel = ElderRiskIndex.riskLevelCode(alert.getRiskScore());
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
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
    }

    /** 预警阈值：优先读配置，读不到时退回默认值，保证任务不会因为配置缺失而不预警 */
    private int scoreThreshold() {
        return thresholds == null || thresholds.getAlertScoreThreshold() <= 0
                ? DEFAULT_SCORE_THRESHOLD : thresholds.getAlertScoreThreshold();
    }

    private int missedThreshold() {
        return thresholds == null || thresholds.getAlertMissedThreshold() <= 0
                ? DEFAULT_MISSED_THRESHOLD : thresholds.getAlertMissedThreshold();
    }

    private int missedDaysThreshold() {
        return thresholds == null || thresholds.getAlertMissedDaysThreshold() <= 0
                ? 2 : thresholds.getAlertMissedDaysThreshold();
    }

    private boolean alertDeviceOffline() {
        return thresholds == null || thresholds.isAlertDeviceOffline();
    }

    private int stockDays() {
        return thresholds == null || thresholds.getAlertStockDays() <= 0
                ? 3 : thresholds.getAlertStockDays();
    }

    private int vitalHighDays() {
        return thresholds == null || thresholds.getAlertVitalHighDays() <= 0
                ? 2 : thresholds.getAlertVitalHighDays();
    }

    private int vitalSystolic() {
        return thresholds == null || thresholds.getAlertVitalSystolic() <= 0
                ? 160 : thresholds.getAlertVitalSystolic();
    }

    private double vitalGlucose() {
        return thresholds == null || thresholds.getAlertVitalGlucose() <= 0
                ? 11.1 : thresholds.getAlertVitalGlucose();
    }

    private int followupDays() {
        return thresholds == null || thresholds.getAlertFollowupDays() <= 0
                ? 3 : thresholds.getAlertFollowupDays();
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

    /** 近 7 天出现漏服的天数；一天多次漏服只算一天 */
    private long missedDays(List<VoiceRecord> records) {
        LocalDate from = LocalDate.now().minusDays(7);
        return records.stream()
                .filter(record -> Integer.valueOf(6).equals(record.getStatus())
                        || Integer.valueOf(7).equals(record.getStatus()))
                .map(VoiceRecord::getCreatedAt)
                .filter(Objects::nonNull)
                .map(LocalDateTime::toLocalDate)
                .filter(day -> !day.isBefore(from))
                .distinct()
                .count();
    }

    /** 已绑定且离线的设备，返回可直接写进预警因素的句子 */
    private List<String> offlineDeviceFactors(Long elderId) {
        List<IotDevice> devices = iotDeviceService.listByElderIds(List.of(elderId));
        return devices.stream()
                .filter(device -> Integer.valueOf(0).equals(device.getStatus()))
                .map(device -> "设备离线：" + deviceLabel(device))
                .limit(3)
                .collect(Collectors.toList());
    }

    private List<String> lowStockFactors(Long elderId) {
        return medicationStockService.alerts(List.of(elderId), stockDays()).stream()
                .map(item -> "药品库存不足："
                        + blankTo(String.valueOf(item.get("medicineName")), "未知药品")
                        + " 约剩 " + item.get("daysLeft") + " 天")
                .limit(3)
                .collect(Collectors.toList());
    }

    /** 近 3 天血压/血糖超线天数；一天多次只算一天 */
    private int highVitalDays(Long elderId) {
        List<ElderVital> vitals = elderVitalService.list(Wrappers.<ElderVital>lambdaQuery()
                .eq(ElderVital::getElderId, elderId)
                .in(ElderVital::getVitalType, ElderVital.TYPE_BP, ElderVital.TYPE_GLUCOSE)
                .ge(ElderVital::getMeasuredAt, LocalDateTime.now().minusDays(3)));
        return (int) vitals.stream()
                .filter(this::vitalExceeded)
                .map(vital -> vital.getMeasuredAt() == null ? null : vital.getMeasuredAt().toLocalDate())
                .filter(Objects::nonNull)
                .distinct()
                .count();
    }

    private boolean vitalExceeded(ElderVital vital) {
        if (ElderVital.TYPE_BP.equals(vital.getVitalType())) {
            return vital.getSystolic() != null && vital.getSystolic() >= vitalSystolic();
        }
        if (ElderVital.TYPE_GLUCOSE.equals(vital.getVitalType())) {
            return vital.getValue() != null
                    && vital.getValue().doubleValue() >= vitalGlucose();
        }
        return false;
    }

    private List<String> followupSuggestions(Long elderId) {
        LocalDate today = LocalDate.now();
        LocalDate end = today.plusDays(Math.max(1, followupDays()));
        return elderFollowUpService.list(Wrappers.<ElderFollowUp>lambdaQuery()
                        .eq(ElderFollowUp::getElderId, elderId)
                        .eq(ElderFollowUp::getStatus, ElderFollowUp.STATUS_PLANNED)
                        .ge(ElderFollowUp::getVisitDate, today)
                        .le(ElderFollowUp::getVisitDate, end))
                .stream()
                .map(item -> "复诊临近：" + item.getVisitDate()
                        + (item.getHospital() == null ? "" : " " + item.getHospital())
                        + (item.getDepartment() == null ? "" : " " + item.getDepartment()))
                .limit(2)
                .collect(Collectors.toList());
    }

    private String deviceLabel(IotDevice device) {
        if (device.getDeviceName() != null && !device.getDeviceName().isBlank()) {
            return device.getDeviceName();
        }
        return device.getDeviceSn() == null ? "未命名设备" : device.getDeviceSn();
    }

    /** 风险因素与巡检信号合并去重，避免同一条预警里出现重复句子 */
    private String mergeJoin(Object base, List<String> extra) {
        List<String> parts = new ArrayList<>();
        String baseText = join(base);
        if (baseText != null && !baseText.isBlank()) {
            parts.add(baseText);
        }
        if (extra != null) {
            extra.stream().filter(item -> item != null && !item.isBlank()).forEach(parts::add);
        }
        if (parts.isEmpty()) {
            return null;
        }
        return String.join("、", new java.util.LinkedHashSet<>(parts));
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
