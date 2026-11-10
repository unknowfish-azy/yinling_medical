package com.example.ylysh.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 照护智能体的工具注册表。
 * <p>
 * 所有工具都以当前负责的老人为作用域（elderId 已由编排层校验归属），
 * 查询类工具只读，写操作（转社区工单）标记为 mutating，需用户确认后执行。
 */
@Slf4j
@Component
public class AgentToolRegistry {

    private static final int STATUS_PENDING = 0;
    private static final int STATUS_CONFIRMED = 3;
    private static final int STATUS_ALERT = 5;
    private static final int STATUS_SUSPECTED = 6;
    private static final int STATUS_SEVERE = 7;

    private static final int PLAN_ENABLED = 1;
    private static final int ADHERENCE_DAYS = 14;
    private static final int ALERT_DAYS = 7;

    private static final DateTimeFormatter DOSE_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final Map<String, AgentTool> tools = new LinkedHashMap<>();

    private final ElderService elderService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final EmergencyEventService emergencyEventService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final RiskScoringService riskScoringService;
    private final AuditLogService auditLogService;
    private final CareKnowledgeService careKnowledgeService;

    public AgentToolRegistry(ElderService elderService,
                             MedicationPlanService medicationPlanService,
                             VoiceRecordService voiceRecordService,
                             EmergencyEventService emergencyEventService,
                             CommunityWorkOrderService communityWorkOrderService,
                             RiskScoringService riskScoringService,
                             AuditLogService auditLogService,
                             CareKnowledgeService careKnowledgeService) {
        this.elderService = elderService;
        this.medicationPlanService = medicationPlanService;
        this.voiceRecordService = voiceRecordService;
        this.emergencyEventService = emergencyEventService;
        this.communityWorkOrderService = communityWorkOrderService;
        this.riskScoringService = riskScoringService;
        this.auditLogService = auditLogService;
        this.careKnowledgeService = careKnowledgeService;
        register();
    }

    private void register() {
        tools.put("elder.profile", new AgentTool("elder.profile", "老人档案",
                "查询老人年龄、联系电话与照护关系", false, this::profile));
        tools.put("plan.list", new AgentTool("plan.list", "用药计划",
                "查询当前启用的用药计划、剂量与提醒时间", false, this::plans));
        tools.put("record.adherence", new AgentTool("record.adherence", "依从率统计",
                "统计近 14 天服药依从率与漏服次数", false, this::adherence));
        tools.put("record.alerts", new AgentTool("record.alerts", "异常预警",
                "查询近 7 天需关注的语音异常记录", false, this::alerts));
        tools.put("risk.score", new AgentTool("risk.score", "AI 风险评分",
                "计算可解释风险分与未来 24 小时漏服预测", false, this::risk));
        tools.put("sos.pending", new AgentTool("sos.pending", "未处理呼救",
                "查询尚未处理的 SOS 呼救事件", false, this::pendingSos));
        tools.put("knowledge.search", new AgentTool("knowledge.search", "用药护理知识库",
                "检索服药时间、漏服处理、慢病用药与防跌倒等护理科普，回答时给出处", false, this::knowledge));
        tools.put("workorder.create", new AgentTool("workorder.create", "转社区工单",
                "把高风险老人转给社区网格员/医生，带 SLA 时限", true, this::createWorkOrder));
    }

    public Optional<AgentTool> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    public Collection<AgentTool> all() {
        return tools.values();
    }

    public List<Map<String, Object>> describe() {
        return tools.values().stream().map(tool -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", tool.name());
            item.put("title", tool.title());
            item.put("description", tool.description());
            item.put("mutating", tool.mutating());
            return item;
        }).collect(Collectors.toList());
    }

    // ------------------------------------------------------------------
    // 工具实现
    // ------------------------------------------------------------------

    private Map<String, Object> profile(Map<String, Object> args) {
        Long elderId = elderId(args);
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return result("未找到该老人档案", Map.of());
        }
        StringBuilder summary = new StringBuilder(elder.getName());
        if (elder.getAge() != null) {
            summary.append("，").append(elder.getAge()).append(" 岁");
        }
        if (elder.getPhone() != null && !elder.getPhone().isBlank()) {
            summary.append("，联系电话 ").append(elder.getPhone());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("name", elder.getName());
        data.put("age", elder.getAge());
        data.put("phone", elder.getPhone());
        return result(summary.toString(), data);
    }

    private Map<String, Object> plans(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, PLAN_ENABLED));
        plans.sort(Comparator.comparing(MedicationPlan::getRemindTime,
                Comparator.nullsLast(Comparator.naturalOrder())));

        if (plans.isEmpty()) {
            return result("当前没有启用中的用药计划", Map.of("count", 0));
        }

        List<Map<String, Object>> items = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        for (MedicationPlan plan : plans) {
            Map<String, Object> item = new LinkedHashMap<>();
            String time = plan.getRemindTime() == null ? "未设置时间" : plan.getRemindTime().format(DOSE_FORMATTER);
            item.put("time", time);
            item.put("medicineName", plan.getMedicineName());
            item.put("dosage", plan.getDosage());
            items.add(item);
            parts.add(time + " " + plan.getMedicineName()
                    + (plan.getDosage() == null || plan.getDosage().isBlank() ? "" : " " + plan.getDosage()));
        }
        String summary = "当前启用 " + plans.size() + " 条用药计划：" + String.join("；", parts);
        return result(summary, Map.of("count", plans.size(), "plans", items));
    }

    private Map<String, Object> adherence(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(ADHERENCE_DAYS)));
        long total = records.size();
        long confirmed = count(records, STATUS_CONFIRMED);
        long suspected = count(records, STATUS_SUSPECTED);
        long severe = count(records, STATUS_SEVERE);
        long pending = count(records, STATUS_PENDING);
        long alert = count(records, STATUS_ALERT);
        double rate = total == 0 ? 100.0 : Math.round(confirmed * 1000.0 / total) / 10.0;

        String summary = total == 0
                ? "近 " + ADHERENCE_DAYS + " 天没有服药记录"
                : "近 " + ADHERENCE_DAYS + " 天共 " + total + " 条记录，已确认 " + confirmed
                        + " 次，依从率 " + rate + "%，其中疑似漏服 " + suspected + " 次、严重漏服 "
                        + severe + " 次、待确认 " + pending + " 条、需关注 " + alert + " 条";

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", ADHERENCE_DAYS);
        data.put("records", total);
        data.put("confirmed", confirmed);
        data.put("suspected", suspected);
        data.put("severe", severe);
        data.put("pending", pending);
        data.put("alert", alert);
        data.put("rate", rate);
        return result(summary, data);
    }

    private Map<String, Object> alerts(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, STATUS_ALERT)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(ALERT_DAYS))
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT 5"));
        if (records.isEmpty()) {
            return result("近 " + ALERT_DAYS + " 天没有需关注的语音异常", Map.of("count", 0));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (VoiceRecord record : records) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("time", record.getCreatedAt() == null ? null : record.getCreatedAt().format(TIME_FORMATTER));
            item.put("text", record.getAsrText());
            items.add(item);
        }
        String latest = records.get(0).getAsrText();
        String summary = "近 " + ALERT_DAYS + " 天有 " + records.size() + " 条需关注记录"
                + (latest == null || latest.isBlank() ? "" : "，最近一次说「" + latest + "」");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", records.size());
        data.put("items", items);
        return result(summary, data);
    }

    private Map<String, Object> risk(Map<String, Object> args) {
        Long elderId = elderId(args);
        Elder elder = elderService.getById(elderId);
        String elderName = elder == null ? String.valueOf(args.get("elderName")) : elder.getName();
        Map<String, Object> risk = riskScoringService.analyze(elderId, elderName, recentRecords(elderId),
                enabledPlans(elderId));

        List<String> factors = strings(risk.get("factors"));
        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = (Map<String, Object>) risk.get("forecast");
        String summary = "AI 风险分 " + risk.get("score") + "（" + risk.get("level") + "），主要因素："
                + (factors.isEmpty() ? "无明显异常" : String.join("、", factors))
                + "；未来 24 小时预计漏服 " + forecast.get("expectedMissed") + " 次";

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("score", risk.get("score"));
        data.put("level", risk.get("level"));
        data.put("factors", factors);
        data.put("suggestions", risk.get("suggestions"));
        data.put("adherence", (risk.get("stats") instanceof Map<?, ?> stats) ? stats.get("adherence") : null);
        data.put("forecast", forecast);
        return result(summary, data);
    }

    private Map<String, Object> pendingSos(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<EmergencyEvent> events = emergencyEventService.list(Wrappers.<EmergencyEvent>lambdaQuery()
                .eq(EmergencyEvent::getElderId, elderId)
                .eq(EmergencyEvent::getStatus, 0)
                .orderByDesc(EmergencyEvent::getCreateTime)
                .last("LIMIT 5"));
        if (events.isEmpty()) {
            return result("当前没有未处理的呼救事件", Map.of("count", 0));
        }
        EmergencyEvent latest = events.get(0);
        String summary = "当前有 " + events.size() + " 条未处理呼救，最近一次在 "
                + (latest.getCreateTime() == null ? "未知时间" : latest.getCreateTime().format(TIME_FORMATTER))
                + (latest.getEscalateTime() != null ? "，且已升级通知第二联系人" : "");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", events.size());
        data.put("latestTime", latest.getCreateTime() == null ? null
                : latest.getCreateTime().format(TIME_FORMATTER));
        data.put("notifyLevel", latest.getNotifyLevel());
        return result(summary, data);
    }

    /** 用药护理知识库检索：返回可引用的科普条目，避免模型自由发挥 */
    private Map<String, Object> knowledge(Map<String, Object> args) {
        String query = args.get("query") == null ? "" : String.valueOf(args.get("query"));
        List<Map<String, Object>> hits = careKnowledgeService.search(query, 3);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", hits.size());
        data.put("hits", hits);
        if (hits.isEmpty()) {
            return result("知识库暂未收录与「" + query + "」相关的内容，建议咨询医生或药师。", data);
        }
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            parts.add((i + 1) + ".《" + hits.get(i).get("title") + "》" + hits.get(i).get("content"));
        }
        return result("知识库命中 " + hits.size() + " 条：" + String.join(" ", parts)
                + "（以上为健康科普，具体请遵医嘱）", data);
    }

    private Map<String, Object> createWorkOrder(Map<String, Object> args) {
        Long elderId = elderId(args);
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return result("老人档案不存在，无法转单", Map.of());
        }

        CommunityWorkOrder existing = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .eq(CommunityWorkOrder::getElderId, elderId)
                                .ne(CommunityWorkOrder::getStatus, 2)
                                .and(scope -> scope.eq(CommunityWorkOrder::getSource, "agent")
                                        .or().likeRight(CommunityWorkOrder::getTitle, "AI 照护助手"))
                                .orderByDesc(CommunityWorkOrder::getCreateTime)
                                .last("LIMIT 1"))
                .stream()
                .findFirst()
                .orElse(null);
        if (existing != null) {
            Map<String, Object> data = workOrderData(existing);
            data.put("alreadyCreated", true);
            return result("已有未完成的照护工单 " + existing.getOrderNo() + "，无需重复创建", data);
        }

        Map<String, Object> risk = riskScoringService.analyze(elderId, elder.getName(),
                recentRecords(elderId), enabledPlans(elderId));
        int score = ((Number) risk.get("score")).intValue();
        String riskLevel = score >= 60 ? "high" : score >= 40 ? "medium" : "low";
        List<String> factors = strings(risk.get("factors"));
        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = (Map<String, Object>) risk.get("forecast");
        String content = "AI 照护助手转单：风险分 " + score + "（" + risk.get("level") + "）。主要因素："
                + (factors.isEmpty() ? "无明显异常" : String.join("、", factors))
                + "。未来 24 小时预计漏服 " + forecast.get("expectedMissed") + " 次。";

        CommunityWorkOrder order = communityWorkOrderService.createOrder(elderId, elder.getName(),
                elder.getPhone(), "agent", "AI 照护助手转单：" + elder.getName() + " 风险分 " + score,
                content, riskLevel);
        auditLogService.record("agent.work_order.create", "community_work_order", order.getId(),
                "智能体转社区工单，老人 " + elder.getName() + "，风险分 " + score, elderId);

        Map<String, Object> data = workOrderData(order);
        data.put("alreadyCreated", false);
        return result("已创建社区工单 " + order.getOrderNo() + "，SLA " + order.getSlaMinutes()
                + " 分钟，处理人 " + (order.getAssigneeName() == null ? "待派单" : order.getAssigneeName()), data);
    }

    // ------------------------------------------------------------------
    // 内部方法
    // ------------------------------------------------------------------

    private Map<String, Object> workOrderData(CommunityWorkOrder order) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", order.getId());
        data.put("orderNo", order.getOrderNo());
        data.put("riskLevel", order.getRiskLevel());
        data.put("slaMinutes", order.getSlaMinutes());
        data.put("assigneeName", order.getAssigneeName());
        return data;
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

    private long count(List<VoiceRecord> records, int status) {
        return records.stream().filter(record -> Integer.valueOf(status).equals(record.getStatus())).count();
    }

    private List<String> strings(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(Objects::nonNull).map(String::valueOf).collect(Collectors.toList());
    }

    private Long elderId(Map<String, Object> args) {
        return ((Number) args.get("elderId")).longValue();
    }

    private Map<String, Object> result(String summary, Map<String, Object> data) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("data", data);
        return result;
    }
}
