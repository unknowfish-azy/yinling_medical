package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.EffectAnalysisService;
import com.example.ylysh.service.ElderRiskIndex;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.MedicationMetrics;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.RiskModelService;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.UpliftService;
import com.example.ylysh.service.VoiceRecordService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 管理端驾驶舱与质量治理的口径测试。
 * <p>
 * 这两页最容易出错的地方不是功能，而是数字：<br>
 * 1. 没有明确服药结果时，依从率必须缺省，不能变成 0%（等于替老人断言没吃药）；<br>
 * 2. 超时归因拆成多个维度后，各维度的超时数之和要等于总超时数，否则管理员按社区整改完，
 * 全区数字还是原地不动。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminControllerCockpitTest {

    @Mock
    private AdminUserService adminUserService;
    @Mock
    private CommunityUserService communityUserService;
    @Mock
    private ElderService elderService;
    @Mock
    private FamilyUserService familyUserService;
    @Mock
    private CommunityWorkOrderService communityWorkOrderService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private RiskModelService riskModelService;
    @Mock
    private EffectAnalysisService effectAnalysisService;
    @Mock
    private UpliftService upliftService;
    @Mock
    private RiskScoringService riskScoringService;
    @Mock
    private ElderRiskIndex elderRiskIndex;
    @Mock
    private VoiceRecordService voiceRecordService;
    @Mock
    private MedicationPlanService medicationPlanService;
    @Mock
    private DoseTaskService doseTaskService;
    @Mock
    private IotDeviceService iotDeviceService;
    @Mock
    private Flyway flyway;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private DataSource dataSource;
    @Mock
    private com.example.ylysh.security.token.TokenVersionProvider tokenVersionProvider;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        AdminController controller = new AdminController(
                adminUserService, communityUserService, elderService, familyUserService,
                communityWorkOrderService, auditLogService, riskModelService,
                effectAnalysisService, upliftService, riskScoringService, elderRiskIndex,
                voiceRecordService, medicationPlanService, doseTaskService,
                iotDeviceService, flyway, jdbcTemplate, dataSource, tokenVersionProvider);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        when(elderService.list()).thenReturn(List.of(elder(1L, "张秀兰"), elder(2L, "李国强")));
        when(voiceRecordService.list(any(Wrapper.class))).thenReturn(List.of());
        when(medicationPlanService.list(any(Wrapper.class))).thenReturn(List.of());
        when(iotDeviceService.list(any(Wrapper.class))).thenReturn(List.of());
        when(iotDeviceService.list()).thenReturn(List.of());
        when(communityUserService.list(any(Wrapper.class))).thenReturn(List.of());
        when(communityUserService.list()).thenReturn(List.of());
        // 三处页面都从这一份索引取风险分，所以这里只需保证索引给出的分数是一致的
        when(elderRiskIndex.byElderId()).thenAnswer(invocation -> {
            Map<Long, ElderRiskIndex.Row> map = new LinkedHashMap<>();
            for (Elder one : List.of(elder(1L, "张秀兰"), elder(2L, "李国强"))) {
                map.put(one.getId(), riskRow(one));
            }
            return map;
        });
        when(elderRiskIndex.rowOf(any(Elder.class)))
                .thenAnswer(invocation -> riskRow(invocation.getArgument(0)));
    }

    @Test
    @DisplayName("没有任何服药结果时，全区依从率缺省而不是 0%")
    void cockpitOmitsAdherenceWithoutEvidence() throws Exception {
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(List.of());
        // 应服 2 剂、一条结果都没有：这是"没收到确认"，不是"没吃药"
        when(doseTaskService.snapshotPerElder(anyList(), any(), any(), any(), any()))
                .thenReturn(snapshots(2, 0));

        mockMvc.perform(get("/api/admin/cockpit").param("days", "14"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.overview.elders").value(2))
                .andExpect(jsonPath("$.data.overview.adherenceAvailable").value(false))
                .andExpect(jsonPath("$.data.overview.adherence").doesNotExist())
                // 没有在办工单时超时率无从判断，不能给 0% 冒充"零超时"
                .andExpect(jsonPath("$.data.overview.overdueRate").doesNotExist());
    }

    @Test
    @DisplayName("有明确结果时按应服剂次算依从率，分档人数合计等于总人数")
    void cockpitComputesAdherenceAndBands() throws Exception {
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(List.of());
        // 两位老人各应服 2 剂、各确认 1 剂 → 50%
        when(doseTaskService.snapshotPerElder(anyList(), any(), any(), any(), any()))
                .thenReturn(snapshots(2, 1));

        mockMvc.perform(get("/api/admin/cockpit").param("days", "14"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.overview.adherence").value(50.0))
                .andExpect(jsonPath("$.data.overview.adherenceAvailable").value(true))
                // 80 分进"极高"、30 分进"中"，两档各 1 人，其余两档为 0
                .andExpect(jsonPath("$.data.riskBands.length()").value(4))
                .andExpect(jsonPath("$.data.riskBands[0].count").value(1))
                .andExpect(jsonPath("$.data.riskBands[1].count").value(0))
                .andExpect(jsonPath("$.data.riskBands[2].count").value(1))
                .andExpect(jsonPath("$.data.communities.length()").value(2))
                .andExpect(jsonPath("$.data.communities[0].community").value("朝阳社区"));
    }

    @Test
    @DisplayName("社区对比按工单数排序不炸；没有已接单工单时不报「平均响应 0 分钟」")
    void communityComparisonSortsWithoutCastAndOmitsEmptyResponse() throws Exception {
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/communities").param("days", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                // setValue 是 int，旧代码直接强转 Long 排序，两个社区必抛 ClassCastException
                .andExpect(jsonPath("$.data[0].orders").value(0))
                .andExpect(jsonPath("$.data[0].finishRate").doesNotExist())
                .andExpect(jsonPath("$.data[0].avgResponseMinutes").doesNotExist());
    }

    @Test
    @DisplayName("超时归因各维度之和等于总超时数，且未完成超时与逾期完成分开计数")
    void qualityAttributesOverdueConsistently() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        // 逾期 3 小时才完成 → 算超时（逾期完成）
        CommunityWorkOrder lateFinished = order(1L, "sos", "high", 2,
                now.minusHours(5), now.minusHours(3), now.minusHours(1));
        // 在办、SLA 还有 2 小时 → 不算超时
        CommunityWorkOrder onTime = order(1L, "missed", "medium", 1,
                now.minusHours(1), now.plusHours(2), null);
        // 在办、SLA 已过 4 小时 → 算超时（在办超时）
        CommunityWorkOrder openOverdue = order(2L, "missed", "medium", 3,
                now.minusHours(6), now.minusHours(4), null);
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(List.of(lateFinished, onTime, openOverdue));

        mockMvc.perform(get("/api/admin/quality").param("days", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.orders").value(3))
                .andExpect(jsonPath("$.data.summary.finished").value(1))
                .andExpect(jsonPath("$.data.summary.overdue").value(2))
                .andExpect(jsonPath("$.data.summary.openOverdue").value(1))
                .andExpect(jsonPath("$.data.summary.lateFinished").value(1))
                // 超时按社区拆分：幸福社区 1/1（100%）排在朝阳社区 1/2（50%）前面
                .andExpect(jsonPath("$.data.byCommunity[0].key").value("幸福社区"))
                .andExpect(jsonPath("$.data.byCommunity[0].overdue").value(1))
                .andExpect(jsonPath("$.data.byCommunity[1].overdue").value(1))
                // 来源维度：漏服 2 单里 1 单超时，呼救 1 单超时
                .andExpect(jsonPath("$.data.bySource[0].key").value("紧急呼救"))
                .andExpect(jsonPath("$.data.bySource[0].overdue").value(1))
                .andExpect(jsonPath("$.data.summary.overdue").value(2));
    }

    @Test
    @DisplayName("家属回访长期待确认时给出高优先级整改建议")
    void qualitySuggestsWhenConfirmBacklog() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        // 三单都已完成、都没做家属回访确认
        List<CommunityWorkOrder> orders = List.of(
                order(1L, "sos", "high", 2, now.minusHours(6), now.minusHours(3), now.minusHours(5)),
                order(1L, "missed", "medium", 2, now.minusHours(6), now.minusHours(3), now.minusHours(5)),
                order(2L, "device", "low", 2, now.minusHours(6), now.minusHours(3), now.minusHours(5)));
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(orders);

        mockMvc.perform(get("/api/admin/quality").param("days", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirm.pending").value(3))
                .andExpect(jsonPath("$.data.confirm.rate").value(0.0))
                .andExpect(jsonPath("$.data.suggestions[0].level").value("high"))
                .andExpect(jsonPath("$.data.suggestions[0].source").value("confirm"));
    }

    @Test
    @DisplayName("社区下钻返回该社区的老人名单，按风险分降序")
    void cockpitCommunityDrillsDown() throws Exception {
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(List.of());
        // 应服 0、结果 0：下钻页必须显示「暂无数据」而不是 0%
        when(doseTaskService.snapshotPerElder(anyList(), any(), any(), any(), any()))
                .thenReturn(snapshots(0, 0));

        mockMvc.perform(get("/api/admin/cockpit/community").param("name", "朝阳社区"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.community").value("朝阳社区"))
                .andExpect(jsonPath("$.data.elders.length()").value(1))
                .andExpect(jsonPath("$.data.elders[0].score").value(80))
                .andExpect(jsonPath("$.data.elders[0].adherenceAvailable").value(false));
    }

    @Test
    @DisplayName("资源配置把走访与工单折算成工时：社区管理员不计入走访人力，缺口社区排最前")
    void resourcePlanCountsOnlyFieldStaff() throws Exception {
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(List.of());
        when(communityUserService.list(any(Wrapper.class))).thenReturn(List.of(
                staff(1L, "陈网格", "grid", "朝阳社区"),
                staff(2L, "王医生", "doctor", "朝阳社区"),
                // 社区管理员是管理岗，不跑走访；算进来会把缺口算小
                staff(3L, "赵管理", "admin", "朝阳社区")));

        mockMvc.perform(get("/api/admin/resource-plan").param("days", "30"))
                .andExpect(status().isOk())
                // 两位老人各占一个社区，一缺一富余
                .andExpect(jsonPath("$.data.summary.communities").value(2))
                .andExpect(jsonPath("$.data.summary.staff").value(2))
                .andExpect(jsonPath("$.data.communities[0].community").value("幸福社区"))
                .andExpect(jsonPath("$.data.communities[0].gap").value(1))
                .andExpect(jsonPath("$.data.communities[0].tone").value("high"))
                .andExpect(jsonPath("$.data.communities[1].community").value("朝阳社区"))
                .andExpect(jsonPath("$.data.communities[1].staff").value(2))
                .andExpect(jsonPath("$.data.communities[1].gap").value(-1))
                // 富余社区留 1 人，出 1 人补缺口社区
                .andExpect(jsonPath("$.data.transfers.length()").value(1))
                .andExpect(jsonPath("$.data.transfers[0].from").value("朝阳社区"))
                .andExpect(jsonPath("$.data.transfers[0].to").value("幸福社区"))
                .andExpect(jsonPath("$.data.transfers[0].count").value(1))
                .andExpect(jsonPath("$.data.notes.length()").value(7));
    }

    @Test
    @DisplayName("窗口之前创建、至今未结的单子单独报「上期结转」，不被窗口藏起来")
    void qualityReportsCarriedOverOrders() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        // 45 天前创建、SLA 早过、到现在还挂着：窗口设 30 天也不能当它不存在
        CommunityWorkOrder stale = order(1L, "missed", "medium", 1,
                now.minusDays(45), now.minusDays(43), null);
        CommunityWorkOrder fresh = order(1L, "missed", "medium", 2,
                now.minusDays(2), now.minusDays(1), now.minusHours(20));
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(List.of(stale, fresh));

        mockMvc.perform(get("/api/admin/quality").param("days", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.carriedOver.open").value(1))
                .andExpect(jsonPath("$.data.carriedOver.overdue").value(1))
                .andExpect(jsonPath("$.data.carriedOver.oldestDays").value(45))
                .andExpect(jsonPath("$.data.suggestions[0].source").value("carriedOver"))
                .andExpect(jsonPath("$.data.suggestions[0].level").value("high"));
    }

    @Test
    @DisplayName("已超时并自动重派的单子算违约，但不算「此刻超时」")
    void qualitySeparatesRedispatchFromCurrentOverdue() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        // 超时后被巡检重派，拿到一个新时限（20 分钟后才到期）
        CommunityWorkOrder redispatched = order(1L, "missed", "medium", 3,
                now.minusHours(3), now.plusMinutes(20), null);
        // 真正此刻已经过期 10 分钟
        CommunityWorkOrder current = order(2L, "missed", "medium", 1,
                now.minusHours(6), now.minusMinutes(10), null);
        when(communityWorkOrderService.list(any(Wrapper.class)))
                .thenReturn(List.of(redispatched, current));

        mockMvc.perform(get("/api/admin/quality").param("days", "30"))
                .andExpect(status().isOk())
                // 违约合计 2：重派的单子不能因为换了新时限就从违约里消失
                .andExpect(jsonPath("$.data.summary.overdue").value(2))
                // 此刻超时只有 1 单，否则会报出"11 单超时"而社区端同一批单显示"临期"
                .andExpect(jsonPath("$.data.summary.openOverdue").value(1))
                .andExpect(jsonPath("$.data.summary.redispatched").value(1))
                .andExpect(jsonPath("$.data.summary.lateFinished").value(0));
    }

    @Test
    @DisplayName("质量趋势按创建周分桶：上周 3/5 超时、本周 0/5 超时，判为改善")
    void qualityTrendComparesWeeks() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        List<CommunityWorkOrder> orders = new ArrayList<>();
        // 上一周：20 单全部完成，其中 12 单晚于 SLA 完成（60%）
        for (int i = 0; i < 20; i++) {
            LocalDateTime create = now.minusDays(7 + i % 3);
            LocalDateTime deadline = create.plusDays(1);
            LocalDateTime finish = i < 12 ? deadline.plusHours(2) : deadline.minusHours(2);
            orders.add(order(1L, "missed", "medium", 2, create, deadline, finish));
        }
        // 本周：20 单全部完成且都在 SLA 之内
        for (int i = 0; i < 20; i++) {
            orders.add(order(1L, "missed", "medium", 2,
                    now.minusDays(i % 3), now.plusDays(1), now.minusMinutes(1)));
        }
        when(communityWorkOrderService.list(any(Wrapper.class))).thenReturn(orders);

        mockMvc.perform(get("/api/admin/quality/trend").param("weeks", "6"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.weeks").value(6))
                // 每周 20 单，样本够，按周一批
                .andExpect(jsonPath("$.data.bucketWeeks").value(1))
                .andExpect(jsonPath("$.data.buckets.length()").value(6))
                // 最近一批 20 单 0 超时，基线 20 单 12 超时（60%）
                .andExpect(jsonPath("$.data.verdict.level").value("improving"))
                .andExpect(jsonPath("$.data.verdict.overdueRateDelta").value(-60.0))
                .andExpect(jsonPath("$.data.notes.length()").value(4));
    }

    /**
     * 批量应服快照：两位老人各一份，口径与 DoseTaskService 一致。
     *
     * @param due       每人应服剂次
     * @param confirmed 每人已确认剂次
     */
    private Map<Long, MedicationMetrics.Snapshot> snapshots(int due, int confirmed) {
        MedicationMetrics.Snapshot one = new MedicationMetrics.Snapshot(
                confirmed, confirmed, 0, 0, 0, 0, 0, 0, due);
        Map<Long, MedicationMetrics.Snapshot> map = new LinkedHashMap<>();
        map.put(1L, one);
        map.put(2L, one);
        return map;
    }

    private com.example.ylysh.entity.CommunityUser staff(Long id, String realName, String role, String community) {
        com.example.ylysh.entity.CommunityUser user = new com.example.ylysh.entity.CommunityUser();
        user.setId(id);
        user.setRealName(realName);
        user.setRole(role);
        user.setCommunity(community);
        user.setStatus(1);
        return user;
    }

    private Elder elder(Long id, String name) {
        Elder elder = new Elder();
        elder.setId(id);
        elder.setName(name);
        elder.setAge(78);
        // 两位老人分属不同社区，社区分层与下钻才有东西可验
        elder.setCommunity(1L == id ? "朝阳社区" : "幸福社区");
        return elder;
    }

    /** 一号老人 80 分（极高风险），二号老人 30 分（中风险），用来验证分档与排序 */
    private long scoreOf(Long elderId) {
        return Long.valueOf(1L).equals(elderId) ? 80L : 30L;
    }

    /** 索引里的一行结论；分档阈值 60/40/20 与 RiskScoringService 保持一致 */
    private ElderRiskIndex.Row riskRow(Elder elder) {
        long score = scoreOf(elder.getId());
        Map<String, Object> risk = risk(score);
        int band = score >= 60 ? ElderRiskIndex.CRITICAL
                : score >= 40 ? ElderRiskIndex.HIGH
                : score >= 20 ? ElderRiskIndex.MEDIUM : ElderRiskIndex.LOW;
        return new ElderRiskIndex.Row(elder.getId(), elder.getName(), elder.getCommunity(),
                elder.getCommunity(), score, (String) risk.get("level"),
                (String) risk.get("levelColor"), band);
    }

    private Map<String, Object> risk(long score) {
        Map<String, Object> risk = new LinkedHashMap<>();
        risk.put("score", score);
        risk.put("level", score >= 60 ? "极高风险" : score >= 40 ? "高风险" : score >= 20 ? "中风险" : "低风险");
        risk.put("levelColor", score >= 60 ? "#dc2626" : "#d97706");
        return risk;
    }

    private CommunityWorkOrder order(Long elderId, String source, String riskLevel, int status,
                                     LocalDateTime createTime, LocalDateTime deadline,
                                     LocalDateTime finishTime) {
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setElderId(elderId);
        order.setElderName(1L == elderId ? "张秀兰" : "李国强");
        order.setSource(source);
        order.setRiskLevel(riskLevel);
        order.setStatus(status);
        order.setCreateTime(createTime);
        order.setDeadline(deadline);
        order.setFinishTime(finishTime);
        order.setAcceptTime(createTime.plusMinutes(4));
        order.setVisitRequired(0);
        return order;
    }
}
