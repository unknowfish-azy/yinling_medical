package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.NotifyBlockRule;
import com.example.ylysh.entity.NotifyLog;
import com.example.ylysh.entity.NotifyPreference;
import com.example.ylysh.entity.NotifyRoute;
import com.example.ylysh.mapper.NotifyLogMapper;
import com.example.ylysh.mapper.NotifyPreferenceMapper;
import com.example.ylysh.service.sms.SmsSender;
import com.example.ylysh.service.sms.SmsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 家属通知服务：把紧急呼救、严重漏服、主动巡检预警等事件按家属偏好推送。
 * <p>
 * 能力：飞书 / 短信多通道、级别阈值、免打扰、夜间聚合、失败重试、家属回执。
 * 短信通道未配置华为云凭据时自动回退为留痕模拟。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    public static final String SEVERITY_INFO = "info";
    public static final String SEVERITY_WARNING = "warning";
    public static final String SEVERITY_CRITICAL = "critical";

    public static final String CHANNEL_FEISHU = "feishu";
    public static final String CHANNEL_SMS = "sms";

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final List<String> SUPPORTED_CHANNELS = Arrays.asList(CHANNEL_FEISHU, CHANNEL_SMS);
    private static final List<String> SEVERITY_ORDER = Arrays.asList(SEVERITY_INFO, SEVERITY_WARNING, SEVERITY_CRITICAL);
    private static final int MAX_RETRY = 3;
    private static final int INBOX_SCAN_LIMIT = 120;
    private static final int DEFAULT_MAX_PER_HOUR = 8;

    private final NotifyPreferenceMapper preferenceMapper;
    private final NotifyLogMapper logMapper;
    private final FamilyUserService familyUserService;
    private final FamilyElderService familyElderService;
    private final SmsService smsService;
    private final ObjectMapper objectMapper;
    private final NotifyRouteService routeService;
    private final NotifyBlockRuleService blockRuleService;
    private final NotificationMetricsService metrics;

    private final RestClient restClient = buildClient();

    /** 通知该老人绑定的全部家属 */
    public void notifyElderFamily(Long elderId, String severity, String bizKey, String title, String content) {
        notifyUsers(familyElderService.userIdsOfElder(elderId), elderId, severity, bizKey, title, content);
    }

    /** 仅通知第一优先级紧急联系人（SOS 首轮） */
    public void notifyElderPrimary(Long elderId, String severity, String bizKey, String title, String content) {
        notifyUsers(familyElderService.contactUserIds(elderId, 1), elderId, severity, bizKey, title, content);
    }

    /** 通知前 N 位紧急联系人（SOS 升级轮） */
    public void notifyElderContacts(Long elderId, int limit, String severity, String bizKey,
                                    String title, String content) {
        notifyUsers(familyElderService.contactUserIds(elderId, limit), elderId, severity, bizKey, title, content);
    }

    /** 逐个家属发送，单个失败不影响其他人 */
    @Observed(name = "notify.dispatch", contextualName = "notify-dispatch")
    public void notifyUsers(List<Long> userIds, Long elderId, String severity, String bizKey,
                            String title, String content) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        for (Long userId : userIds) {
            try {
                notifyUser(userId, elderId, severity, bizKey, title, content);
            } catch (Exception e) {
                log.warn("通知发送异常 userId={} bizKey={}: {}", userId, bizKey, e.getMessage());
            }
        }
    }

    private void notifyUser(Long userId, Long elderId, String severity, String bizKey,
                            String title, String content) {
        NotifyPreference pref = preferenceOf(userId);
        if (!severityAllowed(pref.getMinSeverity(), severity)) {
            return;
        }

        // 第一道闸：统一屏蔽规则。命中后写入跳过日志，保留“为什么没发”的证据。
        String eventType = NotifyRouteService.eventTypeOf(bizKey);
        NotifyBlockRule blockRule = blockRuleService.match(eventType, null, elderId, title + " " + content);
        if (blockRule != null) {
            recordSkipped(userId, elderId, severity, bizKey, title, content, "rule",
                    "命中屏蔽规则 #" + blockRule.getId() + "：" + safeText(blockRule.getNote()),
                    null, null, blockRule.getId());
            return;
        }

        // 第二道闸：通知路由。决定通道、标题前缀、免打扰策略与节流间隔。
        NotifyRoute route = routeService.match(userId, eventType, severity, title, content);
        String finalTitle = title;
        String quietPolicy = NotifyRoute.QUIET_INHERIT;
        if (route != null) {
            finalTitle = withPrefix(route.getTemplatePrefix(), title);
            quietPolicy = route.getQuietPolicy() == null ? NotifyRoute.QUIET_INHERIT : route.getQuietPolicy();
            int interval = route.getMinIntervalMinutes() == null ? 0 : route.getMinIntervalMinutes();
            if (interval > 0 && throttled(userId, route.getId(), interval)) {
                recordSkipped(userId, elderId, severity, bizKey, title, content, "route",
                        "路由节流：同一路由 " + interval + " 分钟内已提醒过", route.getId(), route.getName(), null);
                return;
            }
        }

        List<String> channels = channelsFor(pref, route);
        if (channels.isEmpty()) {
            return;
        }

        // 第三道闸：每小时预算。设备抖动或批量巡检导致短时间刷屏时，非紧急消息顺延到下一整点聚合。
        int maxPerHour = maxPerHourOf(pref);
        if (maxPerHour > 0 && !SEVERITY_CRITICAL.equals(severity)
                && sentWithinLastHour(userId) >= maxPerHour) {
            LocalDateTime deferAt = nextHour();
            for (String channel : channels) {
                NotifyLog record = openLog(userId, channel, bizKey, elderId, severity, finalTitle, content);
                if (record == null) {
                    continue;
                }
                if (route != null) {
                    record.setRouteId(route.getId());
                    record.setRouteName(route.getName());
                }
                record.setStatus(NotifyLog.STATUS_QUIET_PENDING);
                record.setReason("超出每小时预算（" + maxPerHour + " 条），将于 "
                        + deferAt.format(DATE_TIME_FORMAT) + " 聚合发送");
                record.setNextRetryAt(deferAt);
                logMapper.updateById(record);
                metrics.deferred("budget");
            }
            return;
        }

        // 免打扰时段只拦截非紧急消息；路由可配置穿透 / 转聚合 / 直接丢弃。
        boolean inQuiet = !SEVERITY_CRITICAL.equals(severity) && inQuietHours(pref);
        boolean quiet = inQuiet && !NotifyRoute.QUIET_BYPASS.equals(quietPolicy);
        if (quiet && NotifyRoute.QUIET_DROP.equals(quietPolicy)) {
            recordSkipped(userId, elderId, severity, bizKey, title, content, "route",
                    "免打扰时段按路由配置丢弃", route == null ? null : route.getId(),
                    route == null ? null : route.getName(), null);
            return;
        }
        LocalDateTime flushAt = quiet ? nextQuietEnd(pref) : null;
        for (String channel : channels) {
            NotifyLog record = openLog(userId, channel, bizKey, elderId, severity, finalTitle, content);
            if (record == null) {
                continue;
            }
            if (route != null) {
                record.setRouteId(route.getId());
                record.setRouteName(route.getName());
            }
            if (quiet) {
                record.setStatus(NotifyLog.STATUS_QUIET_PENDING);
                String prefix = NotifyRoute.QUIET_BATCH.equals(quietPolicy)
                        ? "路由配置：免打扰时段转早间聚合，将于 " : "免打扰时段，将于 ";
                record.setReason(prefix + flushAt.format(DATE_TIME_FORMAT) + " 聚合发送");
                record.setNextRetryAt(flushAt);
                logMapper.updateById(record);
                metrics.deferred("quiet");
                continue;
            }
            ChannelResult result = send(channel, pref, finalTitle, content);
            finishLog(record, result);
        }
    }

    /** 发送测试消息，返回每个通道的结果，便于前端立即反馈 */
    public List<Map<String, Object>> test(Long userId) {
        NotifyPreference pref = preferenceOf(userId);
        List<Map<String, Object>> results = new ArrayList<>();
        String bizKey = "test:" + userId + ":" + System.currentTimeMillis();
        String title = "银铃药守测试通知";
        String content = "这是一条测试消息，收到说明通知通道配置正确。";
        List<String> channels = channelsOf(pref);
        if (channels.isEmpty()) {
            results.add(resultItem("none", false, "尚未启用任何通道，请先勾选飞书或短信"));
            return results;
        }
        for (String channel : channels) {
            NotifyLog record = openLog(userId, channel, bizKey, null, SEVERITY_INFO, title, content);
            if (record == null) {
                results.add(resultItem(channel, false, "重复请求，已忽略"));
                continue;
            }
            ChannelResult result = send(channel, pref, title, content);
            finishLog(record, result);
            if (!result.success()) {
                // 测试消息失败不进入自动重试队列，避免后台反复补发无意义的测试文案
                record.setRetryCount(MAX_RETRY);
                logMapper.updateById(record);
            }
            results.add(resultItem(channel, result.success(), result.reason()));
        }
        return results;
    }

    /**
     * 家属端通知收件箱：按业务键聚合多通道记录，返回最近通知与回执状态。
     */
    public List<Map<String, Object>> inbox(Long userId, int limit, boolean unreadOnly) {
        int size = Math.min(50, Math.max(1, limit));
        List<NotifyLog> logs = logMapper.selectList(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getUserId, userId)
                .ne(NotifyLog::getStatus, NotifyLog.STATUS_SKIPPED)
                .orderByDesc(NotifyLog::getId)
                .last("LIMIT " + INBOX_SCAN_LIMIT));
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (NotifyLog item : logs) {
            String key = item.getBizKey() == null ? "log:" + item.getId() : item.getBizKey();
            Map<String, Object> exist = merged.get(key);
            if (exist == null) {
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("id", item.getId());
                view.put("bizKey", key);
                view.put("elderId", item.getElderId());
                view.put("severity", item.getSeverity() == null ? SEVERITY_WARNING : item.getSeverity());
                view.put("title", item.getTitle());
                view.put("content", item.getContent());
                view.put("status", item.getStatus());
                view.put("reason", item.getReason());
                view.put("channels", new ArrayList<String>(List.of(item.getChannel())));
                view.put("ackAt", item.getAckAt());
                view.put("ackBy", item.getAckBy());
                view.put("createdAt", item.getCreatedAt());
                merged.put(key, view);
            } else {
                @SuppressWarnings("unchecked")
                List<String> channels = (List<String>) exist.get("channels");
                if (item.getChannel() != null && !channels.contains(item.getChannel())) {
                    channels.add(item.getChannel());
                }
                // 任一通道进入待发/失败，收件箱按更"未完成"的状态展示
                Integer previousStatus = (Integer) exist.get("status");
                // Map.of 不允许 null key：历史数据里 status 为空时 getOrDefault(null, 0) 会抛 NPE
                int previousWeight = previousStatus == null ? 0 : STATUS_WEIGHT.getOrDefault(previousStatus, 0);
                if (item.getStatus() != null && STATUS_WEIGHT.getOrDefault(item.getStatus(), 0)
                        > previousWeight) {
                    exist.put("status", item.getStatus());
                    exist.put("reason", item.getReason());
                }
            }
        }
        List<Map<String, Object>> items = new ArrayList<>(merged.values());
        if (unreadOnly) {
            items.removeIf(item -> item.get("ackAt") != null);
        }
        return items.stream().limit(size).toList();
    }

    /** 家属确认已知晓：同一业务键下该用户的全部通道一并标记回执 */
    public int ack(Long userId, Long logId, String ackBy) {
        NotifyLog target = logMapper.selectById(logId);
        if (target == null || !userId.equals(target.getUserId())) {
            return 0;
        }
        return ackByBizKey(userId, target.getBizKey(), ackBy);
    }

    /** 按业务键回执：SOS 等业务在处理时可直接调用，保持通知与事件状态一致 */
    public int ackByBizKey(Long userId, String bizKey, String ackBy) {
        if (bizKey == null) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        List<NotifyLog> related = logMapper.selectList(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getUserId, userId)
                .eq(NotifyLog::getBizKey, bizKey)
                .isNull(NotifyLog::getAckAt));
        for (NotifyLog item : related) {
            item.setAckAt(now);
            item.setAckBy(ackBy);
            logMapper.updateById(item);
        }
        return related.size();
    }

    /** 一键确认全部未读通知 */
    public int ackAll(Long userId, String ackBy) {
        List<NotifyLog> pending = logMapper.selectList(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getUserId, userId)
                .isNull(NotifyLog::getAckAt)
                .ne(NotifyLog::getStatus, NotifyLog.STATUS_SKIPPED));
        LocalDateTime now = LocalDateTime.now();
        for (NotifyLog item : pending) {
            item.setAckAt(now);
            item.setAckBy(ackBy);
            logMapper.updateById(item);
        }
        return pending.size();
    }

    /** 未回执通知数，供顶部消息中心角标 */
    public int unreadCount(Long userId) {
        return Math.toIntExact(logMapper.selectCount(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getUserId, userId)
                .isNull(NotifyLog::getAckAt)
                .ne(NotifyLog::getStatus, NotifyLog.STATUS_SKIPPED)));
    }

    /** 失败重试：最多 3 次，间隔 10 分钟 */
    public int retryFailed() {
        List<NotifyLog> failed = logMapper.selectList(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getStatus, NotifyLog.STATUS_FAILED)
                .lt(NotifyLog::getRetryCount, MAX_RETRY)
                .and(wrapper -> wrapper.isNull(NotifyLog::getNextRetryAt)
                        .or().le(NotifyLog::getNextRetryAt, LocalDateTime.now()))
                .last("LIMIT 50"));
        int success = 0;
        for (NotifyLog item : failed) {
            // 二次回查：重试前重新跑一遍屏蔽规则与偏好，避免排队期间规则变化后仍发出
            NotifyBlockRule blockRule = blockRuleService.match(
                    NotifyRouteService.eventTypeOf(item.getBizKey()), null, item.getElderId(),
                    item.getTitle() + " " + item.getContent());
            if (blockRule != null) {
                item.setStatus(NotifyLog.STATUS_SKIPPED);
                item.setReason("命中屏蔽规则 #" + blockRule.getId() + "，停止重试");
                item.setBlockRuleId(blockRule.getId());
                logMapper.updateById(item);
                continue;
            }
            NotifyPreference pref = preferenceOf(item.getUserId());
            if (!severityAllowed(pref.getMinSeverity(), item.getSeverity())) {
                item.setStatus(NotifyLog.STATUS_SKIPPED);
                item.setReason("家属已提高最低推送级别，停止重试");
                logMapper.updateById(item);
                continue;
            }
            // 排队期间家属可能已确认或关闭通道，重试前同样要复核，避免补发打扰
            if (item.getAckAt() != null) {
                item.setStatus(NotifyLog.STATUS_SKIPPED);
                item.setReason("家属已确认，停止重试");
                logMapper.updateById(item);
                continue;
            }
            if (!channelsOf(pref).contains(item.getChannel())) {
                item.setStatus(NotifyLog.STATUS_SKIPPED);
                item.setReason("家属已关闭该通知通道，停止重试");
                logMapper.updateById(item);
                continue;
            }
            ChannelResult result = send(item.getChannel(), pref, item.getTitle(), item.getContent());
            metrics.delivery(item.getChannel(), result.success());
            if (result.success()) {
                item.setStatus(NotifyLog.STATUS_SENT);
                item.setReason("重试成功：" + result.reason());
                success++;
            } else {
                int retried = item.getRetryCount() == null ? 0 : item.getRetryCount();
                item.setRetryCount(retried + 1);
                item.setNextRetryAt(LocalDateTime.now().plusMinutes(10));
                item.setReason(retried + 1 >= MAX_RETRY
                        ? "重试 " + MAX_RETRY + " 次仍失败：" + result.reason()
                        : "重试失败：" + result.reason());
            }
            logMapper.updateById(item);
        }
        return success;
    }

    /** 免打扰结束后的早间聚合：同一家属同一通道合并为一条摘要 */
    public int flushQuietHours() {
        List<NotifyLog> pending = logMapper.selectList(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getStatus, NotifyLog.STATUS_QUIET_PENDING)
                .le(NotifyLog::getNextRetryAt, LocalDateTime.now())
                .last("LIMIT 100"));
        if (pending.isEmpty()) {
            return 0;
        }
        Map<String, List<NotifyLog>> groups = new LinkedHashMap<>();
        for (NotifyLog item : pending) {
            groups.computeIfAbsent(item.getUserId() + "|" + item.getChannel(), key -> new ArrayList<>()).add(item);
        }
        int sent = 0;
        for (List<NotifyLog> group : groups.values()) {
            NotifyLog first = group.get(0);
            NotifyPreference pref = preferenceOf(first.getUserId());
            List<String> enabledChannels = channelsOf(pref);
            // 聚合发送前二次回查：规则或偏好变化后，排队中的消息也要被拦下
            List<NotifyLog> targets = new ArrayList<>();
            for (NotifyLog item : group) {
                NotifyBlockRule blockRule = blockRuleService.match(
                        NotifyRouteService.eventTypeOf(item.getBizKey()), null, item.getElderId(),
                        item.getTitle() + " " + item.getContent());
                if (blockRule != null) {
                    item.setStatus(NotifyLog.STATUS_SKIPPED);
                    item.setReason("命中屏蔽规则 #" + blockRule.getId() + "，聚合前拦截");
                    item.setBlockRuleId(blockRule.getId());
                    logMapper.updateById(item);
                    continue;
                }
                if (!severityAllowed(pref.getMinSeverity(), item.getSeverity())) {
                    item.setStatus(NotifyLog.STATUS_SKIPPED);
                    item.setReason("家属已提高最低推送级别，聚合前取消");
                    logMapper.updateById(item);
                    continue;
                }
                if (item.getAckAt() != null) {
                    item.setStatus(NotifyLog.STATUS_SKIPPED);
                    item.setReason("家属已确认，取消聚合发送");
                    logMapper.updateById(item);
                    continue;
                }
                if (!enabledChannels.contains(item.getChannel())) {
                    item.setStatus(NotifyLog.STATUS_SKIPPED);
                    item.setReason("家属已关闭该通道，取消聚合发送");
                    logMapper.updateById(item);
                    continue;
                }
                targets.add(item);
            }
            if (targets.isEmpty()) {
                continue;
            }
            // 预算顺延到整点时可能仍处于免打扰时段，这里再确认一次，避免夜里发出摘要。
            if (inQuietHours(pref)) {
                LocalDateTime quietEnd = nextQuietEnd(pref);
                for (NotifyLog item : targets) {
                    item.setReason("仍处于免打扰时段，顺延至 "
                            + quietEnd.format(DATE_TIME_FORMAT) + " 聚合发送");
                    item.setNextRetryAt(quietEnd);
                    logMapper.updateById(item);
                }
                continue;
            }
            // 聚合前二次校验每小时预算：上一轮刚发完时，剩下的消息顺延到下一整点，避免一次性倾泻。
            int maxPerHour = maxPerHourOf(pref);
            if (maxPerHour > 0 && sentWithinLastHour(first.getUserId()) >= maxPerHour) {
                LocalDateTime deferAt = nextHour();
                for (NotifyLog item : targets) {
                    item.setReason("超出每小时预算（" + maxPerHour + " 条），顺延至 "
                            + deferAt.format(DATE_TIME_FORMAT) + " 聚合发送");
                    item.setNextRetryAt(deferAt);
                    logMapper.updateById(item);
                }
                continue;
            }
            StringBuilder content = new StringBuilder("共 " + targets.size() + " 条关怀提醒：\n");
            for (NotifyLog item : targets) {
                content.append("· ").append(item.getTitle()).append("：").append(abbreviate(item.getContent(), 60)).append('\n');
            }
            ChannelResult result = send(first.getChannel(), pref, summaryTitle(), content.toString());
            metrics.delivery(first.getChannel(), result.success());
            for (NotifyLog item : targets) {
                if (result.success()) {
                    item.setStatus(NotifyLog.STATUS_SENT);
                    item.setReason("免打扰结束，已聚合发送");
                    sent++;
                } else {
                    item.setStatus(NotifyLog.STATUS_FAILED);
                    item.setReason("聚合发送失败：" + result.reason());
                    item.setRetryCount(0);
                    item.setNextRetryAt(LocalDateTime.now().plusMinutes(10));
                }
                logMapper.updateById(item);
            }
        }
        return sent;
    }

    public NotifyPreference preferenceOf(Long userId) {
        NotifyPreference pref = preferenceMapper.selectById(userId);
        if (pref != null) {
            return pref;
        }
        NotifyPreference created = new NotifyPreference();
        created.setUserId(userId);
        FamilyUser user = familyUserService.getById(userId);
        String phone = user == null ? null : user.getPhone();
        created.setPhone(phone);
        created.setChannels(StringUtils.hasText(phone) ? CHANNEL_SMS : "");
        created.setQuietStart("22:00");
        created.setQuietEnd("07:00");
        created.setMinSeverity(SEVERITY_WARNING);
        created.setMaxPerHour(DEFAULT_MAX_PER_HOUR);
        return created;
    }

    public NotifyPreference savePreference(NotifyPreference pref) {
        NotifyPreference saved = preferenceOf(pref.getUserId());
        saved.setChannels(normalizeChannels(pref.getChannels()));
        saved.setFeishuWebhook(trim(pref.getFeishuWebhook()));
        saved.setPhone(trim(pref.getPhone()));
        saved.setQuietStart(normalizeTime(pref.getQuietStart(), "22:00"));
        saved.setQuietEnd(normalizeTime(pref.getQuietEnd(), "07:00"));
        saved.setMinSeverity(SEVERITY_ORDER.contains(pref.getMinSeverity()) ? pref.getMinSeverity() : SEVERITY_WARNING);
        int maxPerHour = pref.getMaxPerHour() == null ? DEFAULT_MAX_PER_HOUR
                : Math.max(0, Math.min(120, pref.getMaxPerHour()));
        saved.setMaxPerHour(maxPerHour);
        saved.setUpdatedAt(LocalDateTime.now());
        if (preferenceMapper.selectById(saved.getUserId()) == null) {
            preferenceMapper.insert(saved);
        } else {
            preferenceMapper.updateById(saved);
        }
        return saved;
    }

    public List<NotifyLog> recentLogs(Long userId, int limit) {
        int size = Math.min(Math.max(limit, 1), 100);
        return logMapper.selectList(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getUserId, userId)
                .orderByDesc(NotifyLog::getId)
                .last("limit " + size));
    }

    /**
     * 按当前路由与规则回放一条通知，回答“会不会发、为什么发、为什么没发”。
     * 只读预览，不计入屏蔽规则命中次数。
     */
    public Map<String, Object> preview(Long userId, Map<String, Object> body) {
        Map<String, Object> input = body == null ? Map.of() : body;
        String bizKey = text(input.get("bizKey"), "manual:preview");
        String eventType = text(input.get("eventType"), NotifyRouteService.eventTypeOf(bizKey));
        String severity = normalizeSeverity(text(input.get("severity"), SEVERITY_WARNING));
        String title = text(input.get("title"), "用药提醒预览");
        String content = text(input.get("content"), "这是一条路由诊断预览，不会真正发送。");
        Long elderId = longValue(input.get("elderId"));

        NotifyPreference pref = preferenceOf(userId);
        NotifyBlockRule blockRule = blockRuleService.previewMatch(eventType, null, elderId, title + " " + content);
        NotifyRoute route = routeService.match(userId, eventType, severity, title, content);

        List<String> channels = channelsFor(pref, route);
        String quietPolicy = route == null || route.getQuietPolicy() == null
                ? NotifyRoute.QUIET_INHERIT : route.getQuietPolicy();
        boolean inQuiet = !SEVERITY_CRITICAL.equals(severity) && inQuietHours(pref);
        boolean quiet = inQuiet && !NotifyRoute.QUIET_BYPASS.equals(quietPolicy);
        boolean dropped = quiet && NotifyRoute.QUIET_DROP.equals(quietPolicy);
        LocalDateTime flushAt = quiet ? nextQuietEnd(pref) : null;

        int maxPerHour = maxPerHourOf(pref);
        long lastHourSent = sentWithinLastHour(userId);
        boolean budgetExceeded = maxPerHour > 0 && !SEVERITY_CRITICAL.equals(severity)
                && lastHourSent >= maxPerHour;

        List<String> decisions = new ArrayList<>();
        if (!severityAllowed(pref.getMinSeverity(), severity)) {
            decisions.add("全局最低级别为 " + pref.getMinSeverity() + "，低于该级别的通知不会发送");
        } else {
            decisions.add("通过全局级别校验（最低 " + pref.getMinSeverity() + "）");
        }
        if (blockRule != null) {
            decisions.add("命中屏蔽规则 #" + blockRule.getId() + "「" + blockRule.getPattern() + "」："
                    + safeText(blockRule.getNote()));
        } else {
            decisions.add("未命中屏蔽规则");
        }
        if (route != null) {
            decisions.add("命中路由「" + route.getName() + "」，优先级 " + route.getPriority()
                    + "，免打扰策略 " + quietPolicy);
        } else {
            decisions.add("未命中任何路由，沿用全局偏好");
        }
        decisions.add(dropped ? "当前处于免打扰时段，按路由配置直接丢弃"
                : quiet ? "当前处于免打扰时段，转入 " + (flushAt == null ? "" : flushAt.format(DATE_TIME_FORMAT)) + " 聚合"
                : "不在免打扰时段或已配置穿透，立即发送");
        if (maxPerHour <= 0) {
            decisions.add("未设置每小时预算，不限制发送频率");
        } else if (budgetExceeded) {
            decisions.add("近一小时已触达 " + lastHourSent + " 条，达到每小时预算 " + maxPerHour
                    + " 条，非紧急消息顺延到 " + nextHour().format(DATE_TIME_FORMAT) + " 聚合");
        } else {
            decisions.add("每小时预算 " + maxPerHour + " 条，近一小时已用 " + lastHourSent + " 条");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("bizKey", bizKey);
        result.put("eventType", eventType);
        result.put("severity", severity);
        result.put("finalTitle", withPrefix(route == null ? null : route.getTemplatePrefix(), title));
        result.put("blocked", blockRule != null);
        result.put("blockRule", blockRule == null ? null : ruleView(blockRule));
        result.put("route", route == null ? null : routeView(route));
        result.put("channels", channels);
        result.put("quiet", quiet);
        result.put("quietPolicy", quietPolicy);
        result.put("dropped", dropped);
        result.put("flushAt", flushAt == null ? null : flushAt.format(DATE_TIME_FORMAT));
        result.put("budgetPerHour", maxPerHour);
        result.put("lastHourSent", lastHourSent);
        result.put("budgetExceeded", budgetExceeded);
        result.put("decisions", decisions);
        return result;
    }

    /** 通知链路近 7 天诊断：发送、拦截、节流与路由命中分布。 */
    public Map<String, Object> diagnose(Long userId) {
        LocalDateTime since = LocalDateTime.now().minusDays(7);
        List<NotifyLog> logs = logMapper.selectList(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getUserId, userId)
                .ge(NotifyLog::getCreatedAt, since)
                .orderByDesc(NotifyLog::getId)
                .last("LIMIT 200"));

        int sent = 0;
        int failed = 0;
        int quietPending = 0;
        int blocked = 0;
        int routed = 0;
        int unmatched = 0;
        Map<String, Integer> byRoute = new LinkedHashMap<>();
        List<Map<String, Object>> recentBlocked = new ArrayList<>();
        for (NotifyLog item : logs) {
            Integer status = item.getStatus();
            if (status != null) {
                if (status == NotifyLog.STATUS_SENT) {
                    sent++;
                } else if (status == NotifyLog.STATUS_FAILED) {
                    failed++;
                } else if (status == NotifyLog.STATUS_QUIET_PENDING) {
                    quietPending++;
                }
            }
            if (item.getBlockRuleId() != null) {
                blocked++;
                if (recentBlocked.size() < 8) {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", item.getId());
                    view.put("title", item.getTitle());
                    view.put("channel", item.getChannel());
                    view.put("reason", item.getReason());
                    view.put("createdAt", item.getCreatedAt());
                    recentBlocked.add(view);
                }
            } else if (item.getRouteId() != null) {
                routed++;
                String name = item.getRouteName() == null ? "未命名路由" : item.getRouteName();
                byRoute.merge(name, 1, Integer::sum);
            } else {
                unmatched++;
            }
        }

        List<NotifyRoute> routes = routeService.listForUser(userId);
        long enabledRoutes = routes.stream().filter(r -> r.getEnabled() != null && r.getEnabled() == 1).count();
        int budgetPerHour = maxPerHourOf(preferenceOf(userId));
        long lastHourSent = sentWithinLastHour(userId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", 7);
        result.put("sampleSize", logs.size());
        result.put("sent", sent);
        result.put("failed", failed);
        result.put("quietPending", quietPending);
        result.put("blocked", blocked);
        result.put("routed", routed);
        result.put("unmatched", unmatched);
        result.put("budgetPerHour", budgetPerHour);
        result.put("lastHourSent", lastHourSent);
        result.put("budgetRemaining", budgetPerHour <= 0 ? -1
                : Math.max(0, budgetPerHour - (int) lastHourSent));
        result.put("routeTotal", routes.size());
        result.put("routeEnabled", enabledRoutes);
        result.put("byRoute", byRoute);
        result.put("recentBlocked", recentBlocked);
        return result;
    }

    private List<String> channelsFor(NotifyPreference pref, NotifyRoute route) {
        List<String> userChannels = channelsOf(pref);
        if (route == null || !StringUtils.hasText(route.getChannels())) {
            return userChannels;
        }
        List<String> selected = new ArrayList<>();
        for (String item : route.getChannels().split(",")) {
            String channel = item.trim().toLowerCase();
            if (userChannels.contains(channel) && !selected.contains(channel)) {
                selected.add(channel);
            }
        }
        // 路由指定了通道但用户全部关闭时，回退到用户已启用通道，避免紧急消息被静默
        return selected.isEmpty() ? userChannels : selected;
    }

    private boolean throttled(Long userId, Long routeId, int minutes) {
        if (routeId == null) {
            return false;
        }
        Long count = logMapper.selectCount(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getUserId, userId)
                .eq(NotifyLog::getRouteId, routeId)
                .ne(NotifyLog::getStatus, NotifyLog.STATUS_SKIPPED)
                .ge(NotifyLog::getCreatedAt, LocalDateTime.now().minusMinutes(minutes)));
        return count != null && count > 0;
    }

    private int maxPerHourOf(NotifyPreference pref) {
        Integer value = pref == null ? null : pref.getMaxPerHour();
        return value == null ? DEFAULT_MAX_PER_HOUR : Math.max(0, value);
    }

    /** 近一小时已实际尝试触达的条数（各通道合计，跳过与待聚合不计入）。 */
    private long sentWithinLastHour(Long userId) {
        Long count = logMapper.selectCount(new LambdaQueryWrapper<NotifyLog>()
                .eq(NotifyLog::getUserId, userId)
                .in(NotifyLog::getStatus, NotifyLog.STATUS_SENT, NotifyLog.STATUS_FAILED)
                .ge(NotifyLog::getCreatedAt, LocalDateTime.now().minusHours(1)));
        return count == null ? 0L : count;
    }

    /** 预算用尽后的顺延时间点：下一整点，和免打扰聚合共用 flushQuietHours 通道。 */
    private LocalDateTime nextHour() {
        return LocalDateTime.now().truncatedTo(ChronoUnit.HOURS).plusHours(1);
    }

    /** 聚合摘要标题按当前时段动态变化，避免白天收到仍写着“早间”的摘要。 */
    private String summaryTitle() {
        int hour = LocalTime.now().getHour();
        if (hour < 11) {
            return "早间关怀摘要";
        }
        if (hour < 14) {
            return "午间关怀摘要";
        }
        if (hour < 18) {
            return "午后关怀摘要";
        }
        return "晚间关怀摘要";
    }

    private void recordSkipped(Long userId, Long elderId, String severity, String bizKey,
                               String title, String content, String channel, String reason,
                               Long routeId, String routeName, Long blockRuleId) {
        NotifyLog record = openLog(userId, channel, bizKey, elderId, severity, title, content);
        if (record == null) {
            return;
        }
        record.setStatus(NotifyLog.STATUS_SKIPPED);
        record.setReason(truncate(reason, 240));
        record.setRouteId(routeId);
        record.setRouteName(routeName);
        record.setBlockRuleId(blockRuleId);
        logMapper.updateById(record);
        metrics.skipped(channel);
    }

    private String withPrefix(String prefix, String title) {
        String base = StringUtils.hasText(title) ? title : "通知";
        return StringUtils.hasText(prefix) ? prefix + base : base;
    }

    private String safeText(String text) {
        return StringUtils.hasText(text) ? text : "未填写说明";
    }

    private String text(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private Long longValue(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String normalizeSeverity(String severity) {
        return SEVERITY_ORDER.contains(severity) ? severity : SEVERITY_WARNING;
    }

    private Map<String, Object> ruleView(NotifyBlockRule rule) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", rule.getId());
        view.put("pattern", rule.getPattern());
        view.put("mode", rule.getMode());
        view.put("scope", rule.getScope());
        view.put("note", rule.getNote());
        return view;
    }

    private Map<String, Object> routeView(NotifyRoute route) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", route.getId());
        view.put("name", route.getName());
        view.put("priority", route.getPriority());
        view.put("eventTypes", route.getEventTypes());
        view.put("minSeverity", route.getMinSeverity());
        view.put("channels", route.getChannels());
        view.put("quietPolicy", route.getQuietPolicy());
        view.put("templatePrefix", route.getTemplatePrefix());
        view.put("minIntervalMinutes", route.getMinIntervalMinutes());
        return view;
    }

    private static final Map<Integer, Integer> STATUS_WEIGHT = Map.of(
            NotifyLog.STATUS_SENT, 0,
            NotifyLog.STATUS_SKIPPED, 1,
            NotifyLog.STATUS_QUIET_PENDING, 2,
            NotifyLog.STATUS_FAILED, 3);

    private ChannelResult send(String channel, NotifyPreference pref, String title, String content) {
        if (CHANNEL_FEISHU.equals(channel)) {
            return sendFeishu(pref.getFeishuWebhook(), title, content);
        }
        if (CHANNEL_SMS.equals(channel)) {
            return sendSms(pref.getPhone(), title, content);
        }
        return new ChannelResult(false, "不支持的通道：" + channel);
    }

    private ChannelResult sendFeishu(String webhook, String title, String content) {
        if (!StringUtils.hasText(webhook)) {
            return new ChannelResult(false, "未配置飞书 Webhook");
        }
        if (!webhook.startsWith("https://open.feishu.cn/") && !webhook.startsWith("https://open.larksuite.com/")) {
            return new ChannelResult(false, "Webhook 必须为飞书官方地址");
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("msg_type", "text");
            payload.put("content", Map.of("text", title + "\n" + content + "\n— 银铃药守 · 居家用药安全"));
            String body = restClient.post()
                    .uri(webhook)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(objectMapper.writeValueAsString(payload))
                    .retrieve()
                    .body(String.class);
            JsonNode node = objectMapper.readTree(body == null ? "{}" : body);
            int code = node.path("code").asInt(-1);
            if (code == 0) {
                return new ChannelResult(true, "飞书群消息已送达");
            }
            return new ChannelResult(false, "飞书返回 code=" + code + "，" + node.path("msg").asText(""));
        } catch (Exception e) {
            return new ChannelResult(false, "飞书调用失败：" + e.getMessage());
        }
    }

    private ChannelResult sendSms(String phone, String title, String content) {
        if (!StringUtils.hasText(phone)) {
            return new ChannelResult(false, "未配置手机号");
        }
        SmsSender.SmsResult result = smsService.send(phone, title + "\n" + content);
        return new ChannelResult(result.success(), result.reason());
    }

    private NotifyLog openLog(Long userId, String channel, String bizKey, Long elderId,
                              String severity, String title, String content) {
        NotifyLog record = new NotifyLog();
        record.setUserId(userId);
        record.setChannel(channel);
        record.setBizKey(bizKey);
        record.setElderId(elderId);
        record.setSeverity(severity);
        record.setTitle(truncate(title, 128));
        record.setContent(truncate(content, 900));
        record.setStatus(NotifyLog.STATUS_SKIPPED);
        record.setReason("发送中");
        record.setRetryCount(0);
        record.setCreatedAt(LocalDateTime.now());
        try {
            logMapper.insert(record);
            return record;
        } catch (DuplicateKeyException e) {
            log.debug("重复通知已忽略 userId={} channel={} bizKey={}", userId, channel, bizKey);
            return null;
        }
    }

    private void finishLog(NotifyLog record, ChannelResult result) {
        record.setStatus(result.success() ? NotifyLog.STATUS_SENT : NotifyLog.STATUS_FAILED);
        record.setReason(truncate(result.reason(), 240));
        if (!result.success()) {
            record.setRetryCount(0);
            record.setNextRetryAt(LocalDateTime.now().plusMinutes(10));
        }
        logMapper.updateById(record);
        metrics.delivery(record.getChannel(), result.success());
    }

    private boolean severityAllowed(String minSeverity, String severity) {
        int min = SEVERITY_ORDER.indexOf(SEVERITY_ORDER.contains(minSeverity) ? minSeverity : SEVERITY_WARNING);
        int current = SEVERITY_ORDER.indexOf(SEVERITY_ORDER.contains(severity) ? severity : SEVERITY_WARNING);
        return current >= min;
    }

    private boolean inQuietHours(NotifyPreference pref) {
        LocalTime start = parseTime(pref.getQuietStart());
        LocalTime end = parseTime(pref.getQuietEnd());
        if (start == null || end == null || start.equals(end)) {
            return false;
        }
        LocalTime now = LocalTime.now();
        if (start.isBefore(end)) {
            return !now.isBefore(start) && now.isBefore(end);
        }
        return !now.isBefore(start) || now.isBefore(end);
    }

    /** 免打扰结束时间：跨天时段归到次日 */
    private LocalDateTime nextQuietEnd(NotifyPreference pref) {
        LocalTime start = parseTime(pref.getQuietStart());
        LocalTime end = parseTime(pref.getQuietEnd());
        LocalDate today = LocalDate.now();
        if (start == null || end == null) {
            return LocalDateTime.now();
        }
        if (start.isBefore(end)) {
            return LocalDateTime.of(today, end);
        }
        return LocalTime.now().isBefore(end)
                ? LocalDateTime.of(today, end)
                : LocalDateTime.of(today.plusDays(1), end);
    }

    private LocalTime parseTime(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return LocalTime.parse(value.trim(), TIME_FORMAT);
        } catch (Exception e) {
            return null;
        }
    }

    private String normalizeTime(String value, String fallback) {
        LocalTime time = parseTime(value);
        return time == null ? fallback : time.format(TIME_FORMAT);
    }

    private List<String> channelsOf(NotifyPreference pref) {
        if (!StringUtils.hasText(pref.getChannels())) {
            return List.of();
        }
        List<String> channels = new ArrayList<>();
        for (String item : pref.getChannels().split(",")) {
            String channel = item.trim().toLowerCase();
            if (SUPPORTED_CHANNELS.contains(channel) && !channels.contains(channel)) {
                channels.add(channel);
            }
        }
        return channels;
    }

    private String normalizeChannels(String channels) {
        if (!StringUtils.hasText(channels)) {
            return "";
        }
        List<String> normalized = new ArrayList<>();
        for (String item : channels.split(",")) {
            String channel = item.trim().toLowerCase();
            if (SUPPORTED_CHANNELS.contains(channel) && !normalized.contains(channel)) {
                normalized.add(channel);
            }
        }
        return String.join(",", normalized);
    }

    private String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }

    private String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        String flat = value.replace('\n', ' ');
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    private Map<String, Object> resultItem(String channel, boolean ok, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("channel", channel);
        item.put("ok", ok);
        item.put("reason", reason);
        return item;
    }

    private static RestClient buildClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(3000);
        return RestClient.builder().requestFactory(factory).build();
    }

    private record ChannelResult(boolean success, String reason) {
    }
}
