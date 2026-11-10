package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.NotifyLog;
import com.example.ylysh.entity.NotifyPreference;
import com.example.ylysh.mapper.NotifyLogMapper;
import com.example.ylysh.mapper.NotifyPreferenceMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 家属通知服务：把紧急呼救、严重漏服、主动巡检预警等事件按家属偏好推送到飞书群机器人或短信通道。
 * <p>
 * 说明：短信通道当前为演示实现（生成内容并留痕，不接真实网关）；飞书群机器人为真实 HTTP 调用。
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
    private static final List<String> SUPPORTED_CHANNELS = Arrays.asList(CHANNEL_FEISHU, CHANNEL_SMS);
    private static final List<String> SEVERITY_ORDER = Arrays.asList(SEVERITY_INFO, SEVERITY_WARNING, SEVERITY_CRITICAL);

    private final NotifyPreferenceMapper preferenceMapper;
    private final NotifyLogMapper logMapper;
    private final FamilyUserService familyUserService;
    private final FamilyElderService familyElderService;
    private final ObjectMapper objectMapper;

    private final RestClient restClient = buildClient();

    /** 通知该老人绑定的全部家属 */
    public void notifyElderFamily(Long elderId, String severity, String bizKey, String title, String content) {
        if (elderId == null) {
            return;
        }
        notifyUsers(familyElderService.userIdsOfElder(elderId), severity, bizKey, title, content);
    }

    /** 逐个家属发送，单个失败不影响其他人 */
    public void notifyUsers(List<Long> userIds, String severity, String bizKey, String title, String content) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        for (Long userId : userIds) {
            try {
                notifyUser(userId, severity, bizKey, title, content);
            } catch (Exception e) {
                log.warn("通知发送异常 userId={} bizKey={}: {}", userId, bizKey, e.getMessage());
            }
        }
    }

    private void notifyUser(Long userId, String severity, String bizKey, String title, String content) {
        NotifyPreference pref = preferenceOf(userId);
        if (!severityAllowed(pref.getMinSeverity(), severity)) {
            return;
        }
        // 免打扰时段只拦截非紧急消息
        if (!SEVERITY_CRITICAL.equals(severity) && inQuietHours(pref)) {
            log.debug("命中免打扰，跳过通知 userId={} bizKey={}", userId, bizKey);
            return;
        }
        for (String channel : channelsOf(pref)) {
            NotifyLog record = openLog(userId, channel, bizKey, title, content);
            if (record == null) {
                continue;
            }
            ChannelResult result = send(channel, pref, title, content);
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
            NotifyLog record = openLog(userId, channel, bizKey, title, content);
            if (record == null) {
                results.add(resultItem(channel, false, "重复请求，已忽略"));
                continue;
            }
            ChannelResult result = send(channel, pref, title, content);
            finishLog(record, result);
            results.add(resultItem(channel, result.success(), result.reason()));
        }
        return results;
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
        // 演示实现：不接真实短信网关，只生成并记录待发送内容
        log.info("[模拟短信] to={} title={} content={}", maskPhone(phone), title, content);
        return new ChannelResult(true, "演示短信通道已生成待发送内容（未接网关）");
    }

    private NotifyLog openLog(Long userId, String channel, String bizKey, String title, String content) {
        NotifyLog record = new NotifyLog();
        record.setUserId(userId);
        record.setChannel(channel);
        record.setBizKey(bizKey);
        record.setTitle(title);
        record.setContent(truncate(content, 900));
        record.setStatus(2);
        record.setReason("发送中");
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
        record.setStatus(result.success() ? 1 : 0);
        record.setReason(truncate(result.reason(), 240));
        logMapper.updateById(record);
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

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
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
