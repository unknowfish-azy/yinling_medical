package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.entity.AlertRule;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.NotifyBlockRule;
import com.example.ylysh.service.AlertRuleService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.IotEventDeduper;
import com.example.ylysh.service.NotifyBlockRuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理后台通知治理：统一屏蔽规则与跨源去重诊断。
 * <p>
 * 规则是全局配置，只有管理员可以修改；每次变更都写审计，便于复盘“某条通知为什么被拦”。
 */
@RestController
@RequestMapping("/api/admin/notify")
@RequiredArgsConstructor
public class AdminNotifyController {

    private final NotifyBlockRuleService blockRuleService;
    private final IotEventDeduper eventDeduper;
    private final IotDeviceService iotDeviceService;
    private final AuditLogService auditLogService;
    private final AlertRuleService alertRuleService;
    private final JdbcTemplate jdbcTemplate;

    @GetMapping("/rules")
    public Result<List<NotifyBlockRule>> rules() {
        return Result.ok(blockRuleService.listAll());
    }

    /** 新增（不传 id）或修改（传 id）屏蔽规则 */
    @PostMapping("/rules")
    public Result<NotifyBlockRule> saveRule(@RequestBody NotifyBlockRule body) {
        try {
            NotifyBlockRule saved = blockRuleService.save(body);
            auditLogService.record(body.getId() == null ? "admin.notify.rule.create" : "admin.notify.rule.update",
                    "notify_block_rule", saved.getId(),
                    body.getId() == null ? "新增屏蔽规则：" + saved.getPattern() : "修改屏蔽规则：" + saved.getPattern());
            return Result.ok(saved);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    @DeleteMapping("/rules/{id}")
    public Result<Map<String, Object>> deleteRule(@PathVariable Long id) {
        blockRuleService.delete(id);
        auditLogService.record("admin.notify.rule.delete", "notify_block_rule", id, "删除屏蔽规则");
        return Result.ok(Map.of("deleted", id != null));
    }

    @GetMapping("/rules/presets")
    public Result<List<Map<String, Object>>> presets() {
        return Result.ok(blockRuleService.presets());
    }

    /** 可配置告警规则：设备阈值与联动动作，修改后立即生效 */
    @GetMapping("/alert-rules")
    public Result<List<AlertRule>> alertRules() {
        return Result.ok(alertRuleService.listAll());
    }

    @PostMapping("/alert-rules")
    public Result<AlertRule> saveAlertRule(@RequestBody AlertRule body) {
        try {
            AlertRule saved = alertRuleService.save(body);
            auditLogService.record(body.getId() == null ? "admin.alert.rule.create" : "admin.alert.rule.update",
                    "alert_rule", saved.getId(),
                    (body.getId() == null ? "新增" : "修改") + "告警规则：" + saved.getName()
                            + " " + saved.getExpression());
            return Result.ok(saved);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    @DeleteMapping("/alert-rules/{id}")
    public Result<Map<String, Object>> deleteAlertRule(@PathVariable Long id) {
        alertRuleService.delete(id);
        auditLogService.record("admin.alert.rule.delete", "alert_rule", id, "删除告警规则");
        return Result.ok(Map.of("deleted", id != null));
    }

    @PostMapping("/rules/presets/import")
    public Result<Map<String, Object>> importPresets() {
        int created = blockRuleService.importPresets();
        auditLogService.record("admin.notify.rule.preset", "notify_block_rule", null,
                "导入常用屏蔽规则模板 " + created + " 条");
        return Result.ok(Map.of("created", created));
    }

    /** 平台级治理诊断：规则命中、跨源去重、设备可信度与路由使用分布 */
    @GetMapping("/diagnose")
    public Result<Map<String, Object>> diagnose() {
        LocalDateTime since = LocalDateTime.now().minusDays(7);

        Long duplicate24h = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM iot_event WHERE canonical_id IS NOT NULL AND create_time >= ?",
                Long.class, LocalDateTime.now().minusDays(1));
        List<Map<String, Object>> recentDuplicates = jdbcTemplate.queryForList(
                "SELECT id, device_sn, elder_id, event_type, canonical_id, dedupe_note, create_time "
                        + "FROM iot_event WHERE canonical_id IS NOT NULL ORDER BY id DESC LIMIT 10");
        List<Map<String, Object>> recentBlocked = jdbcTemplate.queryForList(
                "SELECT id, title, channel, reason, created_at FROM notify_log "
                        + "WHERE block_rule_id IS NOT NULL AND created_at >= ? ORDER BY id DESC LIMIT 10", since);
        List<Map<String, Object>> routeUsage = jdbcTemplate.queryForList(
                "SELECT COALESCE(route_name, '未命中路由') AS name, COUNT(*) AS total FROM notify_log "
                        + "WHERE created_at >= ? GROUP BY COALESCE(route_name, '未命中路由') "
                        + "ORDER BY total DESC LIMIT 10", since);

        List<Map<String, Object>> devices = new ArrayList<>();
        List<IotDevice> recentDevices = iotDeviceService.list(Wrappers.<IotDevice>lambdaQuery()
                .orderByDesc(IotDevice::getLastSeen)
                .last("LIMIT 20"));
        for (IotDevice device : recentDevices) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("deviceSn", device.getDeviceSn());
            view.put("deviceName", device.getDeviceName());
            view.put("deviceType", device.getDeviceType());
            view.put("battery", device.getBattery());
            view.put("status", device.getStatus());
            view.put("lastSeen", device.getLastSeen());
            view.put("trust", Math.round(eventDeduper.trustOf(device) * 100) / 100.0);
            devices.add(view);
        }

        List<NotifyBlockRule> rules = blockRuleService.listAll();
        long totalHits = rules.stream().mapToLong(r -> r.getHitCount() == null ? 0 : r.getHitCount()).sum();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ruleTotal", rules.size());
        result.put("ruleEnabled", rules.stream().filter(r -> r.getEnabled() != null && r.getEnabled() == 1).count());
        result.put("ruleHits", totalHits);
        result.put("duplicate24h", duplicate24h == null ? 0 : duplicate24h);
        result.put("recentDuplicates", recentDuplicates);
        result.put("recentBlocked", recentBlocked);
        result.put("routeUsage", routeUsage);
        result.put("devices", devices);
        return Result.ok(result);
    }
}
