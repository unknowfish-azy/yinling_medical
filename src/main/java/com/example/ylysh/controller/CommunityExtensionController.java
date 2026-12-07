package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.CommunityExtensionCheckinRequest;
import com.example.ylysh.dto.request.CommunityExtensionCreateAnnouncementRequest;
import com.example.ylysh.dto.request.CommunityExtensionCreateHandoverRequest;
import com.example.ylysh.dto.request.CommunityExtensionCreateVisitRequest;
import com.example.ylysh.dto.request.CommunityExtensionFinishVisitRequest;
import com.example.ylysh.dto.request.CommunityExtensionSaveVolunteerRequest;
import com.example.ylysh.dto.request.CommunityExtensionToggleVolunteerRequest;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.ElderRiskIndex;
import com.example.ylysh.service.ElderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 社区端扩展能力：上门走访任务、处置 SOP、交接班、邻里志愿者、辖区地图、
 * 今日优先名单、公告宣教与家属回访评分。
 * <p>
 * 所有查询与写操作都按登录人所属社区隔离，跨社区数据一律不可见。
 */
@RestController
@RequestMapping("/api/community/ext")
@RequiredArgsConstructor
public class CommunityExtensionController {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final int VISIT_PENDING = 0;
    private static final int VISIT_CHECKED_IN = 1;
    private static final int VISIT_DONE = 2;
    private static final int VISIT_CANCELLED = 3;

    private final CommunityUserService communityUserService;
    private final ElderService elderService;
    private final ElderRiskIndex elderRiskIndex;
    private final AuditLogService auditLogService;
    private final JdbcTemplate jdbcTemplate;

    private CommunityUser me() {
        return communityUserService.getById(UserContext.getUserId());
    }

    private String community() {
        CommunityUser staff = me();
        return staff == null ? null : staff.getCommunity();
    }

    private String staffName(CommunityUser staff) {
        if (staff == null) {
            return null;
        }
        return staff.getRealName() == null || staff.getRealName().isBlank()
                ? staff.getUsername() : staff.getRealName();
    }

    private List<Elder> communityElders() {
        String community = community();
        if (community == null) {
            return List.of();
        }
        return elderService.list(Wrappers.<Elder>lambdaQuery().eq(Elder::getCommunity, community));
    }

    private boolean elderInCommunity(Long elderId) {
        if (elderId == null) {
            return false;
        }
        Elder elder = elderService.getById(elderId);
        return elder != null && community() != null && community().equals(elder.getCommunity());
    }

    // ==================== 上门走访任务 ====================

    @GetMapping("/visits")
    public Result<List<Map<String, Object>>> visits(@RequestParam(required = false) Integer status,
                                                    @RequestParam(required = false) String date) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, elder_id AS elderId, elder_name AS elderName, community, source, order_id AS orderId,
                       title, service_items AS serviceItems, scheduled_date AS scheduledDate, time_slot AS timeSlot,
                       assignee_id AS assigneeId, assignee_name AS assigneeName, status,
                       checkin_time AS checkinTime, checkin_address AS checkinAddress,
                       finish_time AS finishTime, finish_note AS finishNote,
                       family_confirm AS familyConfirm, family_rating AS familyRating, family_comment AS familyComment,
                       created_at AS createdAt
                FROM elder_visit_task WHERE community = ?
                """);
        List<Object> args = new ArrayList<>();
        args.add(community());
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        if (date != null && !date.isBlank()) {
            sql.append(" AND scheduled_date = ?");
            args.add(Date.valueOf(date));
        }
        sql.append(" ORDER BY scheduled_date DESC, id DESC LIMIT 200");
        return Result.ok(jdbcTemplate.queryForList(sql.toString(), args.toArray()));
    }

    /** 手工创建走访任务：老人必须属于当前社区 */
    @PostMapping("/visits")
    public Result<Map<String, Object>> createVisit(@Valid @RequestBody CommunityExtensionCreateVisitRequest body) {
        Long elderId = body.elderId();
        if (!elderInCommunity(elderId)) {
            auditDenied("community.visit.create.denied", elderId);
            return Result.fail("无权为该老人创建走访任务");
        }
        String title = body.title();
        if (title == null || title.isBlank()) {
            return Result.fail("请填写走访任务标题");
        }
        Elder elder = elderService.getById(elderId);
        LocalDate scheduledDate = parseDate(body.scheduledDate(), LocalDate.now().plusDays(1));
        Long assigneeId = body.assigneeId();
        CommunityUser assignee = assigneeId == null ? me() : communityUserService.getById(assigneeId);
        if (assignee != null && !community().equals(assignee.getCommunity())) {
            return Result.fail("负责人不属于本社区");
        }
        jdbcTemplate.update("""
                        INSERT INTO elder_visit_task (elder_id, elder_name, community, source, order_id, title,
                        service_items, scheduled_date, time_slot, assignee_id, assignee_name, status, created_by, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                        """,
                elderId, elder.getName(), community(), defaultValue(body.source(), "manual"),
                body.orderId(), title, body.serviceItems(),
                Date.valueOf(scheduledDate), defaultValue(body.timeSlot(), "上午"),
                assignee == null ? null : assignee.getId(), staffName(assignee),
                UserContext.getUserId(), LocalDateTime.now());
        auditLogService.record("community.visit.create", "elder_visit_task", elderId,
                "创建走访任务：" + title, elderId);
        return Result.ok(Map.of("created", true));
    }

    /**
     * 按风险名单批量生成随访任务：只给极高/高风险老人建单，
     * 已有未完成任务的老人跳过，避免重复上门。
     */
    @PostMapping("/visits/generate")
    public Result<Map<String, Object>> generateVisits() {
        String community = community();
        CommunityUser staff = me();
        int created = 0;
        LocalDate targetDate = LocalDate.now();
        for (ElderRiskIndex.Row row : elderRiskIndex.rows()) {
            if (!community.equals(row.community()) || row.band() > ElderRiskIndex.HIGH) {
                continue;
            }
            Integer open = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM elder_visit_task WHERE elder_id = ? AND status IN (0, 1)",
                    Integer.class, row.elderId());
            if (open != null && open > 0) {
                continue;
            }
            jdbcTemplate.update("""
                            INSERT INTO elder_visit_task (elder_id, elder_name, community, source, title,
                            service_items, scheduled_date, time_slot, assignee_id, assignee_name, status, created_by, created_at)
                            VALUES (?, ?, ?, 'followup', '高风险随访：用药与居家安全', '用药核对,设备检查,居家安全',
                            ?, '上午', ?, ?, 0, ?, ?)
                            """,
                    row.elderId(), row.name(), community, Date.valueOf(targetDate),
                    staff == null ? null : staff.getId(), staffName(staff),
                    UserContext.getUserId(), LocalDateTime.now());
            created++;
        }
        auditLogService.record("community.visit.generate", "elder_visit_task", null,
                "按风险名单生成随访任务 " + created + " 条");
        return Result.ok(Map.of("created", created));
    }

    /** 到场签到：记录定位，状态置为已签到 */
    @PostMapping("/visits/{id}/checkin")
    public Result<Void> checkin(@PathVariable Long id,
                                @RequestBody(required = false) @Valid CommunityExtensionCheckinRequest body) {
        Map<String, Object> visit = visitInCommunity(id);
        if (visit == null) {
            auditDenied("community.visit.checkin.denied", id);
            return Result.fail("无权操作该走访任务");
        }
        if (!Integer.valueOf(VISIT_PENDING).equals(visit.get("status"))) {
            return Result.fail("仅待上门任务可签到");
        }
        jdbcTemplate.update("""
                        UPDATE elder_visit_task SET status = 1, checkin_time = ?, checkin_lat = ?, checkin_lng = ?,
                        checkin_address = ?, assignee_id = COALESCE(assignee_id, ?), assignee_name = COALESCE(assignee_name, ?)
                        WHERE id = ?
                        """,
                LocalDateTime.now(),
                doubleValue(body == null ? null : body.latitude()),
                doubleValue(body == null ? null : body.longitude()),
                body == null ? null : stringValue(body.address()),
                UserContext.getUserId(), staffName(me()), id);
        auditLogService.record("community.visit.checkin", "elder_visit_task", id,
                "走访签到：" + visit.get("title"));
        return Result.ok();
    }

    /** 完成走访：写服务小结，记录完成时间 */
    @PostMapping("/visits/{id}/finish")
    public Result<Void> finishVisit(@PathVariable Long id,
                                    @RequestBody(required = false) @Valid CommunityExtensionFinishVisitRequest body) {
        Map<String, Object> visit = visitInCommunity(id);
        if (visit == null) {
            auditDenied("community.visit.finish.denied", id);
            return Result.fail("无权操作该走访任务");
        }
        if (Integer.valueOf(VISIT_DONE).equals(visit.get("status"))) {
            return Result.fail("该任务已完成");
        }
        String note = body == null ? null : stringValue(body.note());
        jdbcTemplate.update("""
                        UPDATE elder_visit_task SET status = 2, finish_time = ?, finish_note = ?,
                        service_items = COALESCE(?, service_items)
                        WHERE id = ?
                        """,
                LocalDateTime.now(), note,
                body == null ? null : stringValue(body.serviceItems()), id);
        auditLogService.record("community.visit.finish", "elder_visit_task", id,
                "完成走访：" + visit.get("title") + (note == null ? "" : "｜" + note));
        return Result.ok();
    }

    @PostMapping("/visits/{id}/cancel")
    public Result<Void> cancelVisit(@PathVariable Long id) {
        Map<String, Object> visit = visitInCommunity(id);
        if (visit == null) {
            return Result.fail("无权操作该走访任务");
        }
        jdbcTemplate.update("UPDATE elder_visit_task SET status = 3 WHERE id = ?", id);
        auditLogService.record("community.visit.cancel", "elder_visit_task", id, "取消走访任务");
        return Result.ok();
    }

    private Map<String, Object> visitInCommunity(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, title, status FROM elder_visit_task WHERE id = ? AND community = ?", id, community());
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ==================== 处置 SOP ====================

    @GetMapping("/sops")
    public Result<List<Map<String, Object>>> sops(@RequestParam(required = false) String source) {
        String normalized = source == null || source.isBlank() ? "all" : source;
        return Result.ok(jdbcTemplate.queryForList("""
                SELECT id, source, risk_level AS riskLevel, title, steps, scripts, enabled
                FROM care_sop WHERE enabled = 1 AND (source = ? OR source = 'all')
                ORDER BY CASE WHEN source = 'all' THEN 1 ELSE 0 END, id
                """, normalized));
    }

    // ==================== 交接班 ====================

    @GetMapping("/handovers")
    public Result<List<Map<String, Object>>> handovers() {
        return Result.ok(jdbcTemplate.queryForList("""
                SELECT id, community, shift_date AS shiftDate, shift_type AS shiftType,
                       from_staff_name AS fromStaffName, to_staff_name AS toStaffName,
                       summary, open_order_count AS openOrderCount, pending_visit_count AS pendingVisitCount,
                       device_alert_count AS deviceAlertCount, status,
                       created_at AS createdAt, accepted_at AS acceptedAt
                FROM shift_handover WHERE community = ? ORDER BY id DESC LIMIT 20
                """, community()));
    }

    /** 交班：自动把当前未结工单、待上门、设备异常拍快照，避免接班人自己再数一遍 */
    @PostMapping("/handovers")
    public Result<Map<String, Object>> createHandover(
            @RequestBody(required = false) @Valid CommunityExtensionCreateHandoverRequest body) {
        String community = community();
        CommunityUser staff = me();
        int openOrders = count("""
                SELECT COUNT(*) FROM community_work_order o JOIN elder e ON e.id = o.elder_id
                WHERE e.community = ? AND e.deleted = 0 AND o.status IN (0, 1)
                """, community);
        int pendingVisits = count(
                "SELECT COUNT(*) FROM elder_visit_task WHERE community = ? AND status IN (0, 1)", community);
        int deviceAlerts = count("""
                SELECT COUNT(*) FROM iot_device d JOIN elder e ON e.id = d.elder_id
                WHERE e.community = ? AND e.deleted = 0 AND (d.status = 0 OR d.battery < 20)
                """, community);
        String shiftType = body == null ? "day" : defaultValue(stringValue(body.shiftType()), "day");
        String summary = body == null ? null : stringValue(body.summary());
        jdbcTemplate.update("""
                        INSERT INTO shift_handover (community, shift_date, shift_type, from_staff_id, from_staff_name,
                        summary, open_order_count, pending_visit_count, device_alert_count, status, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)
                        """,
                community, Date.valueOf(LocalDate.now()), shiftType,
                staff == null ? null : staff.getId(), staffName(staff), summary,
                openOrders, pendingVisits, deviceAlerts, LocalDateTime.now());
        auditLogService.record("community.handover.create", "shift_handover", null,
                "创建交接班：未结工单 " + openOrders + "，待上门 " + pendingVisits + "，设备异常 " + deviceAlerts);
        return Result.ok(Map.of("openOrders", openOrders, "pendingVisits", pendingVisits,
                "deviceAlerts", deviceAlerts));
    }

    @PostMapping("/handovers/{id}/accept")
    public Result<Void> acceptHandover(@PathVariable Long id) {
        int updated = jdbcTemplate.update("""
                UPDATE shift_handover SET status = 1, to_staff_id = ?, to_staff_name = ?, accepted_at = ?
                WHERE id = ? AND community = ? AND status = 0
                """, UserContext.getUserId(), staffName(me()), LocalDateTime.now(), id, community());
        if (updated == 0) {
            return Result.fail("接班失败：记录不存在或已被接班");
        }
        auditLogService.record("community.handover.accept", "shift_handover", id, "接班确认");
        return Result.ok();
    }

    // ==================== 邻里志愿者 ====================

    @GetMapping("/volunteers")
    public Result<List<Map<String, Object>>> volunteers() {
        return Result.ok(jdbcTemplate.queryForList("""
                SELECT id, community, name, phone, address, lat, lng, skill, status, created_at AS createdAt
                FROM community_volunteer WHERE community = ? ORDER BY status DESC, id
                """, community()));
    }

    @PostMapping("/volunteers")
    public Result<Void> saveVolunteer(@Valid @RequestBody CommunityExtensionSaveVolunteerRequest body) {
        String name = body.name();
        if (name == null || name.isBlank()) {
            return Result.fail("请填写志愿者姓名");
        }
        Long id = body.id();
        if (id == null) {
            jdbcTemplate.update("""
                            INSERT INTO community_volunteer (community, name, phone, address, lat, lng, skill, status, created_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?)
                            """,
                    community(), name, body.phone(), body.address(),
                    body.lat(), body.lng(),
                    body.skill(), LocalDateTime.now());
        } else {
            jdbcTemplate.update("""
                            UPDATE community_volunteer SET name = ?, phone = ?, address = ?, lat = ?, lng = ?, skill = ?
                            WHERE id = ? AND community = ?
                            """,
                    name, body.phone(), body.address(),
                    body.lat(), body.lng(),
                    body.skill(), id, community());
        }
        auditLogService.record("community.volunteer.save", "community_volunteer", id, "保存志愿者：" + name);
        return Result.ok();
    }

    @PostMapping("/volunteers/{id}/status")
    public Result<Void> toggleVolunteer(@PathVariable Long id,
                                        @Valid @RequestBody CommunityExtensionToggleVolunteerRequest body) {
        int status = body.status() == null ? 1 : body.status();
        jdbcTemplate.update("UPDATE community_volunteer SET status = ? WHERE id = ? AND community = ?",
                status == 1 ? 1 : 0, id, community());
        return Result.ok();
    }

    /** 就近推荐：按老人家庭住址与志愿者常驻点直线距离排序 */
    @GetMapping("/volunteers/recommend")
    public Result<List<Map<String, Object>>> recommendVolunteers(@RequestParam Long elderId) {
        if (!elderInCommunity(elderId)) {
            return Result.fail("无权查看该老人");
        }
        Elder elder = elderService.getById(elderId);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, name, phone, address, lat, lng, skill
                FROM community_volunteer WHERE community = ? AND status = 1
                """, community());
        for (Map<String, Object> row : rows) {
            Double distance = distanceKm(elder, row.get("lat"), row.get("lng"));
            row.put("distanceKm", distance == null ? null : Math.round(distance * 100) / 100.0);
        }
        rows.sort((a, b) -> {
            Object da = a.get("distanceKm");
            Object db = b.get("distanceKm");
            if (da == null) {
                return db == null ? 0 : 1;
            }
            if (db == null) {
                return -1;
            }
            return Double.compare(((Number) da).doubleValue(), ((Number) db).doubleValue());
        });
        return Result.ok(rows);
    }

    private Double distanceKm(Elder elder, Object lat, Object lng) {
        if (elder == null || elder.getHomeLat() == null || elder.getHomeLng() == null
                || !(lat instanceof Number) || !(lng instanceof Number)) {
            return null;
        }
        double lat1 = Math.toRadians(elder.getHomeLat().doubleValue());
        double lat2 = Math.toRadians(((Number) lat).doubleValue());
        double dLat = lat2 - lat1;
        double dLng = Math.toRadians(((Number) lng).doubleValue() - elder.getHomeLng().doubleValue());
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    // ==================== 辖区地图 ====================

    @GetMapping("/grid")
    public Result<Map<String, Object>> grid() {
        String community = community();
        Map<Long, ElderRiskIndex.Row> riskMap = elderRiskIndex.byElderId();
        List<Map<String, Object>> elderRows = jdbcTemplate.queryForList("""
                SELECT e.id, e.name, e.age, e.home_lng AS lng, e.home_lat AS lat, e.home_address AS address,
                       (SELECT COUNT(*) FROM community_work_order o WHERE o.elder_id = e.id AND o.status IN (0, 1)) AS openOrders,
                       (SELECT COUNT(*) FROM iot_device d WHERE d.elder_id = e.id AND d.status = 1) AS onlineDevices,
                       (SELECT COUNT(*) FROM iot_device d WHERE d.elder_id = e.id) AS devices
                FROM elder e WHERE e.community = ? AND e.deleted = 0 ORDER BY e.id
                """, community);

        List<Map<String, Object>> markers = new ArrayList<>();
        Map<String, Map<String, Object>> buildings = new LinkedHashMap<>();
        for (Map<String, Object> row : elderRows) {
            Long elderId = ((Number) row.get("id")).longValue();
            ElderRiskIndex.Row risk = riskMap.get(elderId);
            row.put("riskScore", risk == null ? null : risk.score());
            row.put("riskLevel", risk == null ? "未知" : risk.level());
            String address = (String) row.get("address");
            String building = buildingOf(address);
            Map<String, Object> agg = buildings.computeIfAbsent(building, key -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", key);
                item.put("total", 0);
                item.put("highRisk", 0);
                item.put("openOrders", 0);
                return item;
            });
            agg.put("total", ((Number) agg.get("total")).intValue() + 1);
            agg.put("openOrders", ((Number) agg.get("openOrders")).intValue()
                    + ((Number) row.get("openOrders")).intValue());
            if (risk != null && risk.band() <= ElderRiskIndex.HIGH) {
                agg.put("highRisk", ((Number) agg.get("highRisk")).intValue() + 1);
            }
            if (row.get("lat") != null && row.get("lng") != null) {
                markers.add(row);
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("community", community);
        data.put("total", elderRows.size());
        data.put("markers", markers);
        data.put("buildings", new ArrayList<>(buildings.values()));
        data.put("center", centerOf(markers));
        return Result.ok(data);
    }

    private Map<String, Object> centerOf(List<Map<String, Object>> markers) {
        double lat = 0;
        double lng = 0;
        for (Map<String, Object> marker : markers) {
            lat += ((Number) marker.get("lat")).doubleValue();
            lng += ((Number) marker.get("lng")).doubleValue();
        }
        int size = Math.max(markers.size(), 1);
        return Map.of("lat", lat / size, "lng", lng / size);
    }

    /** 住址归并到楼栋：优先取「xx号」，否则取前 8 个字，便于聚合展示 */
    private String buildingOf(String address) {
        if (address == null || address.isBlank()) {
            return "未登记住址";
        }
        int index = address.indexOf('号');
        if (index > 0 && index < address.length() - 1) {
            return address.substring(0, index + 1);
        }
        return address.length() > 8 ? address.substring(0, 8) : address;
    }

    // ==================== 今日优先名单 ====================

    @GetMapping("/priority")
    public Result<List<Map<String, Object>>> priority(@RequestParam(defaultValue = "12") int limit) {
        String community = community();
        Map<Long, int[]> counters = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT o.elder_id AS elderId,
                       SUM(CASE WHEN o.status IN (0, 1) THEN 1 ELSE 0 END) AS openOrders,
                       SUM(CASE WHEN o.status IN (0, 1) AND o.deadline < NOW() THEN 1 ELSE 0 END) AS overdueOrders
                FROM community_work_order o JOIN elder e ON e.id = o.elder_id
                WHERE e.community = ? AND e.deleted = 0 GROUP BY o.elder_id
                """, community)) {
            counters.put(((Number) row.get("elderId")).longValue(), new int[]{
                    ((Number) row.get("openOrders")).intValue(),
                    ((Number) row.get("overdueOrders")).intValue()});
        }
        Map<Long, Integer> devices = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT e.id AS elderId, COUNT(d.id) AS issues
                FROM elder e LEFT JOIN iot_device d ON d.elder_id = e.id AND (d.status = 0 OR d.battery < 20)
                WHERE e.community = ? AND e.deleted = 0 GROUP BY e.id
                """, community)) {
            devices.put(((Number) row.get("elderId")).longValue(), ((Number) row.get("issues")).intValue());
        }
        Map<Long, Integer> missed = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT e.id AS elderId, COUNT(d.id) AS missed
                FROM elder e LEFT JOIN dose_task d ON d.elder_id = e.id AND d.status = 2
                     AND d.due_date >= DATE_SUB(CURDATE(), INTERVAL 7 DAY)
                WHERE e.community = ? AND e.deleted = 0 GROUP BY e.id
                """, community)) {
            missed.put(((Number) row.get("elderId")).longValue(), ((Number) row.get("missed")).intValue());
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (ElderRiskIndex.Row row : elderRiskIndex.rows()) {
            if (!community.equals(row.community())) {
                continue;
            }
            int[] orderCounts = counters.getOrDefault(row.elderId(), new int[]{0, 0});
            int deviceIssues = devices.getOrDefault(row.elderId(), 0);
            int missedCount = missed.getOrDefault(row.elderId(), 0);
            int priorityScore = (int) row.score() + orderCounts[1] * 15 + orderCounts[0] * 6
                    + deviceIssues * 8 + missedCount * 2;
            List<String> reasons = new ArrayList<>();
            if (row.score() >= 40) {
                reasons.add("风险分 " + row.score());
            }
            if (orderCounts[1] > 0) {
                reasons.add(orderCounts[1] + " 单已超时");
            } else if (orderCounts[0] > 0) {
                reasons.add(orderCounts[0] + " 单在办");
            }
            if (deviceIssues > 0) {
                reasons.add(deviceIssues + " 台设备异常");
            }
            if (missedCount >= 2) {
                reasons.add("近 7 天漏服 " + missedCount + " 次");
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", row.elderId());
            item.put("name", row.name());
            item.put("riskScore", row.score());
            item.put("riskLevel", row.level());
            item.put("priorityScore", priorityScore);
            item.put("reasons", reasons);
            item.put("suggestion", suggestionOf(reasons, orderCounts[1] > 0, deviceIssues > 0, missedCount));
            result.add(item);
        }
        result.sort((a, b) -> Integer.compare((int) b.get("priorityScore"), (int) a.get("priorityScore")));
        return Result.ok(result.stream().limit(Math.max(1, Math.min(limit, 50))).toList());
    }

    private String suggestionOf(List<String> reasons, boolean overdue, boolean deviceIssue, int missed) {
        if (overdue) {
            return "先处理超时工单，10 分钟内电话联系家属说明进展";
        }
        if (deviceIssue) {
            return "核对设备电量与佩戴状态，必要时安排上门";
        }
        if (missed >= 2) {
            return "检查分装与提醒，电话确认最近漏服原因";
        }
        if (!reasons.isEmpty()) {
            return "24 小时内电话或上门核实风险变化";
        }
        return "保持日常随访";
    }

    // ==================== 公告与健康宣教 ====================

    @GetMapping("/announcements")
    public Result<List<Map<String, Object>>> announcements() {
        return Result.ok(jdbcTemplate.queryForList("""
                SELECT id, community, title, content, category, tags, sender_name AS senderName,
                       read_count AS readCount, target_count AS targetCount, created_at AS createdAt
                FROM community_announcement WHERE community = ? ORDER BY id DESC LIMIT 50
                """, community()));
    }

    @PostMapping("/announcements")
    public Result<Void> createAnnouncement(@Valid @RequestBody CommunityExtensionCreateAnnouncementRequest body) {
        String title = body.title();
        String content = body.content();
        if (title == null || title.isBlank() || content == null || content.isBlank()) {
            return Result.fail("请填写标题和内容");
        }
        int target = communityElders().size();
        jdbcTemplate.update("""
                        INSERT INTO community_announcement (community, title, content, category, tags,
                        sender_id, sender_name, read_count, target_count, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                        """,
                community(), title, content,
                defaultValue(body.category(), "notice"),
                body.tags(), UserContext.getUserId(), staffName(me()),
                target, LocalDateTime.now());
        auditLogService.record("community.announcement.create", "community_announcement", null,
                "发布公告：" + title);
        return Result.ok();
    }

    @DeleteMapping("/announcements/{id}")
    public Result<Void> deleteAnnouncement(@PathVariable Long id) {
        jdbcTemplate.update("DELETE FROM community_announcement WHERE id = ? AND community = ?", id, community());
        auditLogService.record("community.announcement.delete", "community_announcement", id, "删除公告");
        return Result.ok();
    }

    // ==================== 家属回访评分 ====================

    @GetMapping("/followups")
    public Result<Map<String, Object>> followups(@RequestParam(defaultValue = "30") int days) {
        LocalDateTime since = LocalDate.now().minusDays(Math.max(1, Math.min(days, 180))).atStartOfDay();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT f.id, f.order_id AS orderId, f.elder_id AS elderId, o.order_no AS orderNo,
                       o.title, f.rating, f.comment, f.created_at AS createdAt
                FROM order_followup f LEFT JOIN community_work_order o ON o.id = f.order_id
                WHERE f.community = ? AND f.created_at >= ? ORDER BY f.id DESC LIMIT 100
                """, community(), since);
        Double avg = jdbcTemplate.queryForObject("""
                SELECT AVG(rating) FROM order_followup WHERE community = ? AND created_at >= ?
                """, Double.class, community(), since);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", rows);
        data.put("count", rows.size());
        data.put("avgRating", avg == null ? null : Math.round(avg * 10) / 10.0);
        return Result.ok(data);
    }

    // ==================== 工具方法 ====================

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private void auditDenied(String action, Long targetId) {
        auditLogService.record(action, "community_ext", targetId == null ? null : String.valueOf(targetId),
                "跨社区访问被拒绝");
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String defaultValue(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Double doubleValue(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate parseDate(Object value, LocalDate fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(String.valueOf(value), DATE_FORMATTER);
        } catch (Exception e) {
            return fallback;
        }
    }
}
