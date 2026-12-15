package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.AdminBatchStatusRequest;
import com.example.ylysh.dto.request.AdminCreateStaffRequest;
import com.example.ylysh.dto.request.AdminOffboardRequest;
import com.example.ylysh.dto.request.AdminResetPasswordRequest;
import com.example.ylysh.dto.request.AdminUpdateStaffRequest;
import com.example.ylysh.dto.request.AdminUpdateStatusRequest;
import com.example.ylysh.entity.AuditLog;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.security.token.TokenVersionProvider;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.ElderRiskIndex;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EffectAnalysisService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.MedicationMetrics;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.QualityTrend;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.ResourcePlanner;
import com.example.ylysh.service.VoiceRecordService;
import com.example.ylysh.service.UpliftService;
import com.example.ylysh.service.RiskModelService;
import com.example.ylysh.ml.RiskModel;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 管理后台：系统概览、社区账号管理、全量审计查询。
 * <p>
 * 只做账号治理与只读观测，不直接修改老人用药数据；所有写操作都记录审计。
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    /** 老人档案缺社区时归到这一档：它在报表里必须可见，但不该被当成一个服务片区 */
    private static final String UNASSIGNED_COMMUNITY = "未分配社区";

    private final AdminUserService adminUserService;
    private final CommunityUserService communityUserService;
    private final ElderService elderService;
    private final FamilyUserService familyUserService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final AuditLogService auditLogService;
    private final RiskModelService riskModelService;
    private final EffectAnalysisService effectAnalysisService;
    private final UpliftService upliftService;
    private final RiskScoringService riskScoringService;
    /** 全量风险索引：驾驶舱、社区分层、资源配置共用，避免同一批老人被算三遍 */
    private final ElderRiskIndex elderRiskIndex;
    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final DoseTaskService doseTaskService;
    private final IotDeviceService iotDeviceService;
    private final Flyway flyway;
    private final JdbcTemplate jdbcTemplate;
    private final DataSource dataSource;
    private final TokenVersionProvider tokenVersionProvider;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /**
     * 管理后台概览：人员规模、今日工单、审计量与系统版本信息。
     */
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elders", elderService.count());
        data.put("families", familyUserService.count());
        data.put("staff", communityUserService.count(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getStatus, 1)));
        data.put("admins", adminUserService.count());
        data.put("ordersToday", communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .ge(CommunityWorkOrder::getCreateTime, todayStart)));
        data.put("ordersPending", communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getStatus, 0, 1)));
        data.put("audits7d", auditLogService.count(Wrappers.<AuditLog>lambdaQuery()
                .ge(AuditLog::getCreateTime, LocalDateTime.now().minusDays(7))));
        long slaOverdue = communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .ne(CommunityWorkOrder::getStatus, 2)
                .lt(CommunityWorkOrder::getDeadline, LocalDateTime.now()));
        data.put("slaOverdue", slaOverdue);
        data.put("disabledStaff", communityUserService.count(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getStatus, 0)));
        data.put("flywayVersion", flywayVersion());
        RiskModel model = riskModelService.current().orElse(null);
        data.put("modelVersion", model == null ? "未训练" : model.getVersion());
        data.put("modelAuc", model == null || model.getMetrics() == null ? null : model.getMetrics().getAuc());
        boolean dbOk = dbOk();
        data.put("dbOk", dbOk);

        List<Map<String, Object>> alerts = new ArrayList<>();
        if (!dbOk) {
            alerts.add(alert("danger", "数据库连接异常，请立即检查数据库与连接池"));
        }
        if (slaOverdue > 0) {
            alerts.add(alert("warning", slaOverdue + " 张工单已超过 SLA 时限仍未完成"));
        }
        if (model == null) {
            alerts.add(alert("warning", "用药风险模型尚未训练，AI 风险预测暂用规则基线"));
        }
        long staleStaff = communityUserService.count(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getStatus, 1)
                .isNull(CommunityUser::getLastLoginAt)
                .lt(CommunityUser::getCreatedAt, LocalDateTime.now().minusDays(7)));
        if (staleStaff > 0) {
            alerts.add(alert("info", staleStaff + " 个启用中的社区账号 7 天内从未登录"));
        }
        data.put("alerts", alerts);
        return Result.ok(data);
    }

    /**
     * 社区人员列表：可按社区、关键字、启用状态筛选。
     */
    @GetMapping("/staff")
    public Result<List<Map<String, Object>>> staff(@RequestParam(required = false) String community,
                                                   @RequestParam(required = false) String keyword,
                                                   @RequestParam(required = false) Integer status) {
        String communityKey = community == null ? "" : community.trim();
        String keywordKey = keyword == null ? "" : keyword.trim();
        List<CommunityUser> users = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                .eq(!communityKey.isEmpty(), CommunityUser::getCommunity, communityKey)
                .eq(status != null, CommunityUser::getStatus, status)
                .and(!keywordKey.isEmpty(), wrapper -> wrapper
                        .like(CommunityUser::getUsername, keywordKey)
                        .or().like(CommunityUser::getRealName, keywordKey))
                .orderByAsc(CommunityUser::getCommunity)
                .orderByAsc(CommunityUser::getId));
        return Result.ok(users.stream().map(this::staffVo).collect(Collectors.toList()));
    }

    /**
     * 新增社区人员账号，默认密码 Aa123456，首次登录后建议由本人修改。
     */
    @PostMapping("/staff")
    public Result<Map<String, Object>> createStaff(@Valid @RequestBody AdminCreateStaffRequest body) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        String realName = body.realName() == null ? "" : body.realName().trim();
        String role = body.role() == null ? "" : body.role().trim();
        String community = body.community() == null ? "" : body.community().trim();
        String phone = body.phone() == null ? "" : body.phone().trim();

        if (username.length() < 3) {
            return Result.fail("账号至少 3 个字符");
        }
        if (password.isEmpty()) {
            password = "Aa123456";
        }
        if (password.length() < 8) {
            return Result.fail("密码至少 8 位");
        }
        if (!"grid".equals(role) && !"doctor".equals(role)) {
            return Result.fail("角色只能是网格员或社区医生");
        }
        if (realName.isEmpty() || community.isEmpty()) {
            return Result.fail("请填写姓名和所属社区");
        }
        if (communityUserService.findByUsername(username) != null) {
            return Result.fail("该账号已存在");
        }

        CommunityUser user = new CommunityUser();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(password));
        user.setRealName(realName);
        user.setRole(role);
        user.setCommunity(community);
        user.setPhone(phone.isEmpty() ? null : phone);
        user.setStatus(1);
        try {
            communityUserService.save(user);
        } catch (DuplicateKeyException e) {
            return Result.fail("该账号已存在");
        }
        auditLogService.record("admin.staff.create", "community_user", user.getId(),
                "新增社区人员：" + realName + "（" + username + "，"
                        + ("doctor".equals(role) ? "社区医生" : "网格员") + "，" + community + "）");
        return Result.ok(staffVo(user));
    }

    /**
     * 编辑社区人员资料：账号不可改，可调整姓名、角色、社区与电话。
     */
    @PutMapping("/staff/{id}")
    public Result<Void> updateStaff(@PathVariable Long id, @Valid @RequestBody AdminUpdateStaffRequest body) {
        CommunityUser user = communityUserService.getById(id);
        if (user == null) {
            return Result.fail("账号不存在");
        }
        String realName = body.realName() == null ? "" : body.realName().trim();
        String role = body.role() == null ? "" : body.role().trim();
        String community = body.community() == null ? "" : body.community().trim();
        String phone = body.phone() == null ? "" : body.phone().trim();
        if (realName.isEmpty() || community.isEmpty()) {
            return Result.fail("请填写姓名和所属社区");
        }
        if (!"grid".equals(role) && !"doctor".equals(role)) {
            return Result.fail("角色只能是网格员或社区医生");
        }
        CommunityUser update = new CommunityUser();
        update.setId(id);
        update.setRealName(realName);
        update.setRole(role);
        update.setCommunity(community);
        update.setPhone(phone.isEmpty() ? null : phone);
        communityUserService.updateById(update);
        auditLogService.record("admin.staff.update", "community_user", id,
                "修改社区人员：" + user.getRealName() + " → " + realName + "，角色 " + role + "，社区 " + community);
        return Result.ok();
    }

    /**
     * 批量启用 / 停用社区人员。
     */
    @PostMapping("/staff/batch-status")
    public Result<Map<String, Object>> batchStatus(@Valid @RequestBody AdminBatchStatusRequest body) {
        int status = body.status() == null ? -1 : body.status();
        if (status != 0 && status != 1) {
            return Result.fail("状态只能是 0（停用）或 1（启用）");
        }
        List<Long> ids = body.ids() == null ? new ArrayList<>() : body.ids();
        if (ids.isEmpty()) {
            return Result.fail("请选择要操作的人员");
        }
        long affected = 0;
        for (Long id : ids) {
            CommunityUser user = communityUserService.getById(id);
            if (user == null) {
                continue;
            }
            CommunityUser update = new CommunityUser();
            update.setId(id);
            update.setStatus(status);
            if (communityUserService.updateById(update)) {
                affected++;
                auditLogService.record(status == 1 ? "admin.staff.batch-enable" : "admin.staff.batch-disable",
                        "community_user", id,
                        (status == 1 ? "批量启用" : "批量停用") + "：" + user.getRealName() + "（" + user.getUsername() + "）");
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("affected", affected);
        return Result.ok(data);
    }

    /**
     * 离职交接：停用账号并把名下未完成工单转给同社区指定人员。
     */
    @PostMapping("/staff/{id}/offboard")
    public Result<Map<String, Object>> offboard(@PathVariable Long id, @Valid @RequestBody AdminOffboardRequest body) {
        CommunityUser user = communityUserService.getById(id);
        if (user == null) {
            return Result.fail("账号不存在");
        }
        Long targetId = body.targetUserId();
        CommunityUser target = targetId == null ? null : communityUserService.getById(targetId);
        if (target == null || !Integer.valueOf(1).equals(target.getStatus())) {
            return Result.fail("请选择同社区启用中的接收人");
        }
        if (!user.getCommunity().equals(target.getCommunity())) {
            return Result.fail("接收人必须与离职人员同社区");
        }
        if (target.getId().equals(id)) {
            return Result.fail("接收人不能是离职人员本人");
        }

        int moved = communityWorkOrderService.reassignUnfinished(id, targetId);
        CommunityUser update = new CommunityUser();
        update.setId(id);
        update.setStatus(0);
        communityUserService.updateById(update);
        auditLogService.record("admin.staff.offboard", "community_user", id,
                "离职交接：" + user.getRealName() + " 停用，未完成工单 " + moved + " 张转派给 " + target.getRealName());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("movedOrders", moved);
        return Result.ok(data);
    }

    /**
     * 启用 / 停用社区人员账号。停用后该账号立即无法登录。
     */
    @PutMapping("/staff/{id}/status")
    public Result<Void> updateStatus(@PathVariable Long id, @Valid @RequestBody AdminUpdateStatusRequest body) {
        int status = body.status() == null ? -1 : body.status();
        if (status != 0 && status != 1) {
            return Result.fail("状态只能是 0（停用）或 1（启用）");
        }
        CommunityUser user = communityUserService.getById(id);
        if (user == null) {
            return Result.fail("账号不存在");
        }
        CommunityUser update = new CommunityUser();
        update.setId(id);
        update.setStatus(status);
        communityUserService.updateById(update);
        // 停用即使已签发令牌失效（设计文档 §4.7）
        if (status == 0) {
            tokenVersionProvider.bump(UserContext.ROLE_COMMUNITY, id);
        }
        auditLogService.record(status == 1 ? "admin.staff.enable" : "admin.staff.disable",
                "community_user", id,
                (status == 1 ? "启用" : "停用") + "社区账号：" + user.getRealName() + "（" + user.getUsername() + "）");
        return Result.ok();
    }

    /**
     * 重置社区人员密码，未指定时恢复为 123456。
     */
    @PostMapping("/staff/{id}/reset-password")
    public Result<Void> resetPassword(@PathVariable Long id, @RequestBody(required = false) @Valid AdminResetPasswordRequest body) {
        CommunityUser user = communityUserService.getById(id);
        if (user == null) {
            return Result.fail("账号不存在");
        }
        String password = body == null ? "" : body.password();
        if (password.isEmpty()) {
            return Result.fail("请输入新密码");
        }
        if (password.length() < 8) {
            return Result.fail("密码至少 8 位");
        }
        CommunityUser update = new CommunityUser();
        update.setId(id);
        update.setPassword(passwordEncoder.encode(password));
        communityUserService.updateById(update);
        // 重置密码后旧令牌全部失效（设计文档 §4.7：版本号递增）
        tokenVersionProvider.bump(UserContext.ROLE_COMMUNITY, id);
        auditLogService.record("admin.staff.reset-password", "community_user", id,
                "重置社区账号密码：" + user.getRealName() + "（" + user.getUsername() + "）");
        return Result.ok();
    }

    /**
     * 全量审计查询：支持关键字、角色、时间范围与分页。
     */
    @GetMapping("/audit")
    public Result<Map<String, Object>> audit(@RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) String role,
                                             @RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        String keywordKey = keyword == null ? "" : keyword.trim();
        String roleKey = role == null ? "" : role.trim();
        LocalDateTime start = parseDate(from, false);
        LocalDateTime end = parseDate(to, true);
        if (start == null && from != null && !from.isBlank()) {
            return Result.fail("开始日期格式应为 yyyy-MM-dd");
        }
        if (end == null && to != null && !to.isBlank()) {
            return Result.fail("结束日期格式应为 yyyy-MM-dd");
        }
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));

        Page<AuditLog> result = auditLogService.page(new Page<>(safePage, safeSize),
                Wrappers.<AuditLog>lambdaQuery()
                        .eq(!roleKey.isEmpty(), AuditLog::getRole, roleKey)
                        .ge(start != null, AuditLog::getCreateTime, start)
                        .lt(end != null, AuditLog::getCreateTime, end)
                        .and(!keywordKey.isEmpty(), wrapper -> wrapper
                                .like(AuditLog::getUsername, keywordKey)
                                .or().like(AuditLog::getAction, keywordKey)
                                .or().like(AuditLog::getDetail, keywordKey))
                        .orderByDesc(AuditLog::getCreateTime));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", result.getRecords());
        data.put("total", result.getTotal());
        data.put("page", safePage);
        data.put("size", safeSize);
        return Result.ok(data);
    }

    /**
     * 运营趋势：新建/完成工单、超时工单与审计量按天聚合。
     */
    @GetMapping("/trend")
    public Result<List<Map<String, Object>>> trend(@RequestParam(defaultValue = "7") int days) {
        int safeDays = Math.min(30, Math.max(7, days));
        LocalDateTime start = LocalDate.now().minusDays(safeDays - 1L).atStartOfDay();
        List<CommunityWorkOrder> orders = communityWorkOrderService.list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .ge(CommunityWorkOrder::getCreateTime, start));
        List<AuditLog> audits = auditLogService.list(Wrappers.<AuditLog>lambdaQuery()
                .select(AuditLog::getCreateTime)
                .ge(AuditLog::getCreateTime, start));

        List<Map<String, Object>> points = new ArrayList<>();
        for (int i = safeDays - 1; i >= 0; i--) {
            LocalDate day = LocalDate.now().minusDays(i);
            LocalDateTime dayStart = day.atStartOfDay();
            LocalDateTime dayEnd = dayStart.plusDays(1);
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.format(DateTimeFormatter.ofPattern("MM-dd")));
            point.put("created", orders.stream()
                    .filter(o -> inRange(o.getCreateTime(), dayStart, dayEnd)).count());
            point.put("finished", orders.stream()
                    .filter(o -> inRange(o.getFinishTime(), dayStart, dayEnd)).count());
            point.put("overdue", orders.stream()
                    .filter(o -> Integer.valueOf(2).equals(o.getStatus()))
                    .filter(o -> o.getDeadline() != null && o.getFinishTime() != null
                            && o.getFinishTime().isAfter(o.getDeadline()))
                    .filter(o -> inRange(o.getFinishTime(), dayStart, dayEnd)).count());
            point.put("audits", audits.stream()
                    .filter(a -> inRange(a.getCreateTime(), dayStart, dayEnd)).count());
            points.add(point);
        }
        return Result.ok(points);
    }

    /**
     * 社区维度对比：人员、老人、工单完成率与平均响应时长。
     */
    @GetMapping("/communities")
    public Result<List<Map<String, Object>>> communities(@RequestParam(defaultValue = "30") int days) {
        int safeDays = Math.min(90, Math.max(7, days));
        LocalDateTime start = LocalDate.now().minusDays(safeDays - 1L).atStartOfDay();
        List<Elder> elders = elderService.list();
        List<CommunityWorkOrder> orders = communityWorkOrderService.list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .ge(CommunityWorkOrder::getCreateTime, start));

        Map<Long, String> elderCommunity = new LinkedHashMap<>();
        for (Elder elder : elders) {
            elderCommunity.put(elder.getId(), communityOf(elder.getCommunity()));
        }
        Map<String, List<CommunityWorkOrder>> ordersByCommunity = orders.stream()
                .collect(Collectors.groupingBy(order ->
                        communityOf(elderCommunity.get(order.getElderId())), LinkedHashMap::new, Collectors.toList()));
        // 与驾驶舱、资源配置同源：管理岗不算在岗走访人力
        Map<String, Long> staffCount = fieldStaffByCommunity();
        Map<String, Long> elderCount = elders.stream()
                .collect(Collectors.groupingBy(elder -> communityOf(elder.getCommunity()), Collectors.counting()));

        List<Map<String, Object>> items = new ArrayList<>();
        for (String community : elderCount.keySet()) {
            List<CommunityWorkOrder> list = ordersByCommunity.getOrDefault(community, List.of());
            long finished = list.stream().filter(o -> Integer.valueOf(2).equals(o.getStatus())).count();
            long overdue = list.stream()
                    .filter(o -> !Integer.valueOf(2).equals(o.getStatus()))
                    .filter(o -> o.getDeadline() != null && o.getDeadline().isBefore(LocalDateTime.now()))
                    .count();

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("community", community);
            item.put("elders", elderCount.getOrDefault(community, 0L));
            item.put("staff", staffCount.getOrDefault(community, 0L));
            item.put("orders", (long) list.size());
            item.put("finished", finished);
            // 没有工单不等于"完成率 100%"：那会让一个压根没派单的社区看起来最优秀
            item.put("finishRate", list.isEmpty() ? null : Math.round(finished * 1000.0 / list.size()) / 10.0);
            item.put("overdue", overdue);
            // 同理：一单都没被接时不是"平均 0 分钟响应"，是没有样本
            item.put("avgResponseMinutes", avgFirstResponseMin(list));
            items.add(item);
        }
        // 用 longValue 兜住类型：这里曾把 Integer 直接强转 Long，社区数 ≥2 就 ClassCastException
        items.sort((a, b) -> Long.compare(longValue(b.get("orders")), longValue(a.get("orders"))));
        return Result.ok(items);
    }

    /**
     * 干预效果看板：把家属端"效果中心"的因果口径抬到全区治理视角。
     * <p>
     * 主结论是全区 DID + PSM 双口径（复用同一套 EffectAnalysisService，不另算）；
     * 再把优先级名单（Uplift：PSM ATT 优先、退回 DiD、再退回缺口）作为"先投谁"的落点。
     * 社区分层只给样本量与前后变化，样本不足时明确标注，不假装每个社区都有显著结论。
     */
    @GetMapping("/effect")
    public Result<Map<String, Object>> effect(@RequestParam(defaultValue = "7") int windowDays,
                                              @RequestParam(defaultValue = "14") int upliftDays) {
        int window = Math.min(30, Math.max(7, windowDays));
        int uplift = Math.min(30, Math.max(7, upliftDays));
        List<Elder> allElders = elderService.list();
        List<Long> allIds = allElders.stream().map(Elder::getId).collect(Collectors.toList());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", window);
        data.put("upliftDays", uplift);
        data.put("elderCount", allIds.size());
        data.put("generatedAt", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));

        // 全区效应 + 社区分层一次算完：DiD + PSM 两块并列，谁也不替谁下结论；
        // 逐社区各调一次评估会把预警、计划、记录、台账各查 N 遍，社区越多越慢，
        // 而且分社区的数字之和未必等于全区那个数（各自的样本筛选独立）
        Map<Long, String> communityOfElder = new LinkedHashMap<>();
        Map<String, List<Long>> idsByCommunity = new LinkedHashMap<>();
        for (Elder elder : allElders) {
            String community = communityOf(elder.getCommunity());
            communityOfElder.put(elder.getId(), community);
            idsByCommunity.computeIfAbsent(community, key -> new ArrayList<>()).add(elder.getId());
        }
        Map<String, Object> assessed = effectAnalysisService.didWithGroups(allIds, window, communityOfElder);
        Map<String, Object> globalEffect = castMap(assessed.get("global"));
        data.put("did", globalEffect);

        // 先投谁：预期提升 = min(自身缺口, 群体净效应)。净效应必须用上面这份评估——
        // 让名单自己再算一遍，不仅多跑一倍查询，还会因为窗口不同而与面板上的结论对不上
        data.put("uplift", upliftService.priorityList(allIds, uplift, globalEffect));

        Map<String, Map<String, Object>> groups = new LinkedHashMap<>();
        if (assessed.get("groups") instanceof Map<?, ?> raw) {
            raw.forEach((key, value) -> {
                if (value instanceof Map<?, ?> group) {
                    groups.put(String.valueOf(key), castMap(group));
                }
            });
        }
        List<Map<String, Object>> byCommunity = new ArrayList<>();
        idsByCommunity.forEach((community, ids) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("community", community);
            item.put("elders", ids.size());
            Map<String, Object> group = groups.get(community);
            if (group != null) {
                item.put("converted", group.get("interventionSamples"));
                item.put("dismissed", group.get("controlSamples"));
                item.put("didAvailable", group.get("didAvailable"));
                item.put("didAbsolute", group.get("didAbsolute"));
                item.put("didSignificant", group.get("didSignificant"));
                item.put("psmAvailable", group.get("psmAvailable"));
                item.put("psmAtt", group.get("psmAtt"));
                item.put("enoughSamples", group.get("enoughSamples"));
                item.put("note", group.get("note"));
            } else {
                // 该社区没有任何可用样本（连预警都没有）：字段照样给全，前端不必判空
                item.put("converted", 0);
                item.put("dismissed", 0);
                item.put("didAvailable", false);
                item.put("enoughSamples", false);
                item.put("psmAvailable", false);
                item.put("note", "该社区近 " + window * 6 + " 天内没有已处置的主动巡检预警");
            }
            byCommunity.add(item);
        });
        data.put("byCommunity", byCommunity);
        return Result.ok(data);
    }

    /**
     * 区域驾驶舱：全区一屏，按社区分层，可下钻到人。
     * <p>
     * 依从率一律走 {@link DoseTaskService#snapshotOf} + {@link MedicationMetrics}，
     * 先按人算应服再累加，不在这里自己拼分母；风险分复用 {@link RiskScoringService}
     * 的同一套阈值（60/40/20），避免驾驶舱和社区端出现两张不同的风险名单。
     */
    @GetMapping("/cockpit")
    public Result<Map<String, Object>> cockpit(@RequestParam(defaultValue = "14") int days) {
        int window = Math.min(30, Math.max(7, days));
        LocalDate endExclusive = LocalDate.now().plusDays(1);
        LocalDate start = endExclusive.minusDays(window);
        LocalDateTime from = start.atStartOfDay();

        List<Elder> elders = elderService.list();
        List<IotDevice> devices = iotDeviceService.list();
        // 在办与超时取全部未完结单，不受窗口限制：窗口只影响服药与风险的计算周期，
        // 一张挂了 40 天没人管的单子不会因为窗口设成 14 天就消失
        List<CommunityWorkOrder> orders = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .ne(CommunityWorkOrder::getStatus, 2)).stream()
                .filter(order -> !Integer.valueOf(2).equals(order.getStatus()))
                .toList();

        List<Long> elderIds = elders.stream().map(Elder::getId).collect(Collectors.toList());
        Map<Long, List<VoiceRecord>> recordsByElder = elderIds.isEmpty() ? Map.of()
                : voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                        .in(VoiceRecord::getElderId, elderIds)
                        .ge(VoiceRecord::getCreatedAt, from))
                .stream().collect(Collectors.groupingBy(VoiceRecord::getElderId));
        Map<Long, List<MedicationPlan>> plansByElder = elderIds.isEmpty() ? Map.of()
                : medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                        .in(MedicationPlan::getElderId, elderIds)
                        .eq(MedicationPlan::getStatus, 1))
                .stream().collect(Collectors.groupingBy(MedicationPlan::getElderId));
        Map<Long, List<CommunityWorkOrder>> ordersByElder = orders.stream()
                .filter(order -> order.getElderId() != null)
                .collect(Collectors.groupingBy(CommunityWorkOrder::getElderId));
        Map<Long, List<IotDevice>> devicesByElder = devices.stream()
                .filter(device -> device.getElderId() != null)
                .collect(Collectors.groupingBy(IotDevice::getElderId));

        // 每人只算一次：全局与社区都从这份结果聚合，避免同一老人被算两遍。
        // 风险分走 ElderRiskIndex（固定 14 天窗口），不跟着看板 days 变——
        // 否则同一位老人把窗口从 14 改成 30 就会换个风险档，社区名单和编制测算跟着一起漂。
        Map<Long, ElderRiskIndex.Row> riskIndex = elderRiskIndex.byElderId();
        // 应服剂次一次取齐：逐人调 snapshotOf 是每人两条 SQL，一百位老人就是两百次往返
        Map<Long, MedicationMetrics.Snapshot> snapshots = doseTaskService.snapshotPerElder(elderIds,
                id -> plansByElder.getOrDefault(id, List.of()),
                start, endExclusive,
                id -> recordsByElder.getOrDefault(id, List.of()));
        List<ElderRow> rows = new ArrayList<>(elders.size());
        for (Elder elder : elders) {
            List<VoiceRecord> records = recordsByElder.getOrDefault(elder.getId(), List.of());
            List<MedicationPlan> plans = plansByElder.getOrDefault(elder.getId(), List.of());
            // 注意别写成 getOrDefault(elder.getId(), rowOf(elder))：Java 的默认值是立刻求值的，
            // 那样每个老人都要多算一次，缓存等于没有
            ElderRiskIndex.Row risk = riskIndex.get(elder.getId());
            if (risk == null) {
                risk = elderRiskIndex.rowOf(elder);
            }
            MedicationMetrics.Snapshot snapshot = snapshots.get(elder.getId());
            if (snapshot == null) {
                // 兜底：表格里没有这位老人（新建档/刚删除）时按无应服口径算，绝不编分母
                snapshot = MedicationMetrics.of(records, 0);
            }
            List<CommunityWorkOrder> mine = ordersByElder.getOrDefault(elder.getId(), List.of());
            long open = mine.stream().filter(o -> !Integer.valueOf(2).equals(o.getStatus())).count();
            long overdue = mine.stream()
                    .filter(o -> !Integer.valueOf(2).equals(o.getStatus()))
                    .filter(o -> o.getDeadline() != null && o.getDeadline().isBefore(LocalDateTime.now()))
                    .count();
            List<IotDevice> myDevices = devicesByElder.getOrDefault(elder.getId(), List.of());
            long online = myDevices.stream().filter(d -> Integer.valueOf(1).equals(d.getStatus())).count();
            rows.add(new ElderRow(elder, risk.community(),
                    risk.score(), risk.level(), risk.levelColor(),
                    snapshot, (int) open, (int) overdue,
                    myDevices.size(), (int) online));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", window);
        data.put("generatedAt", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        // 风险分是缓存的（最多落后 60 秒），把新鲜度一并告诉前端，别让看板假装是实时的
        data.put("riskCacheSeconds", elderRiskIndex.ageSeconds());
        data.put("overview", cockpitSummary(rows, null));

        // 风险分档：阈值与 RiskScoringService 保持一致，图上四段加起来就是总人数
        data.put("riskBands", riskBands(rows));

        // 社区分层：按老人数降序，未分配社区排最后
        Map<String, List<ElderRow>> byCommunity = rows.stream()
                .collect(Collectors.groupingBy(row -> row.community(), LinkedHashMap::new, Collectors.toList()));
        List<CommunityUser> staff = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getStatus, 1));
        // 在岗人数只算跑上门/接工单的人：管理岗计入会让"人够不够"看起来更好
        Map<String, Long> staffByCommunity = staff.stream()
                .filter(user -> !"admin".equals(user.getRole()))
                .collect(Collectors.groupingBy(user -> communityOf(user.getCommunity()), Collectors.counting()));
        Map<String, Long> adminByCommunity = staff.stream()
                .filter(user -> "admin".equals(user.getRole()))
                .collect(Collectors.groupingBy(user -> communityOf(user.getCommunity()), Collectors.counting()));
        List<Map<String, Object>> communities = new ArrayList<>();
        byCommunity.forEach((community, list) -> {
            Map<String, Object> item = cockpitSummary(list, community);
            item.put("staff", staffByCommunity.getOrDefault(community, 0L));
            // 管理岗单列：社区汇报时说不清"3 个人"里几个能上门，这一列就是答案
            item.put("adminStaff", adminByCommunity.getOrDefault(community, 0L));
            communities.add(item);
        });
        communities.sort((left, right) -> Long.compare(longValue(right.get("elders")), longValue(left.get("elders"))));
        data.put("communities", communities);

        data.put("notes", List.of(
                "依从率 = 已确认剂次 ÷ max(应服剂次, 已知结果剂次)，应服取台账优先、缺失回退计划推算",
                "没有明确结果时依从率返回 null（不是 0%），界面上显示为「暂无数据」",
                "风险分档沿用药盒评分阈值：≥60 极高、40-60 高、20-40 中、<20 低",
                "在办与超时是当前全部未完结工单，不受统计窗口限制；社区在岗人数不含社区管理员（管理岗不跑上门）"));
        return Result.ok(data);
    }

    /**
     * 社区下钻：点开某个社区后看这份名单，风险分降序，和社区端的风险列表同源。
     */
    @GetMapping("/cockpit/community")
    public Result<Map<String, Object>> cockpitCommunity(@RequestParam String name,
                                                        @RequestParam(defaultValue = "14") int days) {
        int window = Math.min(30, Math.max(7, days));
        LocalDate endExclusive = LocalDate.now().plusDays(1);
        LocalDate start = endExclusive.minusDays(window);
        LocalDateTime from = start.atStartOfDay();
        String target = communityOf(name);

        List<Elder> all = elderService.list();
        List<Elder> elders = all.stream()
                .filter(elder -> target.equals(communityOf(elder.getCommunity())))
                .collect(Collectors.toList());
        if (elders.isEmpty()) {
            return Result.fail("该社区没有老人档案");
        }
        List<Long> elderIds = elders.stream().map(Elder::getId).collect(Collectors.toList());
        Map<Long, List<VoiceRecord>> recordsByElder = voiceRecordService.list(
                        Wrappers.<VoiceRecord>lambdaQuery()
                                .in(VoiceRecord::getElderId, elderIds)
                                .ge(VoiceRecord::getCreatedAt, from))
                .stream().collect(Collectors.groupingBy(VoiceRecord::getElderId));
        Map<Long, List<MedicationPlan>> plansByElder = medicationPlanService.list(
                        Wrappers.<MedicationPlan>lambdaQuery()
                                .in(MedicationPlan::getElderId, elderIds)
                                .eq(MedicationPlan::getStatus, 1))
                .stream().collect(Collectors.groupingBy(MedicationPlan::getElderId));
        Map<Long, List<CommunityWorkOrder>> ordersByElder = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .in(CommunityWorkOrder::getElderId, elderIds)
                                .orderByDesc(CommunityWorkOrder::getCreateTime))
                .stream().collect(Collectors.groupingBy(CommunityWorkOrder::getElderId));
        Map<Long, List<IotDevice>> devicesByElder = iotDeviceService.list(
                        Wrappers.<IotDevice>lambdaQuery()
                                .in(IotDevice::getElderId, elderIds))
                .stream().collect(Collectors.groupingBy(IotDevice::getElderId));

        // 与驾驶舱同一份风险结论：下钻看到的分数必须和总览那一格对得上。
        // 索引只取一次，循环里再调 rowOf 会把 Map 重建 N 遍
        Map<Long, ElderRiskIndex.Row> riskIndex = elderRiskIndex.byElderId();
        Map<Long, MedicationMetrics.Snapshot> snapshots = doseTaskService.snapshotPerElder(elderIds,
                id -> plansByElder.getOrDefault(id, List.of()),
                start, endExclusive,
                id -> recordsByElder.getOrDefault(id, List.of()));
        List<ElderRow> rows = new ArrayList<>(elders.size());
        for (Elder elder : elders) {
            List<VoiceRecord> records = recordsByElder.getOrDefault(elder.getId(), List.of());
            List<MedicationPlan> plans = plansByElder.getOrDefault(elder.getId(), List.of());
            ElderRiskIndex.Row risk = riskIndex.get(elder.getId());
            if (risk == null) {
                risk = elderRiskIndex.rowOf(elder);
            }
            MedicationMetrics.Snapshot snapshot = snapshots.get(elder.getId());
            if (snapshot == null) {
                // 兜底：表格里没有这位老人（新建档/刚删除）时按无应服口径算，绝不编分母
                snapshot = MedicationMetrics.of(records, 0);
            }
            List<CommunityWorkOrder> mine = ordersByElder.getOrDefault(elder.getId(), List.of());
            long open = mine.stream().filter(o -> !Integer.valueOf(2).equals(o.getStatus())).count();
            long overdue = mine.stream()
                    .filter(o -> !Integer.valueOf(2).equals(o.getStatus()))
                    .filter(o -> o.getDeadline() != null && o.getDeadline().isBefore(LocalDateTime.now()))
                    .count();
            List<IotDevice> myDevices = devicesByElder.getOrDefault(elder.getId(), List.of());
            long online = myDevices.stream().filter(d -> Integer.valueOf(1).equals(d.getStatus())).count();
            rows.add(new ElderRow(elder, target, risk == null ? 0 : risk.score(),
                    risk == null ? "低风险" : risk.level(),
                    risk == null ? "#0d9488" : risk.levelColor(),
                    snapshot, (int) open, (int) overdue, myDevices.size(), (int) online));
        }
        rows.sort((left, right) -> Long.compare(right.score(), left.score()));

        List<Map<String, Object>> list = new ArrayList<>();
        for (ElderRow row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.elder().getId());
            item.put("name", row.elder().getName());
            item.put("age", row.elder().getAge());
            item.put("phone", row.elder().getPhone());
            item.put("score", row.score());
            item.put("level", row.level());
            item.put("levelColor", row.levelColor());
            item.put("adherence", row.snapshot().rateOrNull());
            item.put("adherenceAvailable", row.snapshot().hasEvidence());
            item.put("confirmed", row.snapshot().confirmed());
            item.put("known", row.snapshot().known());
            item.put("due", row.snapshot().due());
            item.put("missed", row.snapshot().missed());
            item.put("openOrders", row.openOrders());
            item.put("overdueOrders", row.overdueOrders());
            item.put("devices", row.devices());
            item.put("onlineDevices", row.onlineDevices());
            list.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("community", target);
        data.put("windowDays", window);
        data.put("summary", cockpitSummary(rows, target));
        data.put("elders", list);
        return Result.ok(data);
    }

    /** 一份老人集合的汇总：全局、社区、下钻三处共用同一段计算。 */
    private Map<String, Object> cockpitSummary(List<ElderRow> rows, String community) {
        int high = 0, medium = 0, low = 0;
        long scoreSum = 0;
        int openOrders = 0, overdueOrders = 0, devices = 0, onlineDevices = 0;
        int total = 0, confirmed = 0, suspected = 0, severe = 0;
        int pending = 0, inProgress = 0, failed = 0, alert = 0, due = 0;
        for (ElderRow row : rows) {
            long score = row.score();
            scoreSum += score;
            // 阈值只在 ElderRiskIndex.band() 里定义一次，这里不再抄 60/20：
            // 抄一遍就会出现「调低阈值后风险分布图变了、KPI 没变」的对不上账。
            // 三档是两档合并：极高单列，高+中合成「中高」（KPI 上写的就是这两个词）
            int band = ElderRiskIndex.band((int) score);
            if (band == ElderRiskIndex.CRITICAL) {
                high++;
            } else if (band <= ElderRiskIndex.MEDIUM) {
                medium++;
            } else {
                low++;
            }
            openOrders += row.openOrders();
            overdueOrders += row.overdueOrders();
            devices += row.devices();
            onlineDevices += row.onlineDevices();
            MedicationMetrics.Snapshot snapshot = row.snapshot();
            total += snapshot.total();
            confirmed += snapshot.confirmed();
            suspected += snapshot.suspected();
            severe += snapshot.severe();
            pending += snapshot.pending();
            inProgress += snapshot.inProgress();
            failed += snapshot.failed();
            alert += snapshot.alert();
            due += snapshot.due();
        }
        MedicationMetrics.Snapshot aggregate = new MedicationMetrics.Snapshot(
                total, confirmed, suspected, severe, pending, inProgress, failed, alert, due);

        Map<String, Object> item = new LinkedHashMap<>();
        if (community != null) {
            item.put("community", community);
        }
        item.put("elders", rows.size());
        item.put("highRisk", high);
        item.put("mediumRisk", medium);
        item.put("lowRisk", low);
        item.put("avgScore", rows.isEmpty() ? 0 : Math.round(scoreSum * 10.0 / rows.size()) / 10.0);
        item.put("adherence", aggregate.rateOrNull());
        item.put("adherenceAvailable", aggregate.hasEvidence());
        item.put("confirmed", confirmed);
        item.put("known", aggregate.known());
        item.put("due", due);
        item.put("missed", aggregate.missed());
        item.put("pendingRecords", aggregate.unknown());
        item.put("openOrders", openOrders);
        item.put("overdueOrders", overdueOrders);
        // 没有在办工单时超时率是「无从判断」而不是 0%：给 0 会让一个压根没派单的
        // 社区在表里显示成「零超时」的最优片区
        item.put("overdueRate", openOrders == 0 ? null
                : Math.round(overdueOrders * 1000.0 / openOrders) / 10.0);
        item.put("devices", devices);
        item.put("onlineDevices", onlineDevices);
        item.put("deviceOnlineRate", devices == 0 ? null
                : Math.round(onlineDevices * 1000.0 / devices) / 10.0);
        return item;
    }

    /** 四档风险分布，供驾驶舱做热力条。 */
    private List<Map<String, Object>> riskBands(List<ElderRow> rows) {
        // 门槛只是展示用的（"≥60"），分档本身一律走 ElderRiskIndex.band()。
        // 这里再抄一遍 60/40/20 的 if-else，就会出现「调阈值后 KPI 变了、分布图没变」的老问题
        String[] labels = {"极高", "高", "中", "低"};
        int[] lowerBounds = {60, 40, 20, 0};
        String[] colors = {"#dc2626", "#ea580c", "#d97706", "#0d9488"};
        int[] counts = new int[labels.length];
        for (ElderRow row : rows) {
            counts[ElderRiskIndex.band((int) row.score())]++;
        }
        List<Map<String, Object>> list = new ArrayList<>(labels.length);
        for (int band = 0; band < labels.length; band++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", labels[band]);
            item.put("min", lowerBounds[band]);
            item.put("count", counts[band]);
            item.put("ratio", rows.isEmpty() ? 0.0
                    : Math.round(counts[band] * 1000.0 / rows.size()) / 10.0);
            item.put("color", colors[band]);
            list.add(item);
        }
        return list;
    }

    /** 驾驶舱内的老人一行，全局/社区/下钻共用。 */
    private record ElderRow(Elder elder, String community, long score, String level, String levelColor,
                            MedicationMetrics.Snapshot snapshot, int openOrders, int overdueOrders,
                            int devices, int onlineDevices) {
    }

    /**
     * 质量治理：把"超时多少单"拆成"超时集中在哪"。
     * <p>
     * 超时口径分两种且都算：未完成已过 SLA（还在拖）+ 已完成但完成时间晚于 SLA（拖完了）。
     * 只数前者会让"临时挂起"的工单在月度复盘里凭空消失。
     */
    @GetMapping("/quality")
    public Result<Map<String, Object>> quality(@RequestParam(defaultValue = "30") int days) {
        int window = Math.min(90, Math.max(7, days));
        LocalDateTime from = LocalDate.now().minusDays(window - 1L).atStartOfDay();
        LocalDateTime now = LocalDateTime.now();

        List<CommunityWorkOrder> orders = communityWorkOrderService.list(
                Wrappers.<CommunityWorkOrder>lambdaQuery()
                        .ge(CommunityWorkOrder::getCreateTime, from));
        Map<Long, String> communityByElder = elderService.list().stream()
                .collect(Collectors.toMap(Elder::getId, elder -> communityOf(elder.getCommunity()),
                        (left, right) -> left));
        Map<Long, CommunityUser> staffById = communityUserService.list().stream()
                .collect(Collectors.toMap(CommunityUser::getId, user -> user, (left, right) -> left));

        long total = orders.size();
        long finished = orders.stream().filter(o -> Integer.valueOf(2).equals(o.getStatus())).count();
        long openOrders = total - finished;
        long overdue = orders.stream().filter(o -> isOverdue(o, now)).count();
        long openOverdue = orders.stream().filter(o -> isCurrentlyOverdue(o, now)).count();
        long lateFinished = orders.stream()
                .filter(o -> Integer.valueOf(2).equals(o.getStatus()))
                .filter(o -> o.getDeadline() != null && o.getFinishTime() != null
                        && o.getFinishTime().isAfter(o.getDeadline()))
                .count();
        // 超时后被自动重派、正在重新计时的单子：既不"此刻超时"，也不该从违约里消失
        long redispatched = overdue - openOverdue - lateFinished;
        long escalated = orders.stream()
                .filter(o -> o.getEscalateLevel() != null && !"normal".equals(o.getEscalateLevel())).count();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", window);
        data.put("generatedAt", now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("orders", total);
        summary.put("finished", finished);
        summary.put("openOrders", openOrders);
        summary.put("overdue", overdue);
        summary.put("openOverdue", openOverdue);
        summary.put("lateFinished", lateFinished);
        summary.put("redispatched", redispatched);
        summary.put("overdueRate", total == 0 ? null : roundOne(overdue * 100.0 / total));
        summary.put("escalated", escalated);
        summary.put("avgFirstResponseMin", avgFirstResponseMin(orders));
        data.put("summary", summary);

        // 上期结转：窗口之前创建、到现在还没结的单子。它不在窗口里，却是超时的主要来源，
        // 只看窗口内的新建工单，会让"越拖越久"的那批单子在报表上彻底隐身
        List<CommunityWorkOrder> carried = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .ne(CommunityWorkOrder::getStatus, 2)
                                .lt(CommunityWorkOrder::getCreateTime, from)).stream()
                .filter(order -> !Integer.valueOf(2).equals(order.getStatus()))
                .filter(order -> order.getCreateTime() != null && order.getCreateTime().isBefore(from))
                .toList();
        Map<String, Object> carry = new LinkedHashMap<>();
        carry.put("open", carried.size());
        carry.put("overdue", carried.stream().filter(order -> isOverdue(order, now)).count());
        carry.put("oldestDays", carried.stream()
                .filter(order -> order.getCreateTime() != null)
                .mapToLong(order -> Duration.between(order.getCreateTime(), now).toDays())
                .max().orElse(0));
        data.put("carriedOver", carry);

        // 三个维度的超时归因：同一批工单换角度看，加起来都等于总超时数
        data.put("byCommunity", overdueGroups(orders, o -> communityOf(
                communityByElder.get(o.getElderId())), now));
        data.put("bySource", overdueGroups(orders, o -> sourceLabel(o.getSource()), now));
        data.put("byRisk", overdueGroups(orders, o -> riskLabel(o.getRiskLevel()), now));

        // 首响分档：找出"是没人接"还是"接了在拖"
        data.put("responseBands", responseBands(orders));

        // 处理人负荷：未结多了会拖，超时多了说明卡在某个环节
        Map<Long, List<CommunityWorkOrder>> byAssignee = orders.stream()
                .filter(o -> o.getAssigneeId() != null)
                .collect(Collectors.groupingBy(CommunityWorkOrder::getAssigneeId, LinkedHashMap::new,
                        Collectors.toList()));
        List<Map<String, Object>> staffLoad = new ArrayList<>();
        byAssignee.forEach((assigneeId, list) -> {
            CommunityUser user = staffById.get(assigneeId);
            long done = list.stream().filter(o -> Integer.valueOf(2).equals(o.getStatus())).count();
            long late = list.stream().filter(o -> isOverdue(o, now)).count();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", user == null ? "已离职人员" : user.getRealName());
            item.put("community", user == null ? "—" : communityOf(user.getCommunity()));
            item.put("role", user != null && "doctor".equals(user.getRole()) ? "社区医生" : "网格员");
            item.put("orders", list.size());
            item.put("finished", done);
            item.put("open", list.size() - done);
            item.put("overdue", late);
            item.put("overdueRate", list.isEmpty() ? 0.0 : roundOne(late * 100.0 / list.size()));
            item.put("avgFirstResponseMin", avgFirstResponseMin(list));
            staffLoad.add(item);
        });
        staffLoad.sort((left, right) -> Long.compare(longValue(right.get("open")), longValue(left.get("open"))));
        data.put("staffLoad", staffLoad);

        // 家属回访闭环：工单做完不等于家属知道，confirmStatus 是这道关
        long confirmPending = orders.stream().filter(o -> Integer.valueOf(2).equals(o.getStatus()))
                .filter(o -> o.getConfirmStatus() == null || Integer.valueOf(0).equals(o.getConfirmStatus()))
                .count();
        long confirmDone = orders.stream().filter(o -> Integer.valueOf(1).equals(o.getConfirmStatus())).count();
        long disputed = orders.stream().filter(o -> Integer.valueOf(2).equals(o.getConfirmStatus())).count();
        long confirmBase = confirmPending + confirmDone + disputed;
        Map<String, Object> confirm = new LinkedHashMap<>();
        confirm.put("pending", confirmPending);
        confirm.put("confirmed", confirmDone);
        confirm.put("disputed", disputed);
        confirm.put("base", confirmBase);
        confirm.put("rate", confirmBase == 0 ? null : roundOne(confirmDone * 100.0 / confirmBase));
        confirm.put("available", confirmBase > 0);
        data.put("confirm", confirm);

        // 上门任务：要求上门但没上门，是风险最高的一种"完成"
        long visitRequired = orders.stream().filter(o -> Integer.valueOf(1).equals(o.getVisitRequired())).count();
        long visitDone = orders.stream()
                .filter(o -> Integer.valueOf(1).equals(o.getVisitRequired()))
                .filter(o -> Integer.valueOf(2).equals(o.getStatus())).count();
        Map<String, Object> visit = new LinkedHashMap<>();
        visit.put("required", visitRequired);
        visit.put("done", visitDone);
        visit.put("rate", visitRequired == 0 ? null : roundOne(visitDone * 100.0 / visitRequired));
        data.put("visit", visit);

        data.put("suggestions", qualitySuggestions(orders, summary, data, now));
        return Result.ok(data);
    }

    /**
     * 质量趋势：每一周新产生的工单最终处理得怎么样，用来看「整改有没有用」。
     * <p>
     * 与 {@code /quality} 的区别：那边回答"现在什么状况"，这里回答"比上个月好了没有"。
     * 输入是同一批工单，超时的判定也调同一个 {@link #isOverdue}，不另立口径。
     */
    @GetMapping("/quality/trend")
    public Result<Map<String, Object>> qualityTrend(@RequestParam(defaultValue = "12") int weeks) {
        int count = Math.min(QualityTrend.MAX_WEEKS, Math.max(QualityTrend.MIN_WEEKS, weeks));
        LocalDate today = LocalDate.now();
        // 最早一批是 today-7*(count-1) 往前数 6 天，多取一天不影响分桶（按日期归组）
        LocalDateTime from = today.minusDays(7L * count).atStartOfDay();
        LocalDateTime now = LocalDateTime.now();

        List<QualityTrend.Item> items = communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .ge(CommunityWorkOrder::getCreateTime, from))
                .stream()
                .map(order -> {
                    boolean finished = Integer.valueOf(2).equals(order.getStatus());
                    boolean lateFinished = finished && order.getDeadline() != null
                            && order.getFinishTime() != null && order.getFinishTime().isAfter(order.getDeadline());
                    return new QualityTrend.Item(order.getCreateTime(), finished,
                            isOverdue(order, now), lateFinished,
                            firstResponseMinutes(order),
                            QualityTrend.handleHours(order.getCreateTime(), order.getFinishTime()),
                            Integer.valueOf(1).equals(order.getVisitRequired()), finished);
                })
                .toList();

        Map<String, Object> data = new LinkedHashMap<>(QualityTrend.trend(items, today, count));
        data.put("generatedAt", now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        return Result.ok(data);
    }

    /** 首响时长（分钟）：接单时间 - 创建时间；没有接单时间返回 null，不按 0 分钟算"秒接" */
    private Integer firstResponseMinutes(CommunityWorkOrder order) {
        if (order == null || order.getCreateTime() == null || order.getAcceptTime() == null) {
            return null;
        }
        return (int) Math.max(0, Duration.between(order.getCreateTime(), order.getAcceptTime()).toMinutes());
    }

    /** 按某个维度切工单，算出每组的总数与超时数，按超时率降序。 */
    private List<Map<String, Object>> overdueGroups(List<CommunityWorkOrder> orders,
                                                    java.util.function.Function<CommunityWorkOrder, String> keyOf,
                                                    LocalDateTime now) {
        Map<String, List<CommunityWorkOrder>> grouped = orders.stream()
                .collect(Collectors.groupingBy(order -> {
                    String key = keyOf.apply(order);
                    return key == null || key.isBlank() ? "未标注" : key;
                }, LinkedHashMap::new, Collectors.toList()));
        List<Map<String, Object>> list = new ArrayList<>();
        grouped.forEach((key, group) -> {
            long overdue = group.stream().filter(o -> isOverdue(o, now)).count();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key);
            item.put("orders", group.size());
            item.put("overdue", overdue);
            item.put("rate", group.isEmpty() ? 0.0 : roundOne(overdue * 100.0 / group.size()));
            list.add(item);
        });
        list.sort((left, right) -> {
            int byRate = Double.compare(doubleValue(right.get("rate")), doubleValue(left.get("rate")));
            return byRate != 0 ? byRate : Long.compare(longValue(right.get("overdue")), longValue(left.get("overdue")));
        });
        return list;
    }

    /** 首响时长分档：区分"没人接单"和"接了在拖"两种不同的慢。 */
    private List<Map<String, Object>> responseBands(List<CommunityWorkOrder> orders) {
        String[][] bands = {{"≤5 分钟", "0", "5"}, {"5-15 分钟", "5", "15"},
                {"15-30 分钟", "15", "30"}, {">30 分钟", "30", ""}};
        long accepted = orders.stream().filter(o -> o.getAcceptTime() != null && o.getCreateTime() != null).count();
        List<Map<String, Object>> list = new ArrayList<>();
        for (String[] band : bands) {
            long min = Long.parseLong(band[1]);
            String maxText = band[2];
            long count = orders.stream()
                    .filter(o -> o.getAcceptTime() != null && o.getCreateTime() != null)
                    .filter(o -> {
                        long minutes = Duration.between(o.getCreateTime(), o.getAcceptTime()).toMinutes();
                        if ("0".equals(band[1])) {
                            return minutes <= 5;
                        }
                        if (maxText.isEmpty()) {
                            return minutes > 30;
                        }
                        return minutes > min && minutes <= Long.parseLong(maxText);
                    }).count();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", band[0]);
            item.put("count", count);
            item.put("ratio", accepted == 0 ? 0.0 : roundOne(count * 100.0 / accepted));
            list.add(item);
        }
        return list;
    }

    /**
     * 从数字里读出该改什么。全部是规则判断，不调用大模型——
     * 这个页面上的每条建议都要能指回一个具体数字，不然管理员没法验证。
     */
    private List<Map<String, Object>> qualitySuggestions(List<CommunityWorkOrder> orders,
                                                         Map<String, Object> summary,
                                                         Map<String, Object> data,
                                                         LocalDateTime now) {
        List<Map<String, Object>> suggestions = new ArrayList<>();
        long total = longValue(summary.get("orders"));
        double avgRate = doubleValue(summary.get("overdueRate"));
        if (total == 0) {
            suggestions.add(suggestion("low", "本期没有工单",
                    "所选时间窗口内没有产生工单，可放宽窗口或检查自动建单是否正常。", "orders"));
            return suggestions;
        }

        // 1) 窗口之前压下来的单子：不清掉它，窗口内的改善只是"新增部分变好了"
        Map<String, Object> carried = castMap(data.get("carriedOver"));
        long carriedOpen = longValue(carried.get("open"));
        if (carriedOpen > 0) {
            long carriedOverdue = longValue(carried.get("overdue"));
            suggestions.add(suggestion(carriedOverdue > 0 ? "high" : "medium",
                    carriedOpen + " 张单子是上期结转的",
                    String.format("这些单在所选窗口之前创建、至今仍未结案，最长已挂 %d 天，其中 %d 张已超时。"
                                    + "本期的超时率只统计窗口内新建的单，看不到这部分，建议先把结转单清掉再看趋势。",
                            longValue(carried.get("oldestDays")), carriedOverdue),
                    "carriedOver"));
        }

        // 2) 哪个社区的超时率明显高于全区
        for (Map<String, Object> item : castList(data.get("byCommunity"))) {
            long count = longValue(item.get("orders"));
            double rate = doubleValue(item.get("rate"));
            if (count >= 5 && rate >= 20 && rate > avgRate * 1.5) {
                suggestions.add(suggestion("high",
                        item.get("key") + "超时最集中",
                        String.format("近 %d 天 %d 单中 %d 单超时（%.1f%%），是全区均值 %.1f%% 的 %.1f 倍，建议核查该社区人力与派单规则。",
                                longValue(data.get("windowDays")), count, longValue(item.get("overdue")),
                                rate, avgRate, avgRate == 0 ? 0.0 : rate / avgRate),
                        "byCommunity"));
                break;
            }
        }

        // 2) 哪类来源最容易超时
        Map<String, Object> worstSource = null;
        for (Map<String, Object> item : castList(data.get("bySource"))) {
            if (longValue(item.get("orders")) >= 3 && doubleValue(item.get("rate")) >= 30) {
                worstSource = item;
                break;
            }
        }
        if (worstSource != null) {
            suggestions.add(suggestion("medium",
                    worstSource.get("key") + "类工单超时率偏高",
                    String.format("%d 单中 %d 单超时（%.1f%%）。若是设备类，优先排查设备上报延迟造成的「假紧急」；若是呼救类，需要检查派单是否绕过了值班人。",
                            longValue(worstSource.get("orders")), longValue(worstSource.get("overdue")),
                            doubleValue(worstSource.get("rate"))),
                    "bySource"));
        }

        // 3) 家属回访没闭环
        Map<String, Object> confirm = castMap(data.get("confirm"));
        long confirmBase = longValue(confirm.get("base"));
        long confirmPending = longValue(confirm.get("pending"));
        if (confirmBase > 0 && confirmPending * 100.0 / confirmBase >= 30) {
            suggestions.add(suggestion("high", "家属回访有积压",
                    String.format("%d 单已完成，其中 %d 单家属尚未确认（%.1f%%）。工单做完不等于家属知道，建议把回访确认纳入当日必办。",
                            longValue(summary.get("finished")), confirmPending,
                            confirmPending * 100.0 / confirmBase),
                    "confirm"));
        }

        // 4) 上门任务完成率低
        Map<String, Object> visit = castMap(data.get("visit"));
        long required = longValue(visit.get("required"));
        Object visitRateRaw = visit.get("rate");
        if (required >= 3 && visitRateRaw instanceof Number rateNumber && rateNumber.doubleValue() < 70) {
            suggestions.add(suggestion("high", "上门任务完成率偏低",
                    String.format("要求上门的 %d 单中完成 %d 单（%.1f%%），未完成的上门任务不能按「已处理」结案。",
                            required, longValue(visit.get("done")), rateNumber.doubleValue()),
                    "visit"));
        }

        // 5) 首响慢：如果大量工单超过 30 分钟才被接单，问题在派单不在处理
        for (Map<String, Object> band : castList(data.get("responseBands"))) {
            if (">30 分钟".equals(band.get("label")) && doubleValue(band.get("ratio")) >= 25) {
                suggestions.add(suggestion("medium", "接单慢于处理慢",
                        String.format("%.1f%% 的工单超过 30 分钟才被接单。这时催处理没用，应先看值班排班与派单是否落到具体人。",
                                doubleValue(band.get("ratio"))),
                        "responseBands"));
                break;
            }
        }

        // 6) 单人负荷过高
        for (Map<String, Object> staff : castList(data.get("staffLoad"))) {
            long open = longValue(staff.get("open"));
            if (open >= 5 && open >= longValue(summary.get("openOrders")) * 0.5) {
                suggestions.add(suggestion("medium", staff.get("name") + "的未结工单过于集中",
                        String.format("%s（%s）当前未结 %d 单，占全区未结工单的一半以上，建议转派分流，避免单点积压。",
                                staff.get("name"), staff.get("community"), open),
                        "staffLoad"));
                break;
            }
        }

        if (suggestions.isEmpty()) {
            suggestions.add(suggestion("low", "本期质量指标未见明显异常",
                    "各社区超时率与回访闭环率都在合理区间，可继续按现有排班运行。", "summary"));
        }
        return suggestions;
    }

    private Map<String, Object> suggestion(String level, String title, String detail, String source) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("level", level);
        item.put("title", title);
        item.put("detail", detail);
        item.put("source", source);
        return item;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> castList(Object value) {
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    /**
     * SLA 违约：只要发生过就算，含"已超时并自动重派、正在重新计时"的单子。
     * 质量治理问的是"有多少单没守住时限"，所以重派过的不能洗白。
     */
    private boolean isOverdue(CommunityWorkOrder order, LocalDateTime now) {
        if (order.getDeadline() == null) {
            return Integer.valueOf(3).equals(order.getStatus());
        }
        if (Integer.valueOf(2).equals(order.getStatus())) {
            return order.getFinishTime() != null && order.getFinishTime().isAfter(order.getDeadline());
        }
        return Integer.valueOf(3).equals(order.getStatus()) || order.getDeadline().isBefore(now);
    }

    /**
     * 当前仍处于超时状态：未完成且新时限也已经过了。
     * <p>
     * 状态 3（已超时）的单子被巡检自动重派时会拿到一个新 deadline 重新计时，
     * 这种单子属于"历史违约、当前在办"，不能算成"此刻超时"——
     * 否则监管端报 11 单超时，社区端同一批单显示"1 单超时 + 10 单临期"，两边对不上。
     */
    private boolean isCurrentlyOverdue(CommunityWorkOrder order, LocalDateTime now) {
        return !Integer.valueOf(2).equals(order.getStatus())
                && order.getDeadline() != null
                && order.getDeadline().isBefore(now);
    }

    private String sourceLabel(String source) {
        if (source == null) {
            return "未标注";
        }
        return switch (source) {
            case "sos" -> "紧急呼救";
            case "missed" -> "漏服提醒";
            case "heart" -> "心率异常";
            case "device" -> "设备异常";
            case "manual" -> "人工创建";
            default -> source;
        };
    }

    private String riskLabel(String risk) {
        if (risk == null) {
            return "未标注";
        }
        return switch (risk) {
            case "high" -> "高风险";
            case "medium" -> "中风险";
            case "low" -> "低风险";
            default -> risk;
        };
    }

    private double roundOne(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private double doubleValue(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0;
    }

    /** 把 Object 安全地当成 Map 用：null 或类型不符时返回空 Map，调用方不用再判空。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    /**
     * 平均首响（分钟）。一张都没接过时返回 null——返回 0 会显示成「秒接」，
     * 让一个从没派过单的社区/人排到响应榜第一。
     */
    private Double avgFirstResponseMin(List<CommunityWorkOrder> orders) {
        List<Long> minutes = orders.stream()
                .filter(o -> o.getCreateTime() != null && o.getAcceptTime() != null)
                .map(o -> Duration.between(o.getCreateTime(), o.getAcceptTime()).toMinutes())
                .toList();
        if (minutes.isEmpty()) {
            return null;
        }
        double sum = 0;
        for (long minute : minutes) {
            sum += minute;
        }
        return roundOne(sum / minutes.size());
    }

    /**
     * 资源配置：把走访量、工单量与对口人数折算成工时，回答"哪个社区缺人、缺几个、调谁过去"。
     * <p>
     * 计算全部在 {@link ResourcePlanner}，这里只负责把三份数据（老人风险档、工单、在岗人员）
     * 按社区对齐。社区管理员（role=admin）不计入走访人力——管理岗不承担上门，
     * 混进来会把缺口算小。
     */
    @GetMapping("/resource-plan")
    public Result<Map<String, Object>> resourcePlan(@RequestParam(defaultValue = "30") int days) {
        int window = Math.min(90, Math.max(7, days));
        LocalDateTime from = LocalDate.now().minusDays(window - 1L).atStartOfDay();

        List<Elder> elders = elderService.list();

        // [在册, 极高, 高, 中, 低]，下标与 ResourcePlanner 的四档口径对应。
        // 风险分走 ElderRiskIndex：原先这里为了算风险把窗口内的服药记录整批查出来，
        // 而评分只认 14 天——窗口设成 30 天时多出的 16 天只会把依从分母灌大、把风险算低，
        // 于是"资源配置"和"驾驶舱"对同一位老人给出两个分数。
        Map<String, int[]> riskByCommunity = new LinkedHashMap<>();
        Map<Long, ElderRiskIndex.Row> riskIndex = elderRiskIndex.byElderId();
        for (Elder elder : elders) {
            String community = communityOf(elder.getCommunity());
            int[] band = riskByCommunity.computeIfAbsent(community, key -> new int[5]);
            band[0]++;
            ElderRiskIndex.Row risk = riskIndex.get(elder.getId());
            if (risk == null) {
                risk = elderRiskIndex.rowOf(elder);
            }
            band[(risk == null ? ElderRiskIndex.LOW : risk.band()) + 1]++;
        }

        // [工单量, 在办, 已超时]
        // 工单量按窗口统计（这是吞吐），在办与超时取全部未完结单（这是存量）。
        // 只按窗口查会把上期压下来的超时单漏掉，于是"手上压着积压"的社区被算成"富余可外调"。
        Map<String, int[]> orderByCommunity = new LinkedHashMap<>();
        Map<Long, String> communityByElder = elders.stream().collect(Collectors.toMap(Elder::getId,
                elder -> communityOf(elder.getCommunity()), (left, right) -> left));
        LocalDateTime now = LocalDateTime.now();
        for (CommunityWorkOrder order : communityWorkOrderService.list(
                Wrappers.<CommunityWorkOrder>lambdaQuery()
                        .ge(CommunityWorkOrder::getCreateTime, from))) {
            String community = communityByElder.getOrDefault(order.getElderId(), UNASSIGNED_COMMUNITY);
            orderByCommunity.computeIfAbsent(community, key -> new int[3])[0]++;
        }
        for (CommunityWorkOrder order : communityWorkOrderService.list(
                        Wrappers.<CommunityWorkOrder>lambdaQuery()
                                .ne(CommunityWorkOrder::getStatus, 2)).stream()
                .filter(order -> !Integer.valueOf(2).equals(order.getStatus())).toList()) {
            String community = communityByElder.getOrDefault(order.getElderId(), UNASSIGNED_COMMUNITY);
            int[] stat = orderByCommunity.computeIfAbsent(community, key -> new int[3]);
            stat[1]++;
            if (isOverdue(order, now)) {
                stat[2]++;
            }
        }

        Map<String, Long> staffByCommunity = fieldStaffByCommunity();

        List<String> communities = new ArrayList<>();
        for (String key : riskByCommunity.keySet()) {
            if (!communities.contains(key)) {
                communities.add(key);
            }
        }
        for (String key : orderByCommunity.keySet()) {
            if (!communities.contains(key)) {
                communities.add(key);
            }
        }
        for (String key : staffByCommunity.keySet()) {
            if (!communities.contains(key)) {
                communities.add(key);
            }
        }

        List<ResourcePlanner.Demand> demands = new ArrayList<>();
        for (String community : communities) {
            int[] band = riskByCommunity.getOrDefault(community, new int[5]);
            int[] stat = orderByCommunity.getOrDefault(community, new int[3]);
            demands.add(new ResourcePlanner.Demand(community, band[0], band[1], band[2], band[3], band[4],
                    stat[0], stat[1], stat[2], staffByCommunity.getOrDefault(community, 0L).intValue(),
                    UNASSIGNED_COMMUNITY.equals(community)));
        }
        return Result.ok(ResourcePlanner.plan(demands, window));
    }

    /**
     * 各社区实际承担走访与工单的在岗人数。
     * <p>
     * 社区管理员（role=admin）是管理岗，不跑上门；计入会把缺口算小、把负荷率摊薄。
     * 驾驶舱、社区对比、资源配置三处必须同源，否则同一件事在三个页面给出三个数。
     */
    private Map<String, Long> fieldStaffByCommunity() {
        return communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                        .eq(CommunityUser::getStatus, 1)).stream()
                .filter(user -> !"admin".equals(user.getRole()))
                .collect(Collectors.groupingBy(user -> communityOf(user.getCommunity()),
                        LinkedHashMap::new, Collectors.counting()));
    }

    /**
     * 系统观测：Flyway 迁移历史、JVM 内存、连接池与模型版本。
     */
    @GetMapping("/system")
    public Result<Map<String, Object>> system() {
        Map<String, Object> data = new LinkedHashMap<>();
        List<Map<String, Object>> migrations = new ArrayList<>();
        try {
            for (MigrationInfo info : flyway.info().all()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("version", info.getVersion() == null ? "—" : info.getVersion().getVersion());
                item.put("description", info.getDescription());
                item.put("state", info.getState() == null ? "—" : info.getState().name());
                item.put("installedOn", info.getInstalledOn() == null ? null
                        : info.getInstalledOn().toInstant().toString());
                item.put("executionTime", info.getExecutionTime());
                migrations.add(item);
            }
        } catch (Exception e) {
            data.put("migrationError", e.getMessage());
        }
        data.put("migrations", migrations);

        Runtime runtime = Runtime.getRuntime();
        long usedMb = (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024;
        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("heapUsedMb", usedMb);
        jvm.put("heapTotalMb", runtime.totalMemory() / 1024 / 1024);
        jvm.put("heapMaxMb", runtime.maxMemory() / 1024 / 1024);
        jvm.put("processors", runtime.availableProcessors());
        jvm.put("uptimeMinutes", java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime() / 60000);
        data.put("jvm", jvm);

        if (dataSource instanceof HikariDataSource hikari) {
            Map<String, Object> pool = new LinkedHashMap<>();
            pool.put("active", hikari.getHikariPoolMXBean() == null ? 0 : hikari.getHikariPoolMXBean().getActiveConnections());
            pool.put("idle", hikari.getHikariPoolMXBean() == null ? 0 : hikari.getHikariPoolMXBean().getIdleConnections());
            pool.put("total", hikari.getHikariPoolMXBean() == null ? 0 : hikari.getHikariPoolMXBean().getTotalConnections());
            data.put("pool", pool);
        }

        RiskModel model = riskModelService.current().orElse(null);
        data.put("modelVersion", model == null ? "未训练" : model.getVersion());
        data.put("modelAuc", model == null || model.getMetrics() == null ? null : model.getMetrics().getAuc());
        data.put("modelTrainedAt", model == null ? null : model.getTrainedAt());
        data.put("dbOk", dbOk());
        return Result.ok(data);
    }

    private Map<String, Object> staffVo(CommunityUser user) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", user.getId());
        item.put("username", user.getUsername());
        item.put("realName", user.getRealName());
        item.put("role", user.getRole());
        item.put("roleLabel", "doctor".equals(user.getRole()) ? "社区医生" : "网格员");
        item.put("community", user.getCommunity());
        item.put("phone", user.getPhone());
        item.put("status", user.getStatus());
        item.put("lastLoginAt", user.getLastLoginAt());
        item.put("createdAt", user.getCreatedAt());
        item.put("unfinishedOrders", communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .eq(CommunityWorkOrder::getAssigneeId, user.getId())
                .in(CommunityWorkOrder::getStatus, 0, 1)));
        item.put("handled7d", communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .eq(CommunityWorkOrder::getAssigneeId, user.getId())
                .eq(CommunityWorkOrder::getStatus, 2)
                .ge(CommunityWorkOrder::getFinishTime, LocalDateTime.now().minusDays(7))));
        return item;
    }

    private Map<String, Object> alert(String level, String text) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("level", level);
        item.put("text", text);
        return item;
    }

    private String communityOf(String community) {
        return community == null || community.isBlank() ? UNASSIGNED_COMMUNITY : community;
    }

    private boolean inRange(LocalDateTime time, LocalDateTime start, LocalDateTime end) {
        return time != null && !time.isBefore(start) && time.isBefore(end);
    }

    private LocalDateTime parseDate(String value, boolean endOfDay) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            LocalDate day = LocalDate.parse(value.trim());
            return endOfDay ? day.plusDays(1).atStartOfDay() : day.atStartOfDay();
        } catch (Exception e) {
            return null;
        }
    }

    private String flywayVersion() {
        try {
            var current = flyway.info().current();
            return current == null ? "未初始化" : current.getVersion().getVersion();
        } catch (Exception e) {
            return "未知";
        }
    }

    private boolean dbOk() {
        try {
            Integer value = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return value != null && value == 1;
        } catch (Exception e) {
            return false;
        }
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
