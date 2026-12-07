package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderGeofence;
import com.example.ylysh.entity.ElderLocationPoint;
import com.example.ylysh.entity.ElderLocationSetting;
import com.example.ylysh.mapper.ElderGeofenceMapper;
import com.example.ylysh.mapper.ElderLocationPointMapper;
import com.example.ylysh.mapper.ElderLocationSettingMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 老人定位与一天轨迹。
 * <p>
 * 能力：
 * <ul>
 *   <li>定位点接入与抽稀（30 秒内位移不足 15 米的重复点直接忽略）</li>
 *   <li>一天轨迹：轨迹点、总里程、外出时长、离家最远距离、停留点聚类</li>
 *   <li>电子围栏越界：冷却期内不重复告警，越界后通知家属并自动生成社区工单</li>
 *   <li>隐私合规：老人可关闭定位上报，定位点按保留天数定期清理</li>
 * </ul>
 * 坐标系统一为 GCJ-02（高德/腾讯地图直接可用）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LocationService {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter CLOCK_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    /** 默认定位点保留天数 */
    private static final int DEFAULT_RETAIN_DAYS = 30;
    /** 判定「离家」的距离阈值（米） */
    private static final int OUT_OF_HOME_METERS = 200;
    /** 停留点半径（米） */
    private static final int STOP_RADIUS_METERS = 60;
    /** 停留点首尾最大位移（米），用于区分「原地停留」与「缓慢移动」 */
    private static final int STOP_NET_METERS = 55;
    /** 停留点最短时长（分钟） */
    private static final int STOP_MIN_MINUTES = 10;
    /** 同设备重复点过滤：时间窗与位移阈值 */
    private static final int DUPLICATE_SECONDS = 30;
    private static final int DUPLICATE_METERS = 15;
    /** 判定设备在线的最后上报时长（分钟） */
    private static final int ONLINE_MINUTES = 15;
    /** 围栏告警冷却时间：同一老人 30 分钟内只告警一次 */
    private static final long FENCE_ALERT_COOLDOWN_MILLIS = 30 * 60 * 1000L;
    /** 电子围栏默认半径（米） */
    private static final int DEFAULT_FENCE_RADIUS = 800;
    /** 演示/模拟来源的定位点：只落库演示，统计、最新位置与围栏状态口径需排除 */
    public static final String DEMO_SOURCE = ElderLocationPoint.SOURCE_DEMO;
    /** 伪造同意主体黑名单：不得写入「演示/模拟/默认」等占位授权人 */
    private static final List<String> FORBIDDEN_CONSENT_TOKENS =
            List.of("演示", "模拟", "demo", "test", "测试", "默认", "未知", "占位");
    /** 演示用默认家庭坐标（北京朝阳公园附近） */
    private static final double DEFAULT_HOME_LNG = 116.4815;
    private static final double DEFAULT_HOME_LAT = 39.9905;

    private final ElderLocationPointMapper pointMapper;
    private final ElderGeofenceMapper geofenceMapper;
    private final ElderLocationSettingMapper settingMapper;
    private final ElderService elderService;
    private final FamilyElderService familyElderService;
    private final NotificationService notificationService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final EventStreamService eventStreamService;
    private final AuditLogService auditLogService;

    /** 围栏告警冷却记录：elderId → 上次告警时间戳 */
    private final Map<Long, Long> fenceAlertAt = new ConcurrentHashMap<>();

    /** 定位上报结果 */
    public record ReportResult(ElderLocationPoint point, String message, boolean alertTriggered) {
    }

    /**
     * 设备上报定位：valueText 格式为 "lng,lat[,accuracy[,speed[,address]]]"。
     */
    public ReportResult ingest(Long elderId, String deviceSn, String valueText, Integer battery) {
        return ingest(elderId, deviceSn, valueText, battery, false);
    }

    /**
     * IoT 事件入口的位置上报重载。
     *
     * @param demo true 表示来自模拟器/演示流程：写入 source='demo' 的演示点，
     *             只落库用于演示链路自检，不参与最新位置、围栏告警与统计口径
     */
    public ReportResult ingest(Long elderId, String deviceSn, String valueText, Integer battery, boolean demo) {
        if (valueText == null || valueText.isBlank()) {
            throw new IllegalArgumentException("缺少定位数据 valueText");
        }
        String[] parts = valueText.trim().split(",");
        if (parts.length < 2) {
            throw new IllegalArgumentException("定位数据格式应为 lng,lat[,accuracy[,speed[,address]]]");
        }
        try {
            BigDecimal lng = new BigDecimal(parts[0].trim());
            BigDecimal lat = new BigDecimal(parts[1].trim());
            Integer accuracy = parts.length > 2 && !parts[2].isBlank() ? Integer.valueOf(parts[2].trim()) : null;
            Double speed = parts.length > 3 && !parts[3].isBlank() ? Double.valueOf(parts[3].trim()) : null;
            String address = parts.length > 4 ? parts[4].trim() : null;
            return report(elderId, deviceSn, lng, lat, accuracy, speed,
                    demo ? DEMO_SOURCE : "gps", address, battery);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("定位数据包含非法数字：" + valueText);
        }
    }

    /**
     * 写入一个定位点（设备上报与老人端网页上报共用）。
     * 老人关闭定位时不落库，返回提示信息。
     */
    public ReportResult report(Long elderId, String deviceSn, BigDecimal lng, BigDecimal lat,
                               Integer accuracy, Double speed, String source, String address, Integer battery) {
        if (elderId == null) {
            throw new IllegalArgumentException("定位点缺少归属老人");
        }
        if (lng == null || lat == null) {
            throw new IllegalArgumentException("定位点缺少经纬度");
        }
        double lngValue = lng.doubleValue();
        double latValue = lat.doubleValue();
        if (lngValue < -180 || lngValue > 180 || latValue < -90 || latValue > 90) {
            throw new IllegalArgumentException("经纬度超出合法范围");
        }
        ElderLocationSetting setting = settingOf(elderId);
        // E-R6：仅「开关开启 + 真实授权主体 + 授权时间」才视为有效同意；
        // 兼容存量行里「家属默认授权（演示）」这类伪造同意——一律按未授权处理。
        if (!hasValidConsent(setting)) {
            return new ReportResult(null,
                    "尚未取得有效定位授权（需老人本人或合法代理确认），本次定位不记录", false);
        }
        boolean demo = DEMO_SOURCE.equals(source);

        LocalDateTime now = LocalDateTime.now();
        ElderLocationPoint last = latestPoint(elderId);
        if (last != null) {
            long seconds = Math.abs(Duration.between(last.getRecordTime(), now).getSeconds());
            double moved = distance(last.getLng().doubleValue(), last.getLat().doubleValue(), lngValue, latValue);
            if (seconds < DUPLICATE_SECONDS && moved < DUPLICATE_METERS) {
                return new ReportResult(last, "30 秒内位移不足 15 米，重复定位已忽略", false);
            }
        }

        ElderLocationPoint point = new ElderLocationPoint();
        point.setElderId(elderId);
        point.setDeviceSn(deviceSn);
        point.setLng(lng.setScale(6, RoundingMode.HALF_UP));
        point.setLat(lat.setScale(6, RoundingMode.HALF_UP));
        point.setAccuracy(accuracy);
        point.setSpeed(speed == null ? null : BigDecimal.valueOf(speed).setScale(2, RoundingMode.HALF_UP));
        point.setSource(source == null || source.isBlank() ? "gps" : source);
        point.setAddress(address == null || address.isBlank() ? null : truncate(address, 120));
        point.setBattery(battery);
        point.setRecordTime(now);
        point.setCreateTime(now);
        pointMapper.insert(point);

        Elder elder = elderService.getById(elderId);
        // 演示/模拟来源只落库演示点：不判定越界、不通知家属、不派社区工单、不推送
        boolean alert = !demo && checkFence(elder, point);
        String message = demo ? "演示定位已记录并标记 source=demo，未触发真实告警与工单"
                : (alert ? "定位已记录，并触发电子围栏越界告警" : "定位已记录");
        return new ReportResult(point, message, alert);
    }

    /**
     * 一天轨迹：轨迹点、里程、外出时长、最远离家距离与停留点。
     */
    public Map<String, Object> track(Long elderId, LocalDate date) {
        Elder elder = elderService.getById(elderId);
        LocalDate day = date == null ? LocalDate.now() : date;
        LocalDateTime start = day.atStartOfDay();
        LocalDateTime end = start.plusDays(1);

        List<ElderLocationPoint> points = pointMapper.selectList(Wrappers.<ElderLocationPoint>lambdaQuery()
                .eq(ElderLocationPoint::getElderId, elderId)
                .ge(ElderLocationPoint::getRecordTime, start)
                .lt(ElderLocationPoint::getRecordTime, end)
                // 轨迹统计口径排除演示/模拟定位点，避免污染里程、外出时长与停留点指标
                .and(w -> w.isNull(ElderLocationPoint::getSource)
                        .or().ne(ElderLocationPoint::getSource, DEMO_SOURCE))
                .orderByAsc(ElderLocationPoint::getRecordTime));

        double homeLng = elder != null && elder.getHomeLng() != null
                ? elder.getHomeLng().doubleValue() : DEFAULT_HOME_LNG;
        double homeLat = elder != null && elder.getHomeLat() != null
                ? elder.getHomeLat().doubleValue() : DEFAULT_HOME_LAT;
        if (points.isEmpty() && elder != null && elder.getHomeLng() != null) {
            homeLng = elder.getHomeLng().doubleValue();
            homeLat = elder.getHomeLat().doubleValue();
        } else if (points.size() > 0 && (elder == null || elder.getHomeLng() == null)) {
            homeLng = points.get(0).getLng().doubleValue();
            homeLat = points.get(0).getLat().doubleValue();
        }

        double distance = 0;
        double maxDistance = 0;
        long outSeconds = 0;
        List<Map<String, Object>> pointVos = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            ElderLocationPoint point = points.get(i);
            double pLng = point.getLng().doubleValue();
            double pLat = point.getLat().doubleValue();
            double fromHome = distance(homeLng, homeLat, pLng, pLat);
            maxDistance = Math.max(maxDistance, fromHome);
            if (i > 0) {
                ElderLocationPoint prev = points.get(i - 1);
                double step = distance(prev.getLng().doubleValue(), prev.getLat().doubleValue(), pLng, pLat);
                distance += step;
                double prevFromHome = distance(homeLng, homeLat,
                        prev.getLng().doubleValue(), prev.getLat().doubleValue());
                if (prevFromHome > OUT_OF_HOME_METERS && fromHome > OUT_OF_HOME_METERS) {
                    long gap = Math.abs(Duration.between(prev.getRecordTime(), point.getRecordTime()).getSeconds());
                    // 单段最多按 30 分钟计入，避免设备长时间离线把外出时长算爆
                    outSeconds += Math.min(gap, 1800);
                }
            }
            pointVos.add(pointVo(point, fromHome));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("elderName", elder == null ? null : elder.getName());
        data.put("date", day.toString());
        data.put("home", homeVo(elder, homeLng, homeLat));
        data.put("points", pointVos);
        data.put("pointCount", points.size());
        data.put("distanceMeters", Math.round(distance));
        data.put("distanceKm", Math.round(distance / 100.0) / 10.0);
        data.put("outMinutes", Math.round(outSeconds / 60.0));
        data.put("maxDistanceMeters", Math.round(maxDistance));
        data.put("stops", stops(points));
        data.put("geofences", fenceVos(elderId));
        data.put("lastReportTime", points.isEmpty() ? null
                : points.get(points.size() - 1).getRecordTime().format(TIME_FORMATTER));
        data.put("online", isOnline(points.isEmpty() ? null : points.get(points.size() - 1)));
        data.put("currentAddress", points.isEmpty() ? null : points.get(points.size() - 1).getAddress());
        data.put("geofenceAlert", outsideFence(elderId, points.isEmpty() ? null : points.get(points.size() - 1)));
        return data;
    }

    /** 最新定位 */
    public Map<String, Object> latest(Long elderId) {
        ElderLocationPoint point = latestPoint(elderId);
        Elder elder = elderService.getById(elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("elderName", elder == null ? null : elder.getName());
        data.put("homeAddress", elder == null ? null : elder.getHomeAddress());
        if (point == null) {
            data.put("hasLocation", false);
            return data;
        }
        double homeLng = elder != null && elder.getHomeLng() != null
                ? elder.getHomeLng().doubleValue() : DEFAULT_HOME_LNG;
        double homeLat = elder != null && elder.getHomeLat() != null
                ? elder.getHomeLat().doubleValue() : DEFAULT_HOME_LAT;
        double fromHome = distance(homeLng, homeLat, point.getLng().doubleValue(), point.getLat().doubleValue());
        data.put("hasLocation", true);
        data.put("lng", point.getLng());
        data.put("lat", point.getLat());
        data.put("address", point.getAddress());
        data.put("accuracy", point.getAccuracy());
        data.put("battery", point.getBattery());
        data.put("deviceSn", point.getDeviceSn());
        data.put("lastReportTime", point.getRecordTime().format(TIME_FORMATTER));
        data.put("online", isOnline(point));
        data.put("distanceFromHome", Math.round(fromHome));
        return data;
    }

    /** 多位老人的最新位置汇总（家属端地图打点 / 社区老人分布） */
    public List<Map<String, Object>> overview(List<Long> elderIds) {
        if (elderIds == null || elderIds.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> data = new ArrayList<>();
        for (Long elderId : elderIds) {
            Elder elder = elderService.getById(elderId);
            if (elder == null) {
                continue;
            }
            ElderLocationPoint point = latestPoint(elderId);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", elderId);
            item.put("elderName", elder.getName());
            item.put("age", elder.getAge());
            item.put("homeLng", elder.getHomeLng());
            item.put("homeLat", elder.getHomeLat());
            item.put("homeAddress", elder.getHomeAddress());
            if (point == null) {
                item.put("hasLocation", false);
                data.add(item);
                continue;
            }
            double homeLng = elder.getHomeLng() == null ? DEFAULT_HOME_LNG : elder.getHomeLng().doubleValue();
            double homeLat = elder.getHomeLat() == null ? DEFAULT_HOME_LAT : elder.getHomeLat().doubleValue();
            double fromHome = distance(homeLng, homeLat,
                    point.getLng().doubleValue(), point.getLat().doubleValue());
            item.put("hasLocation", true);
            item.put("lng", point.getLng());
            item.put("lat", point.getLat());
            item.put("address", point.getAddress());
            item.put("battery", point.getBattery());
            item.put("lastReportTime", point.getRecordTime().format(TIME_FORMATTER));
            item.put("online", isOnline(point));
            item.put("distanceFromHome", Math.round(fromHome));
            item.put("outsideFence", outsideFence(elderId, point));
            data.add(item);
        }
        return data;
    }

    /** 有轨迹的日期列表 */
    public List<Map<String, Object>> days(Long elderId, int days) {
        int span = Math.min(Math.max(days, 1), 90);
        List<Map<String, Object>> rows = pointMapper.countByDay(elderId,
                LocalDate.now().minusDays(span).atStartOfDay(), DEMO_SOURCE);
        List<Map<String, Object>> data = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", String.valueOf(row.get("day")));
            Object total = row.get("total");
            item.put("pointCount", total instanceof Number number ? number.longValue() : 0L);
            data.add(item);
        }
        return data;
    }

    // ------------------------------------------------------------------
    // 电子围栏
    // ------------------------------------------------------------------

    public List<ElderGeofence> fencesOf(Long elderId) {
        return geofenceMapper.selectList(Wrappers.<ElderGeofence>lambdaQuery()
                .eq(ElderGeofence::getElderId, elderId)
                .orderByAsc(ElderGeofence::getId));
    }

    /** 新增或更新围栏，自动补全中心点与默认半径 */
    public ElderGeofence saveFence(Long elderId, Map<String, Object> body) {
        Long id = longValue(body.get("id"));
        String name = stringValue(body.get("name"));
        Integer radius = intValue(body.get("radius"));
        Elder elder = elderService.getById(elderId);
        double centerLng = decimalValue(body.get("centerLng"),
                elder != null && elder.getHomeLng() != null ? elder.getHomeLng().doubleValue() : DEFAULT_HOME_LNG);
        double centerLat = decimalValue(body.get("centerLat"),
                elder != null && elder.getHomeLat() != null ? elder.getHomeLat().doubleValue() : DEFAULT_HOME_LAT);

        ElderGeofence fence;
        if (id != null) {
            fence = geofenceMapper.selectById(id);
            if (fence == null || !elderId.equals(fence.getElderId())) {
                throw new IllegalArgumentException("围栏不存在或无权修改");
            }
        } else {
            fence = new ElderGeofence();
            fence.setElderId(elderId);
            fence.setCreateTime(LocalDateTime.now());
        }
        fence.setName(name.isBlank() ? "日常活动范围" : truncate(name, 60));
        fence.setCenterLng(BigDecimal.valueOf(centerLng).setScale(6, RoundingMode.HALF_UP));
        fence.setCenterLat(BigDecimal.valueOf(centerLat).setScale(6, RoundingMode.HALF_UP));
        fence.setRadius(radius == null || radius < 100 ? DEFAULT_FENCE_RADIUS : Math.min(radius, 10000));
        Object enabledValue = body.get("enabled");
        boolean enabled = enabledValue == null
                || "1".equals(String.valueOf(enabledValue))
                || "true".equalsIgnoreCase(String.valueOf(enabledValue));
        fence.setEnabled(enabled ? 1 : 0);
        fence.setUpdateTime(LocalDateTime.now());
        if (id == null) {
            geofenceMapper.insert(fence);
        } else {
            geofenceMapper.updateById(fence);
        }
        auditLogService.record("location.geofence.save", "elder_geofence", fence.getId(),
                "围栏「" + fence.getName() + "」半径 " + fence.getRadius() + " 米", elderId);
        return fence;
    }

    public void deleteFence(Long elderId, Long id) {
        ElderGeofence fence = geofenceMapper.selectById(id);
        if (fence == null || !elderId.equals(fence.getElderId())) {
            throw new IllegalArgumentException("围栏不存在或无权删除");
        }
        geofenceMapper.deleteById(id);
        auditLogService.record("location.geofence.delete", "elder_geofence", id,
                "删除围栏「" + fence.getName() + "」", elderId);
    }

    /** 越界判定 + 告警联动；返回是否触发告警 */
    private boolean checkFence(Elder elder, ElderLocationPoint point) {
        if (elder == null) {
            return false;
        }
        List<ElderGeofence> fences = fencesOf(elder.getId()).stream()
                .filter(fence -> !Integer.valueOf(0).equals(fence.getEnabled()))
                .toList();
        if (fences.isEmpty()) {
            return false;
        }
        for (ElderGeofence fence : fences) {
            double meters = distance(fence.getCenterLng().doubleValue(), fence.getCenterLat().doubleValue(),
                    point.getLng().doubleValue(), point.getLat().doubleValue());
            if (meters <= fence.getRadius()) {
                continue;
            }
            long now = System.currentTimeMillis();
            Long last = fenceAlertAt.get(elder.getId());
            if (last != null && now - last < FENCE_ALERT_COOLDOWN_MILLIS) {
                return false;
            }
            fenceAlertAt.put(elder.getId(), now);

            String where = point.getAddress() == null
                    ? String.format("%.5f,%.5f", point.getLng().doubleValue(), point.getLat().doubleValue())
                    : point.getAddress();
            String title = "「" + elder.getName() + "」离开电子围栏，疑似走失";
            String content = "老人已离开「" + fence.getName() + "」约 " + Math.round(meters)
                    + " 米，当前位置：" + where + "，请立即联系老人确认安全。";
            notificationService.notifyElderFamily(elder.getId(), NotificationService.SEVERITY_CRITICAL,
                    "geofence:" + elder.getId() + ":" + fence.getId() + ":" + (now / FENCE_ALERT_COOLDOWN_MILLIS),
                    title, content);
            CommunityWorkOrder order = communityWorkOrderService.createOrder(elder.getId(), elder.getName(),
                    elder.getPhone(), "location", "电子围栏越界（疑似走失）", content, "high");

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "geofence");
            payload.put("elderId", elder.getId());
            payload.put("elderlyName", elder.getName());
            payload.put("fenceName", fence.getName());
            payload.put("address", where);
            payload.put("distance", Math.round(meters));
            payload.put("workOrderId", order.getId());
            payload.put("createTime", LocalDateTime.now().format(TIME_FORMATTER));
            eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elder.getId()), "location", payload);

            auditLogService.record("location.geofence.alert", "elder_geofence", fence.getId(),
                    content, elder.getId());
            log.warn("电子围栏越界：老人={}，围栏={}，距离={}米，工单={}",
                    elder.getName(), fence.getName(), Math.round(meters), order.getOrderNo());
            return true;
        }
        return false;
    }

    /** 最新定位点是否在所有已启用围栏之外 */
    private boolean outsideFence(Long elderId, ElderLocationPoint point) {
        if (point == null) {
            return false;
        }
        return fencesOf(elderId).stream()
                .filter(fence -> !Integer.valueOf(0).equals(fence.getEnabled()))
                .anyMatch(fence -> distance(fence.getCenterLng().doubleValue(),
                        fence.getCenterLat().doubleValue(),
                        point.getLng().doubleValue(), point.getLat().doubleValue()) > fence.getRadius());
    }

    private List<Map<String, Object>> fenceVos(Long elderId) {
        List<Map<String, Object>> data = new ArrayList<>();
        for (ElderGeofence fence : fencesOf(elderId)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", fence.getId());
            item.put("name", fence.getName());
            item.put("centerLng", fence.getCenterLng());
            item.put("centerLat", fence.getCenterLat());
            item.put("radius", fence.getRadius());
            item.put("enabled", fence.getEnabled());
            data.add(item);
        }
        return data;
    }

    // ------------------------------------------------------------------
    // 隐私设置
    // ------------------------------------------------------------------

    public ElderLocationSetting settingOf(Long elderId) {
        ElderLocationSetting setting = settingMapper.selectById(elderId);
        if (setting != null) {
            return setting;
        }
        setting = new ElderLocationSetting();
        setting.setElderId(elderId);
        // E-R6：定位采集默认关闭；不得写入「家属默认授权（演示）」等伪造同意主体。
        // 只有老人在设置页显式开启并记录真实授权人后，才开始采集与入库。
        setting.setEnabled(0);
        setting.setConsentBy(null);
        setting.setConsentTime(null);
        setting.setRetainDays(DEFAULT_RETAIN_DAYS);
        setting.setUpdateTime(LocalDateTime.now());
        settingMapper.insert(setting);
        return setting;
    }

    public ElderLocationSetting updateSetting(Long elderId, Boolean enabled, String consentBy) {
        ElderLocationSetting setting = settingOf(elderId);
        if (enabled != null) {
            if (Boolean.TRUE.equals(enabled)) {
                // 开启前必须填写真实授权人（老人本人或合法代理），拒绝演示/模拟/默认类占位主体
                String subject = consentBy == null || consentBy.isBlank()
                        ? "老人本人" : truncate(consentBy, 60).trim();
                if (!isValidConsentSubject(subject)) {
                    throw new IllegalArgumentException(
                            "请填写真实授权人（老人本人或合法代理），不得使用「演示/模拟/默认」等占位同意主体");
                }
                setting.setConsentBy(subject);
                setting.setConsentTime(LocalDateTime.now());
            }
            setting.setEnabled(enabled ? 1 : 0);
        }
        setting.setUpdateTime(LocalDateTime.now());
        settingMapper.updateById(setting);
        auditLogService.record("location.setting.update", "elder", elderId,
                Boolean.TRUE.equals(enabled) ? "开启定位上报" : "关闭定位上报", elderId);
        return setting;
    }

    /** 是否为有效定位授权：开关开启 + 真实授权主体 + 授权时间（兼容清理存量伪造行）。 */
    public static boolean hasValidConsent(ElderLocationSetting setting) {
        return setting != null
                && Integer.valueOf(1).equals(setting.getEnabled())
                && isValidConsentSubject(setting.getConsentBy())
                && setting.getConsentTime() != null;
    }

    /**
     * 授权主体校验：非空、长度受限，且不得包含「演示/模拟/默认/测试/demo/test」等占位词。
     * 真正的身份绑定（本人核验 / 亲属关系与代理凭证）需待迁移到同意记录表后实现。
     */
    public static boolean isValidConsentSubject(String consentBy) {
        if (consentBy == null) {
            return false;
        }
        String value = consentBy.trim();
        if (value.isEmpty() || value.length() > 60) {
            return false;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        for (String token : FORBIDDEN_CONSENT_TOKENS) {
            if (lower.contains(token.toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    /** 清理超过保留期的定位点，返回删除条数 */
    public int purgeExpired() {
        LocalDateTime now = LocalDateTime.now();
        List<ElderLocationSetting> settings = settingMapper.selectList(null);
        Set<Long> handled = new HashSet<>();
        int removed = 0;
        for (ElderLocationSetting setting : settings) {
            int retainDays = setting.getRetainDays() == null || setting.getRetainDays() < 1
                    ? DEFAULT_RETAIN_DAYS : setting.getRetainDays();
            removed += pointMapper.delete(Wrappers.<ElderLocationPoint>lambdaQuery()
                    .eq(ElderLocationPoint::getElderId, setting.getElderId())
                    .lt(ElderLocationPoint::getRecordTime, now.minusDays(retainDays)));
            handled.add(setting.getElderId());
        }
        var wrapper = Wrappers.<ElderLocationPoint>lambdaQuery()
                .lt(ElderLocationPoint::getRecordTime, now.minusDays(DEFAULT_RETAIN_DAYS));
        if (!handled.isEmpty()) {
            wrapper.notIn(ElderLocationPoint::getElderId, handled);
        }
        removed += pointMapper.delete(wrapper);
        return removed;
    }

    // ------------------------------------------------------------------
    // 演示数据
    // ------------------------------------------------------------------

    /**
     * 生成一天生活轨迹：家 → 公园 → 早餐店 → 菜市场 → 社区卫生服务站 → 家。
     * 同一日期的旧演示轨迹会先被清理，保证每次演示效果一致。
     */
    public Map<String, Object> seedDemoTrail(Elder elder, LocalDate date) {
        if (elder == null) {
            throw new IllegalArgumentException("老人不存在");
        }
        ElderLocationSetting setting = settingOf(elder.getId());
        // 演示轨迹同样需要真实授权；不得借「演示」名义绕过 E-R6 同意要求
        if (!hasValidConsent(setting)) {
            throw new IllegalArgumentException(
                    "该老人尚未取得有效定位授权，请先由本人或合法代理在设置中显式开启并记录真实授权人");
        }
        LocalDate day = date == null ? LocalDate.now() : date;
        LocalDateTime start = day.atStartOfDay();
        pointMapper.delete(Wrappers.<ElderLocationPoint>lambdaQuery()
                .eq(ElderLocationPoint::getElderId, elder.getId())
                .ge(ElderLocationPoint::getRecordTime, start)
                .lt(ElderLocationPoint::getRecordTime, start.plusDays(1)));

        if (elder.getHomeLng() == null || elder.getHomeLat() == null) {
            elder.setHomeLng(BigDecimal.valueOf(DEFAULT_HOME_LNG));
            elder.setHomeLat(BigDecimal.valueOf(DEFAULT_HOME_LAT));
            elder.setHomeAddress(elder.getHomeAddress() == null
                    ? "北京市朝阳区朝阳公园路 8 号" : elder.getHomeAddress());
            elderService.updateById(elder);
        }
        if (fencesOf(elder.getId()).isEmpty()) {
            ElderGeofence fence = new ElderGeofence();
            fence.setElderId(elder.getId());
            fence.setName("日常活动范围");
            fence.setCenterLng(elder.getHomeLng());
            fence.setCenterLat(elder.getHomeLat());
            fence.setRadius(DEFAULT_FENCE_RADIUS);
            fence.setEnabled(1);
            fence.setCreateTime(LocalDateTime.now());
            fence.setUpdateTime(LocalDateTime.now());
            geofenceMapper.insert(fence);
        }

        double homeLng = elder.getHomeLng().doubleValue();
        double homeLat = elder.getHomeLat().doubleValue();
        // 到达时间（小时）、经度偏移、纬度偏移、地址、原地停留分钟
        double[] hours = {6.0, 6.65, 8.0, 8.67, 10.17, 11.0, 14.0, 15.0, 17.5, 18.83};
        double[] lngOffsets = {0, 0.0035, -0.002, 0, -0.0038, 0, -0.0048, 0, 0.0032, 0};
        double[] latOffsets = {0, 0.0028, -0.001, 0, 0.0018, 0, -0.0035, 0, 0.0026, 0};
        String[] addresses = {"家中", "朝阳公园东门", "社区早餐店", "家中", "朝阳菜市场", "家中",
                "社区卫生服务站", "家中", "朝阳公园", "家中"};
        int[] stays = {0, 50, 20, 60, 30, 150, 40, 120, 50, 0};

        LocalDateTime now = LocalDateTime.now();
        int created = 0;
        LocalDateTime prevDeparture = timeOf(day, hours[0]);
        double prevLng = homeLng;
        double prevLat = homeLat;
        for (int i = 1; i < hours.length; i++) {
            LocalDateTime arrival = timeOf(day, hours[i]);
            if (arrival.isAfter(now)) {
                break;
            }
            double lng = homeLng + lngOffsets[i];
            double lat = homeLat + latOffsets[i];

            // 上一地点 → 当前地点的移动轨迹，每 5 分钟一个点
            long travelMinutes = Math.max(1, Duration.between(prevDeparture, arrival).toMinutes());
            int travelSteps = (int) Math.max(1, travelMinutes / 5);
            for (int s = 1; s <= travelSteps; s++) {
                LocalDateTime time = prevDeparture.plusMinutes(travelMinutes * s / travelSteps);
                if (time.isAfter(now)) {
                    break;
                }
                double ratio = (double) s / travelSteps;
                if (insertDemoPoint(elder.getId(),
                        prevLng + (lng - prevLng) * ratio + jitter(),
                        prevLat + (lat - prevLat) * ratio + jitter(),
                        time, "前往" + addresses[i], 1.1, 90 - created / 6)) {
                    created++;
                }
            }

            // 到达后原地停留，每 5 分钟一个点，形成可识别的停留点
            LocalDateTime departure = arrival.plusMinutes(stays[i]);
            int dwellSteps = stays[i] / 5;
            for (int s = 0; s <= dwellSteps; s++) {
                LocalDateTime time = arrival.plusMinutes(5L * s);
                if (time.isAfter(now) || time.isAfter(departure)) {
                    break;
                }
                if (insertDemoPoint(elder.getId(), lng + jitter(), lat + jitter(), time, addresses[i],
                        s == 0 ? 0.4 : 0, 90 - created / 6)) {
                    created++;
                }
            }
            prevDeparture = departure;
            prevLng = lng;
            prevLat = lat;
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elder.getId());
        data.put("elderName", elder.getName());
        data.put("date", day.toString());
        data.put("createdPoints", created);
        return data;
    }

    /** 演示：在围栏外上报一个定位点，触发越界告警 */
    public Map<String, Object> seedDemoAway(Elder elder) {
        if (elder == null) {
            throw new IllegalArgumentException("老人不存在");
        }
        seedDemoTrail(elder, LocalDate.now());
        double homeLng = elder.getHomeLng() == null ? DEFAULT_HOME_LNG : elder.getHomeLng().doubleValue();
        double homeLat = elder.getHomeLat() == null ? DEFAULT_HOME_LAT : elder.getHomeLat().doubleValue();
        // 距家约 1.2 公里，明显超出默认 800 米围栏
        double lng = homeLng + 0.0125;
        double lat = homeLat + 0.0045;
        fenceAlertAt.remove(elder.getId());
        // 演示越界点以 source=demo 上报：只落库并标记，绝不触发真实越界告警、通知与社区工单
        ReportResult result = report(elder.getId(), "DEMO-TRACE", BigDecimal.valueOf(lng), BigDecimal.valueOf(lat),
                12, 1.2, DEMO_SOURCE, "朝阳区东四环中路辅路（演示越界位置）", 76);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elder.getId());
        data.put("elderName", elder.getName());
        data.put("address", result.point() == null ? null : result.point().getAddress());
        data.put("alertTriggered", result.alertTriggered());
        data.put("message", result.message());
        return data;
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /** 将「小时 + 小数分钟」转换为当天时间，如 6.65 → 06:39 */
    private LocalDateTime timeOf(LocalDate day, double hour) {
        int h = (int) hour;
        int minutes = (int) Math.round((hour - h) * 60);
        return day.atStartOfDay().plusHours(h).plusMinutes(minutes);
    }

    /** 演示轨迹的随机漂移（约 ±3 米） */
    private double jitter() {
        return (Math.random() - 0.5) * 0.00006;
    }

    /** 写入一个演示定位点，未来时间点直接跳过 */
    private boolean insertDemoPoint(Long elderId, double lng, double lat, LocalDateTime time,
                                    String address, double speed, int battery) {
        if (time.isAfter(LocalDateTime.now())) {
            return false;
        }
        ElderLocationPoint point = new ElderLocationPoint();
        point.setElderId(elderId);
        point.setDeviceSn("DEMO-TRACE");
        point.setLng(BigDecimal.valueOf(lng).setScale(6, RoundingMode.HALF_UP));
        point.setLat(BigDecimal.valueOf(lat).setScale(6, RoundingMode.HALF_UP));
        point.setAccuracy(6 + (int) (Math.random() * 8));
        point.setSpeed(BigDecimal.valueOf(speed).setScale(2, RoundingMode.HALF_UP));
        // 演示轨迹点统一打 demo 来源标记，统计/最新位置/围栏状态口径据此排除
        point.setSource(DEMO_SOURCE);
        point.setAddress(address);
        point.setBattery(Math.max(45, battery));
        point.setRecordTime(time);
        point.setCreateTime(time);
        pointMapper.insert(point);
        return true;
    }

    private ElderLocationPoint latestPoint(Long elderId) {
        return pointMapper.selectOne(Wrappers.<ElderLocationPoint>lambdaQuery()
                .eq(ElderLocationPoint::getElderId, elderId)
                // 「最新位置」与围栏状态口径排除演示/模拟点，避免演示数据覆盖真实实时状态
                .and(w -> w.isNull(ElderLocationPoint::getSource)
                        .or().ne(ElderLocationPoint::getSource, DEMO_SOURCE))
                .orderByDesc(ElderLocationPoint::getRecordTime)
                .last("LIMIT 1"));
    }

    private Map<String, Object> pointVo(ElderLocationPoint point, double fromHome) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("lng", point.getLng());
        item.put("lat", point.getLat());
        item.put("time", point.getRecordTime().format(CLOCK_FORMATTER));
        item.put("fullTime", point.getRecordTime().format(TIME_FORMATTER));
        item.put("address", point.getAddress());
        item.put("accuracy", point.getAccuracy());
        item.put("battery", point.getBattery());
        item.put("distanceFromHome", Math.round(fromHome));
        return item;
    }

    private Map<String, Object> homeVo(Elder elder, double lng, double lat) {
        Map<String, Object> home = new LinkedHashMap<>();
        home.put("lng", lng);
        home.put("lat", lat);
        home.put("address", elder == null ? null : elder.getHomeAddress());
        home.put("name", elder == null ? null : elder.getName());
        return home;
    }

    /** 停留点聚类：连续 10 分钟以上停留在 80 米内视为一个停留点 */
    private List<Map<String, Object>> stops(List<ElderLocationPoint> points) {
        List<Map<String, Object>> stops = new ArrayList<>();
        if (points.size() < 2) {
            return stops;
        }
        int startIdx = 0;
        for (int i = 1; i <= points.size(); i++) {
            boolean close = i == points.size()
                    || distance(points.get(startIdx).getLng().doubleValue(),
                    points.get(startIdx).getLat().doubleValue(),
                    points.get(i).getLng().doubleValue(),
                    points.get(i).getLat().doubleValue()) > STOP_RADIUS_METERS;
            if (!close) {
                continue;
            }
            int endIdx = i - 1;
            long minutes = Duration.between(points.get(startIdx).getRecordTime(),
                    points.get(endIdx).getRecordTime()).toMinutes();
            ElderLocationPoint anchor = points.get(startIdx);
            double netMoved = distance(anchor.getLng().doubleValue(), anchor.getLat().doubleValue(),
                    points.get(endIdx).getLng().doubleValue(), points.get(endIdx).getLat().doubleValue());
            if (endIdx > startIdx && minutes >= STOP_MIN_MINUTES && netMoved <= STOP_NET_METERS) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("lng", anchor.getLng());
                item.put("lat", anchor.getLat());
                item.put("address", stopAddress(points, startIdx, endIdx));
                item.put("startTime", anchor.getRecordTime().format(CLOCK_FORMATTER));
                item.put("endTime", points.get(endIdx).getRecordTime().format(CLOCK_FORMATTER));
                item.put("minutes", minutes);
                stops.add(item);
            }
            startIdx = i;
        }
        return stops;
    }

    /** 停留点地址：优先取停留期间的真实地点，过滤「前往…」这类移动描述 */
    private String stopAddress(List<ElderLocationPoint> points, int startIdx, int endIdx) {
        for (int i = startIdx; i <= endIdx; i++) {
            String address = points.get(i).getAddress();
            if (address != null && !address.startsWith("前往")) {
                return address;
            }
        }
        return points.get(endIdx).getAddress();
    }

    private boolean isOnline(ElderLocationPoint point) {
        return point != null
                && Duration.between(point.getRecordTime(), LocalDateTime.now()).toMinutes() <= ONLINE_MINUTES;
    }

    /** Haversine 距离（米） */
    private double distance(double lng1, double lat1, double lng2, double lat2) {
        double earthRadius = 6371000;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return earthRadius * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer intValue(Object value) {
        Long number = longValue(value);
        return number == null ? null : number.intValue();
    }

    private double decimalValue(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
