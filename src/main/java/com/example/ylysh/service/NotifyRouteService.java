package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.NotifyRoute;
import com.example.ylysh.mapper.NotifyRouteMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 家属通知路由服务。
 * <p>
 * 每条路由描述“什么事件、什么级别、命中什么关键词时，走哪些通道、是否穿透免打扰、是否需要节流”。
 * 匹配顺序按 priority 升序，先命中先生效；没有任何路由命中时回退到原有的全局偏好逻辑。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotifyRouteService {

    private static final List<String> SEVERITY_ORDER = Arrays.asList("info", "warning", "critical");
    private static final Set<String> SUPPORTED_CHANNELS = Set.of("feishu", "sms");
    private static final Set<String> QUIET_POLICIES = Set.of(
            NotifyRoute.QUIET_INHERIT, NotifyRoute.QUIET_BYPASS,
            NotifyRoute.QUIET_BATCH, NotifyRoute.QUIET_DROP);
    /** 路由列表短缓存：一条事件通知只查一次库，管理端保存 / 删除后立即失效。 */
    private static final long CACHE_TTL_MILLIS = 30_000L;

    private final NotifyRouteMapper mapper;

    private final Map<Long, CachedRoutes> routeCache = new ConcurrentHashMap<>();

    private record CachedRoutes(List<NotifyRoute> routes, long cachedAt) {
    }

    public List<NotifyRoute> listForUser(Long userId) {
        if (userId == null) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        CachedRoutes cached = routeCache.get(userId);
        if (cached != null && now - cached.cachedAt() < CACHE_TTL_MILLIS) {
            return cached.routes();
        }
        ensureDefaults(userId);
        List<NotifyRoute> routes = mapper.selectList(Wrappers.<NotifyRoute>lambdaQuery()
                .eq(NotifyRoute::getUserId, userId)
                .orderByAsc(NotifyRoute::getPriority)
                .orderByAsc(NotifyRoute::getId));
        routeCache.put(userId, new CachedRoutes(routes, now));
        return routes;
    }

    public NotifyRoute save(Long userId, NotifyRoute body) {
        if (body == null) {
            throw new IllegalArgumentException("路由内容不能为空");
        }
        String name = body.getName() == null ? "" : body.getName().trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("请填写路由名称");
        }
        if (name.length() > 64) {
            name = name.substring(0, 64);
        }

        NotifyRoute saved;
        if (body.getId() == null) {
            saved = new NotifyRoute();
            saved.setUserId(userId);
        } else {
            saved = mapper.selectById(body.getId());
            if (saved == null || !userId.equals(saved.getUserId())) {
                throw new IllegalArgumentException("路由不存在或无权修改");
            }
        }

        saved.setName(name);
        saved.setEnabled(body.getEnabled() == null ? 1 : (body.getEnabled() == 0 ? 0 : 1));
        int priority = body.getPriority() == null ? 100 : body.getPriority();
        saved.setPriority(Math.max(1, Math.min(999, priority)));
        saved.setEventTypes(normalizeCsv(body.getEventTypes(), 255, true));
        saved.setMinSeverity(normalizeSeverity(body.getMinSeverity()));
        saved.setKeywords(normalizeCsv(body.getKeywords(), 500, false));
        saved.setChannels(normalizeChannels(body.getChannels()));
        saved.setQuietPolicy(normalizeQuietPolicy(body.getQuietPolicy()));
        String prefix = body.getTemplatePrefix() == null ? null : body.getTemplatePrefix().trim();
        saved.setTemplatePrefix(StringUtils.hasText(prefix) ? (prefix.length() > 32 ? prefix.substring(0, 32) : prefix) : null);
        int interval = body.getMinIntervalMinutes() == null ? 0 : body.getMinIntervalMinutes();
        saved.setMinIntervalMinutes(Math.max(0, Math.min(1440, interval)));
        String description = body.getDescription() == null ? null : body.getDescription().trim();
        saved.setDescription(StringUtils.hasText(description)
                ? (description.length() > 255 ? description.substring(0, 255) : description) : null);

        if (saved.getId() == null) {
            mapper.insert(saved);
        } else {
            mapper.updateById(saved);
        }
        routeCache.remove(userId);
        return saved;
    }

    public void delete(Long userId, Long id) {
        NotifyRoute route = id == null ? null : mapper.selectById(id);
        if (route == null || !userId.equals(route.getUserId())) {
            throw new IllegalArgumentException("路由不存在或无权删除");
        }
        mapper.deleteById(id);
        routeCache.remove(userId);
    }

    /** 按优先级匹配第一条符合条件的路由，未命中返回 null。 */
    public NotifyRoute match(Long userId, String eventType, String severity, String title, String content) {
        String haystack = ((title == null ? "" : title) + " " + (content == null ? "" : content))
                .toLowerCase(Locale.ROOT);
        int currentRank = severityRank(severity);
        for (NotifyRoute route : listForUser(userId)) {
            if (route.getEnabled() == null || route.getEnabled() == 0) {
                continue;
            }
            if (!eventTypeAllowed(route.getEventTypes(), eventType)) {
                continue;
            }
            if (currentRank < severityRank(route.getMinSeverity())) {
                continue;
            }
            if (!keywordAllowed(route.getKeywords(), haystack)) {
                continue;
            }
            return route;
        }
        return null;
    }

    /** 首次访问时补齐一套可用的默认路由，保证“打开即能用”。 */
    public void ensureDefaults(Long userId) {
        if (userId == null) {
            return;
        }
        Long count = mapper.selectCount(Wrappers.<NotifyRoute>lambdaQuery()
                .eq(NotifyRoute::getUserId, userId));
        if (count != null && count > 0) {
            return;
        }
        List<NotifyRoute> defaults = new ArrayList<>();
        defaults.add(defaultRoute(userId, "紧急呼救直达", 10, "sos,fall,geofence", "critical",
                "", "", NotifyRoute.QUIET_BYPASS, "【紧急】", 0,
                "呼救、跌倒与电子围栏越界立即触达，并穿透免打扰时段"));
        defaults.add(defaultRoute(userId, "用药漏服提醒", 20, "missed,plan,skip,dose", "warning",
                "", "", NotifyRoute.QUIET_INHERIT, "【用药】", 5,
                "漏服、跳过与计划变更，5 分钟内同一路由只提醒一次"));
        defaults.add(defaultRoute(userId, "设备与社区协同", 30, "community-device,community-order,device,offline", "warning",
                "", "", NotifyRoute.QUIET_BATCH, "【设备】", 30,
                "设备异常与工单进展，免打扰时段自动转早间聚合"));
        defaults.add(defaultRoute(userId, "日常关怀与巡检", 40, "agent-alert,nurse,call,checkin,care-message,nurse-silence", "info",
                "", "", NotifyRoute.QUIET_BATCH, "【关怀】", 15,
                "主动巡检、数字护士与报平安等日常消息，合并触达"));
        defaults.add(defaultRoute(userId, "其他通知兜底", 90, "", "info",
                "", "", NotifyRoute.QUIET_INHERIT, "", 0,
                "未命中上述路由的通知沿用全局偏好"));
        for (NotifyRoute route : defaults) {
            mapper.insert(route);
        }
        routeCache.remove(userId);
        log.info("已为家属 {} 初始化 {} 条默认通知路由", userId, defaults.size());
    }

    public static int severityRank(String severity) {
        int index = SEVERITY_ORDER.indexOf(severity == null ? "" : severity.toLowerCase(Locale.ROOT));
        return index < 0 ? 1 : index;
    }

    public static boolean severityAtLeast(String minSeverity, String severity) {
        return severityRank(severity) >= severityRank(minSeverity);
    }

    public static String eventTypeOf(String bizKey) {
        if (!StringUtils.hasText(bizKey)) {
            return "";
        }
        int index = bizKey.indexOf(':');
        return (index > 0 ? bizKey.substring(0, index) : bizKey).toLowerCase(Locale.ROOT);
    }

    private NotifyRoute defaultRoute(Long userId, String name, int priority, String eventTypes,
                                     String minSeverity, String keywords, String channels,
                                     String quietPolicy, String prefix, int interval, String description) {
        NotifyRoute route = new NotifyRoute();
        route.setUserId(userId);
        route.setName(name);
        route.setEnabled(1);
        route.setPriority(priority);
        route.setEventTypes(eventTypes);
        route.setMinSeverity(minSeverity);
        route.setKeywords(keywords);
        route.setChannels(channels);
        route.setQuietPolicy(quietPolicy);
        route.setTemplatePrefix(prefix);
        route.setMinIntervalMinutes(interval);
        route.setDescription(description);
        return route;
    }

    private boolean eventTypeAllowed(String eventTypes, String eventType) {
        if (!StringUtils.hasText(eventTypes)) {
            return true;
        }
        if (!StringUtils.hasText(eventType)) {
            return false;
        }
        for (String item : eventTypes.split(",")) {
            if (eventType.equalsIgnoreCase(item.trim())) {
                return true;
            }
        }
        return false;
    }

    private boolean keywordAllowed(String keywords, String haystack) {
        if (!StringUtils.hasText(keywords)) {
            return true;
        }
        for (String item : keywords.split(",")) {
            String keyword = item.trim().toLowerCase(Locale.ROOT);
            if (!keyword.isEmpty() && haystack.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private String normalizeCsv(String value, int maxLength, boolean lowerCase) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        LinkedHashSet<String> items = new LinkedHashSet<>();
        for (String raw : value.split(",")) {
            String item = raw.trim();
            if (item.isEmpty()) {
                continue;
            }
            item = lowerCase ? item.toLowerCase(Locale.ROOT) : item;
            items.add(item);
        }
        String joined = String.join(",", items);
        return joined.length() > maxLength ? joined.substring(0, maxLength) : joined;
    }

    private String normalizeChannels(String channels) {
        if (!StringUtils.hasText(channels)) {
            return "";
        }
        LinkedHashSet<String> items = new LinkedHashSet<>();
        for (String raw : channels.split(",")) {
            String item = raw.trim().toLowerCase(Locale.ROOT);
            if (SUPPORTED_CHANNELS.contains(item)) {
                items.add(item);
            }
        }
        return String.join(",", items);
    }

    private String normalizeSeverity(String severity) {
        String value = severity == null ? "" : severity.trim().toLowerCase(Locale.ROOT);
        return SEVERITY_ORDER.contains(value) ? value : "info";
    }

    private String normalizeQuietPolicy(String policy) {
        String value = policy == null ? "" : policy.trim().toLowerCase(Locale.ROOT);
        return QUIET_POLICIES.contains(value) ? value : NotifyRoute.QUIET_INHERIT;
    }
}
