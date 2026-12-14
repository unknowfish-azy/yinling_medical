package com.example.ylysh.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AgentCareTask;
import com.example.ylysh.entity.CaregiverAssessment;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.AgentAutomation;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderFamilyMessage;
import com.example.ylysh.entity.ElderFollowUp;
import com.example.ylysh.entity.ElderGeofence;
import com.example.ylysh.entity.ElderMedicalCase;
import com.example.ylysh.entity.ElderReminder;
import com.example.ylysh.entity.ElderVital;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.NotifyPreference;
import com.example.ylysh.entity.NotifyRoute;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AgentAutomationService;
import com.example.ylysh.service.AgentCareTaskService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CaregiverAssessmentService;
import com.example.ylysh.service.CaregiverScoring;
import com.example.ylysh.service.DoseCheckService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.ElderFamilyMessageService;
import com.example.ylysh.service.ElderFollowUpService;
import com.example.ylysh.service.ElderReminderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.ElderVitalService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.IotDeviceCommandService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.FamilyCareService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.NotifyRouteService;
import com.example.ylysh.service.LocationService;
import com.example.ylysh.service.MedicalCaseService;
import com.example.ylysh.service.MedicationMetrics;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.MedicationStockService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.ProactiveCareService;
import com.example.ylysh.service.TravelPackService;
import com.example.ylysh.service.VitalRules;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 家庭端扩展工具：把家属端页面已有的查询与操作，逐一暴露成智能体工具。
 * <p>
 * 为什么单独成类：{@link AgentToolRegistry} 已经承载了用药、风险、位置等核心工具，
 * 再往里面塞十几个家庭端 CRUD 会把一个类撑到两千行。这里按「家庭端功能域」聚合，
 * 注册表只在启动时把工具并入同一张表，规划、确认、审计仍然走同一条链路。
 * <p>
 * 约定：
 * <ul>
 *   <li>所有工具都以当前老人为作用域（elderId 已由编排层校验归属）；</li>
 *   <li>写操作必须标记 mutating，并在 {@link AgentTool#MUTATING_TOOLS} 中登记；</li>
 *   <li>只读工具给出缓存时效，写操作永远不缓存。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentFamilyToolCatalog {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final DateTimeFormatter DOSE_TIME = DateTimeFormatter.ofPattern("HH:mm");

    /** 规则通道兜底：从原话里抽手机号、住址、设备序列号与联系人优先级 */
    private static final java.util.regex.Pattern PHONE_PATTERN = java.util.regex.Pattern
            .compile("(?<![0-9])(?:\\+?86[- ]?)?(1[3-9]\\d{9})(?![0-9])");
    private static final java.util.regex.Pattern DEVICE_SN_PATTERN = java.util.regex.Pattern
            .compile("(?i)([A-Z]{2,8}-[A-Z0-9-]{2,30})");
    private static final java.util.regex.Pattern ADDRESS_PATTERN = java.util.regex.Pattern
            .compile("(?:住址|地址)[^，。；;!?]{0,4}(?:改成|改为|换成|设为|是|为|：|:)?\\s*([^，。；;!?]{2,60})");
    private static final java.util.regex.Pattern PRIORITY_PATTERN = java.util.regex.Pattern
            .compile("(?:优先级|排序)[^0-9]{0,4}(\\d)");
    private static final java.util.regex.Pattern CLOCK_PATTERN = java.util.regex.Pattern
            .compile("(\\d{1,2})\\s*(?:点|[:：])\\s*(\\d{1,2})?");
    private static final java.util.regex.Pattern DAYS_PATTERN = java.util.regex.Pattern
            .compile("(\\d{1,2})\\s*天");

    private final MedicationPlanService medicationPlanService;
    private final ObjectProvider<DoseCheckService> doseCheckServiceProvider;
    private final DoseTaskService doseTaskService;
    private final com.example.ylysh.service.VoiceRecordService voiceRecordService;
    private final ElderVitalService elderVitalService;
    private final ElderFollowUpService followUpService;
    private final ElderReminderService reminderService;
    private final MedicationStockService medicationStockService;
    private final NotificationService notificationService;
    private final FamilyElderService familyElderService;
    private final EmergencyEventService emergencyEventService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;
    private final MedicalCaseService medicalCaseService;
    private final CaregiverAssessmentService caregiverAssessmentService;
    private final LocationService locationService;
    private final TravelPackService travelPackService;
    private final AgentCareTaskService careTaskService;
    private final ProactiveCareService proactiveCareService;
    private final FamilyCareService familyCareService;
    private final ElderFamilyMessageService elderFamilyMessageService;
    private final NotifyRouteService notifyRouteService;
    private final AgentAutomationService agentAutomationService;
    private final IotDeviceService iotDeviceService;
    private final IotDeviceCommandService iotDeviceCommandService;
    private final AgentWorkflowService workflowService;

    /** 合并进注册表的全部家庭端工具 */
    public Map<String, AgentTool> tools() {
        Map<String, AgentTool> tools = new LinkedHashMap<>();
        registerReadTools(tools);
        registerWriteTools(tools);
        return tools;
    }

    private void registerReadTools(Map<String, AgentTool> tools) {
        tools.put("dose.board", new AgentTool("dose.board", "应服剂次看板",
                "查看近 N 天每天应服几剂、已服几剂、漏服几剂、跳过几剂、还有几剂未确认，"
                        + "用于回答「这几天药吃得怎么样」「今天还有哪顿没吃」",
                false,
                params(param("days", "integer", "回看天数，1~30，默认 7")),
                this::doseBoard).withCacheTtl(30));

        tools.put("record.list", new AgentTool("record.list", "用药记录明细",
                "按时间倒序列出服药记录，可按状态过滤：confirmed 已确认、pending 待确认、"
                        + "alert 需关注、missed 疑似或严重漏服。回答「最近有哪些记录」用它",
                false,
                params(param("days", "integer", "回看天数，1~90，默认 7"),
                        param("status", "string", "confirmed/pending/alert/missed，不填为全部"),
                        param("limit", "integer", "最多返回条数，1~50，默认 20")),
                this::recordList).withCacheTtl(30));

        tools.put("record.detail", new AgentTool("record.detail", "服药记录详情",
                "查看单条服药上报的语音内容、处理状态、跳过原因与照片核验结论；"
                        + "从记录页面打开某条时，「这条记录」可直接定位",
                false,
                params(param("recordId", "integer", "语音上报记录 id；不填时取最近一条")),
                this::recordDetail).withCacheTtl(30));

        tools.put("vital.summary", new AgentTool("vital.summary", "体征汇总",
                "汇总近 N 天血压、血糖、心率、体重、血氧的最新值、均值、越界次数与参考范围，"
                        + "用于回答「最近血压怎么样」「血糖控制得好吗」",
                false,
                params(param("days", "integer", "统计天数，1~365，默认 30"),
                        param("type", "string", "bp/glucose/heart/weight/spo2，不填返回全部")),
                this::vitalSummary).withCacheTtl(60));

        tools.put("followup.list", new AgentTool("followup.list", "复诊日程",
                "查看待复诊与已完成的复诊安排，含日期、医院科室、目的、倒计时与当时的用药快照",
                false, params(), this::followupList).withCacheTtl(60));

        tools.put("followup.detail", new AgentTool("followup.detail", "复诊详情",
                "查看一次复诊的医院科室医生、目的、需要做的检查、复诊前准备、"
                        + "建单时用药快照与复诊后结论",
                false,
                params(param("followupId", "integer", "复诊日程 id；不填时取最近一次待复诊")),
                this::followupDetail).withCacheTtl(60));

        tools.put("checkin.list", new AgentTool("checkin.list", "报平安记录",
                "查看近 N 天老人一键报平安的记录与心情备注，"
                        + "用于回答「她今天报平安了吗」「最近打卡正常吗」",
                false,
                params(param("days", "integer", "回看天数，1~30，默认 7")),
                this::checkinList).withCacheTtl(30));

        tools.put("reminder.list", new AgentTool("reminder.list", "提醒记录",
                "查看家属发起的服药提醒及老人是否已确认，用于回答「我提醒过她吗」「提醒她确认了吗」",
                false,
                params(param("limit", "integer", "最多返回条数，1~50，默认 20")),
                this::reminderList).withCacheTtl(30));

        tools.put("stock.query", new AgentTool("stock.query", "药品库存总览",
                "逐种列出在服药的剩余数量、每次用量、每日用量与预计可用天数，"
                        + "未登记库存的药也会标注出来；用于回答「药都还剩多少」「这些药够吃几天」",
                false,
                params(param("drug", "string", "只看某一味药，不填返回全部在服药")),
                this::stockQuery).withCacheTtl(30));

        tools.put("stock.alerts", new AgentTool("stock.alerts", "低库存药品",
                "按剩余库存与每日用量预测可用天数，列出即将用完的药，用于回答「药还够吗」「快没药了吗」",
                false,
                params(param("threshold", "integer", "可用天数阈值，1~30，默认 5")),
                this::stockAlerts).withCacheTtl(60));

        tools.put("notify.inbox", new AgentTool("notify.inbox", "通知收件箱",
                "查看当前家属账号的通知消息与未读数量，用于回答「有没有新消息」「通知发了什么」",
                false,
                params(param("limit", "integer", "最多返回条数，1~50，默认 20"),
                        param("unread", "boolean", "只看未读，默认 false")),
                this::notifyInbox).withCacheTtl(10));

        tools.put("family.members", new AgentTool("family.members", "家庭成员",
                "查看共同照护这位老人的家属成员、角色、权限与待审批申请，"
                        + "用于回答「还有谁在照护」「谁是主联系人」「谁可以修改计划」",
                false, params(), this::familyMembers).withCacheTtl(60));

        tools.put("case.list", new AgentTool("case.list", "病例档案列表",
                "按时间倒序查看病历、检查报告、出院小结等档案，可按类型或关键词筛选，"
                        + "用于回答「最近有哪些检查报告」「上次住院记录」",
                false,
                params(param("docType", "string", "档案类型：outpatient/inpatient/checkup/prescription/other"),
                        param("keyword", "string", "标题、医院、科室或摘要关键词"),
                        param("limit", "integer", "最多返回条数，1~30，默认 10")),
                this::caseList).withCacheTtl(30));

        tools.put("case.detail", new AgentTool("case.detail", "病例档案详情",
                "查看单条病例档案的医院、科室、诊断摘要、核验状态与社区备注",
                false,
                params(param("caseId", "integer", "病例档案 id")),
                this::caseDetail).withCacheTtl(30));

        tools.put("case.explain", new AgentTool("case.explain", "报告解读",
                "把一条检查报告/病历与近期体征、在服药物、下次复诊放在一起做资料整理，"
                        + "按血常规/肝功能/肾功能/血脂/血糖等报告类型优先抽取对应指标，"
                        + "列出就诊时该问医生的要点；只整理资料，不下诊断结论",
                false,
                params(param("caseId", "integer", "病例档案 id；不填时取最近一条")),
                this::caseExplain).withCacheTtl(30));

        tools.put("case.trend", new AgentTool("case.trend", "报告指标对比",
                "把当前这份检查报告与同一老人更早的同类报告对比，"
                        + "列出同一指标相对上次的变化；只做数值对比，不判断病情好坏",
                false,
                params(param("caseId", "integer", "当前报告 id；不填时取最近一条"),
                        param("limit", "integer", "最多对比几份历史报告，1~10，默认 5")),
                this::caseTrend).withCacheTtl(30));

        tools.put("caregiver.history", new AgentTool("caregiver.history", "照护者负担评估",
                "查看当前家属账号填写的照护者负担评估历史、得分与分工/喘息建议，"
                        + "用于回答「我最近压力大不大」「之前评估结果」",
                false,
                params(param("limit", "integer", "最多返回条数，1~30，默认 5")),
                this::caregiverHistory).withCacheTtl(60));

        tools.put("travel.pack", new AgentTool("travel.pack", "就医随身包",
                "生成带去医院的完整摘要：基本信息、过敏史与诊断、在服药物、近 7 天依从率、"
                        + "近期异常、最新体征、下次复诊与紧急联系人",
                false, params(), this::travelPack).withCacheTtl(30));

        tools.put("geofence.list", new AgentTool("geofence.list", "电子围栏",
                "查看老人日常活动范围围栏的开关、中心点与半径，以及定位授权状态，"
                        + "用于回答「围栏在哪」「离开家会提醒吗」",
                false, params(), this::geofenceList).withCacheTtl(30));

        tools.put("notify.preference", new AgentTool("notify.preference", "通知设置",
                "查看当前家属账号的通知渠道、免打扰时段、最低推送级别与每小时上限",
                false, params(), this::notifyPreference).withCacheTtl(30));

        tools.put("family.bindcode", new AgentTool("family.bindcode", "老人绑定码",
                "主联系人查看老人绑定码，用于邀请其他家属加入共同照护",
                false, params(), this::bindCode).withCacheTtl(30));

        tools.put("family.overview", new AgentTool("family.overview", "家庭协作总览",
                "查看家庭成员、紧急联系人优先级、最近交班备注与老人报平安记录，"
                        + "用于回答「最近交班说了什么」「今天谁值班」「老人报平安了吗」",
                false,
                params(param("noteLimit", "integer", "交班备注条数，1~20，默认 5")),
                this::familyOverview).withCacheTtl(15));

        tools.put("family.pendingBindings", new AgentTool("family.pendingBindings", "待确认绑定申请",
                "主联系人查看等待审批的家属绑定申请，用于回答「谁申请加入」「有没有待审批的绑定」",
                false, params(), this::pendingBindings).withCacheTtl(15));

        tools.put("family.messages", new AgentTool("family.messages", "亲情留言",
                "查看家属给老人留过的亲情留言以及老人端是否已读，"
                        + "用于回答「我给她留过什么话」「留言读了吗」",
                false,
                params(param("limit", "integer", "最多返回条数，1~20，默认 10")),
                this::familyMessages).withCacheTtl(15));

        tools.put("notify.routes", new AgentTool("notify.routes", "通知路由",
                "查看当前家属的通知路由规则：事件类型、最低级别、关键词、通道、免打扰策略与节流间隔",
                false, params(), this::notifyRoutes).withCacheTtl(30));

        tools.put("notify.diagnose", new AgentTool("notify.diagnose", "通知链路诊断",
                "诊断近 7 天通知为什么没收到：发送、拦截、节流与路由分布，"
                        + "用于回答「为什么没收到提醒」「通知是不是没发出去」",
                false, params(), this::notifyDiagnose).withCacheTtl(30));

        tools.put("automation.list", new AgentTool("automation.list", "自动化规则",
                "查看当前家属配置的智能体自动任务：每天/每周/连续漏服时自动建待办、提醒老人或通知家属，"
                        + "用于回答「我设了哪些自动提醒」「自动任务还开着吗」",
                false, params(), this::automationList).withCacheTtl(15));

        tools.put("alert.list", new AgentTool("alert.list", "巡检预警",
                "查看近 7 天主动巡检产生的预警：风险分、主要因素、处理建议与状态，默认只看待处理，"
                        + "用于回答「有哪些预警」「最近的巡检提醒处理了吗」",
                false,
                params(param("onlyPending", "boolean", "只看待处理，默认 true")),
                this::alertList).withCacheTtl(15));
    }

    private void registerWriteTools(Map<String, AgentTool> tools) {
        tools.put("plan.update", new AgentTool("plan.update", "修改用药计划",
                "修改某味药的剂量、剩余库存、启用状态，或删除计划。删除与停用会同步取消未来尚未结算的应服剂次；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("planId", "integer", "用药计划 id；从当前页面打开的对象自动带入，用于精确定位「这条」"),
                        param("drug", "string", "要修改的药品名称"),
                        param("dosage", "string", "新的单次剂量，如 1片、0.5g"),
                        param("stockQuantity", "integer", "剩余库存数量"),
                        param("status", "string", "enable 启用 / disable 停用"),
                        param("delete", "boolean", "是否删除该药的计划")),
                this::updatePlan).withCacheTtl(0));

        tools.put("dose.mark", new AgentTool("dose.mark", "补记服药结果",
                "家属代老人补记某一顿：taken 已服 / skipped 跳过。默认补记今天的药，"
                        + "也可指定日期与时间；属于写操作，需用户确认后生效",
                true,
                params(param("drug", "string", "药品名称"),
                        param("date", "string", "日期 yyyy-MM-dd，支持今天/昨天，默认今天"),
                        param("time", "string", "服药的提醒时间 HH:mm，不填且当天只有一顿可自动匹配"),
                        param("status", "string", "taken 已服（默认）/ skipped 跳过"),
                        param("taskId", "integer", "直接指定应服剂次 id，优先级最高")),
                this::markDose).withCacheTtl(0));

        tools.put("dose.cancel", new AgentTool("dose.cancel", "取消单次用药",
                "按「药名 + 日期 + 时间」取消某一天某一顿的应服剂次，只影响这一剂，不改用药计划；"
                        + "用于「明天早上那包感冒冲剂不吃了」这类请求，属于写操作，需用户确认后生效",
                true,
                params(param("drug", "string", "药品名称，如感冒冲剂"),
                        param("date", "string", "日期 yyyy-MM-dd，支持今天/明天，默认今天"),
                        param("time", "string", "这一顿的提醒时间 HH:mm，不填则按药名匹配最近一剂"),
                        param("taskId", "integer", "直接指定应服剂次 id，优先级最高"),
                        param("reason", "string", "取消原因，写入用药事实事件")),
                this::cancelDose).withCacheTtl(0));

        tools.put("reminder.send", new AgentTool("reminder.send", "提醒老人服药",
                "立即给老人端数字护士发一条提醒，老人端会朗读并在确认后回执；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("drug", "string", "要提醒的药品名称，可空"),
                        param("message", "string", "自定义提醒内容，可空")),
                this::sendReminder).withCacheTtl(0));

        tools.put("followup.create", new AgentTool("followup.create", "新建复诊日程",
                "为老人安排复诊：日期、医院、科室、目的，并把当前用药写成快照；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("date", "string", "复诊日期 yyyy-MM-dd，支持明天/后天/11月25日"),
                        param("hospital", "string", "医院名称"),
                        param("department", "string", "科室"),
                        param("purpose", "string", "复诊目的"),
                        param("time", "string", "就诊时间 HH:mm")),
                this::createFollowup).withCacheTtl(0));

        tools.put("stock.refill", new AgentTool("stock.refill", "发起补药工单",
                "为低库存药品转社区补药工单，24 小时内已有未完成工单时复用原单；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("drug", "string", "需要补货的药品名称")),
                this::refillStock).withCacheTtl(0));

        tools.put("sos.ack", new AgentTool("sos.ack", "处理呼救",
                "对未处理的 SOS 呼救做「我已知晓」或「已处理」，可写处理备注；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("eventId", "integer", "呼救事件 id，不填时取最近一条未处理事件"),
                        param("handle", "boolean", "true 标记已处理，false 仅知晓，默认 false"),
                        param("remark", "string", "处理备注")),
                this::ackSos).withCacheTtl(0));

        tools.put("notify.ack", new AgentTool("notify.ack", "标记通知已读",
                "把当前家属账号的通知标记为已读，可指定单条或全部；属于写操作，需用户确认后生效",
                true,
                params(param("id", "integer", "通知 id；不填表示全部已读")),
                this::ackNotify).withCacheTtl(0));

        tools.put("case.delete", new AgentTool("case.delete", "删除病例档案",
                "删除一条病例档案：主联系人可删家庭组内任一条，其他成员只能删自己上传的；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("caseId", "integer", "病例档案 id")),
                this::deleteCase).withCacheTtl(0));

        tools.put("caregiver.submit", new AgentTool("caregiver.submit", "提交照护者负担评估",
                "提交 12 道照护者负担量表（每题 0~4 分），返回得分、负担等级与分工/喘息建议；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("answers", "string", "12 个 0~4 的分数，用逗号分隔，如 2,3,1,4,..."),
                        param("elderId", "integer", "关联老人 id，可空")),
                this::submitCaregiver).withCacheTtl(0));

        tools.put("geofence.save", new AgentTool("geofence.save", "设置电子围栏",
                "新建或更新老人日常活动范围围栏：名称、中心经纬度、半径（100~10000 米）、是否启用",
                true,
                params(param("name", "string", "围栏名称，默认「日常活动范围」"),
                        param("centerLng", "number", "中心经度"),
                        param("centerLat", "number", "中心纬度"),
                        param("radius", "integer", "半径米数，100~10000"),
                        param("enabled", "boolean", "是否启用，默认 true"),
                        param("id", "integer", "已有围栏 id，不填为新建")),
                this::saveGeofence).withCacheTtl(0));

        tools.put("geofence.delete", new AgentTool("geofence.delete", "删除电子围栏",
                "删除一条电子围栏；属于写操作，需用户确认后生效",
                true,
                params(param("id", "integer", "围栏 id")),
                this::deleteGeofence).withCacheTtl(0));

        tools.put("notify.preference.update", new AgentTool("notify.preference.update", "修改通知设置",
                "修改通知渠道、手机号、免打扰时段、最低推送级别与每小时上限",
                true,
                params(param("channels", "string", "启用通道，逗号分隔，如 feishu,sms"),
                        param("phone", "string", "接收短信的手机号"),
                        param("quietStart", "string", "免打扰开始 HH:mm"),
                        param("quietEnd", "string", "免打扰结束 HH:mm"),
                        param("minSeverity", "string", "最低推送级别 info/warning/critical"),
                        param("maxPerHour", "integer", "每小时最多触达条数，0 表示不限")),
                this::updateNotifyPreference).withCacheTtl(0));

        tools.put("family.approve", new AgentTool("family.approve", "审批家属绑定申请",
                "主联系人批准一条待确认的家属绑定申请；属于写操作，需用户确认后生效",
                true,
                params(param("userId", "integer", "申请绑定的家属用户 id")),
                this::approveFamily).withCacheTtl(0));

        tools.put("family.reject", new AgentTool("family.reject", "驳回家属绑定申请",
                "主联系人驳回一条待确认的家属绑定申请；属于写操作，需用户确认后生效",
                true,
                params(param("userId", "integer", "申请绑定的家属用户 id")),
                this::rejectFamily).withCacheTtl(0));

        tools.put("family.member.remove", new AgentTool("family.member.remove", "移除家庭成员",
                "主联系人把某位家属移出家庭组；属于写操作，需用户确认后生效",
                true,
                params(param("userId", "integer", "要移除的家属用户 id")),
                this::removeFamilyMember).withCacheTtl(0));

        tools.put("family.transferPrimary", new AgentTool("family.transferPrimary", "转让主联系人",
                "主联系人把主联系人身份转让给另一位生效中的家属；属于写操作，需用户确认后生效",
                true,
                params(param("userId", "integer", "接手主联系人的家属用户 id")),
                this::transferPrimary).withCacheTtl(0));

        tools.put("family.bind", new AgentTool("family.bind", "绑定老人",
                "凭老人端出示的绑定码申请加入共同照护：首位家属直接成为主联系人，其余进入主联系人审批；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("bindCode", "string", "老人端 6 位绑定码"),
                        param("relation", "string", "与老人关系，如 女儿、儿子，默认家属")),
                this::bindElder).withCacheTtl(0));

        tools.put("family.unbind.request", new AgentTool("family.unbind.request", "申请解绑老人",
                "申请解除与当前老人的绑定，进入 24 小时冷静期，期间可撤销；主联系人需先转让身份；"
                        + "属于写操作，需用户确认后生效",
                true, params(), this::requestUnbindElder).withCacheTtl(0));

        tools.put("family.unbind.cancel", new AgentTool("family.unbind.cancel", "撤销解绑申请",
                "撤销 24 小时冷静期内的解绑申请，恢复绑定的正常状态；属于写操作，需用户确认后生效",
                true, params(), this::cancelUnbindElder).withCacheTtl(0));

        tools.put("family.member.update", new AgentTool("family.member.update", "调整家庭成员",
                "主联系人调整成员角色（member 可写 / viewer 只读）、紧急联系人优先级与值班状态；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("member", "string", "成员昵称或 userId"),
                        param("userId", "integer", "成员用户 id，优先于昵称"),
                        param("role", "string", "member 可写 / viewer 只读"),
                        param("priority", "integer", "紧急联系人优先级，1 最高"),
                        param("onDuty", "boolean", "是否值班")),
                this::updateFamilyMember).withCacheTtl(0));

        tools.put("care.note.add", new AgentTool("care.note.add", "新增交班备注",
                "给共同照护的家属留一条交班备注，如「今晚我值班」「药已分装」；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("content", "string", "交班内容，最多 300 字"),
                        param("type", "string", "类型 handover 交班 / reminder 提醒，默认交班")),
                this::addCareNote).withCacheTtl(0));

        tools.put("family.message.leave", new AgentTool("family.message.leave", "给老人留言",
                "写一句亲情留言，老人端数字护士会在合适时机读给老人听；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("content", "string", "留言内容，最多 300 字")),
                this::leaveFamilyMessage).withCacheTtl(0));

        tools.put("notify.test", new AgentTool("notify.test", "发送测试通知",
                "按当前通知设置立即发送一条测试消息，验证飞书/短信通道是否可用；"
                        + "属于写操作，需用户确认后生效",
                true, params(), this::testNotify).withCacheTtl(0));

        tools.put("notify.route.save", new AgentTool("notify.route.save", "配置通知路由",
                "新增或修改一条通知路由：事件类型、最低级别、关键词、通道、免打扰策略与节流间隔；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("id", "integer", "已有路由 id，不填为新建"),
                        param("name", "string", "路由名称"),
                        param("eventTypes", "string", "事件类型，逗号分隔，如 sos,missed"),
                        param("minSeverity", "string", "最低级别 info/warning/critical"),
                        param("keywords", "string", "关键词，逗号分隔"),
                        param("channels", "string", "通道 feishu,sms"),
                        param("quietPolicy", "string", "免打扰策略 inherit/bypass/batch/drop"),
                        param("minIntervalMinutes", "integer", "最小发送间隔分钟，0 不限")),
                this::saveNotifyRoute).withCacheTtl(0));

        tools.put("notify.route.delete", new AgentTool("notify.route.delete", "删除通知路由",
                "删除一条自定义通知路由；属于写操作，需用户确认后生效",
                true,
                params(param("routeId", "integer", "路由 id")),
                this::deleteNotifyRoute).withCacheTtl(0));

        tools.put("dose.materialize", new AgentTool("dose.materialize", "补生成应服剂次",
                "按当前用药计划为未来 N 天生成应服剂次，缺剂次时看板与依从率会不准；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("days", "integer", "生成天数，1~30，默认 7")),
                this::materializeDose).withCacheTtl(0));

        tools.put("automation.create", new AgentTool("automation.create", "创建自动化规则",
                "把重复动作交给系统按时执行：每天/每周固定时间自动建待办、提醒老人或通知家属；"
                        + "连续 N 天漏服时也可自动触发。属于写操作，需用户确认后生效",
                true,
                params(param("name", "string", "规则名称，不填时用原话"),
                        param("triggerType", "string", "daily 每天 / weekly 每周 / missed 连续漏服"),
                        param("dayOfWeek", "integer", "weekly 时生效：1=周一 … 7=周日"),
                        param("timeOfDay", "string", "触发时间 HH:mm，默认 08:00"),
                        param("conditionDays", "integer", "连续漏服天数，默认 2"),
                        param("actionTool", "string", "task.create 建待办 / reminder.send 提醒老人 / family.notify 通知家属"),
                        param("content", "string", "任务标题、提醒内容或通知正文")),
                this::createAutomation).withCacheTtl(0));

        tools.put("automation.delete", new AgentTool("automation.delete", "删除自动化规则",
                "删除一条智能体自动任务，之后不再按时触发；属于写操作，需用户确认后生效",
                true,
                params(param("automationId", "integer", "自动化规则 id")),
                this::deleteAutomation).withCacheTtl(0));

        tools.put("automation.toggle", new AgentTool("automation.toggle", "启停自动化规则",
                "开启或暂停一条智能体自动任务，规则保留可随时恢复；属于写操作，需用户确认后生效",
                true,
                params(param("automationId", "integer", "自动化规则 id"),
                        param("enabled", "boolean", "true 启用 / false 暂停")),
                this::toggleAutomation).withCacheTtl(0));

        tools.put("care.visitPrep", new AgentTool("care.visitPrep", "就医准备编排",
                "一次把就医前的事排好：生成就医随身包要点、建「准备资料」「核对并分装药物」"
                        + "「出门带齐证件」三条待办，并通知其他家属；属于写操作，需用户确认后生效",
                true,
                params(param("date", "string", "就诊日期 yyyy-MM-dd，支持明天/后天/11月25日"),
                        param("hospital", "string", "医院名称"),
                        param("department", "string", "科室"),
                        param("purpose", "string", "就诊目的")),
                this::prepareVisit).withCacheTtl(0));

        tools.put("followup.reschedule", new AgentTool("followup.reschedule", "复诊改期",
                "把一次待复诊改到新的日期或时间，也可顺带改医院科室；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("followupId", "integer", "复诊日程 id；从当前页面打开的对象自动带入"),
                        param("date", "string", "新的复诊日期，yyyy-MM-dd 或 明天/后天"),
                        param("time", "string", "新的复诊时间 HH:mm，可不填")),
                this::rescheduleFollowup).withCacheTtl(0));

        tools.put("followup.complete", new AgentTool("followup.complete", "标记复诊完成",
                "把一次复诊标记为已完成，并记录结论与用药调整；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("followupId", "integer", "复诊日程 id；不填时取最近一次待复诊"),
                        param("postNote", "string", "复诊结论、医生意见或用药调整")),
                this::completeFollowup).withCacheTtl(0));

        tools.put("followup.cancel", new AgentTool("followup.cancel", "取消复诊",
                "取消一次待复诊安排，记录保留在历史里、之后可以恢复；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("followupId", "integer", "复诊日程 id；不填时取最近一次待复诊")),
                this::cancelFollowup).withCacheTtl(0));

        tools.put("followup.restore", new AgentTool("followup.restore", "恢复复诊",
                "把一条已取消的复诊恢复为待复诊，重新计入日程与倒计时；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("followupId", "integer", "复诊日程 id；不填时取最近一次已取消")),
                this::restoreFollowup).withCacheTtl(0));

        tools.put("case.createTask", new AgentTool("case.createTask", "报告转待办",
                "把某份报告/病历的复查或跟进事项变成可跟踪的照护任务，默认 3 天内处理；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("caseId", "integer", "病例档案 id；从当前页面打开的对象自动带入"),
                        param("title", "string", "任务标题，不填时按报告标题生成"),
                        param("due", "string", "截止时间 yyyy-MM-dd HH:mm 或 明天下午3点")),
                this::caseCreateTask).withCacheTtl(0));

        tools.put("alert.confirm", new AgentTool("alert.confirm", "确认预警并转工单",
                "确认一条待处理巡检预警并转成社区工单，带 SLA 与指派信息；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("alertId", "integer", "预警 id；不填时取最近一条待处理预警")),
                this::confirmAlert).withCacheTtl(0));

        tools.put("alert.dismiss", new AgentTool("alert.dismiss", "忽略预警",
                "忽略一条待处理巡检预警，记录保留用于复盘；属于写操作，需用户确认后生效",
                true,
                params(param("alertId", "integer", "预警 id；不填时取最近一条待处理预警")),
                this::dismissAlert).withCacheTtl(0));

        tools.put("elder.profile.update", new AgentTool("elder.profile.update", "修改老人档案",
                "修改老人联系电话、家庭住址与住址经纬度；也可把某位家属设为紧急联系人并调整优先级。"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("phone", "string", "新的联系电话"),
                        param("homeAddress", "string", "新的家庭住址，最多 200 字"),
                        param("homeLng", "number", "住址经度 -180~180"),
                        param("homeLat", "number", "住址纬度 -90~90"),
                        param("contactMember", "string", "紧急联系人的昵称，如「女儿小王」"),
                        param("contactUserId", "integer", "紧急联系人 userId，优先于昵称"),
                        param("contactPriority", "integer", "紧急联系人优先级，1 最高")),
                this::updateElderProfile).withCacheTtl(0));

        tools.put("device.bind", new AgentTool("device.bind", "绑定智能设备",
                "把一台尚未绑定的智能药盒或手环绑定到当前老人，绑定后设备上报才会落到这位老人；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("deviceSn", "string", "设备序列号，如 BOX-E1-001")),
                this::bindDevice).withCacheTtl(0));

        tools.put("device.unbind", new AgentTool("device.unbind", "解绑智能设备",
                "解除设备与当前老人的绑定，之后该设备上报不再计入这位老人；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("deviceSn", "string", "设备序列号")),
                this::unbindDevice).withCacheTtl(0));

        tools.put("device.restart", new AgentTool("device.restart", "远程重启设备",
                "向当前老人的智能药盒/手环下发远程重启指令，设备下次上线时执行；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("deviceSn", "string", "设备序列号；不填时取当前老人第一台设备")),
                this::restartDevice).withCacheTtl(0));

        tools.put("device.calibrate", new AgentTool("device.calibrate", "远程校准设备",
                "向当前老人的智能药盒/手环下发零点校准指令，设备下次上线时执行；"
                        + "属于写操作，需用户确认后生效",
                true,
                params(param("deviceSn", "string", "设备序列号；不填时取当前老人第一台设备")),
                this::calibrateDevice).withCacheTtl(0));

        tools.put("workflow.medicationSetup", new AgentTool("workflow.medicationSetup", "用药计划编排",
                "一次完成有依赖的三步：新增用药计划 → 按新计划生成未来 N 天应服剂次 → 发一次服药提醒；"
                        + "任一步失败会自动回滚已完成的步骤并给出每步回执。属于写操作，需用户确认后生效",
                true,
                params(param("drug", "string", "药品名称"),
                        param("dosage", "string", "单次剂量，如 1片、5ml，默认 1片"),
                        param("time", "string", "每日提醒时间，可多个，如 08:00,20:00"),
                        param("times", "integer", "每日次数；没有 time 时按次数生成默认时间"),
                        param("days", "integer", "生成应服剂次的天数，1~30，默认 7")),
                this::medicationSetupWorkflow).withCacheTtl(0));
    }

    // ---------------- 只读取数 ----------------

    private Map<String, Object> doseBoard(Map<String, Object> args) {
        Long elderId = elderId(args);
        int days = clamp(intArg(args, "days"), 1, 30, 7);
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId);
        Map<String, Object> board = doseTaskService.board(elderId, plans, days);
        Map<String, Object> today = todayOf(board);
        String summary = "近 " + days + " 天应服 " + board.get("due") + " 剂，已服 " + board.get("taken")
                + " 剂、漏服 " + board.get("missed") + " 剂、跳过 " + board.get("skipped")
                + " 剂、未确认 " + board.get("unconfirmed") + " 剂。"
                + (today == null ? "今天还没有应服剂次。"
                : "今天应服 " + today.get("due") + " 剂，已服 " + today.get("taken")
                + " 剂，待确认 " + today.get("unconfirmed") + " 剂。");
        return result(summary, board);
    }

    private Map<String, Object> recordList(Map<String, Object> args) {
        Long elderId = elderId(args);
        int days = clamp(intArg(args, "days"), 1, 90, 7);
        int limit = clamp(intArg(args, "limit"), 1, 50, 20);
        Integer status = statusFilter(textArg(args, "status"));
        boolean missedOnly = "missed".equalsIgnoreCase(textArg(args, "status"))
                || "漏服".equals(textArg(args, "status"));
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(days))
                .eq(status != null, VoiceRecord::getStatus, status)
                .in(missedOnly, VoiceRecord::getStatus,
                        VoiceRecord.STATUS_SUSPECTED, VoiceRecord.STATUS_SEVERE)
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT " + limit));

        Map<Long, String> planNames = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> plan.getId() != null && plan.getMedicineName() != null)
                .collect(Collectors.toMap(MedicationPlan::getId, MedicationPlan::getMedicineName, (a, b) -> a));

        List<Map<String, Object>> items = new ArrayList<>();
        int confirmed = 0;
        int pending = 0;
        int alert = 0;
        int missed = 0;
        for (VoiceRecord record : records) {
            int statusValue = record.getStatus() == null ? 0 : record.getStatus();
            if (statusValue == VoiceRecord.STATUS_CONFIRMED) {
                confirmed++;
            } else if (statusValue == VoiceRecord.STATUS_PENDING) {
                pending++;
            } else if (statusValue == VoiceRecord.STATUS_ALERT) {
                alert++;
            } else if (statusValue == VoiceRecord.STATUS_SUSPECTED || statusValue == VoiceRecord.STATUS_SEVERE) {
                missed++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", record.getId());
            item.put("time", record.getCreatedAt() == null ? null
                    : record.getCreatedAt().format(TIME_FORMATTER));
            item.put("medicine", record.getPlanId() == null ? null : planNames.get(record.getPlanId()));
            item.put("status", statusValue);
            item.put("statusText", recordStatusText(statusValue));
            item.put("asrText", record.getAsrText());
            item.put("skipReason", record.getSkipReason());
            items.add(item);
        }

        String summary = "近 " + days + " 天共 " + records.size() + " 条记录：已确认 " + confirmed
                + " 条、待确认 " + pending + " 条、需关注 " + alert + " 条、疑似或严重漏服 " + missed + " 条。";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("total", records.size());
        data.put("confirmed", confirmed);
        data.put("pending", pending);
        data.put("alert", alert);
        data.put("missed", missed);
        data.put("items", items);
        return result(summary, data);
    }

    private Map<String, Object> recordDetail(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long recordId = longArg(args, "recordId");
        if (recordId == null) {
            // 前端对象上下文里语音记录有时放在 noteId 键下，两个键都认
            recordId = longArg(args, "noteId");
        }
        VoiceRecord record;
        if (recordId == null) {
            List<VoiceRecord> latest = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                    .eq(VoiceRecord::getElderId, elderId)
                    .orderByDesc(VoiceRecord::getCreatedAt)
                    .last("LIMIT 1"));
            record = latest.isEmpty() ? null : latest.get(0);
            if (record == null) {
                return result("还没有服药上报记录。", Map.of("found", false));
            }
        } else {
            record = voiceRecordService.getById(recordId);
        }
        if (record == null) {
            return result("这条记录不存在或已删除。", Map.of("found", false));
        }
        requireBound(record.getElderId());
        if (!record.getElderId().equals(elderId)) {
            return result("这条记录不属于当前老人，无法查看。", Map.of("found", false));
        }
        int status = record.getStatus() == null ? 0 : record.getStatus();
        String medicine = null;
        if (record.getPlanId() != null) {
            MedicationPlan plan = medicationPlanService.getById(record.getPlanId());
            medicine = plan == null ? null : plan.getMedicineName();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", record.getId());
        data.put("time", record.getCreatedAt() == null ? null : record.getCreatedAt().format(TIME_FORMATTER));
        data.put("medicine", medicine);
        data.put("status", status);
        data.put("statusText", recordStatusText(status));
        data.put("asrText", record.getAsrText());
        data.put("skipReason", record.getSkipReason());
        data.put("evidenceType", record.getEvidenceType());
        data.put("photoVerifyStatus", record.getPhotoVerifyStatus());
        data.put("photoVerifyDetail", record.getPhotoVerifyDetail());
        data.put("errorMsg", record.getErrorMsg());
        StringBuilder summary = new StringBuilder();
        summary.append(data.get("time") == null ? "这条记录" : data.get("time"))
                .append(" 的").append(medicine == null ? "服药上报" : "「" + medicine + "」上报")
                .append("：").append(data.get("statusText")).append("。");
        if (record.getAsrText() != null && !record.getAsrText().isBlank()) {
            summary.append("语音内容：").append(record.getAsrText()).append("。");
        }
        if (record.getSkipReason() != null && !record.getSkipReason().isBlank()) {
            summary.append("跳过原因：").append(record.getSkipReason()).append("。");
        }
        if (record.getPhotoVerifyDetail() != null && !record.getPhotoVerifyDetail().isBlank()) {
            summary.append("照片核验：").append(record.getPhotoVerifyDetail()).append("。");
        }
        return result(summary.toString(), data);
    }

    private Map<String, Object> vitalSummary(Map<String, Object> args) {
        Long elderId = elderId(args);
        int days = clamp(intArg(args, "days"), 1, 365, 30);
        String type = textArg(args, "type");
        List<ElderVital> list = elderVitalService.list(Wrappers.<ElderVital>lambdaQuery()
                .eq(ElderVital::getElderId, elderId)
                .eq(type != null && !type.isBlank(), ElderVital::getVitalType, type)
                .ge(ElderVital::getMeasuredAt, LocalDateTime.now().minusDays(days))
                .orderByDesc(ElderVital::getMeasuredAt)
                .last("LIMIT 500"));
        if (list.isEmpty()) {
            return result("近 " + days + " 天还没有录入" + (type == null ? "体征" : VitalRules.typeText(type)) + "记录。",
                    Map.of("days", days, "types", List.of()));
        }

        Map<String, List<ElderVital>> grouped = list.stream()
                .collect(Collectors.groupingBy(ElderVital::getVitalType, LinkedHashMap::new, Collectors.toList()));
        List<Map<String, Object>> types = new ArrayList<>();
        List<String> talkingPoints = new ArrayList<>();
        for (Map.Entry<String, List<ElderVital>> entry : grouped.entrySet()) {
            Map<String, Object> one = vitalOne(entry.getKey(), entry.getValue());
            types.add(one);
            talkingPoints.add(one.get("typeText") + "最新 " + one.get("latestText")
                    + "（" + one.get("levelText") + "，均值 " + one.get("avgText") + "）");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("total", list.size());
        data.put("types", types);
        return result("近 " + days + " 天共 " + list.size() + " 条体征记录，" + String.join("；", talkingPoints) + "。",
                data);
    }

    private Map<String, Object> vitalOne(String type, List<ElderVital> items) {
        List<ElderVital> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparing(ElderVital::getMeasuredAt));
        ElderVital latest = sorted.get(sorted.size() - 1);
        VitalRules.Assessment assessment = VitalRules.assess(type,
                latest.getSystolic(), latest.getDiastolic(), latest.getValue());
        int abnormal = (int) items.stream()
                .filter(item -> !VitalRules.LEVEL_NORMAL.equals(
                        VitalRules.assess(type, item.getSystolic(), item.getDiastolic(), item.getValue()).level()))
                .count();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", type);
        data.put("typeText", VitalRules.typeText(type));
        data.put("unit", VitalRules.unitOf(type));
        data.put("count", items.size());
        data.put("abnormalCount", abnormal);
        data.put("latestText", type.equals(ElderVital.TYPE_BP)
                ? latest.getSystolic() + "/" + latest.getDiastolic() + " mmHg"
                : latest.getValue() + " " + latest.getUnit());
        data.put("level", assessment.level());
        data.put("levelText", assessment.levelText());
        data.put("reference", assessment.reference());
        data.put("measuredAt", latest.getMeasuredAt() == null ? null
                : latest.getMeasuredAt().format(TIME_FORMATTER));
        if (ElderVital.TYPE_BP.equals(type)) {
            BigDecimal avgSys = VitalRules.average(items.stream()
                    .map(item -> BigDecimal.valueOf(item.getSystolic())).toList());
            BigDecimal avgDia = VitalRules.average(items.stream()
                    .map(item -> BigDecimal.valueOf(item.getDiastolic())).toList());
            data.put("avgText", avgSys + "/" + avgDia + " mmHg");
            data.put("avgSystolic", avgSys);
            data.put("avgDiastolic", avgDia);
        } else {
            BigDecimal avg = VitalRules.average(items.stream().map(ElderVital::getValue).toList());
            data.put("avgText", avg + " " + latest.getUnit());
            data.put("avgValue", avg);
        }
        return data;
    }

    private Map<String, Object> followupList(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<ElderFollowUp> list = followUpService.list(Wrappers.<ElderFollowUp>lambdaQuery()
                .eq(ElderFollowUp::getElderId, elderId)
                .orderByDesc(ElderFollowUp::getVisitDate)
                .last("LIMIT 50"));
        List<ElderFollowUp> sorted = new ArrayList<>(list);
        sorted.sort(Comparator
                .comparing((ElderFollowUp item) -> !ElderFollowUp.STATUS_PLANNED.equals(item.getStatus()))
                .thenComparing(ElderFollowUp::getVisitDate));
        List<Map<String, Object>> items = sorted.stream().map(this::followupView).toList();
        ElderFollowUp next = sorted.stream()
                .filter(item -> ElderFollowUp.STATUS_PLANNED.equals(item.getStatus()))
                .findFirst().orElse(null);
        String summary = next == null
                ? (items.isEmpty() ? "还没有复诊日程。" : "共 " + items.size() + " 条复诊日程，当前没有待复诊安排。")
                : "最近的复诊是 " + next.getVisitDate() + "（" + followupCountdown(next) + "）"
                + (next.getHospital() == null ? "" : "，医院：" + next.getHospital())
                + (next.getDepartment() == null ? "" : "，科室：" + next.getDepartment()) + "。";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", items.size());
        data.put("pending", sorted.stream()
                .filter(item -> ElderFollowUp.STATUS_PLANNED.equals(item.getStatus())).count());
        data.put("items", items);
        return result(summary, data);
    }

    private Map<String, Object> followupDetail(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long followupId = longArg(args, "followupId");
        ElderFollowUp item = null;
        if (followupId != null) {
            item = followUpService.getById(followupId);
        } else {
            // 不指定时优先取最近一次待复诊；没有待复诊再取最近一次历史
            List<ElderFollowUp> planned = followUpService.list(Wrappers.<ElderFollowUp>lambdaQuery()
                    .eq(ElderFollowUp::getElderId, elderId)
                    .eq(ElderFollowUp::getStatus, ElderFollowUp.STATUS_PLANNED)
                    .orderByAsc(ElderFollowUp::getVisitDate)
                    .last("LIMIT 1"));
            if (!planned.isEmpty()) {
                item = planned.get(0);
            } else {
                List<ElderFollowUp> history = followUpService.list(Wrappers.<ElderFollowUp>lambdaQuery()
                        .eq(ElderFollowUp::getElderId, elderId)
                        .orderByDesc(ElderFollowUp::getVisitDate)
                        .last("LIMIT 1"));
                item = history.isEmpty() ? null : history.get(0);
            }
        }
        if (item == null) {
            return result("没有找到对应的复诊日程。", Map.of("found", false));
        }
        requireBound(item.getElderId());
        if (!item.getElderId().equals(elderId)) {
            return result("这条复诊日程不属于当前老人，无法查看。", Map.of("found", false));
        }
        Map<String, Object> data = new LinkedHashMap<>(followupView(item));
        data.put("checkItems", item.getCheckItems());
        data.put("preparations", item.getPreparations());
        data.put("postNote", item.getPostNote());
        data.put("createdAt", item.getCreatedAt() == null ? null
                : item.getCreatedAt().format(TIME_FORMATTER));
        StringBuilder summary = new StringBuilder();
        summary.append(item.getVisitDate() == null ? "这次复诊" : item.getVisitDate() + " 的复诊")
                .append("（").append(followupCountdown(item)).append("）")
                .append("：").append(data.get("statusText"));
        if (item.getHospital() != null) {
            summary.append("，医院：").append(item.getHospital());
        }
        if (item.getDepartment() != null) {
            summary.append("，科室：").append(item.getDepartment());
        }
        if (item.getDoctor() != null) {
            summary.append("，医生：").append(item.getDoctor());
        }
        if (item.getPurpose() != null) {
            summary.append("。目的：").append(item.getPurpose());
        }
        if (item.getCheckItems() != null && !item.getCheckItems().isBlank()) {
            summary.append("。需要做的检查：").append(item.getCheckItems());
        }
        if (item.getPreparations() != null && !item.getPreparations().isBlank()) {
            summary.append("。复诊前准备：").append(item.getPreparations());
        }
        if (item.getPostNote() != null && !item.getPostNote().isBlank()) {
            summary.append("。复诊结论：").append(item.getPostNote());
        }
        summary.append("。");
        return result(summary.toString(), data);
    }

    private Map<String, Object> rescheduleFollowup(Map<String, Object> args) {
        Long elderId = elderId(args);
        ElderFollowUp item = findFollowup(elderId, longArg(args, "followupId"));
        if (item == null) {
            return result("没有找到对应的复诊日程。", Map.of("updated", false));
        }
        if (!ElderFollowUp.STATUS_PLANNED.equals(item.getStatus())) {
            return result("这条复诊已经完成或已取消，不能再改期。", Map.of("updated", false));
        }
        String query = textArg(args, "query");
        // 改期按「未来」口径解析原话：通用上下文的 date 是查历史口径，
        // 「11月28日」在那边会落到去年，不能直接拿来改期
        LocalDate date = null;
        String future = AgentTimeParser.futureDate(query);
        if (future != null) {
            date = LocalDate.parse(future);
        }
        if (date == null) {
            date = parseDateFromText(query);
        }
        if (date == null) {
            date = parseDate(textArg(args, "date"));
        }
        LocalTime time = parseTime(textArg(args, "time"));
        if (time == null) {
            time = parseTime(query);
        }
        if (date == null && time == null) {
            return result("要改到哪一天？例如「改到明天上午 10 点」或「改到 11 月 28 日」。",
                    Map.of("updated", false));
        }
        if (date != null) {
            item.setVisitDate(date);
        }
        if (time != null) {
            item.setVisitTime(time.format(DOSE_TIME));
        }
        item.setUpdatedAt(LocalDateTime.now());
        followUpService.updateById(item);
        Map<String, Object> data = new LinkedHashMap<>(followupView(item));
        data.put("updated", true);
        return result("已把复诊改到 " + item.getVisitDate()
                + (item.getVisitTime() == null || item.getVisitTime().isBlank() ? "" : " " + item.getVisitTime())
                + (item.getHospital() == null ? "" : "，" + item.getHospital())
                + (item.getDepartment() == null ? "" : " " + item.getDepartment()) + "。", data);
    }

    private Map<String, Object> completeFollowup(Map<String, Object> args) {
        Long elderId = elderId(args);
        ElderFollowUp item = findFollowup(elderId, longArg(args, "followupId"));
        if (item == null) {
            return result("没有找到对应的复诊日程。", Map.of("updated", false));
        }
        if (ElderFollowUp.STATUS_DONE.equals(item.getStatus())) {
            return result("这条复诊已经标记完成了。", Map.of("updated", false));
        }
        if (!ElderFollowUp.STATUS_PLANNED.equals(item.getStatus())) {
            return result("这条复诊已取消，不能标记完成。", Map.of("updated", false));
        }
        String note = textArg(args, "postNote");
        if (note.isBlank()) {
            note = noteFromQuery(textArg(args, "query"));
        }
        item.setStatus(ElderFollowUp.STATUS_DONE);
        if (!note.isBlank()) {
            item.setPostNote(note);
        }
        item.setUpdatedAt(LocalDateTime.now());
        followUpService.updateById(item);
        Map<String, Object> data = new LinkedHashMap<>(followupView(item));
        data.put("updated", true);
        return result("已把 " + item.getVisitDate() + " 的复诊标记完成"
                + (note.isBlank() ? "。" : "，结论已记录：" + note + "。"), data);
    }

    private Map<String, Object> cancelFollowup(Map<String, Object> args) {
        Long elderId = elderId(args);
        ElderFollowUp item = findFollowup(elderId, longArg(args, "followupId"));
        if (item == null) {
            return result("没有找到待复诊的安排。", Map.of("updated", false));
        }
        if (ElderFollowUp.STATUS_CANCELLED.equals(item.getStatus())) {
            return result("这条复诊已经取消过了。", Map.of("updated", false));
        }
        if (!ElderFollowUp.STATUS_PLANNED.equals(item.getStatus())) {
            return result("这条复诊已经完成，不能取消。", Map.of("updated", false));
        }
        item.setStatus(ElderFollowUp.STATUS_CANCELLED);
        item.setUpdatedAt(LocalDateTime.now());
        followUpService.updateById(item);
        auditLogService.record("agent.followup.cancel", "elder_follow_up", item.getId(),
                "智能体取消复诊：" + item.getVisitDate(), elderId);
        Map<String, Object> data = new LinkedHashMap<>(followupView(item));
        data.put("updated", true);
        return result("已取消 " + item.getVisitDate()
                + " 的复诊安排，记录保留在历史里，之后可以恢复。", data);
    }

    private Map<String, Object> restoreFollowup(Map<String, Object> args) {
        Long elderId = elderId(args);
        ElderFollowUp item = findCanceledFollowup(elderId, longArg(args, "followupId"));
        if (item == null) {
            return result("没有找到已取消的复诊安排。", Map.of("updated", false));
        }
        if (!ElderFollowUp.STATUS_CANCELLED.equals(item.getStatus())) {
            return result("这条复诊当前不是已取消状态，无需恢复。", Map.of("updated", false));
        }
        item.setStatus(ElderFollowUp.STATUS_PLANNED);
        item.setUpdatedAt(LocalDateTime.now());
        followUpService.updateById(item);
        auditLogService.record("agent.followup.restore", "elder_follow_up", item.getId(),
                "智能体恢复复诊：" + item.getVisitDate(), elderId);
        // 恢复一条日期已过的复诊会变成逾期项，直接说清楚，别让人以为系统算错了
        String overdue = item.getVisitDate() != null && item.getVisitDate().isBefore(LocalDate.now())
                ? "；原定日期已过，建议再改到之后的日期" : "";
        Map<String, Object> data = new LinkedHashMap<>(followupView(item));
        data.put("updated", true);
        return result("已恢复 " + item.getVisitDate() + " 的复诊安排（"
                + followupCountdown(item) + "）" + overdue + "。", data);
    }

    private Map<String, Object> caseCreateTask(Map<String, Object> args) {
        Long elderId = elderId(args);
        ElderMedicalCase entity = findCase(elderId, longArg(args, "caseId"));
        if (entity == null) {
            return result("没有找到对应的病例档案，先在对话里上传或到「病例档案」页选择一份。",
                    Map.of("created", false));
        }
        String title = textArg(args, "title");
        String query = textArg(args, "query");
        // 通用上下文会把整句原话放进 title，这里不能直接当任务标题用
        if (title.isBlank() || title.equals(query)) {
            title = "";
        }
        if (title.isBlank()) {
            String caseTitle = entity.getTitle() == null || entity.getTitle().isBlank()
                    ? "报告" : entity.getTitle();
            title = "按报告复查：" + caseTitle;
        }
        LocalDateTime due = parseDue(textArg(args, "due"));
        if (due == null) {
            due = parseDue(textArg(args, "query"));
        }
        if (due == null) {
            // 不猜具体日期，但也不留无期限任务：默认 3 天内处理，并在答复里说清楚
            due = LocalDateTime.now().plusDays(3).withHour(18).withMinute(0).withSecond(0).withNano(0);
        }
        AgentCareTaskService.Created created = careTaskService.create(elderId,
                UserContext.getUserId(), title, "visit", due,
                "来自病例档案：" + (entity.getTitle() == null ? entity.getId() : entity.getTitle()));
        AgentCareTask task = created.task();
        auditLogService.record("agent.case.createTask", "agent_care_task", task.getId(),
                "智能体按病例档案创建照护任务：" + task.getTitle(), elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("created", created.created());
        data.put("taskId", task.getId());
        data.put("title", task.getTitle());
        data.put("dueAt", task.getDueAt() == null ? null : task.getDueAt().format(TIME_FORMATTER));
        return result((created.created() ? "已建好待办「" : "已存在同期待办，已重置为待办「")
                + task.getTitle() + "」，截止 "
                + (task.getDueAt() == null ? "未设置" : task.getDueAt().format(TIME_FORMATTER))
                + "；可以在「照护任务」里跟踪。", data);
    }

    /** 按 id 或最近一次待复诊取一条，并校验归属 */
    private ElderFollowUp findFollowup(Long elderId, Long followupId) {
        ElderFollowUp item;
        if (followupId != null) {
            item = followUpService.getById(followupId);
        } else {
            List<ElderFollowUp> planned = followUpService.list(Wrappers.<ElderFollowUp>lambdaQuery()
                    .eq(ElderFollowUp::getElderId, elderId)
                    .eq(ElderFollowUp::getStatus, ElderFollowUp.STATUS_PLANNED)
                    // 不截断：先截断会把未来的复诊漏掉，只剩一批逾期项
                    .orderByAsc(ElderFollowUp::getVisitDate));
            item = pickNearestPlanned(planned);
        }
        if (item == null) {
            return null;
        }
        requireBound(item.getElderId());
        return item.getElderId().equals(elderId) ? item : null;
    }

    /**
     * 未指定 id 时优先取最近一次「今天或未来」的待复诊；
     * 只有历史复诊都逾期时才退回最近一条逾期项，避免「取消这次复诊」取消到很久以前那条。
     */
    static ElderFollowUp pickNearestPlanned(List<ElderFollowUp> planned) {
        if (planned == null || planned.isEmpty()) {
            return null;
        }
        LocalDate today = LocalDate.now();
        for (ElderFollowUp item : planned) {
            if (item.getVisitDate() != null && !item.getVisitDate().isBefore(today)) {
                return item;
            }
        }
        return planned.get(planned.size() - 1);
    }

    /** 恢复场景按「最近一条已取消」取，不能复用只认待复诊的 findFollowup */
    private ElderFollowUp findCanceledFollowup(Long elderId, Long followupId) {
        ElderFollowUp item;
        if (followupId != null) {
            item = followUpService.getById(followupId);
        } else {
            List<ElderFollowUp> canceled = followUpService.list(Wrappers.<ElderFollowUp>lambdaQuery()
                    .eq(ElderFollowUp::getElderId, elderId)
                    .eq(ElderFollowUp::getStatus, ElderFollowUp.STATUS_CANCELLED)
                    .orderByDesc(ElderFollowUp::getVisitDate)
                    .last("LIMIT 1"));
            item = canceled.isEmpty() ? null : canceled.get(0);
        }
        if (item == null) {
            return null;
        }
        requireBound(item.getElderId());
        return item.getElderId().equals(elderId) ? item : null;
    }

    private ElderMedicalCase findCase(Long elderId, Long caseId) {
        ElderMedicalCase entity;
        if (caseId != null) {
            entity = medicalCaseService.getById(caseId);
        } else {
            Map<String, Object> page = medicalCaseService.pageFor(List.of(elderId),
                    new com.example.ylysh.service.MedicalCaseService.CaseQuery(
                            elderId, null, null, null, null, null, 1, 1, false));
            Object records = page.get("records");
            Object id = records instanceof List<?> list && !list.isEmpty()
                    && list.get(0) instanceof Map<?, ?> first ? first.get("id") : null;
            entity = id instanceof Number number ? medicalCaseService.getById(number.longValue()) : null;
        }
        if (entity == null) {
            return null;
        }
        requireBound(entity.getElderId());
        return entity.getElderId().equals(elderId) ? entity : null;
    }

    private LocalDateTime parseDue(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        LocalDate date = parseDate(raw);
        if (date == null) {
            date = parseDateFromText(raw);
        }
        LocalTime time = parseTime(raw);
        if (date == null && time == null) {
            return null;
        }
        LocalDate day = date == null ? LocalDate.now() : date;
        LocalTime clock = time == null ? LocalTime.of(18, 0) : time;
        return LocalDateTime.of(day, clock);
    }

    /** 从整句里找日期：支持 2026-11-28、11月28日、明天/后天 */
    private LocalDate parseDateFromText(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        java.util.regex.Matcher full = java.util.regex.Pattern
                .compile("(\\d{4})[-/年](\\d{1,2})[-/月](\\d{1,2})[日号]?").matcher(text);
        if (full.find()) {
            return LocalDate.of(Integer.parseInt(full.group(1)),
                    Integer.parseInt(full.group(2)), Integer.parseInt(full.group(3)));
        }
        LocalDate today = LocalDate.now();
        if (text.contains("大后天")) {
            return today.plusDays(3);
        }
        if (text.contains("后天")) {
            return today.plusDays(2);
        }
        if (text.contains("明天")) {
            return today.plusDays(1);
        }
        if (text.contains("今天")) {
            return today;
        }
        java.util.regex.Matcher monthDay = java.util.regex.Pattern
                .compile("(\\d{1,2})月(\\d{1,2})[日号]?").matcher(text);
        if (monthDay.find()) {
            LocalDate date = LocalDate.of(today.getYear(),
                    Integer.parseInt(monthDay.group(1)), Integer.parseInt(monthDay.group(2)));
            return date.isBefore(today) ? date.plusYears(1) : date;
        }
        return null;
    }

    /** 从整句里取复诊结论：只认「医生说/医嘱/结论」后的明确内容，不猜 */
    private String noteFromQuery(String query) {
        if (query == null || query.isBlank()) {
            return "";
        }
        for (String marker : List.of("医生说", "医嘱是", "医嘱", "结论是", "诊断结论", "复查结论")) {
            int index = query.indexOf(marker);
            if (index >= 0) {
                String value = query.substring(index + marker.length()).trim();
                if (!value.isBlank()) {
                    return value.replaceAll("^[，,：:]+", "");
                }
            }
        }
        return "";
    }

    private Map<String, Object> reminderList(Map<String, Object> args) {
        Long elderId = elderId(args);
        int limit = clamp(intArg(args, "limit"), 1, 50, 20);
        List<ElderReminder> list = reminderService.list(Wrappers.<ElderReminder>lambdaQuery()
                .eq(ElderReminder::getElderId, elderId)
                .orderByDesc(ElderReminder::getCreatedAt)
                .last("LIMIT " + limit));
        long acked = list.stream()
                .filter(item -> item.getStatus() != null && item.getStatus() == ElderReminder.STATUS_ACKED)
                .count();
        List<Map<String, Object>> items = list.stream().map(item -> {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", item.getId());
            one.put("content", item.getContent());
            one.put("medicine", item.getMedicineName());
            one.put("status", item.getStatus());
            one.put("statusText", item.getStatus() != null && item.getStatus() == ElderReminder.STATUS_ACKED
                    ? "老人已确认" : "待确认");
            one.put("createdAt", item.getCreatedAt() == null ? null
                    : item.getCreatedAt().format(TIME_FORMATTER));
            one.put("ackAt", item.getAckAt() == null ? null : item.getAckAt().format(TIME_FORMATTER));
            return one;
        }).toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", items.size());
        data.put("acked", acked);
        data.put("items", items);
        return result(items.isEmpty() ? "还没有发起过提醒。"
                        : "最近 " + items.size() + " 条提醒中，老人已确认 " + acked + " 条。",
                data);
    }

    private Map<String, Object> checkinList(Map<String, Object> args) {
        Long elderId = elderId(args);
        int days = clamp(intArg(args, "days"), 1, 30, 7);
        List<Map<String, Object>> items = familyCareService.checkinViews(elderId, days);
        String summary;
        if (items.isEmpty()) {
            summary = "近 " + days + " 天没有报平安记录。";
        } else {
            Map<String, Object> latest = items.get(0);
            summary = "近 " + days + " 天共报平安 " + items.size() + " 次，最近一次在 "
                    + latest.get("createdAt") + "，状态：" + latest.get("moodText") + "。";
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("total", items.size());
        data.put("items", items);
        return result(summary, data);
    }

    private Map<String, Object> stockQuery(Map<String, Object> args) {
        Long elderId = elderId(args);
        String keyword = textArg(args, "drug");
        List<Map<String, Object>> all = medicationStockService.stockOverview(elderId);
        List<Map<String, Object>> items = keyword.isBlank() ? all : all.stream()
                .filter(item -> String.valueOf(item.get("medicineName")).contains(keyword))
                .toList();
        if (items.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("total", 0);
            empty.put("items", List.of());
            return result(all.isEmpty()
                    ? "当前没有启用中的用药计划，查不到药品库存。"
                    : "没有找到「" + keyword + "」对应的在服药品。", empty);
        }
        String summary = "共 " + items.size() + " 种在服药品：" + items.stream()
                .map(this::describeStock)
                .collect(Collectors.joining("、")) + "。";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", items.size());
        data.put("unregistered", items.stream()
                .filter(item -> Boolean.FALSE.equals(item.get("stockRegistered")))
                .count());
        data.put("items", items);
        return result(summary, data);
    }

    /** 库存一句话描述：未登记库存时说清是「没登记」而不是「没药」 */
    private String describeStock(Map<String, Object> item) {
        Object name = item.get("medicineName");
        if (!Boolean.TRUE.equals(item.get("stockRegistered"))) {
            return name + "（未登记库存）";
        }
        Object daysLeft = item.get("daysLeft");
        return name + "剩 " + item.get("stockQuantity")
                + (daysLeft == null ? "" : "（约 " + daysLeft + " 天）");
    }

    private Map<String, Object> stockAlerts(Map<String, Object> args) {
        Long elderId = elderId(args);
        int threshold = clamp(intArg(args, "threshold"), 1, 30, 5);
        List<Map<String, Object>> list = medicationStockService.alerts(List.of(elderId), threshold);
        String summary;
        if (list.isEmpty()) {
            summary = "按当前库存与每日用量，没有可用天数在 " + threshold + " 天以内的药。";
        } else {
            summary = "有 " + list.size() + " 种药即将用完：" + list.stream()
                    .map(item -> item.get("medicineName") + "（约 " + item.get("daysLeft") + " 天）")
                    .collect(Collectors.joining("、")) + "。";
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("threshold", threshold);
        data.put("items", list);
        return result(summary, data);
    }

    private Map<String, Object> notifyInbox(Map<String, Object> args) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new IllegalStateException("当前账号未登录，无法查看通知");
        }
        int limit = clamp(intArg(args, "limit"), 1, 50, 20);
        boolean unread = boolArg(args, "unread");
        List<Map<String, Object>> list = notificationService.inbox(userId, limit, unread);
        int unreadCount = notificationService.unreadCount(userId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("unreadCount", unreadCount);
        data.put("items", list);
        return result(list.isEmpty() ? "通知收件箱是空的。"
                : "共有 " + unreadCount + " 条未读通知，最近 " + list.size() + " 条如下。", data);
    }

    private Map<String, Object> familyMembers(Map<String, Object> args) {
        Long elderId = elderId(args);
        List<Map<String, Object>> members = familyElderService.memberViews(elderId);
        List<Map<String, Object>> pending = members.stream()
                .filter(item -> com.example.ylysh.entity.FamilyElder.STATUS_PENDING.equals(item.get("status")))
                .toList();
        List<Map<String, Object>> active = members.stream()
                .filter(item -> com.example.ylysh.entity.FamilyElder.STATUS_ACTIVE.equals(item.get("status")))
                .toList();
        Map<String, Object> primary = active.stream()
                .min(Comparator.comparing(item -> item.get("priority") == null ? 99
                        : Integer.parseInt(String.valueOf(item.get("priority")))))
                .orElse(null);
        String memberText = active.stream()
                .map(item -> String.valueOf(item.get("nickname"))
                        + (item.get("relation") == null ? "" : "（" + item.get("relation") + "）")
                        + ("readonly".equals(String.valueOf(item.get("role")))
                        || "read".equals(String.valueOf(item.get("role"))) ? " 只读" : ""))
                .collect(Collectors.joining("、"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("members", members);
        data.put("activeMembers", active);
        data.put("pending", pending);
        data.put("primary", primary);
        return result("共有 " + active.size() + " 位家属共同照护"
                + (primary == null ? "" : "，主联系人：" + primary.get("nickname"))
                + (memberText.isBlank() ? "" : "；成员：" + memberText)
                + (pending.isEmpty() ? "。" : "；另有 " + pending.size() + " 条待审批申请。"), data);
    }

    private Map<String, Object> alertList(Map<String, Object> args) {
        Long elderId = elderId(args);
        boolean onlyPending = !"false".equalsIgnoreCase(String.valueOf(args.getOrDefault("onlyPending", "true")));
        List<Map<String, Object>> all = proactiveCareService.listForFamily(elderId);
        List<Map<String, Object>> rows = all.stream()
                .filter(item -> !onlyPending || Boolean.TRUE.equals(item.get("canConfirm")))
                .toList();
        long pending = all.stream().filter(item -> Boolean.TRUE.equals(item.get("canConfirm"))).count();
        String summary;
        if (all.isEmpty()) {
            summary = "近 7 天没有巡检预警。";
        } else if (rows.isEmpty()) {
            summary = "近 7 天共 " + all.size() + " 条巡检预警，均已处理。";
        } else {
            Map<String, Object> first = rows.get(0);
            summary = "近 7 天共 " + all.size() + " 条巡检预警，待处理 " + pending + " 条。最近一条："
                    + textOf(first.get("elderName")) + " 风险分 " + textOf(first.get("riskScore"))
                    + "（" + textOf(first.get("riskLevel")) + "），因素："
                    + textOf(first.get("factors")) + "；建议：" + textOf(first.get("suggestion")) + "。";
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", all.size());
        data.put("pending", pending);
        data.put("items", rows);
        return result(summary, data);
    }

    /** 确认预警：不指定 id 时取最近一条待处理，避免家属还要报编号 */
    private Map<String, Object> confirmAlert(Map<String, Object> args) {
        Long alertId = longArg(args, "alertId");
        if (alertId == null) {
            alertId = latestPendingAlert(elderId(args));
        }
        if (alertId == null) {
            return result("当前没有待处理的巡检预警。", Map.of("confirmed", false));
        }
        Map<String, Object> data = new LinkedHashMap<>(proactiveCareService.confirm(alertId));
        data.put("confirmed", true);
        return result("已确认预警 #" + alertId + " 并转成社区工单 "
                + textOf(data.get("orderNo")) + "，预计 " + textOf(data.get("slaMinutes"))
                + " 分钟内响应。", data);
    }

    private Map<String, Object> dismissAlert(Map<String, Object> args) {
        Long alertId = longArg(args, "alertId");
        if (alertId == null) {
            alertId = latestPendingAlert(elderId(args));
        }
        if (alertId == null) {
            return result("当前没有待处理的巡检预警。", Map.of("dismissed", false));
        }
        proactiveCareService.dismiss(alertId);
        return result("已忽略预警 #" + alertId + "，记录保留用于后续复盘。",
                Map.of("dismissed", true, "alertId", alertId));
    }

    private Long latestPendingAlert(Long elderId) {
        for (Map<String, Object> item : proactiveCareService.listForFamily(elderId)) {
            if (Boolean.TRUE.equals(item.get("canConfirm")) && item.get("id") instanceof Number number) {
                return number.longValue();
            }
        }
        return null;
    }

    private static String textOf(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** 指标规则：panel 用于按报告类型分组，顺序即展示顺序 */
    private record IndicatorRule(String label, String regex, String unit, String panel) {
    }

    /** 报告子类型：标题/摘要出现关键词就归到该类型，panel 决定优先抽取哪组指标 */
    private record ReportSubtype(String label, List<String> keywords, List<String> panels) {
    }

    private static final List<IndicatorRule> INDICATOR_RULES = List.of(
            new IndicatorRule("血压",
                    "(?:血压|BP)[^0-9]{0,6}(\\d{2,3})\\s*[/／]\\s*(\\d{2,3})", "mmHg", "vital"),
            new IndicatorRule("空腹血糖",
                    "(?:空腹血糖|空腹)[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "mmol/L", "glucose"),
            new IndicatorRule("餐后血糖",
                    "餐后(?:2小时)?血糖[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "mmol/L", "glucose"),
            new IndicatorRule("糖化血红蛋白",
                    "(?:糖化血红蛋白|HbA1c)[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "%", "glucose"),
            new IndicatorRule("总胆固醇",
                    "(?:总胆固醇|TC)[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "mmol/L", "lipid"),
            new IndicatorRule("甘油三酯",
                    "(?:甘油三酯|TG)[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "mmol/L", "lipid"),
            new IndicatorRule("低密度脂蛋白",
                    "(?:低密度脂蛋白|LDL)[^0-9]{0,6}(\\d+(?:\\.\\d+)?)", "mmol/L", "lipid"),
            new IndicatorRule("高密度脂蛋白",
                    "(?:高密度脂蛋白|HDL)[^0-9]{0,6}(\\d+(?:\\.\\d+)?)", "mmol/L", "lipid"),
            new IndicatorRule("尿酸",
                    "(?:尿酸|UA)[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "μmol/L", "kidney"),
            new IndicatorRule("肌酐",
                    "(?:肌酐|Cr)[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "μmol/L", "kidney"),
            new IndicatorRule("尿素氮",
                    "(?:尿素氮|BUN)[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "mmol/L", "kidney"),
            new IndicatorRule("血红蛋白",
                    "(?<!糖化)(?:血红蛋白|Hb(?!A1c))[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "g/L", "blood"),
            new IndicatorRule("白细胞",
                    "(?:白细胞|WBC)[^0-9]{0,6}(\\d+(?:\\.\\d+)?)", "×10⁹/L", "blood"),
            new IndicatorRule("红细胞",
                    "(?:红细胞|RBC)[^0-9]{0,6}(\\d+(?:\\.\\d+)?)", "×10¹²/L", "blood"),
            new IndicatorRule("血小板",
                    "(?:血小板|PLT)[^0-9]{0,6}(\\d+(?:\\.\\d+)?)", "×10⁹/L", "blood"),
            new IndicatorRule("谷丙转氨酶",
                    "(?:谷丙转氨酶|丙氨酸氨基转移酶|ALT)[^0-9]{0,6}(\\d+(?:\\.\\d+)?)", "U/L", "liver"),
            new IndicatorRule("谷草转氨酶",
                    "(?:谷草转氨酶|天门冬氨酸氨基转移酶|AST)[^0-9]{0,6}(\\d+(?:\\.\\d+)?)", "U/L", "liver"),
            new IndicatorRule("总胆红素",
                    "(?:总胆红素|TBIL)[^0-9]{0,6}(\\d+(?:\\.\\d+)?)", "μmol/L", "liver"),
            new IndicatorRule("直接胆红素",
                    "(?:直接胆红素|(?<![A-Za-z])DBIL(?![A-Za-z]))[^0-9]{0,6}(\\d+(?:\\.\\d+)?)",
                    "μmol/L", "liver"),
            new IndicatorRule("间接胆红素",
                    "(?:间接胆红素|(?<![A-Za-z])IBIL(?![A-Za-z]))[^0-9]{0,6}(\\d+(?:\\.\\d+)?)",
                    "μmol/L", "liver"),
            new IndicatorRule("白蛋白",
                    "(?<!前)(?:白蛋白|(?<![A-Za-z])ALB(?![A-Za-z]))[^0-9]{0,6}(\\d+(?:\\.\\d+)?)",
                    "g/L", "liver"),
            new IndicatorRule("总蛋白",
                    "(?:总蛋白|(?<![A-Za-z])TP(?![A-Za-z]))[^0-9]{0,6}(\\d+(?:\\.\\d+)?)",
                    "g/L", "liver"),
            new IndicatorRule("碱性磷酸酶",
                    "(?:碱性磷酸酶|(?<![A-Za-z])ALP(?![A-Za-z]))[^0-9]{0,6}(\\d+(?:\\.\\d+)?)",
                    "U/L", "liver"),
            new IndicatorRule("谷氨酰转肽酶",
                    "(?:γ-?谷氨酰转肽酶|谷氨酰转肽酶|(?<![A-Za-z])GGT(?![A-Za-z]))[^0-9]{0,6}(\\d+(?:\\.\\d+)?)",
                    "U/L", "liver"),
            new IndicatorRule("胱抑素C",
                    "(?:胱抑素C|(?<![A-Za-z])CysC(?![A-Za-z]))[^0-9]{0,6}(\\d+(?:\\.\\d+)?)",
                    "mg/L", "kidney"),
            new IndicatorRule("随机血糖",
                    "随机血糖[^0-9]{0,4}(\\d+(?:\\.\\d+)?)", "mmol/L", "glucose"),
            new IndicatorRule("C反应蛋白",
                    "(?:超敏C反应蛋白|高敏C反应蛋白|C反应蛋白|(?<![A-Za-z])hs-?CRP(?![A-Za-z])|(?<![A-Za-z])CRP(?![A-Za-z]))[^0-9]{0,6}(\\d+(?:\\.\\d+)?)",
                    "mg/L", "inflammation")
    );

    private static final List<ReportSubtype> REPORT_SUBTYPES = List.of(
            new ReportSubtype("血常规",
                    List.of("血常规", "全血细胞计数", "白细胞", "红细胞", "血小板", "WBC", "RBC", "PLT"),
                    List.of("blood")),
            new ReportSubtype("肝功能",
                    List.of("肝功能", "转氨酶", "谷丙", "谷草", "胆红素", "白蛋白", "总蛋白",
                            "碱性磷酸酶", "谷氨酰", "ALT", "AST", "ALB", "ALP", "GGT"),
                    List.of("liver")),
            new ReportSubtype("肾功能",
                    List.of("肾功能", "肌酐", "尿素氮", "尿酸", "胱抑素", "BUN", "CysC"),
                    List.of("kidney")),
            new ReportSubtype("血脂",
                    List.of("血脂", "胆固醇", "甘油三酯", "低密度脂蛋白", "高密度脂蛋白", "LDL", "HDL"),
                    List.of("lipid")),
            new ReportSubtype("血糖",
                    List.of("血糖", "糖化血红蛋白", "HbA1c", "OGTT", "葡萄糖"),
                    List.of("glucose")),
            new ReportSubtype("炎症指标",
                    List.of("C反应蛋白", "CRP", "超敏C", "降钙素原", "PCT", "炎症"),
                    List.of("inflammation")),
            new ReportSubtype("尿常规",
                    List.of("尿常规", "尿蛋白", "尿糖", "尿潜血"),
                    List.of()),
            new ReportSubtype("心电图",
                    List.of("心电图", "ECG", "EKG"),
                    List.of()),
            new ReportSubtype("影像检查",
                    List.of("CT", "核磁", "MRI", "B超", "超声", "X线", "胸片", "DR", "影像"),
                    List.of())
    );

    /**
     * 从报告摘要里抽取常见指标。只认「名称+数值」的明确写法，
     * 抽不到就留空，不猜单位、不推断正常与否。
     */
    static void collectIndicators(List<String> out, String text) {
        collectIndicators(out, text, List.of());
    }

    /**
     * 按报告子类型优先抽取：属于该类型的指标排在前面，
     * 摘要里同时出现的其他指标仍会保留，避免因为选错类型而丢数据。
     */
    static void collectIndicators(List<String> out, String text, List<String> focusPanels) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (focusPanels != null && !focusPanels.isEmpty()) {
            for (IndicatorRule rule : INDICATOR_RULES) {
                if (focusPanels.contains(rule.panel())) {
                    matchIndicator(out, text, rule);
                }
            }
        }
        for (IndicatorRule rule : INDICATOR_RULES) {
            matchIndicator(out, text, rule);
        }
    }

    /**
     * 报告细分类型：先看标题/摘要里的检查词，识别「血脂」「肝功能」这类子类型；
     * 识别不到就返回空，由调用方用 docType 的中文名兜底。
     */
    static List<String> reportSubtypes(String title, String summary) {
        return reportSubtypes(title, summary, null);
    }

    /**
     * 报告细分类型：标题、摘要、备注都参与识别；结果按首次出现位置排序，
     * 标题写「血脂+肝功能」就按这个顺序展示，而不是固定顺序。
     */
    static List<String> reportSubtypes(String title, String summary, String note) {
        String text = ((title == null ? "" : title) + " " + (summary == null ? "" : summary)
                + " " + (note == null ? "" : note)).toUpperCase(java.util.Locale.ROOT);
        if (text.isBlank()) {
            return List.of();
        }
        List<String> found = new ArrayList<>();
        List<Integer> positions = new ArrayList<>();
        for (ReportSubtype subtype : REPORT_SUBTYPES) {
            int first = -1;
            for (String keyword : subtype.keywords()) {
                int index = text.indexOf(keyword.toUpperCase(java.util.Locale.ROOT));
                if (index >= 0 && (first < 0 || index < first)) {
                    first = index;
                }
            }
            if (first >= 0) {
                found.add(subtype.label());
                positions.add(first);
            }
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            order.add(i);
        }
        order.sort((a, b) -> Integer.compare(positions.get(a), positions.get(b)));
        List<String> sorted = new ArrayList<>();
        for (int index : order) {
            sorted.add(found.get(index));
        }
        return sorted;
    }

    /** 子类型对应的指标分组，用于让相关指标排在前面 */
    private static List<String> subtypePanels(List<String> subtypes) {
        List<String> panels = new ArrayList<>();
        for (ReportSubtype subtype : REPORT_SUBTYPES) {
            if (subtypes.contains(subtype.label())) {
                subtype.panels().forEach(panel -> {
                    if (!panels.contains(panel)) {
                        panels.add(panel);
                    }
                });
            }
        }
        return panels;
    }

    /** 按报告类型补充就诊时该问医生的问题，避免所有报告都问同一套 */
    private static List<String> subtypeQuestions(List<String> subtypes) {
        List<String> questions = new ArrayList<>();
        if (subtypes.contains("血脂")) {
            questions.add("血脂异常是否需要饮食控制或用药，多久复查一次");
        }
        if (subtypes.contains("血糖")) {
            questions.add("血糖和糖化血红蛋白是否需要调整降糖方案");
        }
        if (subtypes.contains("肝功能")) {
            questions.add("转氨酶异常是否与在服药物有关，需要停药或换药吗");
        }
        if (subtypes.contains("肾功能")) {
            questions.add("肌酐或尿素氮是否需要调整经肾排泄药物的剂量");
        }
        if (subtypes.contains("血常规")) {
            questions.add("血常规异常是否需要复查，近期要注意什么");
        }
        if (subtypes.contains("炎症指标")) {
            questions.add("炎症指标升高是否提示感染，需要复查或用药吗");
        }
        if (subtypes.contains("影像检查") || subtypes.contains("心电图")) {
            questions.add("这项检查结果与目前症状是否相关，需要进一步检查吗");
        }
        return questions.stream().limit(2).toList();
    }

    private static void matchIndicator(List<String> out, String text, IndicatorRule rule) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(rule.regex()).matcher(text);
        if (!matcher.find()) {
            return;
        }
        StringBuilder value = new StringBuilder();
        for (int i = 1; i <= matcher.groupCount(); i++) {
            if (matcher.group(i) != null) {
                if (value.length() > 0) {
                    value.append("/");
                }
                value.append(matcher.group(i));
            }
        }
        // 同一指标摘要和备注各写一次时只留第一条，避免解读/对比里出现两个同名指标
        if (out.stream().anyMatch(existing -> existing.startsWith(rule.label() + " "))) {
            return;
        }
        out.add(rule.label() + " " + value + " " + rule.unit());
    }

    /**
     * 指标前后对比：同一指标算差值；血压这类「150/92」无法算单值差，只展示上次值。
     * 只输出「当前值（上次值，变化）」，不评价正常与否。
     */
    static List<String> compareIndicators(List<String> currentLines, List<String> previousLines) {
        Map<String, String[]> previous = new LinkedHashMap<>();
        for (String line : previousLines) {
            String[] parts = splitIndicatorLine(line);
            if (parts != null) {
                // 历史报告按从近到远传入，同一指标只认最近一次
                previous.putIfAbsent(parts[0], parts);
            }
        }
        List<String> out = new ArrayList<>();
        for (String line : currentLines) {
            String[] current = splitIndicatorLine(line);
            if (current == null) {
                continue;
            }
            String[] old = previous.get(current[0]);
            if (old == null) {
                continue;
            }
            Double currentValue = parseIndicatorNumber(current[1]);
            Double oldValue = parseIndicatorNumber(old[1]);
            String delta = "";
            if (currentValue != null && oldValue != null) {
                double diff = currentValue - oldValue;
                if (Math.abs(diff) < 0.0001) {
                    delta = "，持平";
                } else {
                    delta = "，" + (diff > 0 ? "↑" : "↓") + formatIndicatorNumber(Math.abs(diff));
                }
            }
            out.add(current[0] + " " + current[1] + " " + current[2]
                    + "（上次 " + old[1] + " " + old[2] + delta + "）");
        }
        return out;
    }

    /**
     * 是否属于当前报告之前出的报告。
     * currentVisit 为空时无法判断，保持原有行为；同一天的两份报告也不算「上次」。
     */
    static boolean isEarlierReport(String currentVisit, String baselineVisit) {
        if (currentVisit == null || currentVisit.isBlank()) {
            return true;
        }
        return baselineVisit != null && baselineVisit.compareTo(currentVisit) < 0;
    }

    /** 「名称 数值 单位」拆成三段；名称与单位内部不带空格，第三段允许带单位符号 */
    private static String[] splitIndicatorLine(String line) {
        if (line == null) {
            return null;
        }
        String[] parts = line.split(" ", 3);
        return parts.length == 3 ? parts : null;
    }

    private static Double parseIndicatorNumber(String raw) {
        try {
            return Double.parseDouble(raw.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String formatIndicatorNumber(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value)
                : String.valueOf(Math.round(value * 10.0) / 10.0);
    }

    // ---------------- 写操作 ----------------

    private Map<String, Object> updatePlan(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long planId = longArg(args, "planId");
        String drug = textArg(args, "drug");
        List<MedicationPlan> matched;
        String target;
        // 页面打开的那条优先，但用户明确点了另一味药时以药名为准——
        // 否则停留在 A 药详情页问「把 B 药改成两片」会误改 A
        MedicationPlan pinned = null;
        if (planId != null) {
            pinned = medicationPlanService.getById(planId);
            if (pinned == null || !elderId.equals(pinned.getElderId())) {
                return result("这条用药计划不属于当前老人，无法修改。", Map.of("updated", false));
            }
        }
        String pinnedName = pinned == null || pinned.getMedicineName() == null
                ? "" : pinned.getMedicineName();
        boolean pinnedMatches = pinned != null && (drug.isBlank() || pinnedName.contains(drug));
        if (pinnedMatches) {
            matched = List.of(pinned);
            target = pinnedName.isBlank() ? ("#" + planId) : pinnedName;
        } else {
            if (drug.isBlank()) {
                Object parsed = AgentToolRegistry.parseNewPlan(textArg(args, "query")).get("drug");
                drug = parsed == null ? "" : String.valueOf(parsed).trim();
            }
            if (drug.isBlank()) {
                drug = guessDrug(elderId, textArg(args, "query"));
            }
            if (drug.isBlank()) {
                return result("请告诉我改哪味药，例如「把二甲双胍改成每次两片」。",
                        Map.of("updated", false));
            }
            final String keyword = drug;
            matched = medicationPlanService.listByElderId(elderId).stream()
                    .filter(plan -> plan.getMedicineName() != null
                            && (plan.getMedicineName().equals(keyword)
                            || plan.getMedicineName().contains(keyword)))
                    .toList();
            if (matched.isEmpty()) {
                return result("没有找到「" + keyword + "」的用药计划，请先在用药计划里新增。",
                        Map.of("updated", false));
            }
            target = drug;
        }

        String query = textArg(args, "query");
        String dosage = textArg(args, "dosage");
        if (dosage.isBlank()) {
            dosage = parseDosage(query);
        }
        Integer stock = intArg(args, "stockQuantity");
        String status = textArg(args, "status");
        if (status.isBlank() && containsAnyText(query, "停用", "停了", "不吃了", "别吃了")) {
            status = "disable";
        }
        boolean delete = boolArg(args, "delete")
                || containsAnyText(query, "删掉", "删除", "去掉", "不要这药");
        boolean enable = "enable".equalsIgnoreCase(status) || "启用".equals(status);
        boolean disable = "disable".equalsIgnoreCase(status) || "停用".equals(status);
        List<Long> ids = matched.stream()
                .map(MedicationPlan::getId)
                .filter(java.util.Objects::nonNull)
                .toList();

        // F-R1：涉及剂量、启用/停用、删除的请求一律不直接落库，只生成待专业复核的建议；
        // 仅库存这类非剂量字段允许智能体直接更新。
        if (delete || enable || disable || !dosage.isBlank()) {
            String checkLevel = null;
            String checkSummary = null;
            if (!dosage.isBlank()) {
                DoseCheckService doseCheck = doseCheckServiceProvider.getIfAvailable();
                if (doseCheck != null) {
                    try {
                        Map<String, Object> check = doseCheck.brief(elderId, target, dosage, null);
                        checkLevel = String.valueOf(check.get("level"));
                        checkSummary = String.valueOf(check.get("summary"));
                    } catch (Exception e) {
                        checkLevel = "unknown";
                        checkSummary = "剂量校验异常：" + e.getMessage();
                    }
                }
            }
            StringBuilder suggestion = new StringBuilder("建议");
            if (delete) {
                suggestion.append("删除「").append(target).append("」");
            } else {
                suggestion.append("将「").append(target).append("」");
                if (!dosage.isBlank()) {
                    suggestion.append("剂量改为 ").append(dosage);
                }
                if (enable) {
                    suggestion.append("并启用");
                } else if (disable) {
                    suggestion.append("并停用");
                }
            }
            suggestion.append("（需专业复核后生效）");
            auditLogService.record("agent.plan.review_required", "medication_plan",
                    String.join(",", ids.stream().map(String::valueOf).toList()),
                    "智能体提交用药计划修改建议：" + suggestion, elderId);
            Map<String, Object> review = new LinkedHashMap<>();
            review.put("drug", target);
            review.put("updated", false);
            review.put("pendingReview", true);
            review.put("suggestion", suggestion.toString());
            review.put("planIds", ids);
            if (checkLevel != null) {
                review.put("doseCheckLevel", checkLevel);
                review.put("doseCheckSummary", checkSummary);
            }
            return result("已生成修改建议，需专业复核后生效：" + suggestion, review);
        }

        for (MedicationPlan plan : matched) {
            MedicationPlan update = new MedicationPlan();
            update.setId(plan.getId());
            if (stock != null) {
                update.setStockQuantity(Math.max(0, stock));
            }
            update.setUpdatedAt(LocalDateTime.now());
            medicationPlanService.updateById(update);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("drug", target);
        data.put("updated", true);
        data.put("deleted", false);
        data.put("planIds", ids);
        data.put("cancelledDoses", 0);
        return result("已更新「" + target + "」的库存"
                + (stock == null ? "" : "为 " + stock) + "。", data);
    }

    /**
     * 取消单次用药：只动「这一天这一顿」，不碰用药计划。
     * <p>
     * 定位顺序：taskId → 药名 + 日期 + 时间。原话里没给出结构化参数时，
     * 从 query 里再解析一次日期与时间点，避免「明天早上9点」被当成今天。
     */
    private Map<String, Object> cancelDose(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long taskId = longArg(args, "taskId");
        String rawQuery = textArg(args, "query");
        String drug = textArg(args, "drug");
        LocalDate day = parseDate(textArg(args, "date"));
        LocalTime at = parseTime(textArg(args, "time"));
        if (day == null) {
            day = parseDate(AgentTimeParser.futureDate(rawQuery));
        }
        if (day == null) {
            day = LocalDate.now();
        }
        if (at == null && !rawQuery.isBlank()) {
            at = AgentToolRegistry.parseClock(rawQuery);
        }
        if (drug.isBlank()) {
            drug = guessDrug(elderId, rawQuery);
        }

        DoseTask task;
        if (taskId != null) {
            Long owner = doseTaskService.elderIdOf(taskId);
            if (owner == null || !owner.equals(elderId)) {
                return result("这条应服剂次不属于当前老人，无法取消。", Map.of("cancelled", false));
            }
            task = findTask(taskId, elderId);
        } else {
            if (drug.isBlank()) {
                return result("请告诉我要取消哪味药的哪一顿，例如「明天早上 9 点的感冒冲剂」。",
                        Map.of("cancelled", false));
            }
            final String drugKey = drug;
            final LocalTime atKey = at;
            List<DoseTask> candidates = doseTaskService.listBetween(elderId, day, day.plusDays(1)).stream()
                    .filter(item -> item.getMedicineName() != null
                            && item.getMedicineName().contains(drugKey))
                    .filter(item -> Integer.valueOf(DoseTask.STATUS_PENDING).equals(item.getStatus()))
                    .filter(item -> atKey == null || (item.getDueTime() != null
                            && atKey.format(DOSE_TIME).equals(item.getDueTime().format(DOSE_TIME))))
                    .toList();
            if (candidates.isEmpty()) {
                return result(day + " 没有找到「" + drugKey + "」待取消的应服剂次。",
                        Map.of("cancelled", false));
            }
            if (candidates.size() > 1) {
                return result("「" + drugKey + "」在 " + day + " 有 " + candidates.size()
                                + " 顿待取消，请说明是几点那顿（可选时间："
                                + candidates.stream().map(item -> item.getDueTime() == null ? "--:--"
                                : item.getDueTime().format(DOSE_TIME)).collect(Collectors.joining("、")) + "）。",
                        Map.of("cancelled", false,
                                "candidates", candidates.stream().map(this::doseView).toList()));
            }
            task = candidates.get(0);
        }

        if (task == null) {
            return result("没有找到这条应服剂次。", Map.of("cancelled", false));
        }
        String reason = textArg(args, "reason");
        boolean cancelled = doseTaskService.cancelDose(task.getId(),
                reason.isBlank() ? "家属通过智能体取消本次用药" : reason);
        if (!cancelled) {
            return result("这剂已经结算或取消，不能再改。", Map.of("cancelled", false));
        }
        auditLogService.record("agent.dose.cancel", "dose_task", task.getId(),
                "智能体取消单次用药：" + task.getMedicineName() + " " + task.getDueDate(), elderId);
        Map<String, Object> data = new LinkedHashMap<>(doseView(task));
        data.put("cancelled", true);
        return result("已取消 " + task.getDueDate()
                + (task.getDueTime() == null ? "" : " " + task.getDueTime().format(DOSE_TIME))
                + " 的「" + task.getMedicineName() + "」，其他顿次不受影响。", data);
    }

    private Map<String, Object> markDose(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long taskId = longArg(args, "taskId");
        String drug = textArg(args, "drug");
        String statusText = textArg(args, "status");
        int targetStatus = ("skipped".equalsIgnoreCase(statusText) || "跳过".equals(statusText))
                ? DoseTask.STATUS_SKIPPED : DoseTask.STATUS_TAKEN;

        DoseTask task = null;
        if (taskId != null) {
            Long owner = doseTaskService.elderIdOf(taskId);
            if (owner == null || !owner.equals(elderId)) {
                return result("这条应服剂次不属于当前老人，无法补记。", Map.of("marked", false));
            }
            task = findTask(taskId, elderId);
        } else {
            LocalDate day = parseDate(textArg(args, "date"));
            if (day == null) {
                day = LocalDate.now();
            }
            String time = textArg(args, "time");
            LocalTime at = parseTime(time);
            if (drug.isBlank()) {
                drug = guessDrug(elderId, textArg(args, "query"));
            }
            if (drug.isBlank()) {
                return result("请告诉我要补记哪味药，例如「早上那顿降压药已经吃了」。",
                        Map.of("marked", false));
            }
            final String drugKey = drug;
            final LocalTime atKey = at;
            List<DoseTask> candidates = doseTaskService.listBetween(elderId, day, day.plusDays(1)).stream()
                    .filter(item -> item.getMedicineName() != null
                            && (item.getMedicineName().equals(drugKey)
                            || item.getMedicineName().contains(drugKey)))
                    .filter(item -> item.getStatus() != null
                            && (item.getStatus() == DoseTask.STATUS_PENDING || item.getStatus() == DoseTask.STATUS_MISSED))
                    .filter(item -> atKey == null || (item.getDueTime() != null
                            && atKey.format(DOSE_TIME).equals(item.getDueTime().format(DOSE_TIME))))
                    .toList();
            if (candidates.isEmpty()) {
                return result(day + " 没有找到「" + drug + "」待补记的应服剂次。",
                        Map.of("marked", false));
            }
            if (candidates.size() > 1) {
                return result("「" + drug + "」在 " + day + " 有 " + candidates.size()
                                + " 顿待补记，请说明是几点那顿（可选时间："
                                + candidates.stream().map(item -> item.getDueTime() == null ? "--:--"
                                : item.getDueTime().format(DOSE_TIME)).collect(Collectors.joining("、")) + "）。",
                        Map.of("marked", false, "candidates", candidates.stream().map(this::doseView).toList()));
            }
            task = candidates.get(0);
        }

        if (task == null) {
            return result("没有找到这条应服剂次。", Map.of("marked", false));
        }
        boolean ok = doseTaskService.markManual(task.getId(), targetStatus);
        if (!ok) {
            return result("这条剂次已经结算，不能再改。", Map.of("marked", false));
        }
        String statusLabel = targetStatus == DoseTask.STATUS_SKIPPED ? "跳过" : "已服";
        auditLogService.record("agent.dose.mark", "dose_task", task.getId(),
                "智能体补记服药：" + task.getMedicineName() + " " + task.getDueDate() + " " + statusLabel,
                elderId);
        Map<String, Object> data = new LinkedHashMap<>(doseView(task));
        data.put("marked", true);
        data.put("status", targetStatus);
        data.put("statusText", statusLabel);
        return result("已把 " + task.getDueDate() + " " + (task.getDueTime() == null ? ""
                : task.getDueTime().format(DOSE_TIME)) + " 的「" + task.getMedicineName()
                + "」标记为" + statusLabel + "。", data);
    }

    private Map<String, Object> sendReminder(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new IllegalStateException("当前账号未登录，无法发送提醒");
        }
        String drug = textArg(args, "drug");
        if (drug.isBlank()) {
            drug = guessDrug(elderId, textArg(args, "query"));
        }
        String message = textArg(args, "message");
        String content = message;
        if (content.isBlank()) {
            content = drug.isBlank() ? "记得按时服药。" : "该吃" + drug + "了，记得按时服药。";
        }
        if (content.length() > 300) {
            content = content.substring(0, 300);
        }
        String drugName = drug;
        MedicationPlan plan = drugName.isBlank() ? null : medicationPlanService.listByElderId(elderId).stream()
                .filter(item -> item.getMedicineName() != null && item.getMedicineName().contains(drugName))
                .findFirst().orElse(null);
        ElderReminder reminder = new ElderReminder();
        reminder.setElderId(elderId);
        reminder.setFamilyUserId(userId);
        reminder.setPlanId(plan == null ? null : plan.getId());
        reminder.setMedicineName(drugName.isBlank() ? null : drugName);
        reminder.setDosage(plan == null ? null : plan.getDosage());
        reminder.setContent(content);
        reminder.setStatus(ElderReminder.STATUS_PENDING);
        reminder.setCreatedAt(LocalDateTime.now());
        reminderService.save(reminder);
        auditLogService.record("agent.reminder.send", "elder_reminder", reminder.getId(),
                "智能体发起提醒：" + content, elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sent", true);
        data.put("reminderId", reminder.getId());
        data.put("content", content);
        return result("已给" + elderName(elderId) + "发提醒：「" + content + "」，老人端会朗读并在确认后回执。", data);
    }

    private Map<String, Object> createFollowup(Map<String, Object> args) {
        Long elderId = elderId(args);
        LocalDate date = parseDate(textArg(args, "date"));
        if (date == null) {
            return result("请告诉我复诊日期，例如「下周三」可以说成具体日期，或「11月25日」。",
                    Map.of("created", false));
        }
        ElderFollowUp followUp = new ElderFollowUp();
        followUp.setElderId(elderId);
        followUp.setHospital(trim(textArg(args, "hospital"), 120));
        followUp.setDepartment(trim(textArg(args, "department"), 64));
        followUp.setPurpose(trim(textArg(args, "purpose"), 200));
        followUp.setVisitDate(date);
        String time = textArg(args, "time");
        followUp.setVisitTime(trim(time, 10));
        followUp.setMedicationSnapshot(snapshotOf(elderId));
        followUp.setStatus(ElderFollowUp.STATUS_PLANNED);
        followUp.setCreatedBy(UserContext.getUserId());
        followUp.setCreatedAt(LocalDateTime.now());
        followUp.setUpdatedAt(LocalDateTime.now());
        followUpService.save(followUp);
        auditLogService.record("agent.followup.create", "elder_follow_up", followUp.getId(),
                "智能体新建复诊日程：" + date, elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("created", true);
        data.put("id", followUp.getId());
        data.put("date", date.toString());
        return result("已安排 " + date + (time.isBlank() ? "" : " " + time) + " 的复诊"
                + (followUp.getHospital() == null ? "" : "，医院：" + followUp.getHospital())
                + (followUp.getDepartment() == null ? "" : "，科室：" + followUp.getDepartment())
                + "，并把当前用药写进了复诊快照。", data);
    }

    private Map<String, Object> refillStock(Map<String, Object> args) {
        Long elderId = elderId(args);
        String drug = textArg(args, "drug");
        if (drug.isBlank()) {
            drug = guessDrug(elderId, textArg(args, "query"));
        }
        if (drug.isBlank()) {
            List<Map<String, Object>> alerts = medicationStockService.alerts(List.of(elderId), 30);
            return result(alerts.isEmpty() ? "当前没有需要补货的药品。"
                            : "请告诉我补哪种药，当前低库存：" + alerts.stream()
                            .map(item -> String.valueOf(item.get("medicineName")))
                            .collect(Collectors.joining("、")) + "。",
                    Map.of("created", false, "items", alerts));
        }
        Map<String, Object> data = medicationStockService.createRefillOrder(elderId, drug);
        if (data == null) {
            return result("「" + drug + "」没有库存信息，无法生成补药工单。请先在用药计划里补充库存。",
                    Map.of("created", false));
        }
        boolean existed = Boolean.TRUE.equals(data.get("alreadyCreated"));
        auditLogService.record("agent.stock.refill", "community_work_order", data.get("orderId"),
                "智能体发起补药工单：" + drug, elderId);
        return result(existed
                        ? "「" + drug + "」24 小时内已有补药工单 " + data.get("orderNo") + "，已直接复用。"
                        : "已为「" + drug + "」创建补药工单 " + data.get("orderNo")
                        + "，SLA " + data.get("slaMinutes") + " 分钟。",
                data);
    }

    private Map<String, Object> ackSos(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long eventId = longArg(args, "eventId");
        EmergencyEvent event;
        if (eventId != null) {
            event = emergencyEventService.getById(eventId);
            if (event == null || (event.getElderId() != null && !event.getElderId().equals(elderId))) {
                return result("没有找到这条呼救事件。", Map.of("ok", false));
            }
        } else {
            event = emergencyEventService.list(Wrappers.<EmergencyEvent>lambdaQuery()
                            .eq(EmergencyEvent::getElderId, elderId)
                            .eq(EmergencyEvent::getStatus, 0)
                            .orderByDesc(EmergencyEvent::getCreateTime)
                            .last("LIMIT 1"))
                    .stream().findFirst().orElse(null);
        }
        if (event == null) {
            return result("当前没有未处理的呼救。", Map.of("ok", false));
        }
        if (Integer.valueOf(1).equals(event.getStatus())) {
            return result("这条呼救已经处理过了。", Map.of("ok", false, "eventId", event.getId()));
        }
        boolean handle = boolArg(args, "handle");
        String remark = trim(textArg(args, "remark"), 200);
        LocalDateTime now = LocalDateTime.now();
        event.setAckTime(event.getAckTime() == null ? now : event.getAckTime());
        event.setAckBy("家属" + (UserContext.getUserId() == null ? "" : UserContext.getUserId()));
        if (handle) {
            event.setStatus(1);
            event.setHandleTime(now);
            event.setHandleBy(event.getAckBy());
            event.setHandleRemark(remark);
        }
        emergencyEventService.updateById(event);
        auditLogService.record("agent.sos.ack", "emergency_event", event.getId(),
                "智能体" + (handle ? "处理" : "知晓") + "呼救"
                        + (remark == null ? "" : "：" + remark), elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ok", true);
        data.put("eventId", event.getId());
        data.put("handled", handle);
        return result(handle ? "已把这次呼救标记为已处理。" : "已记录「我已知晓」这次呼救。", data);
    }

    private Map<String, Object> ackNotify(Map<String, Object> args) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new IllegalStateException("当前账号未登录，无法操作通知");
        }
        Long id = longArg(args, "id");
        int rows = id == null
                ? notificationService.ackAll(userId, "家属" + userId)
                : notificationService.ack(userId, id, "家属" + userId);
        return result(id == null ? "已把全部通知标记为已读。" : "已把这条通知标记为已读。",
                Map.of("updated", rows));
    }

    // ---------------- 第二批：病历、评估、随身包、围栏、通知设置、家庭协作 ----------------

    private Map<String, Object> caseList(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        int limit = clamp(intArg(args, "limit"), 1, 30, 10);
        String keyword = textArg(args, "keyword");
        // 没给关键词时，从问题里识别报告类型（血脂/肝功能…），按类型筛历史档案
        List<String> subtypes = keyword == null || keyword.isBlank()
                ? reportSubtypes(null, textArg(args, "query"))
                : List.of();
        Map<String, Object> page = medicalCaseService.pageFor(List.of(elderId),
                new MedicalCaseService.CaseQuery(elderId, null, textArg(args, "docType"),
                        keyword, null, null, 1, subtypes.isEmpty() ? limit : 30, false));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>) page.get("records");
        if (!subtypes.isEmpty()) {
            List<Map<String, Object>> filtered = filterCasesBySubtype(records, subtypes, limit);
            page = new LinkedHashMap<>(page);
            page.put("records", filtered);
            page.put("total", filtered.size());
            page.put("subtypes", subtypes);
            records = filtered;
        }
        String latest = records.isEmpty() ? null
                : records.get(0).get("title") + "（" + records.get(0).get("docTypeLabel")
                + (records.get(0).get("visitDate") == null ? "" : "，" + records.get(0).get("visitDate"))
                + "）";
        String reply;
        if (records.isEmpty()) {
            reply = subtypes.isEmpty() ? "还没有上传过病例档案。"
                    : "没有找到" + String.join("/", subtypes) + "相关的报告，可以先上传或换个类型再查。";
        } else if (subtypes.isEmpty()) {
            reply = "共有 " + page.get("total") + " 条病例档案，最近一条：" + latest + "。";
        } else {
            reply = "找到 " + records.size() + " 份" + String.join("/", subtypes)
                    + "相关报告，最近一条：" + latest + "。";
        }
        return result(reply, page);
    }

    /** 按报告类型筛档案：就诊日期新的在前，避免「最近一份」取到补传的旧报告 */
    static List<Map<String, Object>> filterCasesBySubtype(List<Map<String, Object>> records,
                                                          List<String> subtypes, int limit) {
        if (records == null || records.isEmpty() || subtypes == null || subtypes.isEmpty()) {
            return List.of();
        }
        return records.stream()
                .filter(record -> {
                    List<String> found = reportSubtypes(textOf(record.get("title")),
                            textOf(record.get("summary")), textOf(record.get("note")));
                    return found.stream().anyMatch(subtypes::contains);
                })
                .sorted((a, b) -> String.valueOf(b.get("visitDate") == null ? "" : b.get("visitDate"))
                        .compareTo(String.valueOf(a.get("visitDate") == null ? "" : a.get("visitDate"))))
                .limit(limit)
                .toList();
    }

    private Map<String, Object> caseDetail(Map<String, Object> args) {
        Long caseId = longArg(args, "caseId");
        if (caseId == null) {
            return result("请告诉我要看哪条档案，可以先说「最近有哪些检查报告」。",
                    Map.of("found", false));
        }
        ElderMedicalCase entity = medicalCaseService.getById(caseId);
        if (entity == null) {
            return result("这条病例档案不存在或已删除。", Map.of("found", false));
        }
        requireBound(entity.getElderId());
        Map<String, Object> detail = medicalCaseService.detail(caseId, false);
        String summary = "「" + detail.get("title") + "」"
                + "，类型：" + detail.get("docTypeLabel")
                + (detail.get("visitDate") == null ? "" : "，就诊日期：" + detail.get("visitDate"))
                + (detail.get("hospital") == null ? "" : "，医院：" + detail.get("hospital"))
                + (detail.get("department") == null ? "" : "，科室：" + detail.get("department"))
                + "，状态：" + detail.get("statusLabel")
                + (detail.get("summary") == null ? "" : "。摘要：" + detail.get("summary"));
        return result(summary, detail);
    }

    /**
     * 报告解读：只做「资料整理」，把档案、近期体征、在服药物与下次复诊放在一起，
     * 并生成就诊时该问医生的问题。不给诊断结论，也不替用户判断严重程度。
     */
    private Map<String, Object> caseExplain(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long caseId = longArg(args, "caseId");
        ElderMedicalCase entity;
        if (caseId != null) {
            entity = medicalCaseService.getById(caseId);
        } else {
            Map<String, Object> page = medicalCaseService.pageFor(List.of(elderId),
                    new com.example.ylysh.service.MedicalCaseService.CaseQuery(
                            elderId, null, null, null, null, null, 1, 1, false));
            Object records = page.get("records");
            if (!(records instanceof List<?> list) || list.isEmpty()) {
                return result("还没有上传过病例档案，先在对话里上传，或到「病例档案」页上传后再解读。",
                        Map.of("found", false));
            }
            Object id = list.get(0) instanceof Map<?, ?> first ? first.get("id") : null;
            entity = id instanceof Number number ? medicalCaseService.getById(number.longValue()) : null;
        }
        if (entity == null) {
            return result("这条病例档案不存在或已删除。", Map.of("found", false));
        }
        requireBound(entity.getElderId());
        if (!entity.getElderId().equals(elderId)) {
            return result("这条病例档案不属于当前老人，无法解读。", Map.of("found", false));
        }
        Map<String, Object> detail = medicalCaseService.detail(entity.getId(), false);

        // 近期体征：复用汇总工具，避免报告解读与「血压怎么样」两处口径不一致
        List<String> vitalLines = new ArrayList<>();
        Map<String, Object> vitalArgs = new LinkedHashMap<>();
        vitalArgs.put("elderId", elderId);
        vitalArgs.put("days", 30);
        Map<String, Object> vitalResult = vitalSummary(vitalArgs);
        if (vitalResult.get("data") instanceof Map<?, ?> vitalData
                && vitalData.get("types") instanceof List<?> types) {
            types.stream().limit(3).forEach(item -> {
                if (item instanceof Map<?, ?> one) {
                    vitalLines.add(one.get("typeText") + "最新 " + one.get("latestText")
                            + "（" + one.get("levelText") + "）");
                }
            });
        }
        String vitals = vitalLines.isEmpty() ? "近 30 天没有体征记录" : String.join("；", vitalLines);

        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> plan.getStatus() != null && plan.getStatus() == 1)
                .toList();
        String medications = plans.isEmpty() ? "当前没有启用的用药计划" : plans.stream()
                .map(plan -> plan.getMedicineName()
                        + (plan.getDosage() == null || plan.getDosage().isBlank() ? "" : " " + plan.getDosage()))
                .collect(Collectors.joining("、"));

        List<ElderFollowUp> planned = followUpService.list(Wrappers.<ElderFollowUp>lambdaQuery()
                .eq(ElderFollowUp::getElderId, elderId)
                .eq(ElderFollowUp::getStatus, ElderFollowUp.STATUS_PLANNED)
                .orderByAsc(ElderFollowUp::getVisitDate)
                .last("LIMIT 1"));
        String nextFollowup = planned.isEmpty() ? "暂未安排下次复诊"
                : planned.get(0).getVisitDate() + "（" + followupCountdown(planned.get(0)) + "）"
                + (planned.get(0).getHospital() == null ? "" : "，" + planned.get(0).getHospital());

        // 报告类型细分：标题/摘要里的检查词优先，识别不到再用 docType 的中文名
        String reportType = textOf(detail.get("docTypeLabel"));
        List<String> subtypes = reportSubtypes(textOf(detail.get("title")),
                textOf(detail.get("summary")), textOf(detail.get("note")));
        List<String> focusPanels = subtypePanels(subtypes);

        List<String> questions = new ArrayList<>(subtypeQuestions(subtypes));
        questions.add("报告里的异常指标是否需要复查，什么时候复查");
        questions.add("结合近期体征，现有用药是否需要调整");
        String careNote = detail.get("careNote") == null ? "" : String.valueOf(detail.get("careNote"));
        if (!careNote.isBlank()) {
            questions.add("社区护理意见「" + careNote + "」在家里具体怎么做");
        } else {
            questions.add("日常生活和饮食上需要特别注意什么");
        }
        questions = questions.stream().distinct().limit(4).toList();

        StringBuilder reply = new StringBuilder("资料整理（不构成诊断）：\n");
        reply.append("档案：").append(detail.get("title")).append("（")
                .append(subtypes.isEmpty() ? reportType
                        : reportType + " · " + String.join(" / ", subtypes))
                .append("）");
        if (detail.get("visitDate") != null) {
            reply.append("，就诊日期 ").append(detail.get("visitDate"));
        }
        if (detail.get("hospital") != null) {
            reply.append("，").append(detail.get("hospital"));
            if (detail.get("department") != null) {
                reply.append(" ").append(detail.get("department"));
            }
        }
        reply.append("。\n");
        if (detail.get("summary") != null && !String.valueOf(detail.get("summary")).isBlank()) {
            reply.append("报告摘要：").append(detail.get("summary")).append("\n");
        }
        // 从摘要/备注里抽取常见指标：按报告类型优先排相关指标，其他指标仍保留；
        // OCR 原文不向家庭端暴露
        List<String> indicators = new ArrayList<>();
        collectIndicators(indicators, textOf(detail.getOrDefault("summary", "")), focusPanels);
        collectIndicators(indicators, textOf(detail.getOrDefault("note", "")), focusPanels);
        if (!indicators.isEmpty()) {
            reply.append("报告里的指标：").append(String.join("；", indicators)).append("。\n");
        }
        reply.append("近期体征：").append(vitals).append("。\n");
        reply.append("在服药物：").append(medications).append("。\n");
        reply.append("下次复诊：").append(nextFollowup).append("。\n");
        reply.append("就诊时可以问医生：");
        for (int i = 0; i < questions.size(); i++) {
            reply.append(i == 0 ? "" : "；").append(i + 1).append("）").append(questions.get(i));
        }
        reply.append("。\n以上只是把已有资料放在一起，具体判断请以医生意见为准。");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("case", detail);
        data.put("reportType", reportType);
        data.put("reportSubtypes", subtypes);
        data.put("indicators", indicators);
        data.put("vitals", vitalLines);
        data.put("medications", medications);
        data.put("nextFollowup", nextFollowup);
        data.put("doctorQuestions", questions);
        data.put("disclaimer", "资料整理，不构成诊断；请以医生意见为准。");
        return result(reply.toString(), data);
    }

    /**
     * 报告指标前后对比：同一指标只和更早的同类报告比，找不到就直说。
     * 血压这类「150/92」不做差值，只展示上次值。
     */
    private Map<String, Object> caseTrend(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long caseId = longArg(args, "caseId");
        ElderMedicalCase current;
        if (caseId != null) {
            current = medicalCaseService.getById(caseId);
        } else {
            Map<String, Object> page = medicalCaseService.pageFor(List.of(elderId),
                    new MedicalCaseService.CaseQuery(elderId, null, null, null, null, null, 1, 1, false));
            Object id = page.get("records") instanceof List<?> list && !list.isEmpty()
                    && list.get(0) instanceof Map<?, ?> first ? first.get("id") : null;
            current = id instanceof Number number ? medicalCaseService.getById(number.longValue()) : null;
        }
        if (current == null) {
            return result("还没有上传过病例档案，先上传检查报告再对比。", Map.of("found", false));
        }
        requireBound(current.getElderId());
        if (!current.getElderId().equals(elderId)) {
            return result("这条病例档案不属于当前老人，无法对比。", Map.of("found", false));
        }
        Map<String, Object> detail = medicalCaseService.detail(current.getId(), false);
        List<String> subtypes = reportSubtypes(textOf(detail.get("title")),
                textOf(detail.get("summary")), textOf(detail.get("note")));
        List<String> focusPanels = subtypePanels(subtypes);
        List<String> currentLines = new ArrayList<>();
        collectIndicators(currentLines, textOf(detail.get("summary")), focusPanels);
        collectIndicators(currentLines, textOf(detail.get("note")), focusPanels);
        if (currentLines.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("found", false);
            data.put("caseId", current.getId());
            return result("这份报告里没有抽取到可对比的数值指标，暂时无法做前后对比。", data);
        }

        int limit = clamp(intArg(args, "limit"), 1, 10, 5);
        String currentVisit = detail.get("visitDate") == null ? null
                : String.valueOf(detail.get("visitDate"));
        Map<String, Object> page = medicalCaseService.pageFor(List.of(elderId),
                new MedicalCaseService.CaseQuery(elderId, null, null, null, null, null, 1, 30, false));
        List<Map<String, Object>> baselines = new ArrayList<>();
        if (page.get("records") instanceof List<?> records) {
            for (Object item : records) {
                if (!(item instanceof Map<?, ?> raw)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> record = (Map<String, Object>) raw;
                Object id = record.get("id");
                if (id == null || id.toString().equals(String.valueOf(current.getId()))) {
                    continue;
                }
                // 只和这份报告之前出的报告比：打开旧报告时，不能把后来的报告当成「上次」
                if (!isEarlierReport(currentVisit, record.get("visitDate") == null ? null
                        : String.valueOf(record.get("visitDate")))) {
                    continue;
                }
                List<String> sub = reportSubtypes(textOf(record.get("title")),
                        textOf(record.get("summary")), textOf(record.get("note")));
                List<String> lines = new ArrayList<>();
                collectIndicators(lines, textOf(record.get("summary")), subtypePanels(sub));
                collectIndicators(lines, textOf(record.get("note")), subtypePanels(sub));
                boolean shared = lines.stream().anyMatch(line -> sameIndicator(line, currentLines));
                if (!shared) {
                    continue;
                }
                Map<String, Object> baseline = new LinkedHashMap<>();
                baseline.put("caseId", id);
                baseline.put("title", record.get("title"));
                baseline.put("visitDate", record.get("visitDate"));
                baseline.put("indicatorLines", lines);
                baselines.add(baseline);
            }
        }
        // 按就诊日期从近到远；没有日期的排后面，避免旧报告被当成「上次」
        baselines.sort((a, b) -> String.valueOf(b.get("visitDate") == null ? "" : b.get("visitDate"))
                .compareTo(String.valueOf(a.get("visitDate") == null ? "" : a.get("visitDate"))));
        if (baselines.size() > limit) {
            baselines = new ArrayList<>(baselines.subList(0, limit));
        }
        if (baselines.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("found", false);
            data.put("caseId", current.getId());
            data.put("indicators", currentLines);
            return result("没有找到更早的同类报告，暂时无法对比；可以在「病例档案」里补传既往检查单。",
                    data);
        }

        // 同一指标取「最近一份出现过它的历史报告」作为上次值
        List<String> previousLines = new ArrayList<>();
        for (Map<String, Object> baseline : baselines) {
            if (baseline.get("indicatorLines") instanceof List<?> lines) {
                lines.stream().map(String::valueOf).forEach(previousLines::add);
            }
        }
        List<String> changes = compareIndicators(currentLines, previousLines);
        StringBuilder reply = new StringBuilder("报告指标对比（只做数值对比，不判断病情）：\n");
        reply.append("当前：").append(detail.get("title"));
        if (detail.get("visitDate") != null) {
            reply.append("（").append(detail.get("visitDate")).append("）");
        }
        reply.append("\n");
        if (changes.isEmpty()) {
            reply.append("历史报告里没有和这份重合的指标，暂时无法逐项对比。\n");
        } else {
            for (String line : changes) {
                reply.append("- ").append(line).append("\n");
            }
        }
        long up = changes.stream().filter(line -> line.contains("↑")).count();
        long down = changes.stream().filter(line -> line.contains("↓")).count();
        long flat = changes.stream().filter(line -> line.contains("持平")).count();
        reply.append("共对比 ").append(baselines.size()).append(" 份更早的同类报告，")
                .append(changes.size()).append(" 项可比：").append(up).append(" 项上升、")
                .append(down).append(" 项下降")
                .append(flat > 0 ? "、" + flat + " 项持平" : "")
                .append("；指标是否异常请以参考范围和医生意见为准。");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("found", true);
        data.put("caseId", current.getId());
        data.put("title", detail.get("title"));
        data.put("visitDate", detail.get("visitDate"));
        data.put("reportSubtypes", subtypes);
        data.put("indicators", currentLines);
        data.put("changes", changes);
        data.put("baselines", baselines);
        return result(reply.toString(), data);
    }

    private static boolean sameIndicator(String line, List<String> lines) {
        int space = line.indexOf(' ');
        if (space <= 0) {
            return false;
        }
        String label = line.substring(0, space);
        return lines.stream().anyMatch(other -> other.startsWith(label + " "));
    }

    private Map<String, Object> deleteCase(Map<String, Object> args) {        Long caseId = longArg(args, "caseId");
        Long userId = UserContext.getUserId();
        if (caseId == null || userId == null) {
            return result("请告诉我要删除哪条病例档案。", Map.of("deleted", false));
        }
        ElderMedicalCase entity = medicalCaseService.getById(caseId);
        if (entity == null) {
            return result("这条病例档案不存在或已删除。", Map.of("deleted", false));
        }
        requireBound(entity.getElderId());
        boolean primary = familyElderService.isPrimary(userId, entity.getElderId());
        if (!primary && !java.util.Objects.equals(entity.getUploadedBy(), userId)) {
            return result("只能删除自己上传的病例，或请主联系人处理。", Map.of("deleted", false));
        }
        medicalCaseService.archive(caseId);
        auditLogService.record("medical_case.delete", "elder_medical_case", caseId,
                "智能体删除病例：" + entity.getTitle(), entity.getElderId());
        return result("已删除病例档案「" + entity.getTitle() + "」，原件与审计记录仍保留。",
                Map.of("deleted", true, "caseId", caseId));
    }

    private Map<String, Object> caregiverHistory(Map<String, Object> args) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new IllegalStateException("当前账号未登录，无法查看评估");
        }
        int limit = clamp(intArg(args, "limit"), 1, 30, 5);
        List<CaregiverAssessment> list = caregiverAssessmentService.list(
                Wrappers.<CaregiverAssessment>lambdaQuery()
                        .eq(CaregiverAssessment::getFamilyUserId, userId)
                        .orderByDesc(CaregiverAssessment::getCreatedAt)
                        .last("LIMIT " + limit));
        List<Map<String, Object>> items = list.stream().map(item -> {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", item.getId());
            one.put("score", item.getScore());
            one.put("level", item.getLevel());
            one.put("levelText", caregiverLevelText(item.getLevel()));
            one.put("suggestions", splitLines(item.getSuggestions()));
            one.put("createdAt", item.getCreatedAt() == null ? null
                    : item.getCreatedAt().format(TIME_FORMATTER));
            return one;
        }).toList();
        if (items.isEmpty()) {
            return result("还没有做过照护者负担评估，可以说「开始照护压力评估」按 12 道题作答。",
                    Map.of("total", 0, "items", items));
        }
        Map<String, Object> latest = items.get(0);
        return result("最近一次照护者负担评估得分 " + latest.get("score") + "（" + latest.get("levelText")
                        + "），共 " + items.size() + " 次记录。",
                Map.of("total", items.size(), "items", items));
    }

    private Map<String, Object> submitCaregiver(Map<String, Object> args) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new IllegalStateException("当前账号未登录，无法提交评估");
        }
        List<Integer> answers = parseAnswers(args.get("answers"));
        if (!CaregiverScoring.valid(answers)) {
            return result("请完整回答 12 道题，每题 0~4 分，用逗号连接后我再提交。",
                    Map.of("submitted", false,
                            "questions", CaregiverScoring.questions()));
        }
        Long elderId = longArg(args, "elderId");
        if (elderId != null) {
            requireBound(elderId);
        }
        CaregiverScoring.Result scored = CaregiverScoring.score(answers);
        CaregiverAssessment assessment = new CaregiverAssessment();
        assessment.setFamilyUserId(userId);
        assessment.setElderId(elderId);
        assessment.setAnswers(answers.stream().map(String::valueOf)
                .reduce((a, b) -> a + "," + b).orElse(""));
        assessment.setScore(scored.score());
        assessment.setLevel(scored.level());
        assessment.setSuggestions(String.join("\n", scored.suggestions()));
        assessment.setCreatedAt(LocalDateTime.now());
        caregiverAssessmentService.save(assessment);
        auditLogService.record("family.caregiver.assess", "caregiver_assessment",
                assessment.getId(), "照护者负担评估得分：" + scored.score(), elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("submitted", true);
        data.put("id", assessment.getId());
        data.put("score", scored.score());
        data.put("level", scored.level());
        data.put("levelText", scored.levelText());
        data.put("suggestions", scored.suggestions());
        return result("评估已提交：得分 " + scored.score() + "（" + scored.levelText() + "）。建议："
                + String.join("；", scored.suggestions()), data);
    }

    private Map<String, Object> travelPack(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return result("未找到这位老人的信息。", Map.of("built", false));
        }
        Map<String, Object> data = travelPackService.build(elder);
        @SuppressWarnings("unchecked")
        Map<String, Object> adherence = (Map<String, Object>) data.get("adherence7d");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> plans = (List<Map<String, Object>>) data.get("plans");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> vitals = (List<Map<String, Object>>) data.get("latestVitals");
        @SuppressWarnings("unchecked")
        Map<String, Object> followUp = (Map<String, Object>) data.get("nextFollowUp");
        @SuppressWarnings("unchecked")
        Map<String, Object> clinical = (Map<String, Object>) data.get("clinical");
        String summary = "就医随身包已生成：在服 " + plans.size() + " 种药，近 7 天依从率 "
                + (adherence == null || adherence.get("rate") == null ? "暂无数据" : adherence.get("rate") + "%")
                + "，最新体征 " + vitals.size() + " 项"
                + (Boolean.TRUE.equals(clinical.get("recorded"))
                ? "，过敏史：" + (clinical.get("allergies") == null ? "未记录" : clinical.get("allergies")) : "")
                + (followUp == null ? "，暂无待复诊安排。"
                : "，下次复诊 " + followUp.get("visitDate")
                + "（还有 " + followUp.get("daysLeft") + " 天）。");
        return result(summary, data);
    }

    private Map<String, Object> geofenceList(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        List<ElderGeofence> fences = locationService.fencesOf(elderId);
        List<Map<String, Object>> items = fences.stream().map(fence -> {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", fence.getId());
            one.put("name", fence.getName());
            one.put("centerLng", fence.getCenterLng());
            one.put("centerLat", fence.getCenterLat());
            one.put("radius", fence.getRadius());
            one.put("enabled", fence.getEnabled());
            return one;
        }).toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("fences", items);
        data.put("setting", locationService.settingOf(elderId));
        long enabled = fences.stream().filter(fence -> !Integer.valueOf(0).equals(fence.getEnabled())).count();
        return result(fences.isEmpty() ? "还没有设置电子围栏。"
                        : "共有 " + fences.size() + " 个围栏，其中 " + enabled + " 个启用："
                        + fences.stream().filter(fence -> !Integer.valueOf(0).equals(fence.getEnabled()))
                        .map(fence -> fence.getName() + "（半径 " + fence.getRadius() + " 米）")
                        .collect(Collectors.joining("、")) + "。",
                data);
    }

    private Map<String, Object> saveGeofence(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", longArg(args, "id"));
        body.put("name", textArg(args, "name"));
        body.put("centerLng", args == null ? null : args.get("centerLng"));
        body.put("centerLat", args == null ? null : args.get("centerLat"));
        body.put("radius", intArg(args, "radius"));
        body.put("enabled", args == null || args.get("enabled") == null
                || boolArg(args, "enabled"));
        if (body.get("centerLng") == null || body.get("centerLat") == null) {
            return result("设置围栏需要中心点经纬度，请告诉我具体位置。",
                    Map.of("saved", false));
        }
        ElderGeofence fence = locationService.saveFence(elderId, body);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("saved", true);
        data.put("id", fence.getId());
        data.put("radius", fence.getRadius());
        return result("已保存围栏「" + fence.getName() + "」，半径 " + fence.getRadius()
                + " 米，老人离开后会自动提醒家属。", data);
    }

    private Map<String, Object> deleteGeofence(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        Long id = longArg(args, "id");
        if (id == null) {
            return result("请告诉我要删除哪个围栏。", Map.of("deleted", false));
        }
        locationService.deleteFence(elderId, id);
        return result("已删除这个电子围栏。", Map.of("deleted", true, "id", id));
    }

    private Map<String, Object> notifyPreference(Map<String, Object> args) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new IllegalStateException("当前账号未登录，无法查看通知设置");
        }
        NotifyPreference preference = notificationService.preferenceOf(userId);
        StringBuilder summary = new StringBuilder("当前通知渠道：")
                .append(preference.getChannels() == null || preference.getChannels().isBlank()
                        ? "未配置" : preference.getChannels())
                .append("；最低级别：").append(preference.getMinSeverity() == null
                        ? "warning" : preference.getMinSeverity());
        if (preference.getQuietStart() != null && preference.getQuietEnd() != null) {
            summary.append("；免打扰 ").append(preference.getQuietStart())
                    .append("-").append(preference.getQuietEnd());
        }
        summary.append("；每小时上限：").append(preference.getMaxPerHour() == null
                ? "不限" : preference.getMaxPerHour()).append("。");
        return result(summary.toString(), toMap(preference));
    }

    private Map<String, Object> updateNotifyPreference(Map<String, Object> args) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new IllegalStateException("当前账号未登录，无法修改通知设置");
        }
        NotifyPreference preference = notificationService.preferenceOf(userId);
        preference.setUserId(userId);
        applyIfPresent(args, "channels", preference::setChannels);
        applyIfPresent(args, "phone", preference::setPhone);
        applyIfPresent(args, "quietStart", preference::setQuietStart);
        applyIfPresent(args, "quietEnd", preference::setQuietEnd);
        applyIfPresent(args, "minSeverity", preference::setMinSeverity);
        Integer maxPerHour = intArg(args, "maxPerHour");
        if (maxPerHour != null) {
            preference.setMaxPerHour(Math.max(0, maxPerHour));
        }
        // 口述"22点到7点"里没有结构化字段，这里补一次抽取
        String query = textArg(args, "query");
        if (containsAnyText(query, "免打扰") && (textArg(args, "quietStart").isBlank()
                || textArg(args, "quietEnd").isBlank())) {
            String[] quiet = parseQuietHours(query);
            if (quiet != null) {
                preference.setQuietStart(quiet[0]);
                preference.setQuietEnd(quiet[1]);
            }
        }
        if (containsAnyText(query, "关闭通知", "关掉通知", "关闭推送")) {
            preference.setChannels("");
        }
        try {
            NotifyPreference saved = notificationService.savePreference(preference);
            auditLogService.record("notify.preference.update", "notify_preference", userId,
                    "智能体修改通知设置：" + saved.getChannels(), null);
            return result("通知设置已更新：渠道 " + (saved.getChannels() == null ? "未配置" : saved.getChannels())
                    + "，最低级别 " + saved.getMinSeverity() + "。", toMap(saved));
        } catch (IllegalArgumentException e) {
            return result(e.getMessage(), Map.of("updated", false));
        }
    }

    private Map<String, Object> bindCode(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long userId = UserContext.getUserId();
        if (userId == null || !familyElderService.isPrimary(userId, elderId)) {
            return result("只有主联系人可以查看绑定码，请让主联系人操作。",
                    Map.of("visible", false));
        }
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return result("未找到这位老人的信息。", Map.of("visible", false));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("elderName", elder.getName());
        data.put("bindCode", elder.getBindCode());
        return result("绑定码是 " + elder.getBindCode() + "，把它发给要加入共同照护的家属即可。", data);
    }

    private Map<String, Object> approveFamily(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long userId = UserContext.getUserId();
        Long target = longArg(args, "userId");
        if (userId == null || target == null || !familyElderService.approve(userId, elderId, target)) {
            return result("审批失败：只有主联系人可以确认，且申请需要处于待确认状态。",
                    Map.of("approved", false));
        }
        auditLogService.record("family.binding.approve", "elder", elderId,
                "智能体批准家属 " + target + " 的绑定申请", elderId);
        return result("已批准这位家属的绑定申请，对方现在可以查看老人数据。",
                Map.of("approved", true, "userId", target));
    }

    private Map<String, Object> rejectFamily(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long userId = UserContext.getUserId();
        Long target = longArg(args, "userId");
        if (userId == null || target == null || !familyElderService.reject(userId, elderId, target)) {
            return result("驳回失败：只有主联系人可以操作。", Map.of("rejected", false));
        }
        auditLogService.record("family.binding.reject", "elder", elderId,
                "智能体驳回家属 " + target + " 的绑定申请", elderId);
        return result("已驳回这位家属的绑定申请。", Map.of("rejected", true, "userId", target));
    }

    private Map<String, Object> removeFamilyMember(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long userId = UserContext.getUserId();
        Long target = longArg(args, "userId");
        if (userId == null || target == null || !familyElderService.removeMember(userId, elderId, target)) {
            return result("移除失败：只有主联系人可以移除其他成员。", Map.of("removed", false));
        }
        auditLogService.record("family.member.remove", "elder", elderId,
                "智能体移除家属 " + target, elderId);
        return result("已把这位家属移出家庭组。", Map.of("removed", true, "userId", target));
    }

    private Map<String, Object> transferPrimary(Map<String, Object> args) {
        Long elderId = elderId(args);
        Long userId = UserContext.getUserId();
        Long target = longArg(args, "userId");
        if (userId == null || target == null || !familyElderService.transferPrimary(userId, elderId, target)) {
            return result("转让失败：只有主联系人可以转让，且对方需为生效中的成员。",
                    Map.of("transferred", false));
        }
        auditLogService.record("family.primary.transfer", "elder", elderId,
                "智能体把主联系人转让给家属 " + target, elderId);
        return result("已把主联系人转让给这位家属。", Map.of("transferred", true, "userId", target));
    }

    private Map<String, Object> familyOverview(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        Map<String, Object> overview = familyCareService.overview(UserContext.getUserId(), elderId);
        if (overview == null) {
            return result("没有找到这位老人的家庭协作信息。", Map.of("found", false));
        }
        int limit = clamp(intArg(args, "noteLimit"), 1, 20, 5);
        List<Map<String, Object>> notes = mapList(overview.get("notes"));
        if (notes.size() > limit) {
            notes = notes.subList(0, limit);
        }
        List<Map<String, Object>> members = mapList(overview.get("members"));
        List<Map<String, Object>> pending = mapList(overview.get("pending"));
        Map<String, Object> checkin = overview.get("lastCheckin") instanceof Map<?, ?> raw
                ? castMap(raw) : null;
        Map<String, Object> data = new LinkedHashMap<>(overview);
        data.put("notes", notes);
        String summary = "共同照护成员 " + members.size() + " 人"
                + (pending.isEmpty() ? "，没有待确认的绑定申请" : "，有 " + pending.size() + " 条待确认申请")
                + (checkin == null ? "；暂无报平安记录" : "；最近一次报平安：" + checkin.get("moodText"))
                + (notes.isEmpty() ? "；暂无交班备注。" : "；最近交班：" + notes.get(0).get("content"));
        return result(summary, data);
    }

    private Map<String, Object> pendingBindings(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        if (!familyElderService.isPrimary(UserContext.getUserId(), elderId)) {
            return result("只有主联系人可以查看待确认的绑定申请。",
                    Map.of("count", 0, "pending", List.of()));
        }
        List<Map<String, Object>> pending = familyElderService.pendingViews(elderId);
        String summary = pending.isEmpty() ? "当前没有待确认的家属绑定申请。"
                : "有 " + pending.size() + " 条待确认申请："
                + pending.stream().map(item -> String.valueOf(item.get("nickname")))
                .limit(5).collect(Collectors.joining("、")) + "。";
        return result(summary, Map.of("count", pending.size(), "pending", pending));
    }

    private Map<String, Object> familyMessages(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        int limit = clamp(intArg(args, "limit"), 1, 20, 10);
        List<ElderFamilyMessage> list = elderFamilyMessageService.list(
                Wrappers.<ElderFamilyMessage>lambdaQuery()
                        .eq(ElderFamilyMessage::getElderId, elderId)
                        .orderByDesc(ElderFamilyMessage::getCreatedAt)
                        .last("LIMIT " + limit));
        List<Map<String, Object>> items = new ArrayList<>();
        for (ElderFamilyMessage message : list) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", message.getId());
            item.put("content", message.getContent());
            item.put("read", Integer.valueOf(1).equals(message.getReadFlag()));
            item.put("createdAt", message.getCreatedAt() == null ? null
                    : message.getCreatedAt().format(TIME_FORMATTER));
            items.add(item);
        }
        String summary = items.isEmpty() ? "还没有给老人留过言。"
                : "最近 " + items.size() + " 条留言，最新一条：" + items.get(0).get("content");
        return result(summary, Map.of("count", items.size(), "items", items));
    }

    private Map<String, Object> notifyRoutes(Map<String, Object> args) {
        List<NotifyRoute> routes = notifyRouteService.listForUser(UserContext.getUserId());
        List<Map<String, Object>> items = new ArrayList<>();
        for (NotifyRoute route : routes) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", route.getId());
            item.put("name", route.getName());
            item.put("enabled", Integer.valueOf(1).equals(route.getEnabled()));
            item.put("priority", route.getPriority());
            item.put("eventTypes", route.getEventTypes());
            item.put("minSeverity", route.getMinSeverity());
            item.put("keywords", route.getKeywords());
            item.put("channels", route.getChannels());
            item.put("quietPolicy", route.getQuietPolicy());
            item.put("minIntervalMinutes", route.getMinIntervalMinutes());
            items.add(item);
        }
        String summary = items.isEmpty() ? "当前还没有通知路由规则。"
                : "当前有 " + items.size() + " 条通知路由，"
                + items.stream().filter(item -> Boolean.TRUE.equals(item.get("enabled"))).count()
                + " 条已启用。";
        return result(summary, Map.of("count", items.size(), "items", items));
    }

    private Map<String, Object> notifyDiagnose(Map<String, Object> args) {
        Map<String, Object> data = notificationService.diagnose(UserContext.getUserId());
        String summary = "近 7 天共 " + data.get("sampleSize") + " 条通知记录：成功 "
                + data.get("sent") + " 条、失败 " + data.get("failed")
                + " 条、免打扰暂存 " + data.get("quietPending") + " 条、被规则拦截 "
                + data.get("blocked") + " 条、未命中路由 " + data.get("unmatched") + " 条。";
        return result(summary, data);
    }

    private Map<String, Object> bindElder(Map<String, Object> args) {
        String code = textArg(args, "bindCode");
        if (code.isBlank()) {
            throw new IllegalArgumentException("请提供老人端出示的绑定码");
        }
        String relation = textArg(args, "relation");
        var outcome = familyElderService.bindByCode(UserContext.getUserId(), code,
                relation.isBlank() ? "家属" : relation);
        if ("INVALID".equals(outcome.status())) {
            throw new IllegalArgumentException(outcome.message());
        }
        auditLogService.record("family.bind." + outcome.status().toLowerCase(),
                "elder", outcome.elderId(), "智能体凭绑定码申请加入：" + outcome.message(),
                outcome.elderId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", outcome.status());
        data.put("elderId", outcome.elderId());
        data.put("elderName", outcome.elderName());
        return result(outcome.message(), data);
    }

    private Map<String, Object> requestUnbindElder(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        if (!familyElderService.requestUnbind(UserContext.getUserId(), elderId)) {
            throw new IllegalArgumentException("无法解绑：主联系人需要先把主联系人转给其他成员");
        }
        auditLogService.record("family.unbind.request", "elder", elderId,
                "智能体提交解绑申请，进入 24 小时冷静期", elderId);
        return result("已提交解绑申请，进入 24 小时冷静期，期间可以撤销。",
                Map.of("elderId", elderId, "coolDownHours", 24));
    }

    private Map<String, Object> cancelUnbindElder(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        if (!familyElderService.cancelUnbind(UserContext.getUserId(), elderId)) {
            throw new IllegalArgumentException("当前没有可撤销的解绑申请");
        }
        auditLogService.record("family.unbind.cancel", "elder", elderId,
                "智能体撤销了解绑申请", elderId);
        return result("已撤销解绑申请，绑定关系恢复正常。", Map.of("elderId", elderId));
    }

    private Map<String, Object> updateFamilyMember(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        Long target = longArg(args, "userId");
        if (target == null) {
            target = resolveMember(elderId, textArg(args, "member"));
        }
        if (target == null) {
            throw new IllegalArgumentException("请说明要调整哪位家庭成员");
        }
        String role = switch (textArg(args, "role")) {
            case "viewer", "只读", "只读成员" -> "viewer";
            case "member", "可写", "可编辑", "家属" -> "member";
            default -> null;
        };
        Integer priority = intArg(args, "priority");
        Boolean onDuty = args.containsKey("onDuty") ? boolArg(args, "onDuty") : null;
        if (role == null && priority == null && onDuty == null) {
            throw new IllegalArgumentException("请说明要调整角色、优先级还是值班状态");
        }
        if (!familyElderService.updateMember(UserContext.getUserId(), elderId, target,
                role, priority, onDuty)) {
            throw new IllegalArgumentException("设置失败：只有主联系人可以调整成员");
        }
        auditLogService.record("family.member.update", "elder", elderId,
                "智能体调整成员 " + target + " 的角色/优先级/值班", elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("userId", target);
        data.put("role", role);
        data.put("priority", priority);
        data.put("onDuty", onDuty);
        return result("已更新这位家属的家庭协作设置。", data);
    }

    /** 修改老人档案：只更新显式传入的字段，并支持顺带调整紧急联系人优先级 */
    private Map<String, Object> updateElderProfile(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        requireWritable(elderId);
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            throw new IllegalArgumentException("老人档案不存在");
        }
        Elder update = new Elder();
        update.setId(elderId);
        Map<String, Object> changed = new LinkedHashMap<>();
        boolean profileChanged = false;
        String query = textArg(args, "query");

        String phone = textArg(args, "phone");
        if (phone.isBlank() && !query.isBlank()) {
            phone = extract(PHONE_PATTERN, query, 1);
        }
        if (!phone.isBlank()) {
            if (!phone.matches("[+\\-0-9]{6,20}")) {
                throw new IllegalArgumentException("联系电话格式不正确，请输入 6~20 位数字");
            }
            update.setPhone(phone);
            changed.put("phone", phone);
            profileChanged = true;
        }
        String address = textArg(args, "homeAddress");
        if (address.isBlank() && !query.isBlank()) {
            address = extract(ADDRESS_PATTERN, query, 1);
        }
        if (!address.isBlank()) {
            if (address.length() > 200) {
                throw new IllegalArgumentException("家庭住址不能超过 200 字");
            }
            update.setHomeAddress(address);
            changed.put("homeAddress", address);
            profileChanged = true;
        }
        BigDecimal lng = decimalArg(args, "homeLng");
        if (lng != null) {
            if (lng.abs().compareTo(BigDecimal.valueOf(180)) > 0) {
                throw new IllegalArgumentException("经度应在 -180~180 之间");
            }
            update.setHomeLng(lng);
            changed.put("homeLng", lng);
            profileChanged = true;
        }
        BigDecimal lat = decimalArg(args, "homeLat");
        if (lat != null) {
            if (lat.abs().compareTo(BigDecimal.valueOf(90)) > 0) {
                throw new IllegalArgumentException("纬度应在 -90~90 之间");
            }
            update.setHomeLat(lat);
            changed.put("homeLat", lat);
            profileChanged = true;
        }

        Integer priority = intArg(args, "contactPriority");
        if (priority == null && !query.isBlank() && query.contains("优先级")) {
            String raw = extract(PRIORITY_PATTERN, query, 1);
            priority = raw.isBlank() ? null : Integer.valueOf(raw);
        }
        Long contactUserId = null;
        if (priority != null) {
            if (priority < 1 || priority > 9) {
                throw new IllegalArgumentException("紧急联系人优先级取 1~9，1 最高");
            }
            contactUserId = longArg(args, "contactUserId");
            if (contactUserId == null) {
                contactUserId = resolveMember(elderId, textArg(args, "contactMember"));
            }
            if (contactUserId == null && !query.isBlank()) {
                contactUserId = memberInQuery(elderId, query);
            }
            if (contactUserId == null) {
                throw new IllegalArgumentException("请说明要把哪位家属设为紧急联系人");
            }
            if (!familyElderService.updateMember(UserContext.getUserId(), elderId,
                    contactUserId, null, priority, null)) {
                throw new IllegalArgumentException("设置失败：只有主联系人可以调整紧急联系人优先级");
            }
            changed.put("contactPriority", contactUserId + "→" + priority);
        }
        if (changed.isEmpty()) {
            throw new IllegalArgumentException("请说明要修改电话、住址还是紧急联系人");
        }
        if (profileChanged) {
            elderService.updateById(update);
        }
        auditLogService.record("elder.profile.update", "elder", elderId,
                "智能体修改老人档案：" + String.join("、", changed.keySet()), elderId);
        return result("已更新" + elder.getName() + "的档案信息。", changed);
    }

    private Map<String, Object> bindDevice(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        requireWritable(elderId);
        String deviceSn = textArg(args, "deviceSn");
        if (deviceSn.isBlank()) {
            deviceSn = extract(DEVICE_SN_PATTERN, textArg(args, "query"), 1);
        }
        if (deviceSn.isBlank()) {
            throw new IllegalArgumentException("请提供设备序列号，如 BOX-E1-001");
        }
        Map<String, Object> data = iotDeviceCommandService.bind(deviceSn, elderId);
        return result("设备 " + deviceSn + " " + data.get("message") + "。", data);
    }

    private Map<String, Object> unbindDevice(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        requireWritable(elderId);
        IotDevice device = resolveDevice(elderId, args);
        Map<String, Object> data = iotDeviceCommandService.unbind(device.getDeviceSn());
        return result("设备 " + device.getDeviceSn() + " " + data.get("message") + "。", data);
    }

    private Map<String, Object> restartDevice(Map<String, Object> args) {
        return deviceCommand(args, "restart");
    }

    private Map<String, Object> calibrateDevice(Map<String, Object> args) {
        return deviceCommand(args, "calibrate");
    }

    private Map<String, Object> deviceCommand(Map<String, Object> args, String command) {
        Long elderId = elderId(args);
        requireBound(elderId);
        requireWritable(elderId);
        IotDevice device = resolveDevice(elderId, args);
        Map<String, Object> data = iotDeviceCommandService.command(device.getDeviceSn(), command);
        return result("「" + device.getDeviceSn() + "」" + data.get("message") + "。", data);
    }

    /** 用药计划编排：药名缺失时从原话里按药名别名兜底识别 */
    private Map<String, Object> medicationSetupWorkflow(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        requireWritable(elderId);
        Map<String, Object> effective = new LinkedHashMap<>(args == null ? Map.of() : args);
        String query = textArg(args, "query");
        String drug = textArg(args, "drug");
        // 模型偶尔把「加到用药」里的片段当成药名；不在药典里的值一律回退到原话识别
        if (!drug.isBlank() && !isKnownDrug(drug)) {
            drug = "";
        }
        if (drug.isBlank()) {
            drug = detectDrug(query);
        }
        if (drug.isBlank()) {
            throw new IllegalArgumentException("请说明要编排哪种药，例如「阿司匹林 08:00 和 20:00」");
        }
        effective.put("drug", drug);
        if (textArg(args, "time").isBlank() && !query.isBlank()) {
            String times = extractTimes(query);
            if (!times.isBlank()) {
                effective.put("time", times);
            }
        }
        if (textArg(args, "days").isBlank() && !query.isBlank()) {
            String days = extract(DAYS_PATTERN, query, 1);
            if (!days.isBlank()) {
                effective.put("days", days);
            }
        }
        Map<String, Object> data = workflowService.medicationSetup(elderId, effective);
        return result(String.valueOf(data.get("message")), data);
    }

    /** 从原话里抽「8点」「08:00」「晚上8点」这类时间，统一成 HH:mm,HH:mm */
    private String extractTimes(String query) {
        java.util.regex.Matcher matcher = CLOCK_PATTERN.matcher(query);
        List<String> times = new ArrayList<>();
        while (matcher.find()) {
            int hour = Integer.parseInt(matcher.group(1));
            int minute = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
            if (hour <= 23 && minute <= 59) {
                times.add(String.format("%02d:%02d", hour, minute));
            }
        }
        return String.join(",", times);
    }

    private String detectDrug(String query) {
        if (query == null || query.isBlank()) {
            return "";
        }
        return com.example.ylysh.catalog.DrugCatalog.all().stream()
                .flatMap(drug -> drug.aliases().stream())
                .filter(alias -> alias != null && alias.length() >= 2 && query.contains(alias))
                .max(java.util.Comparator.comparingInt(String::length))
                .orElse("");
    }

    private boolean isKnownDrug(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String drug = value.trim();
        return com.example.ylysh.catalog.DrugCatalog.all().stream()
                .flatMap(item -> item.aliases().stream())
                .anyMatch(alias -> alias != null && alias.length() >= 2
                        && (alias.equals(drug) || drug.contains(alias)));
    }

    private IotDevice requireDeviceOfElder(Long elderId, String deviceSn) {
        if (deviceSn == null || deviceSn.isBlank()) {
            throw new IllegalArgumentException("请提供设备序列号");
        }
        IotDevice device = iotDeviceService.findBySn(deviceSn);
        if (device == null) {
            throw new IllegalArgumentException("设备不存在：" + deviceSn);
        }
        if (device.getElderId() == null || !device.getElderId().equals(elderId)) {
            throw new IllegalArgumentException("该设备不属于当前老人，请先在设备页绑定");
        }
        return device;
    }

    /** 设备定位：优先用显式序列号，其次从原话里抽，最后在该老人名下取第一台 */
    private IotDevice resolveDevice(Long elderId, Map<String, Object> args) {
        String deviceSn = textArg(args, "deviceSn");
        if (deviceSn.isBlank()) {
            deviceSn = extract(DEVICE_SN_PATTERN, textArg(args, "query"), 1);
        }
        if (deviceSn.isBlank()) {
            List<IotDevice> devices = iotDeviceService.listByElderIds(List.of(elderId));
            if (devices.isEmpty()) {
                throw new IllegalArgumentException("这位老人还没有绑定智能设备");
            }
            return devices.get(0);
        }
        return requireDeviceOfElder(elderId, deviceSn);
    }

    /** 原话里出现某位家属昵称时，返回其 userId */
    private Long memberInQuery(Long elderId, String query) {
        for (Map<String, Object> member : familyElderService.memberViews(elderId)) {
            String nickname = String.valueOf(member.get("nickname"));
            Object raw = member.get("userId");
            if (nickname == null || "null".equals(nickname) || !(raw instanceof Number number)) {
                continue;
            }
            if (query.contains(nickname)) {
                return number.longValue();
            }
        }
        return null;
    }

    private String extract(java.util.regex.Pattern pattern, String text, int group) {
        if (text == null || text.isBlank()) {
            return "";
        }
        java.util.regex.Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(group).trim() : "";
    }

    private void requireWritable(Long elderId) {
        Long userId = UserContext.getUserId();
        if (userId == null || !familyElderService.canWrite(userId, elderId)) {
            throw new IllegalArgumentException("只读成员不能执行该操作，请联系主联系人");
        }
    }

    private BigDecimal decimalArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 不是有效数字");
        }
    }

    private Map<String, Object> addCareNote(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        String content = messageContent(args, "交班", "交接班");
        if (content.isBlank()) {
            throw new IllegalArgumentException("请说明要交接的内容");
        }
        String type = textArg(args, "type");
        if (!familyCareService.addNote(UserContext.getUserId(), elderId, content,
                type.isBlank() ? null : type)) {
            throw new IllegalArgumentException("交班备注保存失败：只读成员不能新增交班备注");
        }
        auditLogService.record("family.care.note", "elder", elderId,
                "智能体新增交班备注", elderId);
        return result("已新增一条交班备注，其他家属可以在家庭协作页看到。",
                Map.of("elderId", elderId, "content", content));
    }

    private Map<String, Object> leaveFamilyMessage(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        String content = messageContent(args, "留言", "捎句话", "带句话", "留句话");
        if (content.isBlank()) {
            throw new IllegalArgumentException("请说明要留言的内容");
        }
        ElderFamilyMessage message = new ElderFamilyMessage();
        message.setElderId(elderId);
        message.setFamilyUserId(UserContext.getUserId());
        message.setContent(content.length() > 300 ? content.substring(0, 300) : content);
        message.setReadFlag(0);
        message.setCreatedAt(LocalDateTime.now());
        elderFamilyMessageService.save(message);
        auditLogService.record("family.message.create", "elder_family_message", message.getId(),
                "智能体给老人留言：" + message.getContent(), elderId);
        return result("已给老人留言，老人端数字护士会在合适时机读给她听。",
                Map.of("messageId", message.getId(), "content", message.getContent()));
    }

    private Map<String, Object> testNotify(Map<String, Object> args) {
        List<Map<String, Object>> results = notificationService.test(UserContext.getUserId());
        long ok = results.stream().filter(item -> Boolean.TRUE.equals(item.get("ok"))).count();
        String summary = ok > 0
                ? "测试通知已发送成功（" + ok + "/" + results.size() + " 个通道）。"
                : "测试通知发送失败：" + results.stream()
                .map(item -> item.get("channel") + " " + item.get("reason"))
                .collect(Collectors.joining("；"));
        return result(summary, Map.of("results", results));
    }

    private Map<String, Object> saveNotifyRoute(Map<String, Object> args) {
        NotifyRoute route = new NotifyRoute();
        route.setId(longArg(args, "id"));
        route.setName(textArg(args, "name"));
        route.setEnabled(args.containsKey("enabled") ? (boolArg(args, "enabled") ? 1 : 0) : 1);
        route.setPriority(intArg(args, "priority"));
        route.setEventTypes(nullIfBlank(textArg(args, "eventTypes")));
        route.setMinSeverity(nullIfBlank(textArg(args, "minSeverity")));
        route.setKeywords(nullIfBlank(textArg(args, "keywords")));
        route.setChannels(nullIfBlank(textArg(args, "channels")));
        route.setQuietPolicy(nullIfBlank(textArg(args, "quietPolicy")));
        route.setMinIntervalMinutes(intArg(args, "minIntervalMinutes"));
        route.setDescription(nullIfBlank(textArg(args, "description")));
        NotifyRoute saved = notifyRouteService.save(UserContext.getUserId(), route);
        return result("通知路由「" + saved.getName() + "」已保存。",
                Map.of("id", saved.getId(), "name", saved.getName()));
    }

    private Map<String, Object> deleteNotifyRoute(Map<String, Object> args) {
        Long id = longArg(args, "routeId");
        if (id == null) {
            id = longArg(args, "id");
        }
        if (id == null) {
            throw new IllegalArgumentException("请说明要删除哪条通知路由");
        }
        notifyRouteService.delete(UserContext.getUserId(), id);
        return result("已删除这条通知路由。", Map.of("deleted", true, "id", id));
    }

    private Map<String, Object> materializeDose(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        int days = clamp(intArg(args, "days"), 1, 30, 7);
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId);
        int created = doseTaskService.materializeForElder(elderId, plans, days);
        return result("已为未来 " + days + " 天补齐应服剂次，共新增 " + created + " 条。",
                Map.of("days", days, "created", created));
    }

    private Map<String, Object> automationList(Map<String, Object> args) {
        List<AgentAutomation> rules = agentAutomationService.list(UserContext.getUserId());
        List<Map<String, Object>> items = new ArrayList<>();
        for (AgentAutomation rule : rules) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", rule.getId());
            item.put("name", rule.getName());
            item.put("triggerType", rule.getTriggerType());
            item.put("dayOfWeek", rule.getDayOfWeek());
            item.put("timeOfDay", rule.getTimeOfDay());
            item.put("conditionDays", rule.getConditionDays());
            item.put("actionTool", rule.getActionTool());
            item.put("enabled", Integer.valueOf(1).equals(rule.getEnabled()));
            item.put("lastRunAt", rule.getLastRunAt() == null ? null
                    : rule.getLastRunAt().format(TIME_FORMATTER));
            item.put("lastResult", rule.getLastResult());
            item.put("description", agentAutomationService.describe(rule));
            items.add(item);
        }
        String summary = items.isEmpty() ? "当前还没有配置智能体自动任务。"
                : "当前有 " + items.size() + " 条自动任务，"
                + items.stream().filter(item -> Boolean.TRUE.equals(item.get("enabled"))).count()
                + " 条已启用。";
        return result(summary, Map.of("count", items.size(), "items", items));
    }

    private Map<String, Object> createAutomation(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        String query = textArg(args, "query");
        String trigger = textArg(args, "triggerType");
        if (trigger.isBlank()) {
            trigger = detectTrigger(query);
        }
        Integer dayOfWeek = intArg(args, "dayOfWeek");
        if (dayOfWeek == null) {
            dayOfWeek = parseWeekday(query);
        }
        String time = textArg(args, "timeOfDay");
        if (time.isBlank()) {
            LocalTime parsed = AgentToolRegistry.parseClock(query);
            time = parsed == null ? "08:00" : parsed.toString();
        }
        Integer conditionDays = intArg(args, "conditionDays");
        if (conditionDays == null) {
            conditionDays = parseConditionDays(query);
        }
        String actionTool = textArg(args, "actionTool");
        if (actionTool.isBlank()) {
            actionTool = detectAutomationAction(query);
        }
        String content = textArg(args, "content");
        if (content.isBlank()) {
            content = query;
        }
        Map<String, Object> actionParams = new LinkedHashMap<>();
        switch (actionTool) {
            case "reminder.send" -> {
                actionParams.put("message", content);
                String drug = guessDrug(elderId, content);
                if (!drug.isBlank()) {
                    actionParams.put("drug", drug);
                }
            }
            case "family.notify" -> {
                actionParams.put("message", content);
                actionParams.put("severity", "info");
            }
            default -> {
                actionParams.put("title", content);
                actionParams.put("category", AgentToolRegistry.categoryOf(content));
            }
        }
        String name = textArg(args, "name");
        if (name.isBlank()) {
            name = query.length() > 40 ? query.substring(0, 40) : query;
        }
        AgentAutomation saved = agentAutomationService.create(UserContext.getUserId(), elderId,
                name, trigger, dayOfWeek, time, conditionDays, actionTool, actionParams);
        auditLogService.record("agent.automation.create", "agent_automation", saved.getId(),
                "创建自动化规则：" + agentAutomationService.describe(saved), elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", saved.getId());
        data.put("name", saved.getName());
        data.put("description", agentAutomationService.describe(saved));
        return result("已创建自动任务：「" + saved.getName() + "」，"
                + agentAutomationService.describe(saved) + "。", data);
    }

    private Map<String, Object> deleteAutomation(Map<String, Object> args) {
        Long id = longArg(args, "automationId");
        if (id == null) {
            id = longArg(args, "id");
        }
        if (id == null) {
            id = resolveAutomationId(textArg(args, "query"));
        }
        if (id == null) {
            throw new IllegalArgumentException("请说明要删除哪条自动任务，或先让我列出自动任务");
        }
        if (!agentAutomationService.delete(UserContext.getUserId(), id)) {
            throw new IllegalArgumentException("自动任务不存在或无权删除");
        }
        return result("已删除这条自动任务。", Map.of("deleted", true, "id", id));
    }

    private Map<String, Object> toggleAutomation(Map<String, Object> args) {
        Long id = longArg(args, "automationId");
        if (id == null) {
            id = longArg(args, "id");
        }
        if (id == null) {
            id = resolveAutomationId(textArg(args, "query"));
        }
        if (id == null) {
            throw new IllegalArgumentException("请说明要启停哪条自动任务，或先让我列出自动任务");
        }
        String query = textArg(args, "query");
        boolean enabled = args.containsKey("enabled") ? boolArg(args, "enabled")
                : !containsAnyText(query, "暂停", "关闭", "停用", "不要");
        AgentAutomation updated = agentAutomationService.toggle(UserContext.getUserId(), id, enabled);
        if (updated == null) {
            throw new IllegalArgumentException("自动任务不存在或无权修改");
        }
        return result(enabled ? "已启用这条自动任务。" : "已暂停这条自动任务，规则仍然保留。",
                Map.of("id", id, "enabled", enabled));
    }

    /** 「第一条 / 最近那条 / 自动任务 3」都能落到具体规则；再不行就返回 null 让用户说清楚 */
    private Long resolveAutomationId(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?:自动任务|规则|第)\\s*(\\d{1,18})").matcher(query);
        if (matcher.find()) {
            return Long.valueOf(matcher.group(1));
        }
        List<AgentAutomation> rules = agentAutomationService.list(UserContext.getUserId());
        if (rules.isEmpty()) {
            return null;
        }
        if (containsAnyText(query, "第一条", "第一个", "最近", "这条", "这个")) {
            return rules.get(0).getId();
        }
        return null;
    }

    private String detectTrigger(String query) {
        String text = query == null ? "" : query;
        if (containsAnyText(text, "每周", "每星期", "每礼拜", "周一到周五")) {
            return AgentAutomation.TRIGGER_WEEKLY;
        }
        if (text.contains("连续") && containsAnyText(text, "漏服", "漏吃", "没吃药", "忘吃药")) {
            return AgentAutomation.TRIGGER_MISSED;
        }
        return AgentAutomation.TRIGGER_DAILY;
    }

    private String detectAutomationAction(String query) {
        String text = query == null ? "" : query;
        if (containsAnyText(text, "通知家属", "告诉家属", "通知家人", "告诉家人")) {
            return "family.notify";
        }
        if (containsAnyText(text, "提醒她吃", "提醒他吃", "提醒老人吃", "催她吃", "催他吃",
                "提醒吃药", "提醒服药")) {
            return "reminder.send";
        }
        return "task.create";
    }

    private Integer parseWeekday(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        String[] names = {"一", "二", "三", "四", "五", "六", "日"};
        for (int i = 0; i < names.length; i++) {
            if (query.contains("周" + names[i]) || query.contains("星期" + names[i])
                    || query.contains("礼拜" + names[i])) {
                return i + 1;
            }
        }
        if (query.contains("周末")) {
            return 6;
        }
        return null;
    }

    private Integer parseConditionDays(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("连续\\s*([一二两三四五六七八九十\\d]+)\\s*天").matcher(query);
        if (!matcher.find()) {
            return null;
        }
        String raw = matcher.group(1);
        return switch (raw) {
            case "一" -> 1;
            case "两", "二" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            default -> {
                try {
                    yield Integer.parseInt(raw);
                } catch (NumberFormatException ignored) {
                    yield 2;
                }
            }
        };
    }

    private Map<String, Object> prepareVisit(Map<String, Object> args) {
        Long elderId = elderId(args);
        requireBound(elderId);
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return result("未找到这位老人的信息。", Map.of("prepared", false));
        }
        LocalDate visitDate = parseDate(textArg(args, "date"));
        if (visitDate == null) {
            visitDate = parseDate(textArg(args, "query"));
        }
        if (visitDate == null) {
            visitDate = LocalDate.now().plusDays(1);
        }
        String hospital = trim(textArg(args, "hospital"), 120);
        String department = trim(textArg(args, "department"), 64);
        String purpose = trim(textArg(args, "purpose"), 200);
        Long userId = UserContext.getUserId();
        long operator = userId == null ? 0L : userId;

        LocalDateTime prepAt = visitDate.minusDays(1).atTime(20, 0);
        List<Long> taskIds = new ArrayList<>();
        taskIds.add(careTaskService.create(elderId, operator, "准备就医资料与随身包",
                AgentCareTask.CATEGORY_VISIT, prepAt, "agent.visitPrep").task().getId());
        taskIds.add(careTaskService.create(elderId, operator, "核对在服药物并分装",
                AgentCareTask.CATEGORY_MEDICATION, prepAt.plusMinutes(30), "agent.visitPrep").task().getId());
        taskIds.add(careTaskService.create(elderId, operator, "出门前带好医保卡与病历",
                AgentCareTask.CATEGORY_VISIT, visitDate.atTime(8, 0), "agent.visitPrep").task().getId());

        Map<String, Object> pack = travelPackService.build(elder);
        @SuppressWarnings("unchecked")
        Map<String, Object> clinical = (Map<String, Object>) pack.get("clinical");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> plans = (List<Map<String, Object>>) pack.get("plans");
        String content = "就医准备：" + visitDate
                + (hospital == null ? "" : "，" + hospital)
                + (department == null ? "" : " " + department)
                + "；在服 " + plans.size() + " 种药"
                + (Boolean.TRUE.equals(clinical.get("recorded"))
                && clinical.get("allergies") != null ? "，过敏史：" + clinical.get("allergies") : "")
                + "。已生成 3 条待办，出门前记得带医保卡与病历。";
        notificationService.notifyElderFamily(elderId, NotificationService.SEVERITY_WARNING,
                "visit-prep:" + elderId + ":" + visitDate, "复诊准备提醒", content);
        auditLogService.record("agent.visit.prepare", "elder", elderId,
                "智能体编排就医准备：" + visitDate + "，" + hospital, elderId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("prepared", true);
        data.put("date", visitDate.toString());
        data.put("taskIds", taskIds);
        data.put("travelPack", pack);
        return result("已为 " + visitDate + " 的就诊排好 3 件事：提前一天准备资料与随身包、"
                + "核对并分装药物、当天出门带齐医保卡与病历；同时已通知其他家属。"
                + "随身包已含在服 " + plans.size() + " 种药与最新体征。", data);
    }

    // ---------------- 工具与结果组装 ----------------

    private DoseTask findTask(Long taskId, Long elderId) {
        return doseTaskService.listBetween(elderId, LocalDate.now().minusDays(30), LocalDate.now().plusDays(1))
                .stream().filter(item -> item.getId().equals(taskId)).findFirst().orElse(null);
    }

    private Map<String, Object> doseView(DoseTask task) {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("id", task.getId());
        one.put("date", task.getDueDate() == null ? null : task.getDueDate().toString());
        one.put("time", task.getDueTime() == null ? null : task.getDueTime().format(DOSE_TIME));
        one.put("medicine", task.getMedicineName());
        one.put("dosage", task.getDosage());
        one.put("status", task.getStatus());
        one.put("statusText", DoseTaskService.statusText(task.getStatus()));
        return one;
    }

    private Map<String, Object> followupView(ElderFollowUp item) {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("id", item.getId());
        one.put("visitDate", item.getVisitDate() == null ? null : item.getVisitDate().toString());
        one.put("visitTime", item.getVisitTime());
        one.put("hospital", item.getHospital());
        one.put("department", item.getDepartment());
        one.put("doctor", item.getDoctor());
        one.put("purpose", item.getPurpose());
        one.put("status", item.getStatus());
        one.put("statusText", ElderFollowUp.STATUS_DONE.equals(item.getStatus()) ? "已完成"
                : ElderFollowUp.STATUS_CANCELLED.equals(item.getStatus()) ? "已取消" : "待复诊");
        one.put("countdown", followupCountdown(item));
        one.put("medicationSnapshot", item.getMedicationSnapshot());
        return one;
    }

    private String followupCountdown(ElderFollowUp item) {
        if (item.getVisitDate() == null) {
            return "";
        }
        long days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), item.getVisitDate());
        if (days < 0) {
            return "已过 " + Math.abs(days) + " 天";
        }
        if (days == 0) {
            return "今天复诊";
        }
        if (days == 1) {
            return "明天复诊";
        }
        return "还有 " + days + " 天";
    }

    private Map<String, Object> todayOf(Map<String, Object> board) {
        Object items = board.get("items");
        if (!(items instanceof List<?> list)) {
            return null;
        }
        String today = LocalDate.now().toString();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map && today.equals(String.valueOf(map.get("date")))) {
                @SuppressWarnings("unchecked")
                Map<String, Object> todayMap = (Map<String, Object>) map;
                return todayMap;
            }
        }
        return null;
    }

    private String snapshotOf(Long elderId) {
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> Integer.valueOf(1).equals(plan.getStatus()))
                .sorted(Comparator.comparing(MedicationPlan::getRemindTime,
                        Comparator.nullsLast(Comparator.<LocalTime>naturalOrder())))
                .toList();
        if (plans.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (MedicationPlan plan : plans) {
            String time = plan.getRemindTime() == null ? "" : plan.getRemindTime().format(DOSE_TIME);
            String line = plan.getMedicineName()
                    + (plan.getDosage() == null ? "" : " " + plan.getDosage())
                    + (time.isEmpty() ? "" : "（" + time + "）");
            if (builder.length() + line.length() + 1 > 1000) {
                break;
            }
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(line);
        }
        return builder.length() == 0 ? null : builder.toString();
    }

    private String elderName(Long elderId) {
        Elder elder = elderService.getById(elderId);
        return elder == null ? "老人" : elder.getName();
    }

    /**
     * 从一句话里认出药名：优先匹配这位老人已在服的计划，其次用药品目录的通用名兜底。
     * 家属很少说完整商品名，"提醒她吃二甲双胍"里的二甲双胍需要能被认出来。
     */
    private String guessDrug(Long elderId, String query) {
        if (query == null || query.isBlank()) {
            return "";
        }
        String hit = medicationPlanService.listByElderId(elderId).stream()
                .map(MedicationPlan::getMedicineName)
                .filter(name -> name != null && !name.isBlank() && query.contains(name))
                .findFirst().orElse(null);
        if (hit != null) {
            return hit;
        }
        Object parsed = AgentToolRegistry.parseNewPlan(query).get("drug");
        if (parsed != null && !String.valueOf(parsed).isBlank()) {
            return String.valueOf(parsed).trim();
        }
        return com.example.ylysh.catalog.DrugCatalog.resolve(query)
                .map(com.example.ylysh.catalog.DrugCatalog.Drug::ingredient)
                .orElse("");
    }

    private Integer statusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        return switch (status.toLowerCase()) {
            case "confirmed", "已确认" -> VoiceRecord.STATUS_CONFIRMED;
            case "pending", "待确认" -> VoiceRecord.STATUS_PENDING;
            case "alert", "需关注" -> VoiceRecord.STATUS_ALERT;
            case "missed", "漏服" -> null;
            default -> null;
        };
    }

    private String recordStatusText(int status) {
        return switch (status) {
            case 0 -> "等待老人确认";
            case 1 -> "语音转写中";
            case 2 -> "内容审核中";
            case VoiceRecord.STATUS_CONFIRMED -> "已按时服药";
            case 4 -> "处理失败";
            case VoiceRecord.STATUS_ALERT -> "需关注";
            case VoiceRecord.STATUS_SUSPECTED -> "疑似漏服";
            case VoiceRecord.STATUS_SEVERE -> "严重漏服";
            case VoiceRecord.STATUS_SKIPPED -> "老人主动跳过";
            default -> "待确认";
        };
    }

    /** "22点到7点" → ["22:00","07:00"] */
    private String[] parseQuietHours(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(\\d{1,2})\\s*(?:点|:)\\s*(\\d{0,2})?\\s*(?:到|至|-|~)\\s*(\\d{1,2})\\s*(?:点|:)?\\s*(\\d{0,2})?")
                .matcher(query);
        if (!matcher.find()) {
            return null;
        }
        int startHour = Integer.parseInt(matcher.group(1));
        int startMinute = matcher.group(2) == null || matcher.group(2).isBlank()
                ? 0 : Integer.parseInt(matcher.group(2));
        int endHour = Integer.parseInt(matcher.group(3));
        int endMinute = matcher.group(4) == null || matcher.group(4).isBlank()
                ? 0 : Integer.parseInt(matcher.group(4));
        if (startHour > 23 || endHour > 23 || startMinute > 59 || endMinute > 59) {
            return null;
        }
        return new String[]{String.format("%02d:%02d", startHour, startMinute),
                String.format("%02d:%02d", endHour, endMinute)};
    }

    /** 从"改成每次两片"这类话里抽剂量；"每天两次"是频次，不在这个方法的职责里 */
    private String parseDosage(String query) {
        if (query == null || query.isBlank()) {
            return "";
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("([一二两半\\d.]+)\\s*(片|粒|袋|支|毫升|ml|mg|g)").matcher(query);
        if (!matcher.find()) {
            return "";
        }
        String number = switch (matcher.group(1)) {
            case "半" -> "0.5";
            case "一" -> "1";
            case "两", "二" -> "2";
            case "三" -> "3";
            case "四" -> "4";
            default -> matcher.group(1);
        };
        String unit = matcher.group(2);
        if ("ml".equalsIgnoreCase(unit)) {
            unit = "毫升";
        }
        return number + unit;
    }

    private boolean containsAnyText(String text, String... keywords) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private LocalDate parseDate(String raw) {        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        LocalDate today = LocalDate.now();
        if ("今天".equals(text)) {
            return today;
        }
        if ("明天".equals(text)) {
            return today.plusDays(1);
        }
        if ("后天".equals(text)) {
            return today.plusDays(2);
        }
        if ("大后天".equals(text)) {
            return today.plusDays(3);
        }
        try {
            return LocalDate.parse(text);
        } catch (Exception ignored) {
            // 继续尝试中文月日
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("^(?:(\\d{4})年)?(\\d{1,2})月(\\d{1,2})[日号]?$").matcher(text);
        if (matcher.find()) {
            int year = matcher.group(1) == null ? today.getYear() : Integer.parseInt(matcher.group(1));
            LocalDate date = LocalDate.of(year, Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3)));
            if (matcher.group(1) == null && date.isBefore(today)) {
                date = date.plusYears(1);
            }
            return date;
        }
        return null;
    }

    private LocalTime parseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("^(\\d{1,2})[:：点](\\d{1,2})?分?$").matcher(text);
        if (!matcher.find()) {
            return null;
        }
        int hour = Integer.parseInt(matcher.group(1));
        int minute = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
        if (hour > 23 || minute > 59) {
            return null;
        }
        return LocalTime.of(hour, minute);
    }

    private Long elderId(Map<String, Object> args) {
        Object raw = args == null ? null : args.get("elderId");
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw != null && !String.valueOf(raw).isBlank()) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                // 落到统一提示
            }
        }
        throw new IllegalArgumentException("缺少老人ID，无法查询这位老人的数据");
    }

    private void requireBound(Long elderId) {
        Long userId = UserContext.getUserId();
        if (userId == null || !familyElderService.elderIdsOf(userId).contains(elderId)) {
            throw new IllegalArgumentException("只能操作已绑定老人的数据");
        }
    }

    /** 按昵称在家庭成员里定位 userId；完全匹配优先，其次包含匹配 */
    private Long resolveMember(Long elderId, String reference) {
        if (reference == null || reference.isBlank()) {
            return null;
        }
        String target = reference.trim();
        Long containsHit = null;
        for (Map<String, Object> member : familyElderService.memberViews(elderId)) {
            String nickname = String.valueOf(member.get("nickname"));
            if (nickname == null || "null".equals(nickname)) {
                continue;
            }
            Object raw = member.get("userId");
            if (!(raw instanceof Number number)) {
                continue;
            }
            if (nickname.equals(target)) {
                return number.longValue();
            }
            if (nickname.contains(target) || target.contains(nickname)) {
                containsHit = number.longValue();
            }
        }
        return containsHit;
    }

    private List<Map<String, Object>> mapList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                items.add(castMap(map));
            }
        }
        return items;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Map<?, ?> raw) {
        return (Map<String, Object>) raw;
    }

    private String nullIfBlank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 交班/留言内容：模型通道直接给 content，规则通道只有整句话。
     * 规则通道从命令词位置切一刀，避免把「帮我给奶奶留言：」也存进正文。
     */
    private String messageContent(Map<String, Object> args, String... keywords) {
        String content = textArg(args, "content");
        if (content.isBlank()) {
            content = textArg(args, "query");
        }
        if (content.isBlank()) {
            return "";
        }
        String text = content.trim();
        for (String keyword : keywords) {
            int index = text.indexOf(keyword);
            if (index < 0) {
                continue;
            }
            String tail = text.substring(index + keyword.length())
                    .replaceFirst("^[：:，,\\s]*(备注)?[：:，,\\s]*", "").trim();
            if (!tail.isBlank()) {
                return tail;
            }
            String head = text.substring(0, index)
                    .replaceFirst("[，,：:；;\\s]+$", "").trim();
            if (!head.isBlank()) {
                return head;
            }
        }
        return text;
    }

    private List<Integer> parseAnswers(Object raw) {
        if (raw instanceof List<?> list) {
            List<Integer> answers = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Number number) {
                    answers.add(number.intValue());
                } else {
                    try {
                        answers.add(Integer.parseInt(String.valueOf(item).trim()));
                    } catch (NumberFormatException ignored) {
                        answers.add(-1);
                    }
                }
            }
            return answers;
        }
        if (raw == null || String.valueOf(raw).isBlank()) {
            return List.of();
        }
        List<Integer> answers = new ArrayList<>();
        for (String part : String.valueOf(raw).split("[,，、\\s]+")) {
            try {
                answers.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                answers.add(-1);
            }
        }
        return answers;
    }

    private String caregiverLevelText(String level) {
        return switch (level == null ? "" : level) {
            case "mild" -> "轻度负担";
            case "moderate" -> "中度负担";
            case "high" -> "重度负担";
            default -> "负担较低";
        };
    }

    private List<String> splitLines(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.split("\\n"));
    }

    private Map<String, Object> toMap(NotifyPreference preference) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("channels", preference.getChannels());
        data.put("phone", preference.getPhone());
        data.put("quietStart", preference.getQuietStart());
        data.put("quietEnd", preference.getQuietEnd());
        data.put("minSeverity", preference.getMinSeverity());
        data.put("maxPerHour", preference.getMaxPerHour());
        return data;
    }

    private void applyIfPresent(Map<String, Object> args, String key,
                                java.util.function.Consumer<String> setter) {
        Object value = args == null ? null : args.get(key);
        if (value != null && !String.valueOf(value).isBlank()) {
            setter.accept(String.valueOf(value).trim());
        }
    }

    private Long longArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw != null && !String.valueOf(raw).isBlank()) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer intArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw != null && !String.valueOf(raw).isBlank()) {
            try {
                return Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private boolean boolArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw instanceof Boolean value) {
            return value;
        }
        return raw != null && ("true".equalsIgnoreCase(String.valueOf(raw))
                || "是".equals(String.valueOf(raw)) || "1".equals(String.valueOf(raw)));
    }

    private String textArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private int clamp(Integer value, int min, int max, int fallback) {
        if (value == null) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private String trim(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        return text.length() > max ? text.substring(0, max) : text;
    }

    @SafeVarargs
    private final Map<String, Object> params(Map.Entry<String, Map<String, Object>>... entries) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : entries) {
            properties.put(entry.getKey(), entry.getValue());
        }
        return properties;
    }

    private Map.Entry<String, Map<String, Object>> param(String name, String type, String description) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        schema.put("description", description);
        return Map.entry(name, schema);
    }

    private Map<String, Object> result(String summary, Map<String, Object> data) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("data", data == null ? Map.of() : data);
        return result;
    }
}
