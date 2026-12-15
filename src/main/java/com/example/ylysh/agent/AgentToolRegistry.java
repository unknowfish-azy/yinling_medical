package com.example.ylysh.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AgentCareTask;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderVital;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AgentCareTaskService;
import com.example.ylysh.service.AgentLongMemoryService;
import com.example.ylysh.service.AgentTrendService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.DoseCheckService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.DrugInteractionService;
import com.example.ylysh.service.ElderRiskIndex;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.ElderVitalService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.EvidenceVerificationService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.LocationService;
import com.example.ylysh.service.MedicalRecordService;
import com.example.ylysh.service.MedicationMetrics;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.VitalRules;
import com.example.ylysh.service.VoiceRecordService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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

    private static final int ADHERENCE_DAYS = 14;
    private static final int ALERT_DAYS = 7;

    private static final DateTimeFormatter DOSE_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    /** 病历与剂量结论的统一声明：给的是记录与提示，不是诊断 */
    private static final String DISCLAIMER = AgentDisclaimer.RECORD;

    private final Map<String, AgentTool> tools = new LinkedHashMap<>();

    private final ElderService elderService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final EmergencyEventService emergencyEventService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final RiskScoringService riskScoringService;
    private final AuditLogService auditLogService;
    private final CareKnowledgeService careKnowledgeService;
    /** 图谱检索：为 knowledge.search 补充跨条目关联与多跳证据 */
    private final GraphRetriever graphRetriever;
    private final LocationService locationService;
    private final IotDeviceService iotDeviceService;
    private final EvidenceVerificationService evidenceVerificationService;
    private final DoseTaskService doseTaskService;
    private final DoseCheckService doseCheckService;
    private final MedicalRecordService medicalRecordService;
    private final NotificationService notificationService;
    private final AgentLongMemoryService longMemoryService;
    private final AgentCareTaskService careTaskService;
    private final AgentTrendService trendService;
    private final ElderVitalService elderVitalService;
    private final DrugInteractionService drugInteractionService;
    /** 家庭端扩展工具：应服看板、记录明细、体征汇总、复诊、提醒、库存、通知、成员等 */
    private final AgentFamilyToolCatalog familyToolCatalog;
    /** 社区侧工单工具：工单查询、状态流转与分类字典管理 */
    private final AgentCommunityToolCatalog communityToolCatalog;

    /** 照片/录音存储根目录，与上传接口保持一致，用于校验路径不越界 */
    @org.springframework.beans.factory.annotation.Value("${voice.upload-dir:}")
    private String uploadDir;

    public AgentToolRegistry(ElderService elderService,
                             MedicationPlanService medicationPlanService,
                             VoiceRecordService voiceRecordService,
                             EmergencyEventService emergencyEventService,
                             CommunityWorkOrderService communityWorkOrderService,
                             RiskScoringService riskScoringService,
                             AuditLogService auditLogService,
                             CareKnowledgeService careKnowledgeService,
                             GraphRetriever graphRetriever,
                             LocationService locationService,
                             IotDeviceService iotDeviceService,
                             EvidenceVerificationService evidenceVerificationService,
                             DoseTaskService doseTaskService,
                             DoseCheckService doseCheckService,
                             MedicalRecordService medicalRecordService,
                             NotificationService notificationService,
                             AgentLongMemoryService longMemoryService,
                             AgentCareTaskService careTaskService,
                             AgentTrendService trendService,
                             ElderVitalService elderVitalService,
                             DrugInteractionService drugInteractionService,
                             AgentFamilyToolCatalog familyToolCatalog,
                             AgentCommunityToolCatalog communityToolCatalog) {
        this.elderService = elderService;
        this.medicationPlanService = medicationPlanService;
        this.voiceRecordService = voiceRecordService;
        this.emergencyEventService = emergencyEventService;
        this.communityWorkOrderService = communityWorkOrderService;
        this.riskScoringService = riskScoringService;
        this.auditLogService = auditLogService;
        this.careKnowledgeService = careKnowledgeService;
        this.graphRetriever = graphRetriever;
        this.locationService = locationService;
        this.iotDeviceService = iotDeviceService;
        this.evidenceVerificationService = evidenceVerificationService;
        this.doseTaskService = doseTaskService;
        this.doseCheckService = doseCheckService;
        this.medicalRecordService = medicalRecordService;
        this.notificationService = notificationService;
        this.longMemoryService = longMemoryService;
        this.careTaskService = careTaskService;
        this.trendService = trendService;
        this.elderVitalService = elderVitalService;
        this.drugInteractionService = drugInteractionService;
        this.familyToolCatalog = familyToolCatalog;
        this.communityToolCatalog = communityToolCatalog;
        register();
    }

    private void register() {
        tools.put("elder.profile", new AgentTool("elder.profile", "老人基本信息",
                "查询老人的年龄、联系电话与照护关系。不含既往诊断、过敏史与体征——"
                        + "问「有什么病 / 得过什么 / 对什么过敏 / 肾功能」请用 medical.record",
                false, this::profile).withCacheTtl(600));
        tools.put("medical.record", new AgentTool("medical.record", "既往病史与过敏史",
                "查询已录入的既往诊断、过敏史与关键体征（体重、eGFR、肝功能、ALT），"
                        + "用于解释用药安全性与剂量依据；未建档时明确返回未录入", false,
                parameters(param("category", "string",
                                "查询类别：all 全部（默认）、diagnosis 诊断病史、allergy 过敏史、vitals 关键体征"),
                        param("keyword", "string", "按病名或过敏原过滤，如「糖尿病」「青霉素」")),
                this::medicalRecord));
        tools.put("plan.list", new AgentTool("plan.list", "用药计划",
                "查询当前启用的用药计划、剂量、提醒时间、餐前餐后与药物关键性", false,
                this::plans).withCacheTtl(180));
        tools.put("record.adherence", new AgentTool("record.adherence", "依从率统计",
                "按应服剂次口径统计服药依从率与漏服次数，可按天数查询", false,
                parameters(param("days", "integer", "统计天数，1~90，默认 14；问「今天」传 1，问「这周」传 7")),
                this::adherence).withCacheTtl(60));
        tools.put("record.alerts", new AgentTool("record.alerts", "异常预警",
                "查询近若干天需关注的语音异常记录", false,
                parameters(param("days", "integer", "回看天数，1~90，默认 7")),
                this::alerts).withCacheTtl(60));
        tools.put("risk.score", new AgentTool("risk.score", "AI 风险评分",
                "计算可解释风险分、融合体征/位置信号与未来 24 小时漏服预测", false,
                this::risk).withCacheTtl(60));
        tools.put("sos.pending", new AgentTool("sos.pending", "未处理呼救",
                "查询尚未处理的 SOS 呼救事件", false, this::pendingSos).withCacheTtl(10));
        tools.put("knowledge.search", new AgentTool("knowledge.search", "用药护理知识库",
                "检索服药时间、漏服处理、慢病用药与防跌倒等护理科普，回答时给出处", false,
                parameters(param("query", "string", "检索关键词，未填时使用用户原问题"),
                        param("drug", "string", "药品名称，用于定位该药的用法与注意事项")),
                this::knowledge));
        tools.put("location.track", new AgentTool("location.track", "位置轨迹",
                "查询指定日期去过的地方、停留时段、外出时长、当前位置与是否越界", false,
                parameters(param("date", "string", "查询日期，格式 yyyy-MM-dd；也接受「今天」「昨天」，默认今天")),
                this::locationTrack).withCacheTtl(30));
        tools.put("device.status", new AgentTool("device.status", "智能设备状态",
                "查询智能药盒、手环的在线状态、电量与最后上报时间", false,
                this::deviceStatus).withCacheTtl(10));
        tools.put("photo.verify", new AgentTool("photo.verify", "服药照片核验",
                "核对服药照片与用药计划是否一致：汇总近期照片取证结果，或按记录 id 重新识别比对", false,
                parameters(param("days", "integer", "回看天数，1~30，默认 7"),
                        param("recordId", "integer", "指定用药记录 id，重新识别该张照片并比对")),
                this::photoVerify));
        tools.put("dose.check", new AgentTool("dose.check", "剂量合理性校验",
                "按过敏史、肾功能 eGFR、肝功能与日剂量上限，校验某药某剂量是否合适", false,
                parameters(param("drug", "string", "要校验的药品名称"),
                        param("dosage", "string", "单次剂量，如 5mg、0.5g、1片"),
                        param("times", "integer", "每日次数，未填时按现有用药计划推断")),
                this::doseCheck));
        tools.put("report.weekly", new AgentTool("report.weekly", "近 N 天健康报告",
                "汇总近 N 天服药次数、依从率、漏服与预警次数、风险分；默认 7 天，问「月报」传 30", false,
                parameters(param("days", "integer", "统计天数，1~90，默认 7；问月报或近一个月传 30")),
                this::weeklyReport));
        tools.put("workorder.create", new AgentTool("workorder.create", "转社区工单",
                "把高风险老人转给社区网格员/医生，带 SLA 时限", true,
                parameters(param("reason", "string", "转单原因，作为工单内容的一部分"),
                        param("priority", "string", "优先级 high/medium/low，默认按风险分推导")),
                this::createWorkOrder));
        tools.put("plan.updateRemind", new AgentTool("plan.updateRemind", "调整用药提醒时间",
                "把某味药的每日提醒时间改到新时间点，属于写操作，需用户确认后生效", true,
                parameters(param("planId", "integer", "用药计划 id；从当前页面打开的对象自动带入"),
                        param("drug", "string", "要调整的药品名称"),
                        param("time", "string", "新的提醒时间，HH:mm 或「早上8点」「晚上8点半」")),
                this::updateRemind).withCacheTtl(0));
        tools.put("plan.create", new AgentTool("plan.create", "新增用药计划",
                "为老人新增一味药的用药计划（药名、单次剂量、每日次数、提醒时间），"
                        + "属于写操作，需用户确认后生效", true,
                parameters(param("drug", "string", "药品名称，如「99感冒冲剂」"),
                        param("dosage", "string", "单次剂量，如 1袋、1片、10ml；未填时按剂型推断"),
                        param("time", "string", "提醒时间 HH:mm，如 09:00"),
                        param("times", "integer", "每日次数，1~6，默认 1")),
                this::createPlan).withCacheTtl(0));
        tools.put("family.notify", new AgentTool("family.notify", "通知家属",
                "把一条照护提醒发送给该老人绑定的家属，属于写操作，需用户确认后发送", true,
                parameters(param("message", "string", "要发送给家属的提醒内容"),
                        param("severity", "string", "级别 info/warning/critical，默认 info")),
                this::notifyFamily).withCacheTtl(0));
        tools.put("memory.save", new AgentTool("memory.save", "记住长期事实",
                "用户明确要求记住的称呼、忌口、偏好等长期事实；只在用户说「记住」时调用", false,
                parameters(param("key", "string", "记忆键，如 称呼/饮食禁忌/偏好"),
                        param("value", "string", "要记住的内容")),
                this::memorySave).withCacheTtl(0));
        tools.put("memory.list", new AgentTool("memory.list", "查看长期记忆",
                "查看之前按用户要求记住的长期事实", false, this::memoryList).withCacheTtl(30));
        tools.put("task.create", new AgentTool("task.create", "创建照护任务",
                "把复诊、购药、测量、服药等安排变成可跟踪任务，到期前提醒、逾期升级；属于写操作", true,
                parameters(param("title", "string", "任务内容，如「明天上午 9 点带她去复诊」"),
                        param("category", "string", "分类 visit复诊 purchase购药 vital测量 medication服药 other其他"),
                        param("due", "string", "截止时间，yyyy-MM-dd HH:mm 或「明天上午9点」")),
                this::createTask).withCacheTtl(0));
        tools.put("task.list", new AgentTool("task.list", "查看照护任务",
                "查看该老人尚未完成的照护任务与截止时间", false, this::listTasks).withCacheTtl(15));
        tools.put("task.complete", new AgentTool("task.complete", "完成任务",
                "把某条照护任务标记为已完成；未指定时完成最近一条待办，属于写操作", true,
                parameters(param("taskId", "integer", "任务 id，未填时按最近一条待办处理")),
                this::completeTask).withCacheTtl(0));
        tools.put("trend.insight", new AgentTool("trend.insight", "趋势与异常洞察",
                "对比近 N 天与前 N 天的依从率、漏服、风险分与体征变化，回答「最近在变好还是变差」", false,
                parameters(param("days", "integer", "统计天数，3~30，默认 7")),
                this::trend).withCacheTtl(120));
        tools.put("plan.review", new AgentTool("plan.review", "用药方案审查",
                "审查当前启用计划的相互作用、关键药与服用时间，发现需要家属确认的问题", false,
                this::planReview).withCacheTtl(300));
        tools.put("vital.record", new AgentTool("vital.record", "记录体征",
                "把家属口述的血压、血糖、心率、体重、血氧结构化记录，属于写操作", true,
                parameters(param("type", "string", "bp血压 glucose血糖 heart心率 weight体重 spo2血氧"),
                        param("systolic", "integer", "收缩压，仅血压使用"),
                        param("diastolic", "integer", "舒张压，仅血压使用"),
                        param("value", "number", "单一数值，非血压时使用"),
                        param("note", "string", "备注，如「晨起空腹」")),
                this::recordVital).withCacheTtl(0));
        // 家庭端功能域工具统一并入：注册、规划、确认、审计仍走同一条链路
        tools.putAll(familyToolCatalog.tools());
        // 社区侧工单工具统一并入：与家庭端共用同一张工具表与确认/审计链路
        tools.putAll(communityToolCatalog.tools());
    }

    /** 把若干「参数名 -> schema」合并为一组 properties，保持声明顺序 */
    @SafeVarargs
    private static Map<String, Object> parameters(Map.Entry<String, Map<String, Object>>... entries) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : entries) {
            properties.put(entry.getKey(), entry.getValue());
        }
        return properties;
    }

    private static Map.Entry<String, Map<String, Object>> param(String name, String type, String description) {
        return Map.entry(name, paramSchema(type, description));
    }

    private static Map<String, Object> paramSchema(String type, String description) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        schema.put("description", description);
        return schema;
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
            item.put("parameters", tool.parameters());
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

    /**
     * 病历查询：只回答「档案里记录了什么」，不做诊断、不给结论。
     * <p>
     * 两处措辞按安全口径写死：
     * 未建档时说「没有记录」，不说「没有问题」；
     * 过敏史为空时说「未记录（不代表没有过敏）」，不说「无过敏史」——后者会让家属误以为可以放心用药。
     */
    private Map<String, Object> medicalRecord(Map<String, Object> args) {
        Long elderId = elderId(args);
        Elder elder = elderService.getById(elderId);
        String name = elder == null ? "老人" : elder.getName();
        MedicalRecordService.ClinicalRecord record = medicalRecordService.recordOf(elderId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("recorded", record.recorded());

        if (!record.recorded()) {
            data.put("disclaimer", DISCLAIMER);
            return result("档案里还没有" + name + "的病史、过敏史与关键体征记录，我不能凭猜测回答；"
                    + "补录体重、eGFR、肝功能与过敏史之后，用药安全判断才有依据。" + DISCLAIMER, data);
        }

        String category = textArg(args, "category").toLowerCase(Locale.ROOT);
        String keyword = textArg(args, "keyword");
        boolean wantAll = category.isEmpty() || MedicalRecordService.CATEGORY_ALL.equals(category);
        boolean wantDiagnosis = wantAll || MedicalRecordService.CATEGORY_DIAGNOSIS.equals(category);
        boolean wantAllergy = wantAll || MedicalRecordService.CATEGORY_ALLERGY.equals(category);
        boolean wantVitals = wantAll || MedicalRecordService.CATEGORY_VITALS.equals(category);

        List<String> diagnoses = wantDiagnosis
                ? MedicalRecordService.matching(record.diagnoses(), keyword) : List.of();
        List<String> allergies = wantAllergy
                ? MedicalRecordService.matching(record.allergies(), keyword) : List.of();

        // 按关键词过滤后一条都没命中时，如实说「没有这条记录」，不能退回讲全部
        if (!keyword.isBlank() && diagnoses.isEmpty() && allergies.isEmpty()) {
            data.put("keyword", keyword);
            data.put("matched", false);
            data.put("disclaimer", DISCLAIMER);
            return result("档案里没有与「" + keyword + "」相关的诊断或过敏记录；"
                    + "没有记录不等于没有这个情况，建议向家属核实。" + DISCLAIMER, data);
        }

        StringBuilder summary = new StringBuilder(name).append("的档案记录：");
        if (wantDiagnosis) {
            summary.append(diagnoses.isEmpty()
                    ? (keyword.isBlank() ? "未记录既往诊断" : "未记录相关诊断")
                    : "既往诊断 " + String.join("、", diagnoses)).append("；");
        }
        if (wantAllergy) {
            summary.append(allergies.isEmpty()
                    ? "档案未记录过敏史（不代表没有过敏）"
                    : "过敏史 " + String.join("、", allergies)).append("；");
        }
        if (wantVitals && record.hasVitals()) {
            List<String> vitals = new ArrayList<>();
            if (record.weightKg() != null) {
                vitals.add("体重 " + plain(record.weightKg()) + " kg");
            }
            if (record.egfr() != null) {
                vitals.add("eGFR " + plain(record.egfr()));
            }
            if (record.alt() != null) {
                vitals.add("ALT " + plain(record.alt()) + " U/L");
            }
            if (record.childPugh() != null && !record.childPugh().isBlank()) {
                vitals.add("肝功能 " + record.childPugh() + " 级");
            }
            if (!vitals.isEmpty()) {
                summary.append("体征 ").append(String.join("、", vitals)).append("；");
            }
        }
        if (summary.charAt(summary.length() - 1) == '；') {
            summary.setLength(summary.length() - 1);
        }
        summary.append("。").append(DISCLAIMER);

        data.put("matched", true);
        data.put("diagnoses", diagnoses);
        data.put("allergies", allergies);
        data.put("allergyRecorded", !record.allergies().isEmpty());
        if (wantVitals) {
            data.put("weightKg", record.weightKg());
            data.put("heightCm", record.heightCm());
            data.put("egfr", record.egfr());
            data.put("alt", record.alt());
            data.put("childPugh", record.childPugh());
        }
        data.put("updatedAt", record.updatedAt());
        data.put("disclaimer", DISCLAIMER);
        return result(summary.toString(), data);
    }

    private Map<String, Object> plans(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
        plans.sort(Comparator.comparing(MedicationPlan::getRemindTime,
                Comparator.nullsLast(Comparator.naturalOrder())));

        if (plans.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("count", 0);
            return AgentFacts.attach(result("当前没有启用中的用药计划", empty),
                    AgentFact.of("planCount", "用药计划条数", 0, "条", "当前", "在服药品数"));
        }

        List<Map<String, Object>> items = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        for (MedicationPlan plan : plans) {
            Map<String, Object> item = new LinkedHashMap<>();
            String time = plan.getRemindTime() == null ? "未设置时间" : plan.getRemindTime().format(DOSE_FORMATTER);
            String criticality = DrugCatalog.criticalityOf(plan.getMedicineName());
            String mealRelation = DrugCatalog.mealRelationOf(plan.getMedicineName());
            String category = DrugCatalog.categoryOf(plan.getMedicineName());
            item.put("time", time);
            item.put("medicineName", plan.getMedicineName());
            item.put("ingredient", DrugCatalog.ingredientOf(plan.getMedicineName()));
            item.put("dosage", plan.getDosage());
            item.put("criticality", criticality);
            item.put("mealRelation", mealRelation);
            item.put("category", category);
            items.add(item);
            parts.add(time + " " + plan.getMedicineName()
                    + (plan.getDosage() == null || plan.getDosage().isBlank() ? "" : " " + plan.getDosage())
                    + (mealRelation.isBlank() ? "" : "（" + mealRelation + "）")
                    + ("L1".equals(criticality) ? "[关键药]" : ""));
        }
        String summary = "当前启用 " + plans.size() + " 条用药计划：" + String.join("；", parts);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", plans.size());
        data.put("plans", items);
        return AgentFacts.attach(result(summary, data),
                AgentFact.of("planCount", "用药计划条数", plans.size(), "条", "当前", "在服药品数"));
    }

    private Map<String, Object> adherence(Map<String, Object> args) {
        Long elderId = elderId(args);
        int days = windowDays(args, ADHERENCE_DAYS);
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, since));
        int due = dueLastDays(elderId, enabledPlans(elderId), days);
        // 台账里未关联语音记录的已服/漏服也要计入：否则手动确认或系统判漏的剂次会凭空消失
        LocalDate today = LocalDate.now();
        List<DoseTask> tasks = doseTaskService.listBetween(elderId,
                today.minusDays(days - 1L), today.plusDays(1));
        int ledgerTaken = 0;
        int ledgerMissed = 0;
        for (DoseTask task : tasks) {
            if (task.getRecordId() != null) {
                continue;
            }
            if (Integer.valueOf(DoseTask.STATUS_TAKEN).equals(task.getStatus())) {
                ledgerTaken++;
            } else if (Integer.valueOf(DoseTask.STATUS_MISSED).equals(task.getStatus())) {
                ledgerMissed++;
            }
        }
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(records, due, ledgerTaken, ledgerMissed);
        // 措辞与口径分开：快照只给计数，怎么讲由 AdherenceNarrative 决定
        // （应服 6 剂但一条结果都没有时，不能报「依从率 0%」）
        String summary = AdherenceNarrative.summary(snapshot, days);
        Double rate = AdherenceNarrative.rateOrNull(snapshot);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("records", snapshot.total());
        data.put("confirmed", snapshot.confirmed());
        data.put("suspected", snapshot.suspected());
        data.put("severe", snapshot.severe());
        data.put("pending", snapshot.pending());
        data.put("alert", snapshot.alert());
        // rate 为 null 表示「还没有结果」，不是 0：模型不得把它写成 0%
        data.put("rate", rate);
        data.put("rateAvailable", rate != null);
        data.put("due", snapshot.due());
        data.put("known", snapshot.known());
        data.put("unknown", snapshot.unknown());
        data.put("denominator", snapshot.denominator());
        data.put("metricRule", "依从率 = 已确认剂次 ÷ max(应服剂次, 已知结果剂次)；"
                + "已知结果为 0 时不计算依从率（返回 null），不得当作 0%；"
                + "台账中未关联语音记录的已服/漏服同样计入");
        // 事实槽位：让答复里的每个数字都能核对"挂的是哪个指标"，
        // 而不是只要结果里出现过同样的数字就算有据（依从率 82 与风险分 82 会互相顶替）
        return AgentFacts.attach(result(summary, data),
                AgentFact.of("adherence", "依从率", rate, "%", days + "d", "依从性", "按时服药比例"),
                AgentFact.of("due", "应服剂次", snapshot.due(), "剂", days + "d", "应服"),
                AgentFact.of("confirmed", "已确认剂次", snapshot.confirmed(), "剂", days + "d",
                        "已确认", "确认剂次"),
                AgentFact.of("suspected", "疑似漏服", snapshot.suspected(), "次", days + "d"),
                AgentFact.of("severe", "严重漏服", snapshot.severe(), "次", days + "d"),
                AgentFact.of("pending", "待确认", snapshot.pending(), "条", days + "d"),
                AgentFact.of("alert", "预警条数", snapshot.alert(), "条", days + "d", "预警"));
    }

    private Map<String, Object> alerts(Map<String, Object> args) {
        Long elderId = elderId(args);
        int days = windowDays(args, ALERT_DAYS);
        var alertQuery = Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_ALERT)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(days));
        List<VoiceRecord> records = voiceRecordService.list(alertQuery
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT 5"));
        // 列表只回最近 5 条，但「有几条」必须说真实总数：
        // 直接拿列表长度当总数，8 条会说成 5 条，家属会以为已经处理完了
        long total = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_ALERT)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(days)));
        if (records.isEmpty()) {
            return result("近 " + days + " 天没有需关注的语音异常", Map.of("count", 0, "days", days));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (VoiceRecord record : records) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("time", record.getCreatedAt() == null ? null : record.getCreatedAt().format(TIME_FORMATTER));
            item.put("text", record.getAsrText());
            items.add(item);
        }
        String latest = records.get(0).getAsrText();
        String summary = "近 " + days + " 天有 " + total + " 条需关注记录"
                + (latest == null || latest.isBlank() ? "" : "，最近一次说「" + latest + "」");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", total);
        data.put("days", days);
        data.put("items", items);
        data.put("itemsShown", items.size());
        return AgentFacts.attach(result(summary, data),
                AgentFact.of("alertCount", "预警条数", total, "条", days + "d", "需关注记录"));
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
        return AgentFacts.attach(result(summary, data),
                AgentFact.of("riskScore", "风险分", number(risk.get("score")), "分", "14d",
                        "风险评分", "风险分值"),
                AgentFact.of("expectedMissed", "预计漏服",
                        number(forecast == null ? null : forecast.get("expectedMissed")), "次", "24h",
                        "预计漏服次数"));
    }

    /** 把工具里取出来的 Object 数值转成 Number；非数值（字符串、null）一律当作"没有可核验值" */
    private static Number number(Object value) {
        return value instanceof Number number ? number : null;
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
        // 列表取 5 条只够回答「最近一次」，条数必须单独数：这是需要上门核实的数字，
        // 拿列表长度顶替会把 8 条说成 5 条
        long total = emergencyEventService.count(Wrappers.<EmergencyEvent>lambdaQuery()
                .eq(EmergencyEvent::getElderId, elderId)
                .eq(EmergencyEvent::getStatus, 0));
        EmergencyEvent latest = events.get(0);
        String summary = "当前有 " + total + " 条未处理呼救，最近一次在 "
                + (latest.getCreateTime() == null ? "未知时间" : latest.getCreateTime().format(TIME_FORMATTER))
                + (latest.getEscalateTime() != null ? "，且已升级通知第二联系人" : "");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", total);
        data.put("itemsShown", events.size());
        data.put("latestTime", latest.getCreateTime() == null ? null
                : latest.getCreateTime().format(TIME_FORMATTER));
        data.put("notifyLevel", latest.getNotifyLevel());
        return AgentFacts.attach(result(summary, data),
                AgentFact.of("sosCount", "未处理呼救", total, "条", "当前", "未处理呼救条数"));
    }

    /** 用药护理知识库检索：关键词命中 + 图谱关联，返回可引用的科普条目，避免模型自由发挥 */
    private Map<String, Object> knowledge(Map<String, Object> args) {
        String query = args.get("query") == null ? "" : String.valueOf(args.get("query"));
        String drug = args.get("drug") == null ? "" : String.valueOf(args.get("drug")).trim();
        if (!drug.isBlank() && !query.contains(drug)) {
            // 模型分别传了药品名与问题：合并成一次检索，避免只按药名召回不到"怎么吃"这类条目
            query = query.isBlank() ? drug : query + " " + drug;
        }
        List<Map<String, Object>> hits = new ArrayList<>(careKnowledgeService.search(query, 3));
        GraphRetriever.Result graph = searchKnowledgeGraph(query);
        boolean rewritten = false;
        if (hits.isEmpty() && !graph.empty()) {
            // 空命中时用图谱种子做一次确定性改写重试（不额外调模型），仍为空则如实返回未收录
            String expanded = graph.expandedQuery(query);
            if (!expanded.isBlank() && !expanded.equals(query)) {
                hits = new ArrayList<>(careKnowledgeService.search(expanded, 3));
                rewritten = !hits.isEmpty();
            }
        }
        hits = mergeGraphHits(hits, graph, 3);
        // 三级响应：precise 直接引用；related 提示"不完全匹配"；unknown 记录缺口并给关联问题
        String tier = careKnowledgeService.tierOf(hits);
        List<String> related = careKnowledgeService.relatedQuestions(query, hits, 3);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", hits.size());
        data.put("query", query);
        data.put("tier", tier);
        data.put("hits", hits);
        data.put("relatedQuestions", related);
        data.put("entities", graph.seedNames());
        data.put("relations", graphRelations(graph));
        data.put("paths", graphPaths(graph));
        Map<String, Object> retrieval = new LinkedHashMap<>();
        retrieval.put("decision", hits.isEmpty() ? "INSUFFICIENT" : "RETRIEVE");
        retrieval.put("attempts", rewritten ? 2 : 1);
        retrieval.put("rewritten", rewritten);
        retrieval.put("graphUsed", !graph.empty());
        retrieval.put("duplicateAvoided", false);
        data.put("retrieval", retrieval);
        if (hits.isEmpty()) {
            String summary = "知识库暂未收录与「" + query + "」相关的内容，建议咨询医生或药师。";
            if (!related.isEmpty()) {
                summary += "你可以先看看：" + String.join("、", related);
            }
            return result(summary, data);
        }
        List<String> parts = new ArrayList<>();
        List<Map<String, Object>> citations = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            Map<String, Object> hit = hits.get(i);
            String source = hit.get("source") == null ? "" : "（来源：" + hit.get("source") + "）";
            String reviewed = hit.get("reviewedAt") == null ? ""
                    : "，复核 " + hit.get("reviewedAt");
            String stale = Boolean.TRUE.equals(hit.get("stale"))
                    ? "，内容较早，请核对最新指南" : "";
            parts.add((i + 1) + ".《" + hit.get("title") + "》" + hit.get("content")
                    + source + reviewed + stale);
            if (hit.get("citation") instanceof Map<?, ?> citation) {
                Map<String, Object> row = new LinkedHashMap<>();
                citation.forEach((key, value) -> row.put(String.valueOf(key), value));
                citations.add(row);
            }
        }
        data.put("citations", citations);
        String prefix = "related".equals(tier)
                ? "没有完全匹配的条目，以下是相关参考：" : "知识库命中 " + hits.size() + " 条：";
        String summary = prefix + String.join(" ", parts)
                + "（以上为健康科普，具体请遵医嘱）";
        String association = associationLine(graph);
        if (!association.isEmpty()) {
            // 只追加一行链路，让模型能用上多跳证据，又不把整张图塞进上下文
            summary += " " + association;
        }
        return result(summary, data);
    }

    private GraphRetriever.Result searchKnowledgeGraph(String query) {
        try {
            // G5：智能体工具同样受检索期灰度约束，未命中分桶时返回空，退回关键词检索
            GraphRetriever.Result result = graphRetriever == null
                    ? GraphRetriever.Result.EMPTY
                    : graphRetriever.search(query, 3, UserContext.getUserId());
            return result == null ? GraphRetriever.Result.EMPTY : result;
        } catch (Exception e) {
            log.debug("图谱检索不可用，本次只用关键词：{}", e.getMessage());
            return GraphRetriever.Result.EMPTY;
        }
    }

    /** 图谱独有条目补进命中列表（最多 max 条），已在列表中的只保留关键词命中版本 */
    private List<Map<String, Object>> mergeGraphHits(List<Map<String, Object>> hits,
                                                     GraphRetriever.Result graph, int max) {
        if (graph == null || graph.empty()) {
            return hits;
        }
        List<Map<String, Object>> merged = new ArrayList<>(hits);
        java.util.Set<String> titles = new java.util.LinkedHashSet<>();
        for (Map<String, Object> hit : merged) {
            titles.add(String.valueOf(hit.get("title")));
        }
        for (GraphRetriever.ScoredChunk scored : graph.chunks()) {
            if (merged.size() >= max) {
                break;
            }
            if (titles.add(scored.chunk().title())) {
                merged.add(graphHit(scored));
            }
        }
        return merged;
    }

    private Map<String, Object> graphHit(GraphRetriever.ScoredChunk scored) {
        KnowledgeChunk chunk = scored.chunk();
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", chunk.title());
        hit.put("content", chunk.content());
        hit.put("score", Math.round(scored.score() * 100) / 100.0);
        hit.put("category", chunk.category());
        hit.put("source", chunk.source());
        hit.put("issuer", chunk.issuer());
        hit.put("reviewedAt", chunk.reviewedAt());
        hit.put("evidenceLevel", chunk.evidenceLevel());
        hit.put("tags", chunk.tagsOrEmpty());
        hit.put("stale", Boolean.FALSE);
        hit.put("exact", Boolean.FALSE);
        hit.put("fromGraph", Boolean.TRUE);
        hit.put("entities", scored.matchedEntities());
        hit.put("paths", graphPaths(scored.paths()));
        Map<String, Object> citation = new LinkedHashMap<>();
        citation.put("title", chunk.title());
        citation.put("source", chunk.source());
        citation.put("issuer", chunk.issuer());
        citation.put("reviewedAt", chunk.reviewedAt());
        citation.put("evidenceLevel", chunk.evidenceLevel());
        citation.put("stale", Boolean.FALSE);
        citation.put("chunkKey", chunk.key());
        hit.put("citation", citation);
        return hit;
    }

    private List<Map<String, Object>> graphRelations(GraphRetriever.Result graph) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (graph == null || graph.empty()) {
            return rows;
        }
        for (GraphRetriever.Relation relation : graph.relations()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from", relation.from());
            row.put("relation", relation.relation());
            row.put("to", relation.to());
            row.put("weight", relation.weight());
            row.put("chunkKey", relation.evidence().chunkKey());
            row.put("snippet", relation.evidence().snippet());
            rows.add(row);
        }
        return rows;
    }

    private List<Map<String, Object>> graphPaths(GraphRetriever.Result graph) {
        if (graph == null || graph.empty()) {
            return List.of();
        }
        return graphPaths(graph.paths());
    }

    private List<Map<String, Object>> graphPaths(List<GraphRetriever.Path> paths) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (GraphRetriever.Path path : paths) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("seeds", path.seeds());
            row.put("score", path.score());
            row.put("complete", path.complete());
            List<Map<String, Object>> steps = new ArrayList<>();
            for (GraphRetriever.Step step : path.steps()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("from", step.from());
                item.put("relation", step.relation());
                item.put("to", step.to());
                item.put("snippet", step.evidence().snippet());
                item.put("chunkKey", step.evidence().chunkKey());
                item.put("chunkTitle", step.evidence().chunkTitle());
                steps.add(item);
            }
            row.put("steps", steps);
            rows.add(row);
        }
        return rows;
    }

    /** 关联摘要：只取第一条完整链路的「种子—条目标题」，最多一行 */
    private String associationLine(GraphRetriever.Result graph) {
        if (graph == null || graph.empty()) {
            return "";
        }
        for (GraphRetriever.Path path : graph.paths()) {
            if (!path.complete() || path.steps().isEmpty()) {
                continue;
            }
            GraphRetriever.Evidence evidence = path.steps().get(path.steps().size() - 1).evidence();
            if (evidence == null || evidence.chunkTitle().isEmpty()) {
                continue;
            }
            return "关联：" + String.join("—", path.seeds()) + "—《" + evidence.chunkTitle() + "》";
        }
        return "";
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
                                        .or().likeRight(CommunityWorkOrder::getTitle, "照护决策智能体")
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
        String derivedLevel = ElderRiskIndex.riskLevelCode(score);
        // 模型可以显式指定优先级与原因；不指定时沿用风险分推导，保持原有行为
        String requested = args.get("priority") == null ? "" : String.valueOf(args.get("priority")).toLowerCase();
        String riskLevel = switch (requested) {
            case "high", "medium", "low" -> requested;
            default -> derivedLevel;
        };
        String reason = args.get("reason") == null ? "" : String.valueOf(args.get("reason")).trim();
        List<String> factors = strings(risk.get("factors"));
        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = (Map<String, Object>) risk.get("forecast");
        String content = "照护决策智能体转单：风险分 " + score + "（" + risk.get("level") + "）。主要因素："
                + (factors.isEmpty() ? "无明显异常" : String.join("、", factors))
                + "。未来 24 小时预计漏服 " + forecast.get("expectedMissed") + " 次。"
                + (reason.isBlank() ? "" : "转单原因：" + reason + "。");

        CommunityWorkOrder order = communityWorkOrderService.createOrder(elderId, elder.getName(),
                elder.getPhone(), "agent", "照护决策智能体转单：" + elder.getName() + " 风险分 " + score,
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

    /**
     * 调整某味药的提醒时间：先按药名精确定位到唯一一条启用计划，再更新。
     * 药名不唯一或时间说不清时不猜，直接把候选与问题回给用户。
     */
    private Map<String, Object> updateRemind(Map<String, Object> args) {
        Long elderId = elderId(args);
        String drug = textArg(args, "drug");
        String timeText = textArg(args, "time");
        List<MedicationPlan> plans = enabledPlans(elderId);
        // 页面已打开某条计划时直接定位，避免同药多时间点时还要用户再说明是哪一个
        Long planId = longArg(args, "planId");
        List<MedicationPlan> matched;
        MedicationPlan pinned = null;
        if (planId != null) {
            pinned = medicationPlanService.getById(planId);
            if (pinned == null || !elderId.equals(pinned.getElderId()) || pinned.getStatus() == null
                    || pinned.getStatus() != 1) {
                return result("这条提醒计划不属于当前老人或已停用，无法调整。",
                        new LinkedHashMap<>(Map.of("updated", false)));
            }
        }
        String pinnedName = pinned == null || pinned.getMedicineName() == null
                ? "" : pinned.getMedicineName();
        boolean pinnedMatches = pinned != null && (drug.isBlank() || pinnedName.contains(drug));
        if (pinnedMatches) {
            matched = List.of(pinned);
            if (drug.isBlank()) {
                drug = pinnedName;
            }
        } else {
            if (drug.isBlank()) {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("count", plans.size());
                data.put("plans", planNames(plans));
                return result("请告诉我要调整哪味药的提醒时间。", data);
            }
            final String keyword = drug;
            matched = plans.stream()
                    .filter(plan -> plan.getMedicineName() != null
                            && plan.getMedicineName().contains(keyword))
                    .toList();
            if (matched.isEmpty()) {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("count", plans.size());
                data.put("plans", planNames(plans));
                return result("用药计划里没有找到「" + drug + "」，请确认药名。", data);
            }
            if (matched.size() > 1) {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("count", matched.size());
                data.put("plans", planNames(matched));
                return result("「" + drug + "」对应 " + matched.size()
                        + " 条提醒计划，请说明是哪一个时间点的。", data);
            }
        }
        LocalTime newTime = parseClock(timeText);
        if (newTime == null) {
            return result("没听清要改到几点，可以说「早上 8 点」或「20:30」。",
                    new LinkedHashMap<>(Map.of("requested", timeText)));
        }
        MedicationPlan plan = matched.get(0);
        LocalTime old = plan.getRemindTime();
        String oldText = old == null ? "未设置" : old.format(DOSE_FORMATTER);
        String newText = newTime.format(DOSE_FORMATTER);
        if (old != null && old.equals(newTime)) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("drug", plan.getMedicineName());
            data.put("time", newText);
            data.put("alreadyApplied", true);
            return result("「" + plan.getMedicineName() + "」的提醒时间已经是 " + newText
                    + "，无需重复修改。", data);
        }
        plan.setRemindTime(newTime);
        plan.setUpdatedAt(LocalDateTime.now());
        medicationPlanService.updateById(plan);
        auditLogService.record("agent.plan.remind.update", "medication_plan", plan.getId(),
                "智能体修改提醒时间：" + plan.getMedicineName() + " " + oldText + " → " + newText, elderId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("drug", plan.getMedicineName());
        data.put("planId", plan.getId());
        data.put("oldTime", oldText);
        data.put("time", newText);
        data.put("alreadyApplied", false);
        return result("已将「" + plan.getMedicineName() + "」的提醒时间从 " + oldText
                + " 改为 " + newText + "。", data);
    }

    /**
     * 新增用药计划：一句「加上 XX 药，每天 9 点吃」要能落成真实计划。
     * <p>
     * 计划表一条记录 = 一种药 + 一个提醒时间，所以「每日 N 次」会拆成 N 条，
     * 用常见时间点铺开；已经存在的同药同时间直接跳过，避免重复提醒。
     */
    private Map<String, Object> createPlan(Map<String, Object> args) {
        Long elderId = elderId(args);
        String query = textArg(args, "query");
        String drug = textArg(args, "drug");
        if (drug.isBlank()) {
            drug = String.valueOf(parseNewPlan(query).getOrDefault("drug", ""));
        }
        drug = drug.trim();
        if (drug.isBlank()) {
            return result("请告诉我药名，例如「加上 99 感冒冲剂，每天 9 点吃」。",
                    new LinkedHashMap<>(Map.of("created", false)));
        }
        if (drug.length() > 60) {
            drug = drug.substring(0, 60);
        }
        String dosage = textArg(args, "dosage");
        if (dosage.isBlank()) {
            dosage = defaultDosage(drug);
        }
        Integer timesArg = intArg(args, "times");
        int times = timesArg == null ? parseTimes(query) : Math.max(1, Math.min(6, timesArg));
        List<LocalTime> remindTimes = planTimes(textArg(args, "time"), times);

        List<String> createdTimes = new ArrayList<>();
        List<Long> createdIds = new ArrayList<>();
        List<String> allTimes = remindTimes.stream().map(time -> time.format(DOSE_FORMATTER)).toList();
        for (LocalTime time : remindTimes) {
            MedicationPlan plan = new MedicationPlan();
            plan.setElderId(elderId);
            plan.setMedicineName(drug);
            plan.setDosage(dosage);
            plan.setRemindTime(time);
            plan.setStatus(MedicationPlan.STATUS_ENABLED);
            plan.setUnitsPerDose(1);
            plan.setRemark("智能体新增：" + briefText(query, 120));
            MedicationPlanService.CreateResult createResult = medicationPlanService.createIfAbsent(plan);
            if (!createResult.created()) {
                continue;
            }
            plan = createResult.plan();
            createdIds.add(plan.getId());
            createdTimes.add(time.format(DOSE_FORMATTER));
            notificationService.notifyElderFamily(elderId, NotificationService.SEVERITY_WARNING,
                    "plan:create:" + plan.getId(), "用药计划变更",
                    "新增用药计划：" + drug + " " + dosage + "，提醒时间 " + time.format(DOSE_FORMATTER)
                            + "，请其他家属同步知悉。");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("drug", drug);
        data.put("dosage", dosage);
        data.put("times", remindTimes.size());
        data.put("remindTimes", allTimes);
        data.put("created", !createdIds.isEmpty());
        data.put("planIds", createdIds);

        if (createdIds.isEmpty()) {
            return result("「" + drug + "」在 " + String.join("、", allTimes)
                    + " 已有用药计划，无需重复添加。", data);
        }
        String warning = conflictWarning(elderId, drug);
        auditLogService.record("agent.plan.create", "medication_plan", createdIds.get(0),
                "智能体新增用药计划：" + drug + " " + dosage + "，时间 "
                        + String.join("、", createdTimes), elderId);
        return result("已新增用药计划：「" + drug + "」" + dosage + "/次，每日 "
                + remindTimes.size() + " 次，提醒时间 " + String.join("、", createdTimes) + "。"
                + warning, data);
    }

    /** 新增前做一次相互作用校验，只提示不阻断，最终由家属确认 */
    private String conflictWarning(Long elderId, String drug) {
        try {
            Map<String, Object> check = drugInteractionService.check(elderId, drug);
            Object conflicts = check.get("conflicts");
            if (conflicts instanceof List<?> list && !list.isEmpty()) {
                return "注意：与现有用药存在 " + list.size() + " 处相互作用风险，建议咨询医生后再服用。";
            }
        } catch (Exception e) {
            log.debug("新增用药相互作用校验失败 elderId={}：{}", elderId, e.getMessage());
        }
        return "";
    }

    /**
     * 为「每日 N 次」分配提醒时间：用户给了单一时间就用它；
     * 多次且没给时间时按常见服药时段铺开，避免所有提醒挤在同一分钟。
     */
    static List<LocalTime> planTimes(String timeText, int times) {
        if (times <= 1) {
            LocalTime single = parseClock(timeText);
            return List.of(single == null ? LocalTime.of(9, 0) : single);
        }
        return switch (times) {
            case 2 -> List.of(LocalTime.of(8, 0), LocalTime.of(20, 0));
            case 3 -> List.of(LocalTime.of(8, 0), LocalTime.of(12, 0), LocalTime.of(18, 0));
            case 4 -> List.of(LocalTime.of(8, 0), LocalTime.of(12, 0),
                    LocalTime.of(17, 0), LocalTime.of(21, 0));
            default -> {
                List<LocalTime> slots = new ArrayList<>();
                for (int i = 0; i < times; i++) {
                    slots.add(LocalTime.of(8, 0).plusHours(3L * i));
                }
                yield slots;
            }
        };
    }

    /**
     * 从一句话里抽取新药计划：药名、剂量、每日次数、提醒时间。
     * 只识别明确的「加上/添加/新增」或「吃 XX 药」句式，不做全局猜测。
     */
    static Map<String, Object> parseNewPlan(String text) {
        Map<String, Object> parsed = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            return parsed;
        }
        String value = text.trim();
        String drug = firstGroup(value,
                "(?:加上|添加|新增|加个|加一种|加一味|开点|开个|加)\\s*([^，。,\\s]{2,30}?)"
                        + "(?:这个药|这种药|这药|药|$|，|,|每天|每日|一天)");
        if (drug.isBlank()) {
            drug = firstGroup(value,
                    "(?:吃|服用)\\s*([^，。,\\s]{2,20}?)(?:这个药|这种药|这药|药|$|，|,|每天|每日|吧|呗)");
        }
        if (!drug.isBlank()) {
            parsed.put("drug", drug.replaceAll("^(给|帮|为)?(老人|她|他|奶奶|爷爷)?", ""));
        }
        java.util.regex.Matcher dosageMatcher = java.util.regex.Pattern
                .compile("(?:每次|一次)?\\s*([一二两半\\d]+)\\s*(片|粒|袋|支|毫升|ml)")
                .matcher(value);
        if (dosageMatcher.find()) {
            parsed.put("dosage", chineseNumber(dosageMatcher.group(1)) + dosageMatcher.group(2));
        }
        int times = parseTimes(value);
        parsed.put("times", times);
        LocalTime clock = parseClock(value);
        if (clock != null) {
            parsed.put("time", clock.format(DOSE_FORMATTER));
        }
        return parsed;
    }

    /** 每日次数：「一天三次」「每日 2 次」「早晚各一次」 */
    static int parseTimes(String text) {
        if (text == null) {
            return 1;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?:一天|每日|每天|1天)\\s*([一二两三四五六\\d])\\s*次").matcher(text);
        if (matcher.find()) {
            int value = Character.isDigit(matcher.group(1).charAt(0))
                    ? Integer.parseInt(matcher.group(1)) : chineseDigit(matcher.group(1));
            return value >= 1 && value <= 6 ? value : 1;
        }
        if (text.contains("早中晚")) {
            return 3;
        }
        if (text.contains("早晚")) {
            return 2;
        }
        return 1;
    }

    private static String firstGroup(String text, String regex) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(regex).matcher(text);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static String chineseNumber(String value) {
        return value.matches("\\d+") ? value : String.valueOf(chineseDigit(value));
    }

    private static int chineseDigit(String value) {
        return switch (value) {
            case "一" -> 1;
            case "两", "二" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "半" -> 1;
            default -> 1;
        };
    }

    /** 没给剂量时按剂型给一个安全默认值，家属确认时仍可看到并修改 */
    static String defaultDosage(String drug) {
        if (drug.contains("冲剂") || drug.contains("颗粒")) {
            return "1袋";
        }
        if (drug.contains("口服液") || drug.contains("糖浆") || drug.contains("合剂")) {
            return "10ml";
        }
        if (drug.contains("胶囊")) {
            return "1粒";
        }
        return "1片";
    }

    /** 通知家属：bizKey 由老人与内容摘要组成，重复确认同一条内容不会重复推送 */
    private Map<String, Object> notifyFamily(Map<String, Object> args) {
        Long elderId = elderId(args);
        String message = textArg(args, "message");
        if (message.isBlank()) {
            return result("请告诉我需要通知家属什么内容。", new LinkedHashMap<>(Map.of("sent", false)));
        }
        if (message.length() > 200) {
            message = message.substring(0, 200);
        }
        String severity = switch (textArg(args, "severity").toLowerCase(Locale.ROOT)) {
            case "critical" -> NotificationService.SEVERITY_CRITICAL;
            case "warning" -> NotificationService.SEVERITY_WARNING;
            default -> NotificationService.SEVERITY_INFO;
        };
        String bizKey = "agent-notify:" + elderId + ":" + Integer.toHexString(message.hashCode());
        notificationService.notifyElderFamily(elderId, severity, bizKey, "家属提醒", message);
        auditLogService.record("agent.family.notify", "elder", elderId,
                "智能体通知家属：" + briefText(message, 80) + "；级别：" + severity, elderId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sent", true);
        data.put("severity", severity);
        data.put("message", message);
        data.put("bizKey", bizKey);
        return result("已把提醒发送给绑定家属：" + briefText(message, 50), data);
    }

    /** 长期记忆写入：只在用户明确说「记住」时被调用，重复写同一键会覆盖 */
    private Map<String, Object> memorySave(Map<String, Object> args) {
        Long elderId = elderId(args);
        String key = textArg(args, "key");
        String value = textArg(args, "value");
        String query = textArg(args, "query");
        // 模型可能凭上下文主动调用：没有明确「记住」就不写，避免把普通陈述记成长期设定
        if (!query.contains("记住")) {
            return result("只有您明确说「记住」时，我才会把内容保存为长期记忆。",
                    new LinkedHashMap<>(Map.of("saved", false)));
        }
        if (value.isBlank()) {
            return result("要记住什么？请再说一遍内容。", new LinkedHashMap<>(Map.of("saved", false)));
        }
        longMemoryService.remember(elderId, UserContext.getUserId(),
                key.isBlank() ? "备注" : key, value, "memory.save");
        auditLogService.record("agent.memory.save", "elder", elderId,
                "智能体记忆：" + key + "=" + value, elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("saved", true);
        data.put("key", key.isBlank() ? "备注" : key);
        data.put("value", value);
        return result("好的，我记住了：" + value, data);
    }

    private Map<String, Object> memoryList(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<Map<String, Object>> items = longMemoryService.listVo(elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", items.size());
        data.put("items", items);
        if (items.isEmpty()) {
            return result("还没有要求我长期记住的事情。对我说「记住……」即可。", data);
        }
        List<String> parts = items.stream()
                .map(item -> item.get("key") + "：" + item.get("value"))
                .toList();
        return result("我记住了 " + items.size() + " 件事：" + String.join("；", parts), data);
    }

    // ------------------------------------------------------------------
    // 照护任务 / 趋势洞察 / 体征与用药审查
    // ------------------------------------------------------------------

    /** 创建照护任务：标题、分类、截止时间三者都能从原话里兜底 */
    private Map<String, Object> createTask(Map<String, Object> args) {
        Long elderId = elderId(args);
        String title = textArg(args, "title");
        if (title.isBlank()) {
            title = textArg(args, "query");
        }
        title = cleanTitle(title);
        String category = textArg(args, "category");
        if (category.isBlank()) {
            category = categoryOf(title);
        }
        LocalDateTime due = parseDue(textArg(args, "due"));
        if (due == null) {
            due = parseDue(title);
        }
        if (due == null) {
            due = LocalDateTime.now().plusHours(2);
        }
        AgentCareTaskService.Created created = careTaskService.create(elderId,
                UserContext.getUserId(), title, category, due, textArg(args, "query"));
        auditLogService.record("agent.task.create", "agent_care_task", created.task().getId(),
                "智能体创建照护任务：" + title + "，截止 " + due, elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", created.task().getId());
        data.put("title", created.task().getTitle());
        data.put("category", created.task().getCategory());
        data.put("dueAt", created.task().getDueAt());
        data.put("created", created.created());
        String dueText = created.task().getDueAt().format(TIME_FORMATTER);
        return result(created.created()
                ? "已创建照护任务：" + created.task().getTitle() + "，截止 " + dueText
                + "。到期前会提醒家属，逾期会自动升级。"
                : "这个任务已经存在：" + created.task().getTitle() + "（截止 " + dueText + "），无需重复创建。",
                data);
    }

    private Map<String, Object> listTasks(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<Map<String, Object>> items = careTaskService.listVo(elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", items.size());
        data.put("items", items);
        if (items.isEmpty()) {
            return result("目前没有未完成的照护任务。可以对我说「提醒我明天上午带她复诊」。", data);
        }
        List<String> parts = items.stream().limit(5)
                .map(item -> item.get("title") + "（" + item.get("dueAt") + "）")
                .toList();
        return result("还有 " + items.size() + " 条未完成的任务：" + String.join("；", parts), data);
    }

    private Map<String, Object> completeTask(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long taskId = longArg(args, "taskId");
        AgentCareTask task = null;
        if (taskId != null) {
            task = careTaskService.complete(taskId, elderId);
        } else {
            AgentCareTask latest = careTaskService.latestActive(elderId);
            if (latest != null) {
                task = careTaskService.complete(latest.getId(), elderId);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        if (task == null) {
            data.put("completed", false);
            return result("没有找到可以完成的照护任务，可以先对我说「有哪些待办」。", data);
        }
        auditLogService.record("agent.task.complete", "agent_care_task", task.getId(),
                "智能体完成任务：" + task.getTitle(), elderId);
        data.put("completed", true);
        data.put("id", task.getId());
        data.put("title", task.getTitle());
        return result("已把任务「" + task.getTitle() + "」标记为完成。", data);
    }

    private Map<String, Object> trend(Map<String, Object> args) {
        Long elderId = elderId(args);
        Map<String, Object> data = trendService.insight(elderId, windowDays(args, 7));
        return result(String.valueOf(data.get("summary")), data);
    }

    private Map<String, Object> planReview(Map<String, Object> args) {
        Long elderId = elderId(args);
        Map<String, Object> view = drugInteractionService.safetyView(elderId);
        Map<String, Object> data = new LinkedHashMap<>(view);
        @SuppressWarnings("unchecked")
        Map<String, Object> stats = view.get("stats") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> conflicts = view.get("conflicts") instanceof List<?> list
                ? (List<Map<String, Object>>) list : List.of();
        Object planCount = stats.getOrDefault("planCount", 0);
        Object critical = stats.getOrDefault("criticalCount", 0);
        if (conflicts.isEmpty()) {
            return result("当前在服 " + planCount + " 种药，未发现已知相互作用；其中关键药 "
                    + critical + " 种，按提醒时间服用即可。", data);
        }
        List<String> parts = conflicts.stream().limit(2)
                .map(item -> item.get("pair") + "：" + item.get("levelText"))
                .toList();
        return result("当前在服 " + planCount + " 种药，发现 " + conflicts.size()
                + " 处需要注意的相互作用：" + String.join("；", parts)
                + "。建议把冲突药品错开时间或咨询医生。", data);
    }

    /** 记录家属口述的体征：先按口述解析，再由 VitalRules 统一判定 */
    private Map<String, Object> recordVital(Map<String, Object> args) {
        Long elderId = elderId(args);
        String query = textArg(args, "query");
        String type = textArg(args, "type");
        if (type.isBlank()) {
            type = String.valueOf(parseVital(query).getOrDefault("type", ""));
        }
        type = normalizeVitalType(type);
        Integer systolic = intArg(args, "systolic");
        Integer diastolic = intArg(args, "diastolic");
        BigDecimal value = decimalArg(args, "value");
        if ("bp".equals(type) && (systolic == null || diastolic == null)) {
            Map<String, Object> parsed = parseVital(query);
            systolic = systolic == null ? intArg(parsed, "systolic") : systolic;
            diastolic = diastolic == null ? intArg(parsed, "diastolic") : diastolic;
        }
        if (!"bp".equals(type) && value == null) {
            value = decimalArg(parseVital(query), "value");
        }
        if (!VitalRules.isSupported(type)) {
            return result("请告诉我要记录哪种体征：血压、血糖、心率、体重或血氧。",
                    new LinkedHashMap<>(Map.of("saved", false)));
        }
        String error = validateVital(type, systolic, diastolic, value);
        if (error != null) {
            return result(error, new LinkedHashMap<>(Map.of("saved", false)));
        }
        ElderVital vital = new ElderVital();
        vital.setElderId(elderId);
        vital.setVitalType(type);
        vital.setSystolic("bp".equals(type) ? systolic : null);
        vital.setDiastolic("bp".equals(type) ? diastolic : null);
        vital.setValue("bp".equals(type) ? null : value);
        vital.setUnit(VitalRules.unitOf(type));
        vital.setMeasuredAt(LocalDateTime.now());
        vital.setRecorderUserId(UserContext.getUserId());
        String note = textArg(args, "note");
        if (note.isBlank()) {
            note = query;
        }
        vital.setNote(note.length() > 200 ? note.substring(0, 200) : note);
        vital.setCreatedAt(LocalDateTime.now());
        elderVitalService.save(vital);

        VitalRules.Assessment assessment = VitalRules.assess(type, systolic, diastolic, value);
        String valueText = "bp".equals(type) ? systolic + "/" + diastolic + " mmHg"
                : plain(value) + " " + VitalRules.unitOf(type);
        auditLogService.record("agent.vital.record", "elder_vital", vital.getId(),
                "智能体记录体征：" + VitalRules.typeText(type) + " " + valueText, elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", vital.getId());
        data.put("type", type);
        data.put("typeText", VitalRules.typeText(type));
        data.put("value", valueText);
        data.put("level", assessment.level());
        data.put("levelText", assessment.levelText());
        data.put("reference", assessment.reference());
        return result("已记录" + VitalRules.typeText(type) + " " + valueText + "，判定"
                + assessment.levelText() + "（参考 " + assessment.reference() + "）。", data);
    }

    private String validateVital(String type, Integer systolic, Integer diastolic, BigDecimal value) {
        if ("bp".equals(type)) {
            if (systolic == null || diastolic == null) {
                return "血压需要同时说出收缩压和舒张压，例如「血压 150/95」。";
            }
            if (systolic < 60 || systolic > 260 || diastolic < 30 || diastolic > 160) {
                return "血压数值超出可记录范围，请核对后重说。";
            }
            if (systolic <= diastolic) {
                return "收缩压应高于舒张压，请核对后重说。";
            }
            return null;
        }
        if (value == null) {
            return "请把测量数值一起告诉我，例如「血糖 6.5」。";
        }
        double number = value.doubleValue();
        return switch (type) {
            case "glucose" -> number < 1 || number > 40 ? "血糖数值超出可记录范围，请核对。" : null;
            case "heart" -> number < 20 || number > 250 ? "心率数值超出可记录范围，请核对。" : null;
            case "weight" -> number < 2 || number > 300 ? "体重数值超出可记录范围，请核对。" : null;
            case "spo2" -> number < 50 || number > 100 ? "血氧应在 50~100% 之间，请核对。" : null;
            default -> null;
        };
    }

    private static String normalizeVitalType(String type) {
        if (type == null) {
            return "";
        }
        String value = type.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "血压" -> ElderVital.TYPE_BP;
            case "血糖" -> ElderVital.TYPE_GLUCOSE;
            case "心率", "心跳" -> ElderVital.TYPE_HEART;
            case "体重" -> ElderVital.TYPE_WEIGHT;
            case "血氧" -> ElderVital.TYPE_SPO2;
            default -> value;
        };
    }

    /** 从一句口述里解析体征：血压取 a/b，其余取类型词后第一个数字 */
    static Map<String, Object> parseVital(String text) {
        Map<String, Object> parsed = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            return parsed;
        }
        String value = text.replace('：', ':');
        String type = null;
        String keyword = null;
        if (value.contains("血压")) {
            type = ElderVital.TYPE_BP;
            keyword = "血压";
        } else if (value.contains("血糖")) {
            type = ElderVital.TYPE_GLUCOSE;
            keyword = "血糖";
        } else if (value.contains("血氧")) {
            type = ElderVital.TYPE_SPO2;
            keyword = "血氧";
        } else if (value.contains("心率")) {
            type = ElderVital.TYPE_HEART;
            keyword = "心率";
        } else if (value.contains("心跳")) {
            type = ElderVital.TYPE_HEART;
            keyword = "心跳";
        } else if (value.contains("体重")) {
            type = ElderVital.TYPE_WEIGHT;
            keyword = "体重";
        }
        if (type == null) {
            return parsed;
        }
        parsed.put("type", type);
        if (ElderVital.TYPE_BP.equals(type)) {
            java.util.regex.Matcher bp = java.util.regex.Pattern
                    .compile("(\\d{2,3})\\s*[/／]\\s*(\\d{2,3})").matcher(value);
            if (bp.find()) {
                parsed.put("systolic", Integer.parseInt(bp.group(1)));
                parsed.put("diastolic", Integer.parseInt(bp.group(2)));
            }
        } else {
            // 从类型词之后取第一个数字：避免「早上 8 点体重 60 公斤」把 8 当成体重
            int index = value.indexOf(keyword);
            String tail = index >= 0 ? value.substring(index + keyword.length()) : value;
            java.util.regex.Matcher number = java.util.regex.Pattern
                    .compile("(\\d+(?:\\.\\d+)?)").matcher(tail);
            if (number.find()) {
                parsed.put("value", new BigDecimal(number.group(1)));
            }
        }
        parsed.put("note", text);
        return parsed;
    }

    /** 任务分类：从标题里识别复诊、购药、测量、服药，识别不到归为其他 */
    static String categoryOf(String text) {
        if (text == null) {
            return AgentCareTask.CATEGORY_OTHER;
        }
        if (text.contains("复诊") || text.contains("医院") || text.contains("看病")
                || text.contains("体检") || text.contains("挂号")) {
            return AgentCareTask.CATEGORY_VISIT;
        }
        if (text.contains("买药") || text.contains("购药") || text.contains("开药")) {
            return AgentCareTask.CATEGORY_PURCHASE;
        }
        if (text.contains("血压") || text.contains("血糖") || text.contains("血氧")
                || text.contains("心率") || text.contains("体重") || text.contains("测量")) {
            return AgentCareTask.CATEGORY_VITAL;
        }
        if (text.contains("吃药") || text.contains("服药") || text.contains("用药")) {
            return AgentCareTask.CATEGORY_MEDICATION;
        }
        return AgentCareTask.CATEGORY_OTHER;
    }

    /**
     * 解析任务截止时间：明天/后天/今天、N 天后、M 月 D 日，配合 8点/晚上8点半。
     * 只有时间没有日期时，早于当前时间就顺延到明天（「9 点复诊」在晚上说通常是明早）。
     */
    static LocalDateTime parseDue(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String raw = text.trim();
        // 待确认动作里存的是 ISO 时间，确认执行时必须原样还原，不能按「今天/明天」重新猜
        if (raw.matches("\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}(:\\d{2})?")) {
            try {
                return clampFuture(LocalDateTime.parse(raw.replace(' ', 'T').substring(0, 16)));
            } catch (Exception ignored) {
                // 格式不合法则继续按自然语言解析
            }
        }
        if (raw.matches("\\d{4}-\\d{2}-\\d{2}")) {
            try {
                return clampFuture(LocalDate.parse(raw).atTime(9, 0));
            } catch (Exception ignored) {
                // 同上
            }
        }
        LocalDate today = LocalDate.now();
        LocalDate date = null;
        if (text.contains("后天")) {
            date = today.plusDays(2);
        } else if (text.contains("明天") || text.contains("明日")) {
            date = today.plusDays(1);
        } else if (text.contains("今天") || text.contains("今日")) {
            date = today;
        }
        java.util.regex.Matcher monthDay = java.util.regex.Pattern
                .compile("(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]").matcher(text);
        if (monthDay.find()) {
            int month = Integer.parseInt(monthDay.group(1));
            int day = Integer.parseInt(monthDay.group(2));
            try {
                LocalDate candidate = LocalDate.of(today.getYear(), month, day);
                date = candidate.isBefore(today) ? candidate.plusYears(1) : candidate;
            } catch (Exception ignored) {
                // 非法日期不猜，交给默认时间
            }
        }
        java.util.regex.Matcher daysLater = java.util.regex.Pattern
                .compile("(\\d+)\\s*天后").matcher(text);
        if (daysLater.find()) {
            date = today.plusDays(Long.parseLong(daysLater.group(1)));
        }
        LocalTime time = parseClock(text);
        if (date == null && time == null) {
            return null;
        }
        if (date == null) {
            LocalDateTime candidate = today.atTime(time);
            return candidate.isAfter(LocalDateTime.now()) ? candidate : candidate.plusDays(1);
        }
        LocalDateTime due = date.atTime(time == null ? LocalTime.of(9, 0) : time);
        return clampFuture(due);
    }

    /**
     * 截止时间不能落在过去：过去时间建出来的任务会立刻逾期并触发升级，
     * 统一顺延到 2 小时后，让家属还有处理窗口。
     */
    private static LocalDateTime clampFuture(LocalDateTime due) {
        return due.isBefore(LocalDateTime.now()) ? LocalDateTime.now().plusHours(2) : due;
    }

    /** 去掉「提醒我 / 记得」这类口头前缀，标题从具体事情开始 */
    static String cleanTitle(String text) {
        String value = text == null ? "" : text.trim().replaceAll("[。！？!?]+$", "");
        value = value.replaceAll("^(请|帮我|麻烦|记得|别忘了|提醒我|提醒一下)[，,]?", "");
        return value.isBlank() ? "照护待办" : value;
    }

    /** 计划摘要：只给药名与时间，供「改哪一条」的追问使用 */
    private List<Map<String, Object>> planNames(List<MedicationPlan> plans) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (MedicationPlan plan : plans) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("planId", plan.getId());
            row.put("medicineName", plan.getMedicineName());
            row.put("time", plan.getRemindTime() == null ? null
                    : plan.getRemindTime().format(DOSE_FORMATTER));
            rows.add(row);
        }
        return rows;
    }

    /**
     * 解析口语时间：支持 08:00 / 8:00 / 早上8点 / 晚上8点半 / 下午3点一刻。
     *
     * @return 解析失败返回 null，由调用方回问一句，不猜时间
     */
    static LocalTime parseClock(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = text.trim().replace('：', ':');
        java.util.regex.Matcher digital = java.util.regex.Pattern
                .compile("(\\d{1,2}):(\\d{1,2})").matcher(value);
        if (digital.find()) {
            return safeTime(Integer.parseInt(digital.group(1)), Integer.parseInt(digital.group(2)));
        }
        java.util.regex.Matcher chinese = java.util.regex.Pattern
                .compile("(早上|上午|中午|下午|晚上|傍晚)?\\s*(\\d{1,2})\\s*[点时]\\s*(半|一刻|\\d{1,2})?")
                .matcher(value);
        if (!chinese.find()) {
            return null;
        }
        int hour = Integer.parseInt(chinese.group(2));
        String period = chinese.group(1);
        if (period != null && (period.contains("下午") || period.contains("晚上") || period.contains("傍晚"))
                && hour < 12) {
            hour += 12;
        }
        int minute = 0;
        String tail = chinese.group(3);
        if ("半".equals(tail)) {
            minute = 30;
        } else if ("一刻".equals(tail)) {
            minute = 15;
        } else if (tail != null && !tail.isBlank()) {
            minute = Integer.parseInt(tail);
        }
        return safeTime(hour, minute);
    }

    private static LocalTime safeTime(int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            return null;
        }
        return LocalTime.of(hour, minute);
    }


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
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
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

    /**
     * 当天位置轨迹：只回传停留点与统计值，避免整条轨迹点撑大模型上下文。
     */
    private Map<String, Object> locationTrack(Map<String, Object> args) {
        Long elderId = elderId(args);
        LocalDate date = dateArg(args);
        Map<String, Object> track = locationService.track(elderId, date);
        int pointCount = track.get("pointCount") == null
                ? 0 : ((Number) track.get("pointCount")).intValue();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("date", track.get("date"));
        data.put("pointCount", pointCount);
        // 措辞跟着查询日期走：家属问「昨天去哪了」，回答却写「今天」是最容易被当成答非所问的一种
        String day = dayLabel(date);
        if (pointCount == 0) {
            return result(day + "还没有定位记录，暂时无法判断老人去了哪里", data);
        }

        List<Map<String, Object>> stops = new ArrayList<>();
        Object rawStops = track.get("stops");
        if (rawStops instanceof List<?> list) {
            for (Object item : list) {
                if (stops.size() >= 6 || !(item instanceof Map<?, ?> stop)) {
                    break;
                }
                Map<String, Object> slim = new LinkedHashMap<>();
                slim.put("address", stop.get("address"));
                slim.put("startTime", stop.get("startTime"));
                slim.put("endTime", stop.get("endTime"));
                slim.put("minutes", stop.get("minutes"));
                stops.add(slim);
            }
        }

        StringBuilder summary = new StringBuilder(day).append("共 ")
                .append(pointCount).append(" 个定位点，移动 ")
                .append(track.get("distanceKm")).append(" 公里，外出约 ")
                .append(track.get("outMinutes")).append(" 分钟");
        if (!stops.isEmpty()) {
            summary.append("。停留地点：");
            for (int i = 0; i < stops.size(); i++) {
                Map<String, Object> stop = stops.get(i);
                if (i > 0) {
                    summary.append("、");
                }
                summary.append(stop.get("address") == null ? "未知地点" : stop.get("address"))
                        .append("（").append(stop.get("startTime"))
                        .append("-").append(stop.get("endTime")).append("）");
            }
        }
        Object current = track.get("currentAddress");
        if (current != null && !String.valueOf(current).isBlank()) {
            summary.append("。当前位置：").append(current);
        }
        if (Boolean.TRUE.equals(track.get("geofenceAlert"))) {
            summary.append("。注意：已越出电子围栏");
        }

        data.put("distanceKm", track.get("distanceKm"));
        data.put("outMinutes", track.get("outMinutes"));
        data.put("maxDistanceMeters", track.get("maxDistanceMeters"));
        data.put("currentAddress", current);
        data.put("lastReportTime", track.get("lastReportTime"));
        data.put("online", track.get("online"));
        data.put("geofenceAlert", track.get("geofenceAlert"));
        data.put("stops", stops);
        return result(summary.toString(), data);
    }

    /** 智能设备：药盒/手环的在线、电量与最后上报 */
    private Map<String, Object> deviceStatus(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<IotDevice> devices = iotDeviceService.list(Wrappers.<IotDevice>lambdaQuery()
                .eq(IotDevice::getElderId, elderId));
        if (devices.isEmpty()) {
            return result("还没有绑定智能药盒或手环，暂时查不到设备状态", Map.of("count", 0));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        List<AgentFact> facts = new ArrayList<>();
        for (IotDevice device : devices) {
            boolean online = device.getStatus() != null && device.getStatus() == 1;
            String name = device.getDeviceName() == null ? device.getDeviceType() : device.getDeviceName();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", name);
            item.put("type", device.getDeviceType());
            item.put("online", online);
            item.put("battery", device.getBattery());
            item.put("lastSeen", device.getLastSeen() == null ? null
                    : device.getLastSeen().format(TIME_FORMATTER));
            items.add(item);
            if (device.getBattery() != null) {
                facts.add(AgentFact.of("battery", "电量", number(device.getBattery()), "%", "当前",
                        "剩余电量"));
            }
            parts.add(name + "：" + (online ? "在线" : "离线")
                    + (device.getBattery() == null ? "" : "，电量 " + device.getBattery() + "%"));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", devices.size());
        data.put("devices", items);
        return AgentFacts.attach(result("已绑定 " + devices.size() + " 台设备，"
                + String.join("；", parts) + "。", data), facts);
    }

    /**
     * 服药照片核验：回答"老人说吃了，照片对得上吗"。
     * <p>
     * 两种用法：不带 recordId 时汇总近 N 天的取证结果；带 recordId 时重新读取本地照片做一次
     * OCR 比对（用于照片刚上传、还没核验过，或家属对上次结论有疑问）。
     * OCR 不可用或照片已被清理时明确降级，不给出"看起来没问题"的假结论。
     */
    private Map<String, Object> photoVerify(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long recordId = longArg(args, "recordId");
        if (recordId != null) {
            VoiceRecord record = voiceRecordService.getById(recordId);
            if (record == null || !Objects.equals(record.getElderId(), elderId)) {
                return result("没有找到这条服药记录，可能不属于当前老人。",
                        new LinkedHashMap<>(Map.of("found", false)));
            }
            return recheckPhoto(record);
        }

        int days = Math.min(30, windowDays(args, 7));
        LocalDateTime from = LocalDateTime.now().minusDays(days);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .isNotNull(VoiceRecord::getPhotoPath)
                .ne(VoiceRecord::getPhotoPath, "")
                .ge(VoiceRecord::getCreatedAt, from)
                .orderByDesc(VoiceRecord::getCreatedAt));

        if (records.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("count", 0);
            data.put("days", days);
            return result("近 " + days + " 天没有带照片的服药记录，无法用照片核对是否吃对药；"
                    + "可以让老人下次服药时拍一张药盒照片再确认。", data);
        }

        int matched = 0;
        int uncertain = 0;
        int mismatch = 0;
        int unknown = 0;
        List<Map<String, Object>> photos = new ArrayList<>();
        for (VoiceRecord record : records) {
            String status = record.getPhotoVerifyStatus();
            if ("matched".equals(status)) {
                matched++;
            } else if ("uncertain".equals(status)) {
                uncertain++;
            } else if ("mismatch".equals(status)) {
                mismatch++;
            } else {
                unknown++;
            }
            if (photos.size() < 5) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("recordId", record.getId());
                item.put("time", record.getCreatedAt() == null ? null
                        : record.getCreatedAt().format(TIME_FORMATTER));
                item.put("status", status);
                item.put("statusText", EvidenceVerificationService.statusText(status));
                item.put("confidence", record.getPhotoVerifyConfidence());
                item.put("planId", record.getPlanId());
                photos.add(item);
            }
        }

        VoiceRecord latestAttention = records.stream()
                .filter(record -> "mismatch".equals(record.getPhotoVerifyStatus())
                        || "uncertain".equals(record.getPhotoVerifyStatus()))
                .findFirst().orElse(null);

        StringBuilder summary = new StringBuilder();
        summary.append("近 ").append(days).append(" 天有 ").append(records.size()).append(" 张服药照片：")
                .append("一致 ").append(matched).append(" 张");
        if (uncertain > 0) {
            summary.append("、需复核 ").append(uncertain).append(" 张");
        }
        if (mismatch > 0) {
            summary.append("、不一致 ").append(mismatch).append(" 张");
        }
        if (unknown > 0) {
            summary.append("、未核验 ").append(unknown).append(" 张");
        }
        summary.append("。");
        int verified = matched + uncertain + mismatch;
        if (latestAttention != null) {
            String when = latestAttention.getCreatedAt() == null ? "最近一次"
                    : latestAttention.getCreatedAt().format(TIME_FORMATTER);
            summary.append(when).append("这张")
                    .append(EvidenceVerificationService.statusText(latestAttention.getPhotoVerifyStatus()))
                    .append("：").append(briefText(latestAttention.getPhotoVerifyDetail(), 60));
            if ("mismatch".equals(latestAttention.getPhotoVerifyStatus())) {
                summary.append("建议核对是否吃错药，并让家属查看照片。");
            } else {
                summary.append("建议家属复核照片后再确认。");
            }
        } else {
            summary.append(photoVerdict(verified, unknown));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", records.size());
        data.put("days", days);
        data.put("matched", matched);
        data.put("uncertain", uncertain);
        data.put("mismatch", mismatch);
        data.put("unverified", unknown);
        data.put("photos", photos);
        return result(summary.toString(), data);
    }

    /** 重新核验单张照片：读本地文件 → OCR → 与计划药名/剂量比对 → 回写结果 */
    private Map<String, Object> recheckPhoto(VoiceRecord record) {
        String photoPath = record.getPhotoPath();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recordId", record.getId());
        data.put("planId", record.getPlanId());
        data.put("storedStatus", record.getPhotoVerifyStatus());
        data.put("storedDetail", record.getPhotoVerifyDetail());

        if (photoPath == null || photoPath.isBlank()) {
            data.put("status", "no_photo");
            return result("这条记录没有照片，只能依据语音或手动确认判断，无法核对是否吃对药。", data);
        }
        byte[] bytes = readPhoto(photoPath);
        if (bytes == null) {
            data.put("status", "degraded");
            data.put("statusText", "照片不可读");
            return result("照片文件已不在本地（可能已被保留策略清理），只能提供上次核验结论："
                    + EvidenceVerificationService.statusText(record.getPhotoVerifyStatus()) + "。", data);
        }

        String medicine = null;
        String dosage = null;
        if (record.getPlanId() != null) {
            MedicationPlan plan = medicationPlanService.getById(record.getPlanId());
            if (plan != null) {
                medicine = plan.getMedicineName();
                dosage = plan.getDosage();
            }
        }
        Map<String, Object> verified = evidenceVerificationService.verify(bytes, medicine, dosage);
        String status = String.valueOf(verified.get("status"));
        data.putAll(verified);
        persistVerify(record.getId(), verified);

        String summary;
        if ("matched".equals(status)) {
            summary = "重新核验这张照片：识别到「" + verified.get("recognizedMedicine")
                    + "」，与计划「" + medicine + "」一致（置信度 " + verified.get("confidence") + "%）。";
        } else if ("mismatch".equals(status)) {
            summary = "重新核验这张照片：" + briefText(String.valueOf(verified.get("detail")), 80)
                    + "建议先别确认，让家属看照片核对是否吃错药。";
        } else if ("uncertain".equals(status)) {
            summary = "重新核验这张照片：识别结果与计划只是部分匹配，需要家属复核照片后再确认。";
        } else {
            summary = "重新核验这张照片：" + briefText(String.valueOf(verified.get("detail")), 80);
        }
        return result(summary, data);
    }

    /** 读取照片：只允许读取配置目录下的文件，避免历史脏数据造成任意路径读取 */
    private byte[] readPhoto(String photoPath) {
        try {
            Path path = Paths.get(photoPath).toAbsolutePath().normalize();
            Path root = (uploadDir == null || uploadDir.isBlank())
                    ? Paths.get(System.getProperty("java.io.tmpdir"), "voice").toAbsolutePath().normalize()
                    : Paths.get(uploadDir).toAbsolutePath().normalize();
            if (!path.startsWith(root) || !Files.isRegularFile(path)) {
                log.warn("服药照片不可读或超出存储目录，拒绝读取：{}", photoPath);
                return null;
            }
            return Files.readAllBytes(path);
        } catch (Exception e) {
            log.warn("读取服药照片失败：{}，原因={}", photoPath, e.getMessage());
            return null;
        }
    }

    /** 核验结果回写记录，字段缺失时只记日志，不影响本次回答 */
    private void persistVerify(Long recordId, Map<String, Object> verified) {
        try {
            VoiceRecord update = new VoiceRecord();
            update.setId(recordId);
            update.setPhotoVerifyStatus(String.valueOf(verified.get("status")));
            update.setPhotoVerifyConfidence(
                    ((Number) verified.getOrDefault("confidence", 0)).intValue());
            update.setPhotoVerifyDetail(briefText(String.valueOf(verified.get("detail")), 480));
            update.setPhotoVerifyTime(LocalDateTime.now());
            voiceRecordService.updateById(update);
        } catch (Exception e) {
            log.warn("照片核验结果回写失败，recordId={}，原因={}", recordId, e.getMessage());
        }
    }

    /** 近 7 天健康周报：服药、漏服、预警与风险分 */
    private Map<String, Object> weeklyReport(Map<String, Object> args) {
        Long elderId = elderId(args);
        Elder elder = elderService.getById(elderId);
        String name = elder == null ? "老人" : elder.getName();
        // 报告窗口由问题决定（"周报"7 天、"月报"30 天）；风险评分始终用 14 天口径，
        // 不能因为用户问月报就把风险分算成 30 天，否则同一老人的分数会随问法漂移。
        int days = windowDays(args, 7);
        LocalDateTime windowStart = LocalDate.now().minusDays(days - 1L).atStartOfDay();
        int riskWindow = Math.max(days, RiskScoringService.WINDOW_DAYS);
        List<VoiceRecord> recent = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(riskWindow)));
        LocalDateTime riskStart = LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS);
        List<VoiceRecord> window14 = recent.stream()
                .filter(record -> record.getCreatedAt() != null && !record.getCreatedAt().isBefore(riskStart))
                .toList();
        List<MedicationPlan> plans = enabledPlans(elderId);
        Map<String, Object> risk = riskScoringService.analyze(elderId, name, window14, plans);

        List<VoiceRecord> records = recent.stream()
                .filter(record -> record.getCreatedAt() != null && !record.getCreatedAt().isBefore(windowStart))
                .toList();
        int due = dueLastDays(elderId, plans, days);
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(records, due);
        double adherence = snapshot.hasEvidence() ? snapshot.roundedRate() : -1;

        String summary = snapshot.hasEvidence()
                ? "近 " + days + " 天应服 " + snapshot.due() + " 剂，已确认 " + snapshot.confirmed() + " 剂，依从率 "
                        + adherence + "%，疑似漏服 " + snapshot.suspected() + " 次、严重漏服 "
                        + snapshot.severe() + " 次、预警 " + snapshot.alert() + " 次；风险分 "
                        + risk.get("score") + "（" + risk.get("level") + "）。"
                : "近 " + days + " 天没有可判定的服药结果（应服 " + due + " 剂），暂时无法计算依从率；风险分 "
                        + risk.get("score") + "（" + risk.get("level") + "）。";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("total", snapshot.total());
        data.put("confirmed", snapshot.confirmed());
        data.put("suspected", snapshot.suspected());
        data.put("severe", snapshot.severe());
        data.put("alerts", snapshot.alert());
        data.put("adherence", adherence < 0 ? null : adherence);
        data.put("due", snapshot.due());
        data.put("unknown", snapshot.unknown());
        data.put("riskScore", risk.get("score"));
        data.put("riskLevel", risk.get("level"));
        data.put("factors", risk.get("factors"));
        // 周报一句话里连着报 7 个数字，最容易被串位：这里逐个挂槽位，
        // 让「依从率」只能对应 adherence、「风险分」只能对应 riskScore
        return AgentFacts.attach(result(summary, data),
                AgentFact.of("adherence", "依从率", adherence < 0 ? null : adherence, "%", days + "d",
                        "依从性", "按时服药比例"),
                AgentFact.of("due", "应服剂次", snapshot.due(), "剂", days + "d", "应服"),
                AgentFact.of("confirmed", "已确认剂次", snapshot.confirmed(), "剂", days + "d",
                        "已确认", "确认剂次"),
                AgentFact.of("suspected", "疑似漏服", snapshot.suspected(), "次", days + "d"),
                AgentFact.of("severe", "严重漏服", snapshot.severe(), "次", days + "d"),
                AgentFact.of("alertCount", "预警条数", snapshot.alert(), "条", days + "d", "预警"),
                AgentFact.of("riskScore", "风险分", number(risk.get("score")), "分", "14d",
                        "风险评分", "风险分值"));
    }

    /**
     * 剂量校验：把「这个药这个剂量能不能吃」交给规则引擎，输出结论与依据。
     * 只做提示，不下处方；临床信息缺失时明确说"信息不足"，不假装正常。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> doseCheck(Map<String, Object> args) {
        Long elderId = elderId(args);
        String drug = args.get("drug") == null ? null : String.valueOf(args.get("drug")).trim();
        String dosage = args.get("dosage") == null ? null : String.valueOf(args.get("dosage")).trim();
        Long rawTimes = longArg(args, "times");
        Integer times = rawTimes == null || rawTimes <= 0 ? null : rawTimes.intValue();

        if (drug == null || drug.isBlank()) {
            return result("没有指定要校验的药名，请告诉我是哪种药、一次吃多少", Map.of("error", "missing_drug"));
        }
        Map<String, Object> detail = doseCheckService.check(elderId, drug, dosage, times);
        String summary = String.valueOf(detail.get("summary"));
        List<Map<String, Object>> findings = (List<Map<String, Object>>) detail.get("findings");
        long actionable = findings == null ? 0 : findings.stream()
                .filter(finding -> !"info".equals(finding.get("level")))
                .count();
        if (Boolean.TRUE.equals(detail.get("profileMissing"))) {
            summary += "。该老人还没录入体重、eGFR、肝功能与过敏史，建议先补临床档案，再判断剂量是否合适";
        } else if (actionable == 0) {
            summary += "。共核对过敏史、肾功能、肝功能与日剂量上限 4 项，均未发现冲突";
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("level", detail.get("level"));
        data.put("levelText", detail.get("levelText"));
        data.put("findings", findings);
        data.put("profileMissing", detail.get("profileMissing"));
        data.put("drug", detail.get("drug"));
        data.put("clinical", detail.get("clinical"));
        data.put("disclaimer", detail.get("disclaimer"));
        return result(summary, data);
    }

    /** 近 N 天应服剂次：台账优先，台账缺失的日期回退计划推算 */
    private int dueLastDays(Long elderId, List<MedicationPlan> plans, int days) {
        return doseTaskService.dueLastDays(elderId, plans, days).count();
    }

    /**
     * 取工具作用域内的老人 ID。编排层与 MCP 都会先校验归属再填进来，
     * 这里只做「缺了就明说」的兜底：直接强转 Number 会在缺参时抛 NPE，
     * 前端看到的是一句「调用失败：null」，排查不了。
     */
    private Long elderId(Map<String, Object> args) {
        Object raw = args == null ? null : args.get("elderId");
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw != null && !String.valueOf(raw).isBlank()) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                // 落到下面统一提示
            }
        }
        throw new IllegalArgumentException("缺少老人ID，无法查询这位老人的数据");
    }

    /** 读取可选的长整型参数（如 recordId），缺省或非法时返回 null */
    private Long longArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(raw).replaceAll("[^0-9]", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 读取可选的字符串参数；缺省返回空串而不是 null，便于直接做 isBlank 判断 */
    private static String textArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    /** 读取可选整数参数：缺省或非法返回 null，由调用方决定是否回问 */
    private static Integer intArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(raw).replaceAll("[^0-9-]", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 读取可选小数参数：血糖、体重等允许一位小数 */
    private static BigDecimal decimalArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(raw).replaceAll("[^0-9.]", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 数值去掉无意义的尾零：55.00 显示成 55，避免家属读出精度错觉 */
    private static String plain(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }

    /** 截断长文本，摘要里只保留能读懂的前半段 */
    private String briefText(String text, int limit) {
        if (text == null) {
            return "";
        }
        String value = text.trim();
        return value.length() <= limit ? value : value.substring(0, limit) + "…";
    }

    /**
     * 读取统计窗口天数：模型可以传 days=7 / 30，缺省用工具默认值，上限 90 天防止全表扫描。
     */
    private int windowDays(Map<String, Object> args, int fallback) {
        Object raw = args == null ? null : args.get("days");
        if (raw == null) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(String.valueOf(raw).replaceAll("[^0-9]", ""));
            return Math.min(90, Math.max(1, value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * 读取目标日期：支持 yyyy-MM-dd、today/yesterday/昨天/今天，缺省为今天。
     */
    private LocalDate dateArg(Map<String, Object> args) {
        Object raw = args == null ? null : args.get("date");
        if (raw == null) {
            return LocalDate.now();
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || text.contains("今天") || "today".equalsIgnoreCase(text)) {
            return LocalDate.now();
        }
        if (text.contains("昨天") || "yesterday".equalsIgnoreCase(text)) {
            return LocalDate.now().minusDays(1);
        }
        if (text.contains("前天")) {
            return LocalDate.now().minusDays(2);
        }
        try {
            return LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
        } catch (Exception e) {
            return LocalDate.now();
        }
    }

    private Map<String, Object> result(String summary, Map<String, Object> data) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("data", data);
        return result;
    }

    /**
     * 照片核验的结论句：「没有不一致」不等于「都一致」。
     * <p>
     * 一张都没核验过时说「照片与计划一致」是凭空下结论，会让家属据此确认服药；
     * 部分未核验时同样不能说整段时间吃对了。照片只是辅助证据，措辞里必须留出这个余地。
     *
     * @param verified 有核验结论的张数（一致 + 需复核 + 不一致）
     * @param unknown  还没有核验结论的张数
     */
    static String photoVerdict(int verified, int unknown) {
        if (verified <= 0) {
            return "这些照片都还没有核验结论，暂时无法判断是否吃对药；可以让家属逐张复核后再确认。";
        }
        if (unknown > 0) {
            return "已核验的 " + verified + " 张与计划一致，还有 " + unknown
                    + " 张没有核验结论，不能据此认定这段时间都吃对了。";
        }
        return "已核验的 " + verified
                + " 张照片与计划一致；照片只作辅助证据，是否按时服药仍以老人确认为准。";
    }

    /** 日期的人话说法：今天/昨天/前天，其余写月日，避免回答里把「昨天」说成「今天」 */
    private static String dayLabel(LocalDate date) {        LocalDate today = LocalDate.now();
        if (date == null || date.equals(today)) {
            return "今天";
        }
        if (date.equals(today.minusDays(1))) {
            return "昨天";
        }
        if (date.equals(today.minusDays(2))) {
            return "前天";
        }
        return date.getMonthValue() + " 月 " + date.getDayOfMonth() + " 日";
    }
}
