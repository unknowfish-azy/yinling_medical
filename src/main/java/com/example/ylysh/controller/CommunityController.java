package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.CommunityConfirmOrderRequest;
import com.example.ylysh.dto.request.CommunityCreateRequest;
import com.example.ylysh.dto.request.CommunityCreateUserRequest;
import com.example.ylysh.dto.request.CommunityEscalateRequest;
import com.example.ylysh.dto.request.CommunityFinishRequest;
import com.example.ylysh.dto.request.CommunityNotifyDeviceRequest;
import com.example.ylysh.dto.request.CommunitySendMessageRequest;
import com.example.ylysh.dto.request.CommunityTransferRequest;
import com.example.ylysh.dto.request.CommunityUpdateUserStatusRequest;
import com.example.ylysh.entity.CareMessage;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.CommunityVisitEvidence;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.CommunityWorkOrderEvent;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.security.token.TokenVersionProvider;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.CareMessageService;
import com.example.ylysh.service.CommunityNotificationService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.CommunityWorkOrderEventService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderRiskIndex;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.IotEventService;
import com.example.ylysh.service.LocationService;
import com.example.ylysh.service.MedicationMetrics;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.VisitEvidenceService;
import com.example.ylysh.service.VoiceRecordService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 社区工作台：工单接单/完成、SLA 看板、老人与设备总览。
 * <p>
 * 仅 role=community 的令牌可访问，且所有数据按登录人所属社区隔离：
 * 网格员与社区医生只能看到本社区的老人、设备与工单。
 */
@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
public class CommunityController {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final CommunityWorkOrderService communityWorkOrderService;
    private final CommunityUserService communityUserService;
    private final ElderService elderService;
    private final IotDeviceService iotDeviceService;
    private final IotEventService iotEventService;
    private final LocationService locationService;
    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final RiskScoringService riskScoringService;
    private final NotificationService notificationService;
    private final EventStreamService eventStreamService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;
    private final CommunityWorkOrderEventService eventService;
    private final CommunityNotificationService notificationCenter;
    private final VisitEvidenceService visitEvidenceService;
    private final CareMessageService careMessageService;
    private final AuthorizationService authorizationService;
    private final TokenVersionProvider tokenVersionProvider;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /** 低电量阈值（百分比） */
    private static final int LOW_BATTERY = 20;

    /** 今日工作台每类待办最多返回几条；数量统计另算，不受这个上限影响 */
    private static final int PAGE_SIZE = 8;

    /**
     * 社区看板：工单状态、今日新增/完成、平均响应时长、SLA 超时与 7 日趋势，
     * 同时附带设备在线率与今日危险事件数。
     */
    @GetMapping("/dashboard")
    public Result<Map<String, Object>> dashboard() {
        List<Long> elderIds = communityElderIds();
        Map<String, Object> data = communityWorkOrderService.dashboard(UserContext.getUserId(), elderIds);

        List<IotDevice> devices = devicesOf(elderIds);
        long online = devices.stream().filter(device -> Integer.valueOf(1).equals(device.getStatus())).count();
        LocalDateTime todayStart = LocalDateTime.now().toLocalDate().atStartOfDay();
        List<String> deviceSns = devices.stream().map(IotDevice::getDeviceSn).collect(Collectors.toList());
        long dangerToday = deviceSns.isEmpty() ? 0 : iotEventService.count(Wrappers.<IotEvent>lambdaQuery()
                .eq(IotEvent::getLevel, "danger")
                .ge(IotEvent::getCreateTime, todayStart)
                .in(IotEvent::getDeviceSn, deviceSns));

        data.put("elders", elderIds.size());
        data.put("devices", devices.size());
        data.put("onlineDevices", online);
        // 一台设备都没绑时是「没有数据」，不是 100% 在线——驾驶舱同一指标也是这个口径
        data.put("deviceOnlineRate", devices.isEmpty() ? null
                : Math.round(online * 1000.0 / devices.size()) / 10.0);
        data.put("dangerToday", dangerToday);
        data.put("updatedAt", LocalDateTime.now().format(TIME_FORMATTER));
        return Result.ok(data);
    }

    /**
     * 今日工作台：把社区人员早上要处理的四类待办聚合成一屏。
     * <p>
     * 待接单 / 我在办 / 临期 / 超时工单全部来自工单服务同一份数据，风险老人复用风险引擎，
     * 不另算依从率；数字与工单列表页严格一致，避免"两处看到两个口径"。
     */
    @GetMapping("/today")
    public Result<Map<String, Object>> today() {
        Long me = UserContext.getUserId();
        List<Long> elderIds = communityElderIds();
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> data = new LinkedHashMap<>();

        // 未完成工单一次性取全，再按四种视角分组，避免重复查询与口径漂移
        List<Map<String, Object>> openOrders = communityWorkOrderService
                .listVo(null, false, me, elderIds).stream()
                .filter(vo -> !Integer.valueOf(2).equals(vo.get("status")))
                .collect(Collectors.toList());

        // 先按四种视角把全量分好组，再截断给列表用。
        // 直接对 limit(8) 之后的结果取 size，会把"30 单临期"显示成"8 单临期"——
        // 数字是页面容量而不是真实待办量，值守人员按它判断今天忙不忙就会看错。
        List<Map<String, Object>> waitAcceptAll = openOrders.stream()
                .filter(vo -> vo.get("assigneeId") == null)
                .sorted(Comparator.comparingInt((Map<String, Object> vo) -> riskRank(vo.get("riskLevel")))
                        .thenComparingLong(vo -> number(vo.get("remainingSeconds"))))
                .toList();
        List<Map<String, Object>> mineActiveAll = openOrders.stream()
                .filter(vo -> me != null && me.equals(vo.get("assigneeId")))
                .sorted(Comparator.comparingLong(vo -> number(vo.get("remainingSeconds"))))
                .toList();
        // 临期：1 小时内到期且尚未超时；超时：以 VO 的 overdue 为准。
        // 不能拿 remainingSeconds <= 0 判超时——没设 deadline 的单子这个值是 0，
        // 会被算成"已超时"，与列表页（同样看 overdue）给出两种结论。
        List<Map<String, Object>> dueSoonAll = openOrders.stream()
                .filter(vo -> {
                    long remaining = number(vo.get("remainingSeconds"));
                    return remaining > 0 && remaining <= 3600;
                })
                .sorted(Comparator.comparingLong(vo -> number(vo.get("remainingSeconds"))))
                .toList();
        List<Map<String, Object>> overdueAll = openOrders.stream()
                .filter(vo -> Boolean.TRUE.equals(vo.get("overdue")))
                .sorted(Comparator.comparingLong(vo -> number(vo.get("remainingSeconds"))))
                .toList();

        List<Map<String, Object>> waitAccept = head(waitAcceptAll, PAGE_SIZE);
        List<Map<String, Object>> mineActive = head(mineActiveAll, PAGE_SIZE);
        List<Map<String, Object>> dueSoon = head(dueSoonAll, PAGE_SIZE);
        List<Map<String, Object>> overdue = head(overdueAll, PAGE_SIZE);

        // 今日已完成工单
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        long finishedToday = communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getElderId, elderIds)
                .eq(CommunityWorkOrder::getStatus, 2)
                .ge(CommunityWorkOrder::getFinishTime, todayStart));

        // 重点关怀对象：直接复用风险名单（含依从率口径、预测与建议），取风险最高的几位
        List<Map<String, Object>> focus = riskElders().getData();
        List<Map<String, Object>> focusTop = focus == null ? List.of()
                : focus.stream().limit(6).collect(Collectors.toList());
        // riskVo 里的 level 是中文（"高风险"/"极高风险"），拿英文 "high" 去比永远为 0。
        // 分数与档位的唯一口径在 ElderRiskIndex.band()，高及以上才算重点关怀对象
        long highRisk = focus == null ? 0 : focus.stream()
                .filter(vo -> {
                    Object score = vo.get("score");
                    return score instanceof Number number
                            && ElderRiskIndex.band(number.intValue()) <= ElderRiskIndex.HIGH;
                }).count();

        // 设备异常：复用同一份告警服务，不在此另算电量/离线阈值
        List<Map<String, Object>> alerts = deviceAlerts().getData();
        List<Map<String, Object>> deviceTop = alerts == null ? List.of()
                : alerts.stream().limit(5).collect(Collectors.toList());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("waitAccept", waitAcceptAll.size());
        summary.put("mineActive", mineActiveAll.size());
        summary.put("dueSoon", dueSoonAll.size());
        summary.put("overdue", overdueAll.size());
        summary.put("finishedToday", finishedToday);
        summary.put("highRiskElders", highRisk);
        summary.put("deviceAlerts", alerts == null ? 0 : alerts.size());
        summary.put("unread", notificationCenter.unreadCount(me));

        data.put("summary", summary);
        data.put("waitAccept", waitAccept);
        data.put("mineActive", mineActive);
        data.put("dueSoon", dueSoon);
        data.put("overdue", overdue);
        data.put("focusElders", focusTop);
        data.put("deviceAlerts", deviceTop);
        data.put("updatedAt", now.format(TIME_FORMATTER));
        return Result.ok(data);
    }

    /** 只截断展示用列表，不影响上面的计数 */
    private static List<Map<String, Object>> head(List<Map<String, Object>> list, int size) {
        return list.size() <= size ? list : List.copyOf(list.subList(0, size));
    }

    /** 风险等级排序权重：high > medium > low */
    private int riskRank(Object level) {
        if ("high".equals(level)) {
            return 0;
        }
        if ("medium".equals(level)) {
            return 1;
        }
        return 2;
    }

    /**
     * 工单列表：status 为空查全部；mine=true 只看派给我的工单。
     */
    @GetMapping("/orders")
    public Result<List<Map<String, Object>>> orders(@RequestParam(required = false) Integer status,
                                                    @RequestParam(defaultValue = "false") boolean mine) {
        return Result.ok(communityWorkOrderService.listVo(status, mine,
                UserContext.getUserId(), communityElderIds()));
    }

    /**
     * 工单分页列表：支持关键词、来源、时间范围与状态筛选，避免工单量大时全量返回。
     */
    @GetMapping("/orders/page")
    public Result<Map<String, Object>> pageOrders(@RequestParam(required = false) Integer status,
                                                  @RequestParam(defaultValue = "false") boolean mine,
                                                  @RequestParam(required = false) String keyword,
                                                  @RequestParam(required = false) String source,
                                                  @RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String to,
                                                  @RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "10") int size) {
        return Result.ok(communityWorkOrderService.pageOrders(status, mine, UserContext.getUserId(),
                communityElderIds(), keyword, source, from, to, page, size));
    }

    /** 工单处理时间线：建单、接单、转派、升级、完成、家属确认全过程留痕 */
    @GetMapping("/orders/{id}/timeline")
    public Result<List<CommunityWorkOrderEvent>> timeline(@PathVariable Long id) {
        if (!orderInCommunity(id)) {
            return Result.fail("无权查看该工单");
        }
        return Result.ok(eventService.timeline(id));
    }

    /**
     * 升级上报：现场无法独立处置时上报街道或联动急救，并可标记需要上门。
     */
    @PostMapping("/orders/{id}/escalate")
    public Result<Void> escalate(@PathVariable Long id,
                                 @RequestBody(required = false) @Valid CommunityEscalateRequest body) {
        if (!orderInCommunity(id)) {
            auditDenied("community.order.escalate.denied", id);
            return Result.fail("无权处理该工单");
        }
        String level = body == null ? "street" : body.level();
        String reason = body == null ? null : body.reason();
        boolean visitRequired = body != null && Boolean.TRUE.equals(body.visitRequired());
        boolean ok = communityWorkOrderService.escalate(id, UserContext.getUserId(), level, reason, visitRequired);
        if (!ok) {
            return Result.fail("升级失败：工单已完成或状态不允许");
        }
        CommunityWorkOrder order = communityWorkOrderService.getById(id);
        auditLogService.record("community.order.escalate", "community_work_order", id,
                "升级上报：" + order.getOrderNo() + "｜" + order.getEscalateReason(), order.getElderId());
        notifyFamily(order, "escalated");
        return Result.ok();
    }

    /**
     * 接单：把工单状态置为处理中，并记录首次响应时间。
     */
    @PostMapping("/orders/{id}/accept")
    public Result<Void> accept(@PathVariable Long id) {
        if (!orderInCommunity(id)) {
            auditDenied("community.order.accept.denied", id);
            return Result.fail("无权处理该工单");
        }
        boolean ok = communityWorkOrderService.accept(id, UserContext.getUserId());
        if (!ok) {
            return Result.fail("接单失败：工单已被他人接单或已完成");
        }
        CommunityWorkOrder order = communityWorkOrderService.getById(id);
        auditLogService.record("community.order.accept", "community_work_order", id,
                "接单：" + order.getOrderNo() + "｜" + order.getTitle(), order.getElderId());
        notifyFamily(order, "accepted");
        return Result.ok();
    }

    /**
     * 完成工单：记录处理结果备注，形成社区干预闭环。
     */
    @PostMapping("/orders/{id}/finish")
    public Result<Void> finish(@PathVariable Long id,
                               @RequestBody(required = false) @Valid CommunityFinishRequest body) {
        if (!orderInCommunity(id)) {
            auditDenied("community.order.finish.denied", id);
            return Result.fail("无权处理该工单");
        }
        String remark = body == null ? null : body.remark();
        boolean ok = communityWorkOrderService.finish(id, UserContext.getUserId(), remark);
        if (!ok) {
            return Result.fail("完成失败：工单已被他人接单或已完成");
        }
        CommunityWorkOrder order = communityWorkOrderService.getById(id);
        auditLogService.record("community.order.finish", "community_work_order", id,
                "处置完成：" + order.getOrderNo() + "｜" + (order.getFinishRemark() == null ? "" : order.getFinishRemark()),
                order.getElderId());
        notifyFamily(order, "finished");
        return Result.ok();
    }

    /**
     * 家属回访登记：社区人员上门或电话联系家属后，代登记回访结果。
     * <p>
     * 管理端「质量治理」里的家属回访确认率数的就是这里的 confirmStatus。
     * 如果社区端不提供登记入口，那个指标只会一直往下掉，整改建议也就无从下手。
     */
    @PostMapping("/orders/{id}/confirm")
    public Result<Void> confirmOrder(@PathVariable Long id,
                                     @RequestBody(required = false) @Valid CommunityConfirmOrderRequest body) {
        if (!orderInCommunity(id)) {
            auditDenied("community.order.confirm.denied", id);
            return Result.fail("无权处理该工单");
        }
        int status = body != null && body.confirmStatus() != null ? body.confirmStatus() : 0;
        if (status != 1 && status != 2) {
            return Result.fail("请选择家属回访结果：已确认或有异议");
        }
        String remark = body == null ? null : body.remark();
        CommunityUser staff = communityUserService.getById(UserContext.getUserId());
        String staffName = staff == null ? null : staff.getRealName();
        String role = staff == null || staff.getRole() == null ? "grid" : staff.getRole();
        boolean ok = communityWorkOrderService.confirmByStaff(
                id, UserContext.getUserId(), staffName, role, status, remark);
        if (!ok) {
            return Result.fail("登记失败：只有已完成的工单可以登记回访结果");
        }
        CommunityWorkOrder order = communityWorkOrderService.getById(id);
        auditLogService.record("community.order.confirm", "community_work_order", id,
                "登记家属回访：" + order.getOrderNo() + "｜" + (status == 1 ? "已确认" : "有异议")
                        + (remark == null || remark.isBlank() ? "" : "｜" + remark),
                order.getElderId());
        return Result.ok();
    }

    /**
     * 现场存证：上门处置后拍照、写说明，并把当时的定位一并留下。
     * <p>
     * 照片只写服务器本地目录，接口不返回路径，读图统一走 {@link #evidenceFile}。
     * 定位由浏览器上报，取不到就留空——不写 0,0，否则地图上会出现一批指到海里的点。
     */
    @PostMapping("/orders/{id}/evidence")
    public Result<Map<String, Object>> addEvidence(@PathVariable Long id,
                                                   @RequestParam(value = "photo", required = false) MultipartFile photo,
                                                   @RequestParam(value = "note", required = false) String note,
                                                   @RequestParam(value = "latitude", required = false) Double latitude,
                                                   @RequestParam(value = "longitude", required = false) Double longitude,
                                                   @RequestParam(value = "address", required = false) String address) {
        CommunityWorkOrder order = id == null ? null : communityWorkOrderService.getById(id);
        if (order == null || !communityElderIds().contains(order.getElderId())) {
            auditDenied("community.order.evidence.denied", id);
            return Result.fail("无权为该工单上传存证");
        }
        // 存证会写进工单闭环记录，归属校验与完成/转派保持一致
        if (!communityWorkOrderService.canOperate(id, UserContext.getUserId())) {
            auditDenied("community.order.evidence.denied", id);
            return Result.fail("只有当前处理人可上传该工单存证");
        }
        CommunityUser staff = communityUserService.getById(UserContext.getUserId());
        Elder elder = elderService.getById(order.getElderId());
        CommunityVisitEvidence saved;
        try {
            saved = visitEvidenceService.save(id, order.getElderId(),
                    elder == null ? null : elder.getCommunity(),
                    UserContext.getUserId(), staff == null ? null : staff.getRealName(),
                    photo, note, latitude, longitude, address);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
        eventService.record(id, "evidence", saved.isHasPhoto() ? "上传现场照片" : "补充处置说明",
                UserContext.getUserId(), staff == null ? null : staff.getRealName(),
                staff == null || staff.getRole() == null ? "grid" : staff.getRole(), saved.getNote());
        auditLogService.record("community.order.evidence", "community_work_order", id,
                "现场存证：" + order.getOrderNo() + "｜" + (saved.isHasPhoto() ? "照片" : "说明")
                        + (saved.getAddress() == null ? "" : "｜" + saved.getAddress()),
                order.getElderId());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", saved.getId());
        data.put("kind", saved.getKind());
        data.put("hasPhoto", saved.isHasPhoto());
        data.put("note", saved.getNote());
        data.put("address", saved.getAddress());
        data.put("latitude", saved.getLatitude());
        data.put("longitude", saved.getLongitude());
        data.put("staffName", saved.getStaffName());
        data.put("createdAt", saved.getCreatedAt() == null ? null
                : saved.getCreatedAt().format(TIME_FORMATTER));
        return Result.ok(data);
    }

    /**
     * 某张工单的现场存证列表，时间正序。
     */
    @GetMapping("/orders/{id}/evidence")
    public Result<List<CommunityVisitEvidence>> evidenceList(@PathVariable Long id) {
        CommunityWorkOrder order = id == null ? null : communityWorkOrderService.getById(id);
        if (order == null || !orderInCommunity(id)
                || !authorizationService.canAccessAndAudit(UserContext.getUserId(),
                UserContext.ROLE_COMMUNITY, order.getElderId(),
                CaregiverAuthorization.DOMAIN_PHOTO, CaregiverAuthorization.ACTION_READ,
                "community_work_order", String.valueOf(id))) {
            return Result.fail("无权查看该工单存证");
        }
        return Result.ok(visitEvidenceService.listByOrder(id));
    }

    /**
     * 读取存证照片。必须带登录态且工单属于本社区，
     * 不允许把 uploadDir 映射成静态资源——那样知道路径就能看到老人居家照片。
     */
    @GetMapping("/orders/{id}/evidence/{evidenceId}/file")
    public ResponseEntity<Resource> evidenceFile(@PathVariable Long id, @PathVariable Long evidenceId) {
        CommunityWorkOrder order = id == null ? null : communityWorkOrderService.getById(id);
        if (order == null || !orderInCommunity(id)
                || !authorizationService.canAccessAndAudit(UserContext.getUserId(),
                UserContext.ROLE_COMMUNITY, order.getElderId(),
                CaregiverAuthorization.DOMAIN_PHOTO, CaregiverAuthorization.ACTION_READ,
                "community_visit_evidence", String.valueOf(evidenceId))) {
            return ResponseEntity.status(403).build();
        }
        CommunityVisitEvidence evidence = visitEvidenceService.getById(evidenceId);
        if (evidence == null || !id.equals(evidence.getOrderId())) {
            return ResponseEntity.notFound().build();
        }
        Path path = visitEvidenceService.fileOf(evidenceId);
        if (path == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(mediaTypeOf(path))
                // 存证属于敏感资料，只允许浏览器私有缓存，不进共享缓存
                .cacheControl(CacheControl.maxAge(10, TimeUnit.MINUTES).cachePrivate())
                .body(new FileSystemResource(path));
    }

    /**
     * 家属沟通会话：社区人员与家属围绕该老人的双向留言。
     */
    @GetMapping("/elders/{id}/messages")
    public Result<Map<String, Object>> messages(@PathVariable Long id,
                                                @RequestParam(value = "limit", defaultValue = "100") int limit) {
        if (!communityElderIds().contains(id)) {
            return Result.fail("无权查看该老人的沟通记录");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messages", careMessageService.thread(id, limit));
        data.put("unreadCommunity", careMessageService.unreadForCommunity(id));
        data.put("unreadFamily", careMessageService.unreadForFamily(id));
        return Result.ok(data);
    }

    /**
     * 社区人员给家属留言。可选挂到某张工单上，便于家属对着具体事件回复。
     */
    @PostMapping("/elders/{id}/messages")
    public Result<CareMessage> sendMessage(@PathVariable Long id,
                                           @RequestBody(required = false) @Valid CommunitySendMessageRequest body) {
        Elder elder = id == null ? null : elderService.getById(id);
        if (elder == null || !communityElderIds().contains(id)) {
            return Result.fail("无权为该老人发送消息");
        }
        String content = body == null ? null : body.content();
        Long orderId = body == null ? null : body.orderId();
        if (orderId != null && !orderInCommunity(orderId)) {
            return Result.fail("关联工单不属于本社区");
        }
        CommunityUser staff = communityUserService.getById(UserContext.getUserId());
        if (staff == null) {
            return Result.fail("登录状态已失效，请重新登录");
        }
        CareMessage message;
        try {
            message = careMessageService.append(id, orderId, elder.getCommunity(),
                    "community", UserContext.getUserId(), staff.getRealName(), content);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
        auditLogService.record("community.message.send", "elder", id,
                "给家属留言：" + abbreviate(content, 60), id);
        notifyFamilyMessage(elder, staff.getRealName(), content, message.getId());
        return Result.ok(message);
    }

    /**
     * 社区侧已读：点开会话后把社区未读清零。返回本次清掉的条数。
     */
    @PostMapping("/elders/{id}/messages/read")
    public Result<Map<String, Object>> readMessages(@PathVariable Long id) {
        if (!communityElderIds().contains(id)) {
            return Result.fail("无权操作该老人的沟通记录");
        }
        int updated = careMessageService.markReadByCommunity(id);
        return Result.ok(Map.of("updated", updated));
    }

    /**
     * 家属侧有新留言时推一条站内提醒，让家属知道去会话里看。
     * 推送失败不能影响留言本身已经落库这件事。
     */
    private void notifyFamilyMessage(Elder elder, String staffName, String content, Long messageId) {
        try {
            notificationService.notifyElderFamily(elder.getId(), NotificationService.SEVERITY_INFO,
                    "care-message:" + elder.getId() + ":" + messageId,
                    "「" + elder.getName() + "」社区留言",
                    (staffName == null ? "社区工作人员" : staffName) + "：" + abbreviate(content, 80));
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(CommunityController.class)
                    .warn("家属留言提醒推送失败，elderId={}：{}", elder.getId(), e.getMessage());
        }
    }

    private MediaType mediaTypeOf(Path path) {
        String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".png")) {
            return MediaType.IMAGE_PNG;
        }
        if (name.endsWith(".webp")) {
            return MediaType.parseMediaType("image/webp");
        }
        if (name.endsWith(".heic")) {
            return MediaType.parseMediaType("image/heic");
        }
        return MediaType.IMAGE_JPEG;
    }

    private String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "…";
    }

    /**
     * 手工建单：社区人员发现漏服、情绪异常等情况时可主动发起关怀工单。
     */
    @PostMapping("/orders")
    public Result<Map<String, Object>> create(@Valid @RequestBody CommunityCreateRequest body) {
        Long elderId = body.elderId();
        Elder elder = elderId == null ? null : elderService.getById(elderId);
        if (elder == null || !communityElderIds().contains(elder.getId())) {
            return Result.fail("请选择本社区需要关怀的老人");
        }
        String title = body.title();
        if (title.isBlank()) {
            return Result.fail("请填写工单标题");
        }
        // 上门关怀与普通关怀属于不同事项，允许同一老人当天并行处理
        String source = "visit".equals(body.source()) ? "visit" : "manual";
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        long openToday = communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .eq(CommunityWorkOrder::getElderId, elder.getId())
                .eq(CommunityWorkOrder::getSource, source)
                .ne(CommunityWorkOrder::getStatus, 2)
                .ge(CommunityWorkOrder::getCreateTime, todayStart));
        if (openToday > 0) {
            return Result.fail("该老人今天已有同类型的未完成工单，请直接在工单列表中跟进");
        }
        String riskLevel = body.riskLevel();
        CommunityWorkOrder order = communityWorkOrderService.createOrder(elder.getId(), elder.getName(),
                elder.getPhone(), source, title.trim(), body.content(),
                riskLevel.isBlank() ? "medium" : riskLevel);
        auditLogService.record("community.order.create", "community_work_order", order.getId(),
                "手工建单：" + order.getOrderNo() + "｜" + order.getTitle(), order.getElderId());
        notifyFamily(order, "created");
        return Result.ok(Map.of("id", order.getId(), "orderNo", order.getOrderNo(),
                "deadline", String.valueOf(order.getDeadline())));
    }

    /**
     * 重点关怀名单：对本社区老人逐一计算 AI 风险分，按风险从高到低返回。
     * 复用药用风险引擎（五维评分 + 个体基线 + 24 小时漏服预测），
     * 让网格员与社区医生先看最需要关注的人，而不是被动等工单。
     */
    @GetMapping("/elders/risk")
    public Result<List<Map<String, Object>>> riskElders() {
        List<Elder> elders = communityElders();
        if (elders.isEmpty()) {
            return Result.ok(List.of());
        }
        List<Long> elderIds = elders.stream().map(Elder::getId).collect(Collectors.toList());
        LocalDateTime from = LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS);
        Map<Long, List<VoiceRecord>> recordsByElder = voiceRecordService.list(
                        Wrappers.<VoiceRecord>lambdaQuery()
                                .in(VoiceRecord::getElderId, elderIds)
                                .ge(VoiceRecord::getCreatedAt, from))
                .stream()
                .collect(Collectors.groupingBy(VoiceRecord::getElderId));
        Map<Long, List<MedicationPlan>> plansByElder = medicationPlanService.list(
                        Wrappers.<MedicationPlan>lambdaQuery()
                                .in(MedicationPlan::getElderId, elderIds)
                                .eq(MedicationPlan::getStatus, 1))
                .stream()
                .collect(Collectors.groupingBy(MedicationPlan::getElderId));

        List<Map<String, Object>> data = new ArrayList<>(elders.size());
        for (Elder elder : elders) {
            Map<String, Object> risk = riskScoringService.analyze(elder.getId(), elder.getName(),
                    recordsByElder.getOrDefault(elder.getId(), List.of()),
                    plansByElder.getOrDefault(elder.getId(), List.of()));
            data.add(riskVo(elder, risk));
        }
        data.sort((left, right) -> {
            int byScore = Long.compare(number(right.get("score")), number(left.get("score")));
            return byScore != 0 ? byScore : Long.compare(number(right.get("missed")), number(left.get("missed")));
        });
        return Result.ok(data);
    }

    /**
     * 老人健康档案：风险评分、14 天趋势、用药计划、实时位置、设备与最近工单。
     * 社区医生据此判断是否需要上门或调整用药方案。
     */
    @GetMapping("/elders/{id}/profile")
    public Result<Map<String, Object>> elderProfile(@PathVariable Long id) {
        Elder elder = id == null ? null : elderService.getById(id);
        if (elder == null || !communityElderIds().contains(id)) {
            return Result.fail("无权查看该老人档案");
        }
        LocalDateTime from = LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, id)
                .ge(VoiceRecord::getCreatedAt, from));
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, id)
                .eq(MedicationPlan::getStatus, 1)
                .orderByAsc(MedicationPlan::getRemindTime));
        Map<String, Object> risk = riskScoringService.analyze(id, elder.getName(), records, plans);

        Map<String, Object> basic = new LinkedHashMap<>();
        basic.put("id", elder.getId());
        basic.put("name", elder.getName());
        basic.put("age", elder.getAge());
        basic.put("phone", elder.getPhone());
        basic.put("community", elder.getCommunity());
        basic.put("homeAddress", elder.getHomeAddress());

        List<Map<String, Object>> planItems = new ArrayList<>(plans.size());
        for (MedicationPlan plan : plans) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", plan.getId());
            item.put("medicineName", plan.getMedicineName());
            item.put("dosage", plan.getDosage());
            item.put("remindTime", plan.getRemindTime() == null ? null
                    : plan.getRemindTime().format(DateTimeFormatter.ofPattern("HH:mm")));
            item.put("stockQuantity", plan.getStockQuantity());
            item.put("unitsPerDose", plan.getUnitsPerDose());
            item.put("remark", plan.getRemark());
            planItems.add(item);
        }

        List<Map<String, Object>> recentOrders = communityWorkOrderService.listVo(null, false,
                UserContext.getUserId(), List.of(id));
        if (recentOrders.size() > 5) {
            recentOrders = new ArrayList<>(recentOrders.subList(0, 5));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elder", basic);
        data.put("risk", risk);
        // 用药明细属于医疗敏感信息，仅社区医生与管理员可查看
        data.put("plans", medicalVisible() ? planItems : List.of());
        data.put("plansRestricted", !medicalVisible());
        data.put("location", locationService.latest(id));
        data.put("devices", devicesOf(List.of(id)).stream()
                .map(device -> deviceVo(device, Map.of(id, elder.getName())))
                .collect(Collectors.toList()));
        data.put("recentOrders", recentOrders);

        // 360° 补充：家属联系人 + 关怀时间线 + 近 14 天服药结果分布。
        // 依从率本身不在这里重算——沿用上面 risk.stats 的统一口径；分布只回答
        // "每天收到几条确认 / 标记了几条漏服"，不把"没记录"当成没吃药。
        data.put("contacts", familyElderService.memberViews(id).stream()
                .filter(contact -> Integer.valueOf(1).equals(contact.get("status")))
                .limit(6).collect(Collectors.toList()));
        data.put("careTimeline", careTimeline(id, recentOrders, from));
        data.put("resultTrend", resultTrend(records, from));
        return Result.ok(data);
    }

    /**
     * 关怀时间线：工单流转事件 + 近 14 天的关键服药记录合成一条按时间倒序的流，
     * 让社区人员打开档案就知道"最近为这位老人做过什么、发生过什么"。
     */
    private List<Map<String, Object>> careTimeline(Long elderId,
                                                    List<Map<String, Object>> recentOrders,
                                                    LocalDateTime from) {
        List<Map<String, Object>> items = new ArrayList<>();
        // 工单事件：取每张工单的时间线，带工单标题与处理人
        for (Map<String, Object> order : recentOrders) {
            Object orderIdValue = order.get("id");
            if (!(orderIdValue instanceof Number number)) {
                continue;
            }
            for (CommunityWorkOrderEvent event : eventService.timeline(number.longValue())) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("time", event.getCreatedAt());
                item.put("type", "order");
                item.put("title", event.getActionLabel());
                item.put("detail", stringValue(order.get("title"))
                        + (event.getRemark() == null || event.getRemark().isBlank()
                        ? "" : "｜" + event.getRemark()));
                item.put("actor", event.getOperatorName());
                items.add(item);
            }
        }
        // 关键服药记录：已确认与漏服才进时间线；待确认/转写中不是"照护动作"
        List<VoiceRecord> keyRecords = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, from)
                .in(VoiceRecord::getStatus, VoiceRecord.STATUS_CONFIRMED,
                        VoiceRecord.STATUS_SUSPECTED, VoiceRecord.STATUS_SEVERE)
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT 12"));
        for (VoiceRecord record : keyRecords) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("time", record.getCreatedAt());
            item.put("type", "record");
            int status = record.getStatus() == null ? -1 : record.getStatus();
            item.put("title", status == VoiceRecord.STATUS_CONFIRMED ? "已确认服药"
                    : status == VoiceRecord.STATUS_SUSPECTED ? "疑似漏服" : "严重漏服");
            item.put("detail", record.getAsrText() == null ? "" : record.getAsrText());
            item.put("actor", "语音记录");
            items.add(item);
        }
        items.sort((left, right) -> {
            Object a = left.get("time");
            Object b = right.get("time");
            if (!(a instanceof LocalDateTime) || !(b instanceof LocalDateTime)) {
                return 0;
            }
            return ((LocalDateTime) b).compareTo((LocalDateTime) a);
        });
        if (items.size() > 20) {
            return new ArrayList<>(items.subList(0, 20));
        }
        return items;
    }

    /** 近 14 天逐日的确认 / 漏服 / 待确认条数分布，口径只认记录状态 */
    private List<Map<String, Object>> resultTrend(List<VoiceRecord> records, LocalDateTime from) {
        Map<LocalDate, long[]> byDay = new java.util.TreeMap<>();
        for (int i = 13; i >= 0; i--) {
            byDay.put(LocalDate.now().minusDays(i), new long[3]);
        }
        for (VoiceRecord record : records) {
            if (record.getCreatedAt() == null) {
                continue;
            }
            LocalDate day = record.getCreatedAt().toLocalDate();
            long[] bucket = byDay.get(day);
            if (bucket == null || record.getStatus() == null) {
                continue;
            }
            int status = record.getStatus();
            if (status == VoiceRecord.STATUS_CONFIRMED) {
                bucket[0]++;
            } else if (status == VoiceRecord.STATUS_SUSPECTED || status == VoiceRecord.STATUS_SEVERE) {
                bucket[1]++;
            } else if (status == VoiceRecord.STATUS_PENDING) {
                bucket[2]++;
            }
        }
        List<Map<String, Object>> data = new ArrayList<>(byDay.size());
        byDay.forEach((day, bucket) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", day.format(DateTimeFormatter.ofPattern("MM-dd")));
            item.put("confirmed", bucket[0]);
            item.put("missed", bucket[1]);
            item.put("pending", bucket[2]);
            data.add(item);
        });
        return data;
    }

    /**
     * 本社区工作人员列表：工单转派时选择目标处理人。
     */
    @GetMapping("/staff")
    public Result<List<Map<String, Object>>> staff() {
        CommunityUser me = communityUserService.getById(UserContext.getUserId());
        if (me == null || me.getCommunity() == null || me.getCommunity().isBlank()) {
            return Result.ok(List.of());
        }
        // 分级处置：网格员只能把工单向上转派给社区医生，医生可转派给同社区任何人
        boolean grid = me.getRole() == null || "grid".equals(me.getRole());
        List<Map<String, Object>> data = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                        .eq(CommunityUser::getCommunity, me.getCommunity())
                        .eq(CommunityUser::getStatus, 1)
                        .eq(grid, CommunityUser::getRole, "doctor"))
                .stream()
                .map(user -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", user.getId());
                    item.put("realName", user.getRealName());
                    item.put("username", user.getUsername());
                    item.put("role", user.getRole());
                    item.put("roleLabel", roleLabel(user.getRole()));
                    item.put("phone", user.getPhone());
                    return item;
                })
                .collect(Collectors.toList());
        return Result.ok(data);
    }

    /**
     * 工单转派：网格员与社区医生之间协同处置，转派后保留原 SLA 时限。
     */
    @PostMapping("/orders/{id}/transfer")
    public Result<Void> transfer(@PathVariable Long id,
                                 @RequestBody(required = false) @Valid CommunityTransferRequest body) {
        if (!orderInCommunity(id)) {
            auditDenied("community.order.transfer.denied", id);
            return Result.fail("无权处理该工单");
        }
        Long targetId = body == null ? null : body.targetUserId();
        if (targetId == null) {
            return Result.fail("请选择转派对象");
        }
        CommunityUser me = communityUserService.getById(UserContext.getUserId());
        CommunityUser target = communityUserService.getById(targetId);
        if (me != null && target != null && !"doctor".equals(me.getRole())
                && !"doctor".equals(target.getRole())) {
            return Result.fail("网格员仅可将工单转派给社区医生，如需同级协同请联系管理员调整角色");
        }
        boolean ok = communityWorkOrderService.transfer(id, UserContext.getUserId(), targetId);
        if (!ok) {
            return Result.fail("转派失败：仅当前处理人可转派，且目标须为同社区启用人员");
        }
        CommunityWorkOrder order = communityWorkOrderService.getById(id);
        auditLogService.record("community.order.transfer", "community_work_order", id,
                "转派：" + order.getOrderNo() + " → " + order.getAssigneeName(), order.getElderId());
        return Result.ok();
    }

    /**
     * 社区协同考核：按 7 天 / 30 天统计每位工作人员的接单量、完成量、超时数与平均响应时长，
     * 并给出团队汇总。数据仅限本社区工单。
     */
    @GetMapping("/performance")
    public Result<Map<String, Object>> performance(@RequestParam(defaultValue = "7") int days) {
        CommunityUser me = communityUserService.getById(UserContext.getUserId());
        if (me == null || me.getCommunity() == null || me.getCommunity().isBlank()) {
            return Result.ok(Map.of());
        }
        List<CommunityUser> staff = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getCommunity, me.getCommunity())
                .eq(CommunityUser::getStatus, 1));
        return Result.ok(communityWorkOrderService.performance(communityElderIds(), days, staff));
    }

    /**
     * 今日风险事件：本社区设备近 24 小时的 warning/danger 事件，供预警中心点击联动老人档案。
     */
    @GetMapping("/events/recent")
    public Result<List<Map<String, Object>>> recentEvents(@RequestParam(defaultValue = "20") int limit) {
        List<IotDevice> devices = devicesOf(communityElderIds());
        if (devices.isEmpty()) {
            return Result.ok(List.of());
        }
        Map<String, IotDevice> deviceBySn = devices.stream()
                .collect(Collectors.toMap(IotDevice::getDeviceSn, device -> device, (a, b) -> a));
        Map<Long, String> elderNames = communityElders().stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        int size = Math.min(Math.max(limit, 1), 50);
        List<IotEvent> events = iotEventService.list(Wrappers.<IotEvent>lambdaQuery()
                .in(IotEvent::getDeviceSn, deviceBySn.keySet())
                .in(IotEvent::getLevel, "warning", "danger")
                .ge(IotEvent::getCreateTime, LocalDateTime.now().minusHours(24))
                .orderByDesc(IotEvent::getCreateTime)
                .last("LIMIT " + size));
        List<Map<String, Object>> data = new ArrayList<>(events.size());
        for (IotEvent event : events) {
            IotDevice device = deviceBySn.get(event.getDeviceSn());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", event.getId());
            item.put("elderId", event.getElderId() != null ? event.getElderId()
                    : device == null ? null : device.getElderId());
            item.put("elderName", elderNames.get(item.get("elderId")));
            item.put("deviceSn", event.getDeviceSn());
            item.put("deviceName", device == null ? "IoT 设备" : device.getDeviceName());
            item.put("eventType", event.getEventType());
            item.put("level", event.getLevel());
            item.put("valueText", event.getValueText());
            item.put("createTime", event.getCreateTime());
            data.add(item);
        }
        return Result.ok(data);
    }

    /**
     * 老人当天轨迹：里程、外出时长、最远离家距离与停留点摘要，用于社区上门与走失排查。
     */
    @GetMapping("/elders/{id}/track")
    public Result<Map<String, Object>> elderTrack(@PathVariable Long id,
                                                  @RequestParam(required = false) String date) {
        if (id == null || !communityElderIds().contains(id)) {
            return Result.fail("无权查看该老人轨迹");
        }
        LocalDate day;
        try {
            day = date == null || date.isBlank() ? LocalDate.now() : LocalDate.parse(date);
        } catch (Exception e) {
            return Result.fail("日期格式应为 yyyy-MM-dd");
        }
        return Result.ok(locationService.track(id, day));
    }

    /**
     * 老人档案列表：手工建单时选择对象，只返回本社区老人。
     */
    @GetMapping("/elders")
    public Result<List<Map<String, Object>>> elders() {
        List<Map<String, Object>> data = communityElders().stream().map(elder -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", elder.getId());
            item.put("name", elder.getName());
            item.put("age", elder.getAge());
            item.put("phone", elder.getPhone());
            item.put("community", elder.getCommunity());
            return item;
        }).collect(Collectors.toList());
        return Result.ok(data);
    }

    /**
     * 设备总览：在线状态、电量与最近一条事件，帮助社区人员判断设备是否可用。
     */
    @GetMapping("/devices")
    public Result<List<Map<String, Object>>> devices() {
        List<Long> elderIds = communityElderIds();
        List<IotDevice> devices = devicesOf(elderIds);
        Map<Long, String> elderNames = communityElders().stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        List<Map<String, Object>> data = devices.stream()
                .map(device -> deviceVo(device, elderNames))
                .collect(Collectors.toList());
        return Result.ok(data);
    }

    /**
     * 设备异常清单：离线、低电量、长时间无数据以及近 24 小时危险事件，
     * 让社区人员主动巡检设备，而不是等老人失联后才发现。
     */
    @GetMapping("/devices/alerts")
    public Result<List<Map<String, Object>>> deviceAlerts() {
        List<Long> elderIds = communityElderIds();
        List<IotDevice> devices = devicesOf(elderIds);
        if (devices.isEmpty()) {
            return Result.ok(List.of());
        }
        Map<Long, String> elderNames = communityElders().stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime dangerFrom = now.minusHours(24);
        LocalDateTime staleBefore = now.minusHours(24);
        List<Map<String, Object>> data = new ArrayList<>();
        for (IotDevice device : devices) {
            List<String> issues = new ArrayList<>();
            String level = "warning";
            if (!Integer.valueOf(1).equals(device.getStatus())) {
                issues.add("设备离线");
            }
            if (device.getBattery() != null && device.getBattery() <= LOW_BATTERY) {
                issues.add("电量仅 " + device.getBattery() + "%");
            }
            if (device.getLastSeen() == null || device.getLastSeen().isBefore(staleBefore)) {
                issues.add("超过 24 小时无数据上报");
            }
            IotEvent danger = iotEventService.getOne(Wrappers.<IotEvent>lambdaQuery()
                    .eq(IotEvent::getDeviceSn, device.getDeviceSn())
                    .eq(IotEvent::getLevel, "danger")
                    .ge(IotEvent::getCreateTime, dangerFrom)
                    .orderByDesc(IotEvent::getCreateTime)
                    .last("LIMIT 1"));
            if (danger != null) {
                issues.add("近 24 小时危险事件：" + (danger.getValueText() == null
                        ? danger.getEventType() : danger.getValueText()));
                level = "danger";
            }
            if (issues.isEmpty()) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("deviceSn", device.getDeviceSn());
            item.put("deviceName", device.getDeviceName());
            item.put("deviceType", device.getDeviceType());
            item.put("elderId", device.getElderId());
            item.put("elderName", elderNames.get(device.getElderId()));
            item.put("status", device.getStatus());
            item.put("battery", device.getBattery());
            item.put("lastSeen", device.getLastSeen());
            item.put("issues", issues);
            item.put("level", level);
            item.put("suggestion", "danger".equals(level)
                    ? "建议立即联系老人或上门查看设备"
                    : "建议电话提醒老人检查设备");
            data.add(item);
        }
        data.sort((left, right) -> "danger".equals(right.get("level")) ? 1 : -1);
        return Result.ok(data);
    }

    /**
     * 设备提醒：向绑定家属与老人推送设备异常说明，并记录社区操作留痕。
     */
    @PostMapping("/devices/{sn}/notify")
    public Result<Void> notifyDevice(@PathVariable String sn,
                                     @RequestBody(required = false) @Valid CommunityNotifyDeviceRequest body) {
        IotDevice device = iotDeviceService.getOne(Wrappers.<IotDevice>lambdaQuery()
                .eq(IotDevice::getDeviceSn, sn)
                .last("LIMIT 1"));
        if (device == null || device.getElderId() == null
                || !communityElderIds().contains(device.getElderId())) {
            return Result.fail("无权操作该设备");
        }
        String message = body == null ? "" : body.message();
        String content = message.isBlank()
                ? "社区检测到「" + device.getDeviceName() + "」状态异常（离线或电量不足），请协助检查设备是否正常佩戴与充电。"
                : message.trim();
        notificationService.notifyElderFamily(device.getElderId(), NotificationService.SEVERITY_WARNING,
                "community-device:" + device.getDeviceSn() + ":" + LocalDate.now(),
                "设备异常提醒", content);
        notificationCenter.notifyCommunity(communityName(), "device",
                "已提醒家属检查设备：" + device.getDeviceName(), content, null, device.getElderId());
        auditLogService.record("community.device.notify", "iot_device", device.getId(),
                "设备提醒：" + device.getDeviceSn() + "｜" + content, device.getElderId());
        return Result.ok();
    }

    /**
     * 站内消息中心：工单流转、设备异常、SLA 超时等持久化待办。
     */
    @GetMapping("/notifications")
    public Result<List<Map<String, Object>>> notifications(@RequestParam(defaultValue = "false") boolean unreadOnly,
                                                           @RequestParam(defaultValue = "30") int limit) {
        return Result.ok(notificationCenter.listMessages(UserContext.getUserId(), unreadOnly, limit));
    }

    @GetMapping("/notifications/unread-count")
    public Result<Map<String, Object>> unreadCount() {
        return Result.ok(Map.of("count", notificationCenter.unreadCount(UserContext.getUserId())));
    }

    @PostMapping("/notifications/{id}/read")
    public Result<Void> readNotification(@PathVariable Long id) {
        return notificationCenter.markRead(UserContext.getUserId(), id) ? Result.ok() : Result.fail("消息不存在");
    }

    @PostMapping("/notifications/read-all")
    public Result<Map<String, Object>> readAllNotifications() {
        return Result.ok(Map.of("updated", notificationCenter.markAllRead(UserContext.getUserId())));
    }

    /**
     * 团队账号管理：仅社区管理员可新增人员、启停账号与重置密码。
     */
    @GetMapping("/admin/users")
    public Result<List<Map<String, Object>>> adminUsers() {
        if (!isAdmin()) {
            return Result.fail("仅社区管理员可管理账号");
        }
        List<Map<String, Object>> data = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                        .eq(CommunityUser::getCommunity, communityName())
                        .orderByAsc(CommunityUser::getId))
                .stream()
                .map(user -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", user.getId());
                    item.put("username", user.getUsername());
                    item.put("realName", user.getRealName());
                    item.put("role", user.getRole());
                    item.put("roleLabel", roleLabel(user.getRole()));
                    item.put("phone", user.getPhone());
                    item.put("status", user.getStatus());
                    item.put("createdAt", user.getCreatedAt());
                    return item;
                })
                .collect(Collectors.toList());
        return Result.ok(data);
    }

    @PostMapping("/admin/users")
    public Result<Map<String, Object>> createUser(@Valid @RequestBody CommunityCreateUserRequest body) {
        if (!isAdmin()) {
            return Result.fail("仅社区管理员可管理账号");
        }
        String username = body.username().trim();
        String realName = body.realName().trim();
        String role = body.role().trim();
        String phone = body.phone().trim();
        if (username.length() < 3 || username.length() > 32) {
            return Result.fail("账号长度需为 3-32 位");
        }
        if (realName.isBlank()) {
            return Result.fail("请填写姓名");
        }
        if (!List.of("grid", "doctor", "admin").contains(role)) {
            return Result.fail("角色仅支持网格员、社区医生或管理员");
        }
        if (communityUserService.findByUsername(username) != null) {
            return Result.fail("该账号已存在");
        }
        CommunityUser user = new CommunityUser();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode("123456"));
        user.setRealName(realName);
        user.setRole(role);
        user.setCommunity(communityName());
        user.setPhone(phone.isBlank() ? null : phone);
        user.setStatus(1);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        communityUserService.save(user);
        auditLogService.record("community.user.create", "community_user", user.getId(),
                "新增社区人员：" + username + "（" + roleLabel(role) + "）", null);
        return Result.ok(Map.of("id", user.getId(), "username", user.getUsername(),
                "initialPassword", "123456"));
    }

    @PostMapping("/admin/users/{id}/status")
    public Result<Void> updateUserStatus(@PathVariable Long id,
                                         @Valid @RequestBody CommunityUpdateUserStatusRequest body) {
        if (!isAdmin()) {
            return Result.fail("仅社区管理员可管理账号");
        }
        CommunityUser user = communityUserService.getById(id);
        if (user == null || !communityName().equals(user.getCommunity())) {
            return Result.fail("账号不存在或不属于本社区");
        }
        if (id.equals(UserContext.getUserId())) {
            return Result.fail("不能停用当前登录账号");
        }
        int status;
        try {
            String raw = body.status();
            status = raw.isBlank() ? 0 : Integer.parseInt(raw);
        } catch (Exception e) {
            return Result.fail("状态参数不正确");
        }
        user.setStatus(status == 1 ? 1 : 0);
        user.setUpdatedAt(LocalDateTime.now());
        communityUserService.updateById(user);
        // 停用即使已签发令牌失效（设计文档 §4.7）
        if (status != 1) {
            tokenVersionProvider.bump(UserContext.ROLE_COMMUNITY, id);
        }
        auditLogService.record("community.user.status", "community_user", id,
                (status == 1 ? "启用" : "停用") + "账号：" + user.getUsername(), null);
        return Result.ok();
    }

    @PostMapping("/admin/users/{id}/reset-password")
    public Result<Map<String, Object>> resetPassword(@PathVariable Long id) {
        if (!isAdmin()) {
            return Result.fail("仅社区管理员可管理账号");
        }
        CommunityUser user = communityUserService.getById(id);
        if (user == null || !communityName().equals(user.getCommunity())) {
            return Result.fail("账号不存在或不属于本社区");
        }
        user.setPassword(passwordEncoder.encode("123456"));
        user.setUpdatedAt(LocalDateTime.now());
        communityUserService.updateById(user);
        // 重置密码后旧令牌全部失效（设计文档 §4.7：版本号递增）
        tokenVersionProvider.bump(UserContext.ROLE_COMMUNITY, id);
        auditLogService.record("community.user.reset-password", "community_user", id,
                "重置账号密码：" + user.getUsername(), null);
        return Result.ok(Map.of("initialPassword", "123456"));
    }

    /**
     * 老人实时位置分布：只返回本社区老人，用于社区端地图打点与走失排查。
     */
    @GetMapping("/locations")
    public Result<List<Map<String, Object>>> locations() {
        Long userId = UserContext.getUserId();
        List<Long> authorized = communityElderIds().stream()
                .filter(elderId -> authorizationService.canAccess(userId, UserContext.ROLE_COMMUNITY,
                        elderId, CaregiverAuthorization.DOMAIN_LOCATION, CaregiverAuthorization.ACTION_READ))
                .toList();
        return Result.ok(locationService.overview(authorized));
    }

    /** 当前登录社区人员可管辖的老人ID；社区信息缺失时按无权处理 */
    private List<Long> communityElderIds() {
        return communityElders().stream().map(Elder::getId).collect(Collectors.toList());
    }

    private CommunityUser currentUser() {
        return communityUserService.getById(UserContext.getUserId());
    }

    private String communityName() {
        CommunityUser user = currentUser();
        return user == null || user.getCommunity() == null ? "" : user.getCommunity();
    }

    private boolean isAdmin() {
        CommunityUser user = currentUser();
        return user != null && "admin".equals(user.getRole());
    }

    /** 用药明细等医疗敏感信息仅社区医生与管理员可见 */
    private boolean medicalVisible() {
        CommunityUser user = currentUser();
        return user != null && ("doctor".equals(user.getRole()) || "admin".equals(user.getRole()));
    }

    private String roleLabel(String role) {
        if ("doctor".equals(role)) {
            return "社区医生";
        }
        if ("admin".equals(role)) {
            return "社区管理员";
        }
        return "网格员";
    }

    private List<Elder> communityElders() {
        CommunityUser user = communityUserService.getById(UserContext.getUserId());
        if (user == null || user.getCommunity() == null || user.getCommunity().isBlank()) {
            return List.of();
        }
        return elderService.list(Wrappers.<Elder>lambdaQuery()
                .eq(Elder::getCommunity, user.getCommunity()))
                .stream()
                .filter(elder -> authorizationService.canAccess(UserContext.getUserId(),
                        UserContext.ROLE_COMMUNITY, elder.getId(),
                        CaregiverAuthorization.DOMAIN_RISK, CaregiverAuthorization.ACTION_READ))
                .collect(Collectors.toList());
    }

    private List<IotDevice> devicesOf(List<Long> elderIds) {
        if (elderIds.isEmpty()) {
            return List.of();
        }
        return iotDeviceService.list(Wrappers.<IotDevice>lambdaQuery()
                .in(IotDevice::getElderId, elderIds));
    }

    private Map<String, Object> deviceVo(IotDevice device, Map<Long, String> elderNames) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("deviceSn", device.getDeviceSn());
        item.put("deviceType", device.getDeviceType());
        item.put("deviceName", device.getDeviceName());
        item.put("elderId", device.getElderId());
        item.put("elderName", elderNames.get(device.getElderId()));
        item.put("status", device.getStatus());
        item.put("battery", device.getBattery());
        item.put("lastSeen", device.getLastSeen());
        IotEvent lastEvent = iotEventService.getOne(Wrappers.<IotEvent>lambdaQuery()
                .eq(IotEvent::getDeviceSn, device.getDeviceSn())
                .orderByDesc(IotEvent::getCreateTime)
                .last("LIMIT 1"));
        if (lastEvent != null) {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("eventType", lastEvent.getEventType());
            event.put("level", lastEvent.getLevel());
            event.put("valueText", lastEvent.getValueText());
            event.put("createTime", lastEvent.getCreateTime());
            item.put("lastEvent", event);
        }
        return item;
    }

    /** 把风险引擎结果压缩成关怀名单需要的字段，减少前端无效数据 */
    private Map<String, Object> riskVo(Elder elder, Map<String, Object> risk) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("elderId", elder.getId());
        item.put("elderName", elder.getName());
        item.put("age", elder.getAge());
        item.put("phone", elder.getPhone());
        item.put("community", elder.getCommunity());
        item.put("score", risk.get("score"));
        item.put("level", risk.get("level"));
        item.put("levelColor", risk.get("levelColor"));
        // 建工单要用的三档码由后端下发，别让前端再抄一遍 60/40 阈值
        int score = (int) number(risk.get("score"));
        item.put("band", ElderRiskIndex.band(score));
        item.put("riskLevel", ElderRiskIndex.riskLevelCode(score));
        Map<String, Object> stats = asMap(risk.get("stats"));
        item.put("adherence", stats.get("adherence"));
        item.put("missed", number(stats.get("suspected")) + number(stats.get("severe")));
        item.put("alert", stats.get("alert"));
        item.put("pending", stats.get("pending"));
        item.put("factors", risk.get("factors"));
        item.put("suggestions", risk.get("suggestions"));
        Map<String, Object> forecast = asMap(risk.get("forecast"));
        item.put("expectedMissed", forecast.get("expectedMissed"));
        item.put("peakAt", forecast.get("peakAt"));
        item.put("peakMedicine", forecast.get("peakMedicine"));
        item.put("peakProbability", forecast.get("peakProbability"));
        return item;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    /**
     * 社区干预结果回写家属：通知 + 实时事件，形成「发现-处置-家属知晓」闭环。
     */
    private void notifyFamily(CommunityWorkOrder order, String action) {
        if (order == null || order.getElderId() == null) {
            return;
        }
        try {
            String label = switch (action) {
                case "created" -> "社区已建立关怀工单";
                case "accepted" -> "社区已接单处理";
                case "finished" -> "社区已处置完成";
                case "escalated" -> "社区已升级上报";
                case "confirmed" -> "社区已收到家属反馈";
                default -> "社区工单状态更新";
            };
            String title = "「" + order.getElderName() + "」" + label;
            String content = switch (action) {
                case "created" -> "社区工作人员已为老人创建关怀工单：" + order.getTitle()
                        + "。处理时限 " + order.getSlaMinutes() + " 分钟，请留意后续反馈。";
                case "accepted" -> "处理人 " + order.getAssigneeName() + " 已接单，正在跟进「"
                        + order.getTitle() + "」。";
                case "finished" -> "「" + order.getTitle() + "」已处置完成。处理结果："
                        + (order.getFinishRemark() == null ? "已联系老人并确认情况" : order.getFinishRemark())
                        + "。请在社区关怀中确认本次处置。";
                case "escalated" -> "「" + order.getTitle() + "」需进一步协同："
                        + (order.getEscalateReason() == null ? "已上报处理" : order.getEscalateReason())
                        + (Integer.valueOf(1).equals(order.getVisitRequired()) ? "（社区将安排上门）" : "");
                case "confirmed" -> "家属已对「" + order.getTitle() + "」的处置结果进行反馈。";
                default -> "工单「" + order.getTitle() + "」状态已更新。";
            };
            notificationService.notifyElderFamily(order.getElderId(),
                    "created".equals(action) || "finished".equals(action) || "escalated".equals(action)
                            ? NotificationService.SEVERITY_WARNING : NotificationService.SEVERITY_INFO,
                    "community-order:" + order.getId() + ":" + action, title, content);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "work_order");
            payload.put("action", action);
            payload.put("eventLabel", label);
            payload.put("orderId", order.getId());
            payload.put("orderNo", order.getOrderNo());
            payload.put("title", order.getTitle());
            payload.put("elderId", order.getElderId());
            payload.put("elderName", order.getElderName());
            payload.put("status", order.getStatus());
            payload.put("assigneeName", order.getAssigneeName());
            payload.put("finishRemark", order.getFinishRemark());
            payload.put("createTime", LocalDateTime.now().format(TIME_FORMATTER));
            eventStreamService.publishToUsers(familyElderService.userIdsOfElder(order.getElderId()),
                    "work_order", payload);
        } catch (Exception e) {
            // 回写失败不影响社区主流程
        }
    }

    /** 越权操作留痕，便于合规审计追溯 */
    private void auditDenied(String action, Long orderId) {
        auditLogService.record(action, "community_work_order", orderId,
                "越权操作：工单不属于当前登录人所属社区", null);
    }

    private boolean orderInCommunity(Long orderId) {
        CommunityWorkOrder order = orderId == null ? null : communityWorkOrderService.getById(orderId);
        return order != null && communityElderIds().contains(order.getElderId());
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
