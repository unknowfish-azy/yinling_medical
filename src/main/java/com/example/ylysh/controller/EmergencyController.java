package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.EmergencyHandleRequest;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.IotSignatureService;
import com.example.ylysh.service.NotificationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * SOS 紧急呼叫接口：触发呼救、查询事件、标记已处理。
 * <p>
 * 鉴权策略（P0 整改）：
 * <ul>
 *   <li>登录用户：一律按 UserContext 归属校验（老人本人或绑定家属），姓名兜底已移除；</li>
 *   <li>匿名呼救：必须携带设备签名（deviceSn + X-IoT-Signature），
 *       由 {@link IotSignatureService#verifySos} 复用 IoT 的 HMAC + 时间窗 + nonce 校验；
 *       签名开关关闭（dev/eval）且未携带设备身份时保留旧客户端降级路径；</li>
 *   <li>限流：按来源 IP 与 elderId 双维度限流，超限返回 429。</li>
 * </ul>
 * 事务边界（P0 整改）：emergency_event 在独立事务内落库，SSE 推送 / 首轮通知 / 社区建单
 * 在事务提交后执行；通知或建单失败回写 notify_status / work_order_status，
 * 保证「通知成功而工单失败」可追踪、可补偿。
 */
@Slf4j
@RestController
@RequestMapping("/api/emergency")
@RequiredArgsConstructor
public class EmergencyController {

    private static final String TYPE_SOS = "SOS";

    private final EmergencyEventService emergencyEventService;
    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final ElderService elderService;
    private final EventStreamService eventStreamService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final NotificationService notificationService;
    private final RateLimitService rateLimitService;
    private final IotSignatureService iotSignatureService;
    private final AuditLogService auditLogService;

    /** 匿名 SOS 是否强制设备签名：prod 强制，dev/eval 可选（向后兼容） */
    @Value("${iot.sos.signature-required:false}")
    private boolean sosSignatureRequired;
    /** SOS 限流开关 */
    @Value("${iot.sos.rate-limit.enabled:true}")
    private boolean sosRateLimitEnabled;
    @Value("${iot.sos.rate-limit.limit:5}")
    private int sosRateLimit;
    @Value("${iot.sos.rate-limit.window-seconds:60}")
    private long sosRateLimitWindowSeconds;
    @Value("${iot.sos.rate-limit.ip-limit:10}")
    private int sosRateLimitIp;
    @Value("${iot.sos.rate-limit.ip-window-seconds:60}")
    private long sosRateLimitIpWindowSeconds;

    /**
     * 触发紧急呼救：写入一条未处理事件。
     * <p>
     * 幂等：clientEventId 重复上报直接返回已有事件 id，不重复通知/建单。
     */
    @PostMapping("/sos")
    public Result<Long> sos(@RequestBody EmergencyEvent event) {
        event.setId(null);
        String clientEventId = normalizeClientEventId(event.getClientEventId());
        event.setClientEventId(clientEventId);
        // 离线补发：同一 clientEventId 只落一条，重复请求直接返回已有事件 id
        Long existingId = findExistingSos(clientEventId);
        if (existingId != null) {
            return Result.ok(existingId);
        }

        checkIpRateLimit();

        Long elderId;
        Elder elder = null;
        Long userId = UserContext.getUserId();
        if (userId != null) {
            // 登录用户：本人或绑定家属，一律归属校验
            elderId = resolveElderId(event.getElderId());
            checkOwnership(elderId);
        } else {
            // 匿名：设备签名通道；开关关闭时保留旧降级路径
            IotDevice device = verifySosDevice(event);
            if (device == null) {
                if (sosSignatureRequired) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                            "匿名呼救需携带设备签名（deviceSn + X-IoT-Signature）");
                }
                elderId = event.getElderId();
            } else {
                elderId = device.getElderId();
                if (elderId == null) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "设备未绑定老人，无法发起呼救");
                }
                if (event.getElderId() != null && !event.getElderId().equals(elderId)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "设备绑定老人与请求老人不一致");
                }
            }
        }
        checkElderRateLimit(elderId);

        // elderId 查不到档案说明是伪造或脏数据，直接拒绝，避免建出无人认领的工单
        if (elderId != null) {
            elder = elderService.getById(elderId);
            if (elder == null) {
                return Result.fail("老人档案不存在，请在老人端重新登录后重试");
            }
        }

        event.setEventType(event.getEventType() == null ? TYPE_SOS : event.getEventType());
        event.setStatus(0);
        event.setNotifyLevel(1);
        event.setAckTime(null);
        event.setAckBy(null);
        event.setEscalateTime(null);
        event.setHandleTime(null);
        event.setHandleBy(null);
        event.setHandleRemark(null);
        event.setNotifyStatus("pending");
        event.setWorkOrderStatus("pending");
        event.setWorkOrderNo(null);
        event.setDeliveryFailReason(null);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime requestedTime = event.getCreateTime();
        // 离线队列补发时保留原始呼救时间；只接受最近 24 小时内的值，避免脏时间影响升级判断
        event.setCreateTime(requestedTime != null
                && !requestedTime.isBefore(now.minusHours(24))
                && !requestedTime.isAfter(now.plusMinutes(1)) ? requestedTime : now);
        event.setElderId(elderId);
        event.setElderlyName(elder == null ? event.getElderlyName() : elder.getName());

        // 事务边界：仅落库 emergency_event，提交后再推送/通知/建单
        Long eventId = saveSos(event);
        if (eventId == null) {
            return Result.fail("呼救落库失败，请稍后重试");
        }
        event.setId(eventId);

        if (elderId != null) {
            publish(event, "sos");
            notifyPrimary(event);
            createWorkOrder(event, elder);
        }
        return Result.ok(event.getId());
    }

    /** 保存呼救；clientEventId 唯一键冲突时回查已有事件，实现幂等 */
    private Long saveSos(EmergencyEvent event) {
        try {
            return emergencyEventService.saveSos(event);
        } catch (DuplicateKeyException e) {
            Long existingId = findExistingSos(event.getClientEventId());
            if (existingId != null) {
                return existingId;
            }
            throw e;
        }
    }

    private Long findExistingSos(String clientEventId) {
        if (clientEventId == null) {
            return null;
        }
        EmergencyEvent existing = emergencyEventService.getOne(
                Wrappers.<EmergencyEvent>lambdaQuery()
                        .eq(EmergencyEvent::getClientEventId, clientEventId)
                        .last("limit 1"),
                false);
        return existing == null ? null : existing.getId();
    }

    private String normalizeClientEventId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }

    /**
     * 呼救事件列表：可按处理状态过滤，按触发时间倒序，仅返回当前家属绑定老人的事件。
     * <p>
     * P0：删除姓名兜底，只按 elderId 归属过滤，避免同名老人越权可见。
     */
    @GetMapping("/list")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Integer status) {
        List<Elder> elders = familyElderService.eldersOf(UserContext.getUserId());
        if (elders.isEmpty()) {
            return Result.ok(List.of());
        }
        Set<Long> elderIds = elders.stream().map(Elder::getId).collect(Collectors.toSet());
        Map<Long, Elder> elderMap = elders.stream()
                .collect(Collectors.toMap(Elder::getId, Function.identity(), (a, b) -> a));

        List<EmergencyEvent> events = emergencyEventService.list(
                new LambdaQueryWrapper<EmergencyEvent>()
                        .eq(status != null, EmergencyEvent::getStatus, status)
                        .orderByDesc(EmergencyEvent::getCreateTime));

        List<Map<String, Object>> data = events.stream()
                .filter(event -> event.getElderId() != null && elderIds.contains(event.getElderId()))
                .map(event -> toVo(event, elderMap))
                .collect(Collectors.toList());
        return Result.ok(data);
    }

    /**
     * 家属点击「我已知晓」：记录已读时间与读取人，事件仍保持未处理，3 分钟内未处理会自动升级。
     */
    @PostMapping("/{id}/ack")
    public Result<LocalDateTime> ack(@PathVariable Long id) {
        EmergencyEvent event = accessibleEvent(id);
        if (event == null) {
            return Result.fail("呼救事件不存在或无权查看");
        }
        if (Integer.valueOf(1).equals(event.getStatus())) {
            return Result.fail("该事件已处理");
        }
        if (event.getAckTime() != null) {
            return Result.ok(event.getAckTime());
        }
        event.setAckTime(LocalDateTime.now());
        event.setAckBy(currentNickname());
        emergencyEventService.updateById(event);
        // 同一条 SOS 在通知中心的飞书/短信记录一并回执，避免家属确认两遍
        notificationService.ackByBizKey(UserContext.getUserId(), "sos:" + event.getId(), event.getAckBy());
        publish(event, "sos-update");
        return Result.ok(event.getAckTime());
    }

    /**
     * 标记事件已处理：写入处理人、处理备注与处理时间。
     */
    @PostMapping("/{id}/handle")
    public Result<Void> handle(@PathVariable Long id,
                               @RequestBody(required = false) @Valid EmergencyHandleRequest body) {
        EmergencyEvent event = accessibleEvent(id);
        if (event == null) {
            return Result.fail("呼救事件不存在或无权查看");
        }
        if (Integer.valueOf(1).equals(event.getStatus())) {
            return Result.fail("该事件已处理");
        }
        String remark = body == null ? null : body.remark();
        event.setStatus(1);
        event.setHandleTime(LocalDateTime.now());
        event.setHandleBy(currentNickname());
        if (remark != null && !remark.isBlank()) {
            event.setHandleRemark(remark.trim());
        }
        if (event.getAckTime() == null) {
            event.setAckTime(event.getHandleTime());
            event.setAckBy(event.getHandleBy());
        }
        emergencyEventService.updateById(event);
        publish(event, "sos-update");
        return Result.ok();
    }

    /**
     * 当前家属可访问的事件，无权访问返回 null。
     * <p>
     * P0：只按 elderId 归属判断，删除姓名兜底，避免同名老人越权。
     */
    private EmergencyEvent accessibleEvent(Long id) {
        EmergencyEvent event = emergencyEventService.getById(id);
        if (event == null || event.getElderId() == null) {
            return null;
        }
        return owned(event.getElderId()) ? event : null;
    }

    private String currentNickname() {
        FamilyUser user = familyUserService.getById(UserContext.getUserId());
        if (user == null) {
            return "家属";
        }
        return user.getNickname() == null || user.getNickname().isBlank()
                ? user.getUsername() : user.getNickname();
    }

    private Map<String, Object> toVo(EmergencyEvent event, Map<Long, Elder> elderMap) {
        Elder elder = event.getElderId() == null ? null : elderMap.get(event.getElderId());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", event.getId());
        item.put("elderId", event.getElderId());
        item.put("elderlyName", event.getElderlyName());
        item.put("phone", elder == null ? null : elder.getPhone());
        item.put("eventType", event.getEventType());
        item.put("status", event.getStatus());
        item.put("notifyLevel", event.getNotifyLevel());
        item.put("secondContact", event.getSecondContact());
        item.put("ackTime", event.getAckTime());
        item.put("ackBy", event.getAckBy());
        item.put("escalateTime", event.getEscalateTime());
        item.put("createTime", event.getCreateTime());
        item.put("handleTime", event.getHandleTime());
        item.put("handleBy", event.getHandleBy());
        item.put("handleRemark", event.getHandleRemark());
        // P0 新增：投递与建单状态，便于前端与运维追踪失败补偿
        item.put("notifyStatus", event.getNotifyStatus());
        item.put("workOrderStatus", event.getWorkOrderStatus());
        item.put("workOrderNo", event.getWorkOrderNo());
        item.put("deliveryFailReason", event.getDeliveryFailReason());
        return item;
    }

    /** 事件变化后实时推送：已知归属推给绑定家属，历史数据广播兜底 */
    private void publish(EmergencyEvent event, String type) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("id", event.getId());
        payload.put("elderId", event.getElderId());
        payload.put("elderlyName", event.getElderlyName());
        payload.put("status", event.getStatus());
        payload.put("notifyLevel", event.getNotifyLevel());

        if (event.getElderId() == null) {
            eventStreamService.broadcast("sos", payload);
            return;
        }
        eventStreamService.publishToUsers(
                familyElderService.userIdsOfElder(event.getElderId()), "sos", payload);
    }

    /**
     * 事务外：首轮通知第一联系人，并把投递结果回写 emergency_event。
     * 通知失败不抛出，避免影响已落库事件；状态与审计保证可追踪、可补偿。
     */
    private void notifyPrimary(EmergencyEvent event) {
        try {
            notificationService.notifyElderPrimary(event.getElderId(), NotificationService.SEVERITY_CRITICAL,
                    "sos:" + event.getId(), "紧急呼救",
                    event.getElderlyName() + " 触发紧急呼救，请立即联系确认安全。");
            event.setNotifyStatus("sent");
            event.setDeliveryFailReason(null);
        } catch (Exception e) {
            log.error("SOS 首轮家属通知失败 eventId={}", event.getId(), e);
            event.setNotifyStatus("failed");
            event.setDeliveryFailReason(truncate(e.getMessage()));
            auditLogService.record("emergency.notify.failed", "emergency_event", event.getId(),
                    "SOS 首轮家属通知失败：" + truncate(e.getMessage()), event.getElderId());
        }
        emergencyEventService.updateById(event);
    }

    /**
     * 事务外：自动建单。通知成功而工单失败时状态可追踪，并写审计便于人工补偿。
     */
    private void createWorkOrder(EmergencyEvent event, Elder elder) {
        try {
            CommunityWorkOrder order = communityWorkOrderService.createOrder(
                    event.getElderId(),
                    event.getElderlyName(),
                    elder.getPhone(),
                    "sos",
                    "老人紧急呼救",
                    event.getEventType() == null ? "老人触发 SOS 紧急呼救，请立即联系确认安全。"
                            : event.getEventType() + "，请立即联系老人确认安全。",
                    "high");
            event.setWorkOrderStatus("created");
            event.setWorkOrderNo(order == null ? null : order.getOrderNo());
            // 不覆盖上一阶段记录的投递失败原因：通知失败后工单成功仍需保留可追踪的失败证据
        } catch (Exception e) {
            log.error("SOS 自动建单失败 eventId={}", event.getId(), e);
            event.setWorkOrderStatus("failed");
            event.setDeliveryFailReason(truncate(e.getMessage()));
            auditLogService.record("emergency.work_order.failed", "emergency_event", event.getId(),
                    "SOS 自动建单失败：" + truncate(e.getMessage()), event.getElderId());
        }
        emergencyEventService.updateById(event);
    }

    /**
     * 登录用户归属解析：老人本人直接取 userId；家属取请求的 elderId（后续校验必须绑定），
     * 未指定时取第一个绑定老人。
     */
    private Long resolveElderId(Long requested) {
        if (UserContext.isElder()) {
            return UserContext.getUserId();
        }
        if (requested != null) {
            return requested;
        }
        List<Long> bound = familyElderService.elderIdsOf(UserContext.getUserId());
        return bound.isEmpty() ? null : bound.get(0);
    }

    /** 归属校验：仅老人本人或绑定家属可操作，删除姓名兜底。 */
    private void checkOwnership(Long elderId) {
        if (elderId == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无法确定老人归属，请重新登录后重试");
        }
        if (!owned(elderId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该老人的呼救事件");
        }
    }

    private boolean owned(Long elderId) {
        Long userId = UserContext.getUserId();
        if (userId == null || elderId == null) {
            return false;
        }
        return UserContext.isElder() ? userId.equals(elderId)
                : familyElderService.elderIdsOf(userId).contains(elderId);
    }

    /**
     * 匿名 SOS 设备签名校验。
     * <p>
     * 返回 null 表示未携带任何设备身份（开关关闭时保留旧客户端降级路径）；
     * 携带了 deviceSn/签名要素但校验失败时抛 403，绝不静默放行。
     */
    private IotDevice verifySosDevice(EmergencyEvent event) {
        String deviceSn = event.getDeviceSn() == null || event.getDeviceSn().isBlank()
                ? header("X-IoT-Device-SN") : event.getDeviceSn();
        if (deviceSn == null || deviceSn.isBlank()) {
            return null;
        }
        Long timestamp = parseLong(header("X-IoT-Timestamp"));
        String nonce = header("X-IoT-Nonce");
        String signature = header("X-IoT-Signature");
        try {
            IotDevice device = iotSignatureService.verifySos(deviceSn, timestamp, nonce, signature);
            if (device == null) {
                throw new IllegalArgumentException("设备未注册：" + deviceSn);
            }
            return device;
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, e.getMessage());
        }
    }

    private void checkIpRateLimit() {
        if (!sosRateLimitEnabled) {
            return;
        }
        String ip = currentClientIp();
        if (!rateLimitService.tryAcquire("sos:ip:" + ip, sosRateLimitIp,
                sosRateLimitIpWindowSeconds * 1000)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "呼救请求过于频繁，请稍后再试");
        }
    }

    private void checkElderRateLimit(Long elderId) {
        if (!sosRateLimitEnabled || elderId == null) {
            return;
        }
        if (!rateLimitService.tryAcquire("sos:manual:elder:" + elderId, sosRateLimit,
                sosRateLimitWindowSeconds * 1000)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "呼救请求过于频繁，请稍后再试");
        }
    }

    private String currentClientIp() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes servlet) {
            String forwarded = servlet.getRequest().getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
            return servlet.getRequest().getRemoteAddr();
        }
        return "unknown";
    }

    private String header(String name) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes servlet) {
            return servlet.getRequest().getHeader(name);
        }
        return null;
    }

    private Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String truncate(String message) {
        if (message == null) {
            return null;
        }
        String trimmed = message.trim();
        return trimmed.length() > 255 ? trimmed.substring(0, 255) : trimmed;
    }
}
