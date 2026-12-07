package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.AdminExtensionRunShadowRequest;
import com.example.ylysh.dto.request.AdminExtensionSaveFlagRequest;
import com.example.ylysh.dto.request.AdminExtensionSaveServicePriceRequest;
import com.example.ylysh.dto.request.AdminExtensionSaveTargetRequest;
import com.example.ylysh.dto.request.AdminExtensionTestRuleRequest;
import com.example.ylysh.dto.request.AdminExtensionToggleFlagRequest;
import com.example.ylysh.dto.request.AdminExtensionToggleRuleRequest;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.entity.AlertRule;
import com.example.ylysh.entity.ModelVersion;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.ModelVersionMapper;
import com.example.ylysh.ml.RiskFeatureExtractor;
import com.example.ylysh.ml.RiskModel;
import com.example.ylysh.ml.RiskSample;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.AlertRuleService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderRiskIndex;
import com.example.ylysh.service.RiskModelService;
import com.example.ylysh.service.VoiceRecordService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 管理端扩展能力：KPI 目标考核、服务结算、数据质量治理、规则中心、
 * 灰度开关、AI 成本核算、模型影子发布与审计异常检测。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/ext")
@RequiredArgsConstructor
public class AdminExtensionController {

    private static final SpelExpressionParser SPEL = new SpelExpressionParser();
    private static final RiskFeatureExtractor FEATURE_EXTRACTOR = new RiskFeatureExtractor();

    /** 云能力估算单价（元/次），用于把调用量折算成可比较的成本口径 */
    private static final BigDecimal PRICE_SIS = new BigDecimal("0.0025");
    private static final BigDecimal PRICE_OCR = new BigDecimal("0.01");
    private static final BigDecimal PRICE_LLM = new BigDecimal("0.006");
    private static final BigDecimal PRICE_SMS = new BigDecimal("0.045");

    private final JdbcTemplate jdbcTemplate;
    private final AlertRuleService alertRuleService;
    private final AuditLogService auditLogService;
    private final AdminUserService adminUserService;
    private final ElderRiskIndex elderRiskIndex;
    private final RiskModelService riskModelService;
    private final VoiceRecordService voiceRecordService;
    private final ModelVersionMapper modelVersionMapper;
    private final ObjectMapper objectMapper;

    // ==================== KPI 目标考核 ====================

    @GetMapping("/kpi")
    public Result<Map<String, Object>> kpi(@RequestParam(required = false) String period) {
        YearMonth month = parsePeriod(period);
        LocalDate start = month.atDay(1);
        LocalDate end = month.plusMonths(1).atDay(1);

        List<String> communities = communities();
        Map<String, double[]> adherence = adherenceByCommunity(start, end);
        Map<String, double[]> sla = slaByCommunity(start, end);
        Map<String, double[]> binding = bindingByCommunity();
        Map<String, double[]> visits = visitDoneByCommunity(start, end);
        Map<String, Map<String, Double>> targets = targetsOf(month.toString());
        Map<String, Integer> highRisk = new HashMap<>();
        for (ElderRiskIndex.Row row : elderRiskIndex.rows()) {
            if (row.band() <= ElderRiskIndex.HIGH) {
                highRisk.merge(row.community(), 1, Integer::sum);
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (String community : communities) {
            double[] adh = adherence.getOrDefault(community, new double[]{0, 0});
            double[] slaRow = sla.getOrDefault(community, new double[]{0, 0});
            double[] bind = binding.getOrDefault(community, new double[]{0, 0});
            double[] visit = visits.getOrDefault(community, new double[]{0, 0});
            Map<String, Double> target = targets.getOrDefault(community, Map.of());
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("adherence", metric("依从率", adh, target.get("adherence")));
            metrics.put("sla", metric("SLA 达成率", slaRow, target.get("sla")));
            metrics.put("familyBind", metric("家属绑定率", bind, target.get("family_bind")));
            metrics.put("visitDone", metric("走访完成率", visit, target.get("visit_done")));

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("community", community);
            row.put("elders", (int) bind[1]);
            row.put("highRisk", highRisk.getOrDefault(community, 0));
            row.put("metrics", metrics);
            rows.add(row);
        }
        rows.sort(Comparator.comparing(r -> String.valueOf(r.get("community"))));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("period", month.toString());
        data.put("rows", rows);
        data.put("metricLabels", List.of(
                Map.of("key", "adherence", "label", "依从率"),
                Map.of("key", "sla", "label", "SLA 达成率"),
                Map.of("key", "familyBind", "label", "家属绑定率"),
                Map.of("key", "visitDone", "label", "走访完成率")));
        return Result.ok(data);
    }

    /** 保存或调整目标值；同一社区同一周期同一指标只保留一条 */
    @PostMapping("/kpi/targets")
    public Result<Void> saveTarget(@Valid @RequestBody AdminExtensionSaveTargetRequest body) {
        String community = body.community();
        String metric = body.metric();
        Double value = body.targetValue();
        if (community == null || metric == null || value == null) {
            return Result.fail("请填写社区、指标与目标值");
        }
        String period = parsePeriod(body.period()).toString();
        jdbcTemplate.update("""
                        INSERT INTO community_kpi_target (community, metric, target_value, period, created_at, updated_at)
                        VALUES (?, ?, ?, ?, NOW(), NOW())
                        ON DUPLICATE KEY UPDATE target_value = VALUES(target_value), updated_at = NOW()
                        """,
                community, metric, BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP), period);
        auditLogService.record("admin.kpi.target.save", "community_kpi_target", null,
                "调整目标：" + community + " " + metric + " = " + value + "%");
        return Result.ok();
    }

    // ==================== 服务结算 ====================

    @GetMapping("/settlement")
    public Result<Map<String, Object>> settlement(@RequestParam(required = false) String month) {
        YearMonth period = parsePeriod(month);
        LocalDate start = period.atDay(1);
        LocalDate end = period.plusMonths(1).atDay(1);
        LocalDateTime startTime = start.atStartOfDay();
        LocalDateTime endTime = end.atStartOfDay();

        Map<String, BigDecimal> prices = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT item, price FROM service_price WHERE enabled = 1")) {
            prices.put(String.valueOf(row.get("item")), (BigDecimal) row.get("price"));
        }

        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        for (String community : communities()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("community", community);
            row.put("sosOrders", 0);
            row.put("highOrders", 0);
            row.put("normalOrders", 0);
            row.put("visits", 0);
            row.put("followups", 0);
            row.put("amount", BigDecimal.ZERO);
            rows.put(community, row);
        }

        for (Map<String, Object> item : jdbcTemplate.queryForList("""
                SELECT e.community, o.source, o.risk_level AS riskLevel, COUNT(*) AS cnt
                FROM community_work_order o JOIN elder e ON e.id = o.elder_id
                WHERE e.deleted = 0 AND o.status = 2 AND o.finish_time >= ? AND o.finish_time < ?
                GROUP BY e.community, o.source, o.risk_level
                """, startTime, endTime)) {
            Map<String, Object> row = rows.get(String.valueOf(item.get("community")));
            if (row == null) {
                continue;
            }
            int count = ((Number) item.get("cnt")).intValue();
            String source = String.valueOf(item.get("source"));
            String risk = String.valueOf(item.get("riskLevel"));
            String itemCode;
            if ("sos".equals(source)) {
                itemCode = "sos_order";
                row.put("sosOrders", ((Number) row.get("sosOrders")).intValue() + count);
            } else if ("high".equals(risk)) {
                itemCode = "high_order";
                row.put("highOrders", ((Number) row.get("highOrders")).intValue() + count);
            } else {
                itemCode = "normal_order";
                row.put("normalOrders", ((Number) row.get("normalOrders")).intValue() + count);
            }
            BigDecimal price = prices.getOrDefault(itemCode, BigDecimal.ZERO);
            row.put("amount", ((BigDecimal) row.get("amount")).add(price.multiply(BigDecimal.valueOf(count))));
        }

        for (Map<String, Object> item : jdbcTemplate.queryForList("""
                SELECT community, COUNT(*) AS cnt FROM elder_visit_task
                WHERE status = 2 AND scheduled_date >= ? AND scheduled_date < ? GROUP BY community
                """, start, end)) {
            Map<String, Object> row = rows.get(String.valueOf(item.get("community")));
            if (row != null) {
                int count = ((Number) item.get("cnt")).intValue();
                row.put("visits", count);
                row.put("amount", ((BigDecimal) row.get("amount"))
                        .add(prices.getOrDefault("visit", BigDecimal.ZERO).multiply(BigDecimal.valueOf(count))));
            }
        }

        for (Map<String, Object> item : jdbcTemplate.queryForList("""
                SELECT community, COUNT(*) AS cnt FROM order_followup
                WHERE created_at >= ? AND created_at < ? GROUP BY community
                """, startTime, endTime)) {
            Map<String, Object> row = rows.get(String.valueOf(item.get("community")));
            if (row != null) {
                int count = ((Number) item.get("cnt")).intValue();
                row.put("followups", count);
                row.put("amount", ((BigDecimal) row.get("amount"))
                        .add(prices.getOrDefault("followup", BigDecimal.ZERO).multiply(BigDecimal.valueOf(count))));
            }
        }

        BigDecimal total = BigDecimal.ZERO;
        List<Map<String, Object>> list = new ArrayList<>(rows.values());
        for (Map<String, Object> row : list) {
            total = total.add((BigDecimal) row.get("amount"));
        }
        list.sort((a, b) -> ((BigDecimal) b.get("amount")).compareTo((BigDecimal) a.get("amount")));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("month", period.toString());
        data.put("rows", list);
        data.put("total", total.setScale(2, RoundingMode.HALF_UP));
        data.put("prices", jdbcTemplate.queryForList(
                "SELECT item, item_name AS itemName, unit, price FROM service_price ORDER BY id"));
        return Result.ok(data);
    }

    @PostMapping("/service-prices")
    public Result<Void> saveServicePrice(@Valid @RequestBody AdminExtensionSaveServicePriceRequest body) {
        String item = body.item();
        Double price = body.price();
        if (item == null || price == null) {
            return Result.fail("请填写结算项与单价");
        }
        jdbcTemplate.update("""
                        UPDATE service_price SET price = ?, updated_at = NOW() WHERE item = ?
                        """, BigDecimal.valueOf(price).setScale(2, RoundingMode.HALF_UP), item);
        auditLogService.record("admin.service.price.save", "service_price", null,
                "调整结算单价：" + item + " = " + price);
        return Result.ok();
    }

    // ==================== 数据质量治理 ====================

    @GetMapping("/quality")
    public Result<Map<String, Object>> quality() {
        List<Map<String, Object>> elders = jdbcTemplate.queryForList("""
                SELECT id, name, community, phone, home_lat AS lat, home_lng AS lng, home_address AS address
                FROM elder WHERE deleted = 0
                """);
        Map<Long, Boolean> familyBound = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("SELECT DISTINCT elder_id FROM family_elder")) {
            familyBound.put(((Number) row.get("elder_id")).longValue(), true);
        }
        Map<Long, Boolean> deviceBound = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT DISTINCT elder_id FROM iot_device WHERE elder_id IS NOT NULL")) {
            deviceBound.put(((Number) row.get("elder_id")).longValue(), true);
        }
        Map<String, Integer> overdueVisits = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT community, COUNT(*) AS cnt FROM elder_visit_task
                WHERE status IN (0, 1) AND scheduled_date < CURDATE() GROUP BY community
                """)) {
            overdueVisits.put(String.valueOf(row.get("community")), ((Number) row.get("cnt")).intValue());
        }
        Map<String, Integer> deviceIssues = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT e.community, COUNT(*) AS cnt FROM iot_device d JOIN elder e ON e.id = d.elder_id
                WHERE e.deleted = 0 AND (d.status = 0 OR d.battery < 20) GROUP BY e.community
                """)) {
            deviceIssues.put(String.valueOf(row.get("community")), ((Number) row.get("cnt")).intValue());
        }

        Map<String, int[]> stats = new LinkedHashMap<>();
        List<Map<String, Object>> missing = new ArrayList<>();
        for (Map<String, Object> elder : elders) {
            String community = String.valueOf(elder.get("community"));
            int[] counter = stats.computeIfAbsent(community, key -> new int[4]);
            counter[0]++;
            List<String> missingFields = new ArrayList<>();
            if (blank(elder.get("phone"))) {
                missingFields.add("电话");
            }
            if (blank(elder.get("address"))) {
                missingFields.add("住址");
            }
            if (elder.get("lat") == null || elder.get("lng") == null) {
                missingFields.add("定位");
            }
            if (missingFields.isEmpty()) {
                counter[1]++;
            } else if (missing.size() < 30) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("elderId", elder.get("id"));
                item.put("name", elder.get("name"));
                item.put("community", community);
                item.put("missing", String.join("、", missingFields));
                missing.add(item);
            }
            if (familyBound.containsKey(((Number) elder.get("id")).longValue())) {
                counter[2]++;
            }
            if (deviceBound.containsKey(((Number) elder.get("id")).longValue())) {
                counter[3]++;
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, int[]> entry : stats.entrySet()) {
            int total = entry.getValue()[0];
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("community", entry.getKey());
            row.put("elders", total);
            row.put("completeRate", rate(entry.getValue()[1], total));
            row.put("familyBindRate", rate(entry.getValue()[2], total));
            row.put("deviceBindRate", rate(entry.getValue()[3], total));
            row.put("overdueVisits", overdueVisits.getOrDefault(entry.getKey(), 0));
            row.put("deviceIssues", deviceIssues.getOrDefault(entry.getKey(), 0));
            rows.add(row);
        }
        rows.sort(Comparator.comparing(r -> String.valueOf(r.get("community"))));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rows", rows);
        data.put("missing", missing);
        data.put("elders", elders.size());
        return Result.ok(data);
    }

    // ==================== 规则中心 ====================

    @GetMapping("/rules")
    public Result<List<Map<String, Object>>> rules() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AlertRule rule : alertRuleService.listAll()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rule.getId());
            row.put("name", rule.getName());
            row.put("eventType", rule.getEventType());
            row.put("expression", rule.getExpression());
            row.put("level", rule.getLevel());
            row.put("action", rule.getAction());
            row.put("title", rule.getTitle());
            row.put("content", rule.getContent());
            row.put("enabled", rule.getEnabled());
            row.put("priority", rule.getPriority());
            row.put("description", rule.getDescription());
            row.put("hitCount", rule.getHitCount());
            row.put("lastHitAt", rule.getLastHitAt());
            rows.add(row);
        }
        return Result.ok(rows);
    }

    @PostMapping("/rules/{id}/toggle")
    public Result<Void> toggleRule(@PathVariable Long id, @Valid @RequestBody AdminExtensionToggleRuleRequest body) {
        AlertRule rule = findRule(id);
        if (rule == null) {
            return Result.fail("规则不存在");
        }
        int enabled = body.enabled() == null ? 1 : body.enabled();
        rule.setEnabled(enabled == 1 ? 1 : 0);
        AlertRule saved = alertRuleService.save(rule);
        snapshot(saved, "toggle");
        auditLogService.record("admin.rule.toggle", "alert_rule", id,
                (enabled == 1 ? "启用" : "停用") + "规则：" + saved.getName());
        return Result.ok();
    }

    /** 记录当前规则为一个版本，便于后续对比与回滚 */
    @PostMapping("/rules/{id}/versions")
    public Result<Void> publishVersion(@PathVariable Long id) {
        AlertRule rule = findRule(id);
        if (rule == null) {
            return Result.fail("规则不存在");
        }
        snapshot(rule, "publish");
        auditLogService.record("admin.rule.version.publish", "alert_rule", id,
                "记录规则版本：" + rule.getName());
        return Result.ok();
    }

    @GetMapping("/rules/{id}/versions")
    public Result<List<Map<String, Object>>> ruleVersions(@PathVariable Long id) {
        return Result.ok(jdbcTemplate.queryForList("""
                SELECT id, rule_id AS ruleId, rule_name AS ruleName, snapshot, action, operator,
                       created_at AS createdAt
                FROM rule_version WHERE rule_id = ? ORDER BY id DESC LIMIT 30
                """, id));
    }

    @PostMapping("/rules/{id}/rollback/{versionId}")
    public Result<Void> rollbackRule(@PathVariable Long id, @PathVariable Long versionId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT snapshot FROM rule_version WHERE id = ? AND rule_id = ?", versionId, id);
        if (rows.isEmpty()) {
            return Result.fail("版本不存在");
        }
        try {
            AlertRule snapshot = objectMapper.readValue(String.valueOf(rows.get(0).get("snapshot")), AlertRule.class);
            AlertRule current = findRule(id);
            if (current != null) {
                snapshot(current, "rollback");
            }
            snapshot.setId(id);
            alertRuleService.save(snapshot);
            auditLogService.record("admin.rule.rollback", "alert_rule", id,
                    "回滚规则到版本 " + versionId);
            return Result.ok();
        } catch (Exception e) {
            return Result.fail("回滚失败：" + e.getMessage());
        }
    }

    /** 表达式试算：用给定 value 跑一遍，帮助管理员改阈值前先验证 */
    @PostMapping("/rules/test")
    public Result<Map<String, Object>> testRule(@Valid @RequestBody AdminExtensionTestRuleRequest body) {
        String expressionText = body.expression();
        Double value = body.value();
        if (expressionText == null || value == null) {
            return Result.fail("请填写表达式与测试数值");
        }
        try {
            Expression expression = SPEL.parseExpression(expressionText);
            SimpleEvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().build();
            context.setVariable("value", value);
            context.setVariable("display", value);
            Boolean matched = expression.getValue(context, Boolean.class);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("matched", Boolean.TRUE.equals(matched));
            data.put("value", value);
            return Result.ok(data);
        } catch (Exception e) {
            return Result.fail("表达式求值失败：" + e.getMessage());
        }
    }

    private AlertRule findRule(Long id) {
        return alertRuleService.listAll().stream().filter(rule -> id.equals(rule.getId())).findFirst().orElse(null);
    }

    private void snapshot(AlertRule rule, String action) {
        try {
            jdbcTemplate.update("""
                            INSERT INTO rule_version (rule_id, rule_name, snapshot, action, operator, created_at)
                            VALUES (?, ?, ?, ?, ?, NOW())
                            """,
                    rule.getId(), rule.getName(), objectMapper.writeValueAsString(rule), action, operatorName());
        } catch (Exception e) {
            log.debug("规则版本快照失败 ruleId={}：{}", rule.getId(), e.getMessage());
        }
    }

    // ==================== 灰度开关 ====================

    @GetMapping("/flags")
    public Result<List<Map<String, Object>>> flags() {
        return Result.ok(jdbcTemplate.queryForList("""
                SELECT id, flag_key AS flagKey, name, description, enabled, communities,
                       rollout_percent AS rolloutPercent, updated_at AS updatedAt
                FROM feature_flag ORDER BY id
                """));
    }

    @PostMapping("/flags")
    public Result<Void> saveFlag(@Valid @RequestBody AdminExtensionSaveFlagRequest body) {
        String key = body.flagKey();
        String name = body.name();
        if (key == null || key.isBlank() || name == null || name.isBlank()) {
            return Result.fail("请填写开关标识与名称");
        }
        Long id = body.id();
        int enabled = "true".equalsIgnoreCase(body.enabled()) || "1".equals(body.enabled())
                ? 1 : 0;
        int percent = clamp(body.rolloutPercent() == null ? 100 : body.rolloutPercent(), 0, 100);
        String communities = body.communities();
        if (id == null) {
            jdbcTemplate.update("""
                            INSERT INTO feature_flag (flag_key, name, description, enabled, communities, rollout_percent, updated_at)
                            VALUES (?, ?, ?, ?, ?, ?, NOW())
                            ON DUPLICATE KEY UPDATE name = VALUES(name), description = VALUES(description),
                            enabled = VALUES(enabled), communities = VALUES(communities),
                            rollout_percent = VALUES(rollout_percent), updated_at = NOW()
                            """,
                    key, name, body.description(), enabled, communities, percent);
        } else {
            jdbcTemplate.update("""
                            UPDATE feature_flag SET name = ?, description = ?, enabled = ?, communities = ?,
                            rollout_percent = ?, updated_at = NOW() WHERE id = ?
                            """,
                    name, body.description(), enabled, communities, percent, id);
        }
        auditLogService.record("admin.flag.save", "feature_flag", id, "保存灰度开关：" + key);
        return Result.ok();
    }

    @PostMapping("/flags/{id}/toggle")
    public Result<Void> toggleFlag(@PathVariable Long id, @Valid @RequestBody AdminExtensionToggleFlagRequest body) {
        int enabled = body.enabled() == null ? 1 : body.enabled();
        jdbcTemplate.update("UPDATE feature_flag SET enabled = ?, updated_at = NOW() WHERE id = ?",
                enabled == 1 ? 1 : 0, id);
        auditLogService.record("admin.flag.toggle", "feature_flag", id,
                (enabled == 1 ? "启用" : "停用") + "灰度开关");
        return Result.ok();
    }

    /** 判断某个社区当前是否命中开关：开关开启 + 社区命中 + 灰度比例命中 */
    @GetMapping("/flags/evaluate")
    public Result<Map<String, Object>> evaluateFlags(@RequestParam String community) {
        List<Map<String, Object>> flags = jdbcTemplate.queryForList(
                "SELECT flag_key AS flagKey, enabled, communities, rollout_percent AS rolloutPercent FROM feature_flag");
        Map<String, Boolean> result = new LinkedHashMap<>();
        int bucket = Math.abs(community.hashCode() % 100);
        for (Map<String, Object> flag : flags) {
            boolean enabled = Integer.valueOf(1).equals(flag.get("enabled"));
            String communities = flag.get("communities") == null ? null : String.valueOf(flag.get("communities"));
            boolean communityHit = communities == null || communities.isBlank()
                    || List.of(communities.split(",")).contains(community);
            int percent = ((Number) flag.get("rolloutPercent")).intValue();
            result.put(String.valueOf(flag.get("flagKey")), enabled && communityHit && bucket < percent);
        }
        return Result.ok(Map.of("community", community, "bucket", bucket, "flags", result));
    }

    // ==================== AI 成本核算 ====================

    @GetMapping("/ai-cost")
    public Result<Map<String, Object>> aiCost(@RequestParam(defaultValue = "30") int days) {
        LocalDateTime since = LocalDate.now().minusDays(clamp(days, 1, 365)).atStartOfDay();
        Map<String, Map<String, Object>> communityRows = new LinkedHashMap<>();
        for (String community : communities()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("community", community);
            row.put("sis", 0);
            row.put("ocr", 0);
            row.put("llm", 0);
            row.put("sms", 0);
            row.put("cost", BigDecimal.ZERO);
            communityRows.put(community, row);
        }

        accumulateCost(communityRows, "sis", PRICE_SIS, jdbcTemplate.queryForList("""
                SELECT e.community, COUNT(*) AS cnt FROM voice_report v JOIN elder e ON e.id = v.elder_id
                WHERE e.deleted = 0 AND v.created_at >= ? GROUP BY e.community
                """, since));
        accumulateCost(communityRows, "ocr", PRICE_OCR, jdbcTemplate.queryForList("""
                SELECT e.community, COUNT(*) AS cnt FROM elder_medical_case c JOIN elder e ON e.id = c.elder_id
                WHERE e.deleted = 0 AND c.deleted = 0 AND c.created_at >= ? GROUP BY e.community
                """, since));
        accumulateCost(communityRows, "llm", PRICE_LLM, jdbcTemplate.queryForList("""
                SELECT e.community, COUNT(*) AS cnt FROM agent_feedback f JOIN elder e ON e.id = f.elder_id
                WHERE e.deleted = 0 AND f.created_at >= ? GROUP BY e.community
                """, since));
        accumulateCost(communityRows, "sms", PRICE_SMS, jdbcTemplate.queryForList("""
                SELECT e.community, COUNT(*) AS cnt FROM notify_log n JOIN elder e ON e.id = n.elder_id
                WHERE e.deleted = 0 AND n.created_at >= ? GROUP BY e.community
                """, since));

        BigDecimal total = BigDecimal.ZERO;
        List<Map<String, Object>> rows = new ArrayList<>(communityRows.values());
        for (Map<String, Object> row : rows) {
            row.put("cost", ((BigDecimal) row.get("cost")).setScale(2, RoundingMode.HALF_UP));
            total = total.add((BigDecimal) row.get("cost"));
        }
        rows.sort((a, b) -> ((BigDecimal) b.get("cost")).compareTo((BigDecimal) a.get("cost")));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("rows", rows);
        data.put("total", total.setScale(2, RoundingMode.HALF_UP));
        data.put("prices", List.of(
                Map.of("scene", "sis", "name", "语音识别 SIS", "unitPrice", PRICE_SIS),
                Map.of("scene", "ocr", "name", "OCR 识别", "unitPrice", PRICE_OCR),
                Map.of("scene", "llm", "name", "大模型调用", "unitPrice", PRICE_LLM),
                Map.of("scene", "sms", "name", "短信通知", "unitPrice", PRICE_SMS)));
        return Result.ok(data);
    }

    private void accumulateCost(Map<String, Map<String, Object>> rows, String scene, BigDecimal price,
                                List<Map<String, Object>> counts) {
        for (Map<String, Object> item : counts) {
            Map<String, Object> row = rows.get(String.valueOf(item.get("community")));
            if (row == null) {
                continue;
            }
            int count = ((Number) item.get("cnt")).intValue();
            row.put(scene, count);
            row.put("cost", ((BigDecimal) row.get("cost")).add(price.multiply(BigDecimal.valueOf(count))));
        }
    }

    // ==================== 模型影子发布 ====================

    @GetMapping("/shadow-runs")
    public Result<List<Map<String, Object>>> shadowRuns() {
        return Result.ok(jdbcTemplate.queryForList("""
                SELECT id, candidate_version AS candidateVersion, active_version AS activeVersion,
                       sample_size AS sampleSize, agree_rate AS agreeRate, avg_abs_diff AS avgAbsDiff,
                       band_shift AS bandShift, candidate_auc AS candidateAuc, active_auc AS activeAuc,
                       status, detail, operator, created_at AS createdAt
                FROM model_shadow_run ORDER BY id DESC LIMIT 20
                """));
    }

    /**
     * 影子对比：让候选模型与线上模型对同一批真实样本各跑一次，
     * 只比较差异、不改变线上风险分，确认一致率后再决定是否切换。
     */
    @PostMapping("/shadow-runs")
    public Result<Map<String, Object>> runShadow(@Valid @RequestBody AdminExtensionRunShadowRequest body) {
        String candidateVersionNo = body.candidateVersion();
        if (candidateVersionNo == null || candidateVersionNo.isBlank()) {
            return Result.fail("请选择候选模型版本");
        }
        ModelVersion candidateVersion = modelVersionMapper.selectOne(Wrappers.<ModelVersion>lambdaQuery()
                .eq(ModelVersion::getVersion, candidateVersionNo).last("LIMIT 1"));
        if (candidateVersion == null || candidateVersion.getModelJson() == null) {
            return Result.fail("候选模型不存在或没有可用的模型文件");
        }
        Optional<ModelVersion> activeVersion = riskModelService.activeVersion();
        if (activeVersion.isPresent() && candidateVersionNo.equals(activeVersion.get().getVersion())) {
            return Result.fail("候选模型已是线上版本，无需影子对比");
        }
        try {
            RiskModel candidate = objectMapper.readValue(candidateVersion.getModelJson(), RiskModel.class);
            RiskModel active = activeVersion
                    .map(version -> readModel(version.getModelJson()))
                    .orElseGet(() -> riskModelService.current().orElse(null));
            if (active == null) {
                return Result.fail("线上模型不可用，请先训练并激活一个版本");
            }

            List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                    .orderByDesc(VoiceRecord::getCreatedAt).last("LIMIT 3000"));
            List<RiskSample> samples = new ArrayList<>(FEATURE_EXTRACTOR.extractAll(
                    FEATURE_EXTRACTOR.groupByElder(records)));
            if (samples.size() > 400) {
                samples = new ArrayList<>(samples.subList(0, 400));
            }
            if (samples.isEmpty()) {
                return Result.fail("暂无可对比样本，请先在老人端积累用药记录");
            }

            int agree = 0;
            int bandShift = 0;
            int positives = 0;
            double diffSum = 0;
            double[] candidateScores = new double[samples.size()];
            double[] activeScores = new double[samples.size()];
            int[] labels = new int[samples.size()];
            for (int i = 0; i < samples.size(); i++) {
                RiskSample sample = samples.get(i);
                double pc = candidate.predict(sample.features());
                double pa = active.predict(sample.features());
                candidateScores[i] = pc;
                activeScores[i] = pa;
                labels[i] = sample.label();
                positives += sample.label();
                if (Math.abs(pc - pa) <= 0.1) {
                    agree++;
                }
                if (!bandOf(pc).equals(bandOf(pa))) {
                    bandShift++;
                }
                diffSum += Math.abs(pc - pa);
            }
            double agreeRate = round2(agree * 100.0 / samples.size());
            double avgDiff = Math.round(diffSum / samples.size() * 10000) / 10000.0;
            long distinctElders = samples.stream().map(RiskSample::elderId).distinct().count();
            // 样本过于集中或正负例太少时 AUC 波动极大，宁可不报也不误导切流决策
            boolean aucReliable = positives >= 20 && labels.length - positives >= 20 && distinctElders >= 10;
            Double candidateAuc = aucReliable ? round4(auc(candidateScores, labels)) : null;
            Double activeAuc = aucReliable ? round4(auc(activeScores, labels)) : null;
            String detail = "样本 " + samples.size() + " 条（覆盖 " + distinctElders + " 位老人）；一致率 "
                    + agreeRate + "%，平均差 " + avgDiff + "，档位变化 " + bandShift + " 条";
            if (aucReliable) {
                detail += "；候选 AUC " + candidateAuc + "，线上 AUC " + activeAuc;
            } else {
                detail += "；样本覆盖或正负例不足，本轮不计算 AUC";
            }

            jdbcTemplate.update("""
                            INSERT INTO model_shadow_run (candidate_version, active_version, sample_size, agree_rate,
                            avg_abs_diff, band_shift, candidate_auc, active_auc, status, detail, operator, created_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'done', ?, ?, NOW())
                            """,
                    candidateVersionNo, activeVersion.map(ModelVersion::getVersion).orElse(null),
                    samples.size(), BigDecimal.valueOf(agreeRate), BigDecimal.valueOf(avgDiff), bandShift,
                    decimalOrNull(candidateAuc), decimalOrNull(activeAuc), detail, operatorName());
            auditLogService.record("admin.model.shadow", "model_version", candidateVersion.getId(),
                    "影子对比：" + detail);

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("sampleSize", samples.size());
            data.put("agreeRate", agreeRate);
            data.put("avgAbsDiff", avgDiff);
            data.put("bandShift", bandShift);
            data.put("candidateAuc", candidateAuc);
            data.put("activeAuc", activeAuc);
            data.put("detail", detail);
            return Result.ok(data);
        } catch (Exception e) {
            return Result.fail("影子对比失败：" + e.getMessage());
        }
    }

    private RiskModel readModel(String json) {
        try {
            return json == null ? null : objectMapper.readValue(json, RiskModel.class);
        } catch (Exception e) {
            return null;
        }
    }

    private String bandOf(double probability) {
        if (probability < 0.2) {
            return "low";
        }
        if (probability < 0.4) {
            return "medium";
        }
        if (probability < 0.6) {
            return "high";
        }
        return "critical";
    }

    private double auc(double[] scores, int[] labels) {
        int positives = 0;
        for (int label : labels) {
            positives += label;
        }
        int negatives = labels.length - positives;
        if (positives == 0 || negatives == 0) {
            return 0;
        }
        Integer[] order = new Integer[scores.length];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(order, Comparator.comparingDouble((Integer i) -> scores[i]).reversed());
        double rankSum = 0;
        int rank = 1;
        int index = 0;
        while (index < order.length) {
            int end = index;
            while (end + 1 < order.length && scores[order[end + 1]] == scores[order[index]]) {
                end++;
            }
            double avgRank = (rank + rank + (end - index)) / 2.0;
            for (int k = index; k <= end; k++) {
                if (labels[order[k]] == 1) {
                    rankSum += avgRank;
                }
            }
            rank += end - index + 1;
            index = end + 1;
        }
        return (rankSum - positives * (positives + 1) / 2.0) / ((double) positives * negatives);
    }

    // ==================== 审计异常检测 ====================

    @GetMapping("/audit-anomalies")
    public Result<Map<String, Object>> auditAnomalies(@RequestParam(defaultValue = "7") int days) {
        LocalDateTime since = LocalDate.now().minusDays(clamp(days, 1, 90)).atStartOfDay();
        List<Map<String, Object>> night = jdbcTemplate.queryForList("""
                SELECT username, role, COUNT(*) AS cnt FROM audit_log
                WHERE create_time >= ? AND (HOUR(create_time) >= 22 OR HOUR(create_time) < 6)
                GROUP BY username, role HAVING cnt >= 3 ORDER BY cnt DESC LIMIT 10
                """, since);
        List<Map<String, Object>> denied = jdbcTemplate.queryForList("""
                SELECT username, role, COUNT(*) AS cnt FROM audit_log
                WHERE create_time >= ? AND action LIKE '%denied%'
                GROUP BY username, role ORDER BY cnt DESC LIMIT 10
                """, since);
        List<Map<String, Object>> multiIp = jdbcTemplate.queryForList("""
                SELECT user_id AS userId, username, COUNT(DISTINCT ip) AS ips FROM audit_log
                WHERE create_time >= ? AND ip IS NOT NULL
                GROUP BY user_id, username HAVING ips >= 3 ORDER BY ips DESC LIMIT 10
                """, since);
        List<Map<String, Object>> bulk = jdbcTemplate.queryForList("""
                SELECT username, role, COUNT(*) AS cnt FROM audit_log
                WHERE create_time >= ? AND (action LIKE '%export%' OR detail LIKE '%导出%')
                GROUP BY username, role HAVING cnt >= 5 ORDER BY cnt DESC LIMIT 10
                """, since);

        List<Map<String, Object>> alerts = new ArrayList<>();
        for (Map<String, Object> row : denied) {
            alerts.add(alert("high", "越权尝试", row.get("username") + "（" + row.get("role") + "）触发 "
                    + row.get("cnt") + " 次拒绝访问", "建议核对该账号权限配置与近期登录来源"));
        }
        for (Map<String, Object> row : multiIp) {
            alerts.add(alert("medium", "多来源登录", row.get("username") + " 近期从 "
                    + row.get("ips") + " 个不同 IP 登录", "建议确认是否为本人操作，必要时重置密码"));
        }
        for (Map<String, Object> row : night) {
            alerts.add(alert("medium", "夜间高频操作", row.get("username") + "（" + row.get("role")
                    + "）夜间操作 " + row.get("cnt") + " 次", "建议核对排班与操作必要性"));
        }
        for (Map<String, Object> row : bulk) {
            alerts.add(alert("low", "批量导出", row.get("username") + " 近期导出 "
                    + row.get("cnt") + " 次", "建议抽查导出内容与审批记录"));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("total", alerts.size());
        data.put("alerts", alerts);
        data.put("night", night);
        data.put("denied", denied);
        data.put("multiIp", multiIp);
        data.put("bulk", bulk);
        return Result.ok(data);
    }

    private Map<String, Object> alert(String severity, String title, String detail, String suggestion) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("severity", severity);
        item.put("title", title);
        item.put("detail", detail);
        item.put("suggestion", suggestion);
        return item;
    }

    // ==================== 通用工具 ====================

    private List<String> communities() {
        return jdbcTemplate.queryForList("""
                SELECT DISTINCT community FROM elder WHERE deleted = 0 AND community IS NOT NULL AND community <> ''
                ORDER BY community
                """, String.class);
    }

    private Map<String, double[]> adherenceByCommunity(LocalDate start, LocalDate end) {
        Map<String, double[]> result = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT e.community,
                       SUM(CASE WHEN d.status = 1 THEN 1 ELSE 0 END) AS confirmed,
                       SUM(CASE WHEN d.status IN (1, 2) THEN 1 ELSE 0 END) AS due
                FROM dose_task d JOIN elder e ON e.id = d.elder_id
                WHERE e.deleted = 0 AND d.due_date >= ? AND d.due_date < ?
                  AND d.due_date <= CURDATE() GROUP BY e.community
                """, start, end)) {
            result.put(String.valueOf(row.get("community")), new double[]{
                    number(row.get("confirmed")), number(row.get("due"))});
        }
        return result;
    }

    private Map<String, double[]> slaByCommunity(LocalDate start, LocalDate end) {
        Map<String, double[]> result = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT e.community,
                       SUM(CASE WHEN o.finish_time <= o.deadline THEN 1 ELSE 0 END) AS onTime,
                       COUNT(*) AS total
                FROM community_work_order o JOIN elder e ON e.id = o.elder_id
                WHERE e.deleted = 0 AND o.status = 2 AND o.deadline IS NOT NULL
                  AND o.finish_time >= ? AND o.finish_time < ? GROUP BY e.community
                """, start.atStartOfDay(), end.atStartOfDay())) {
            result.put(String.valueOf(row.get("community")), new double[]{
                    number(row.get("onTime")), number(row.get("total"))});
        }
        return result;
    }

    private Map<String, double[]> bindingByCommunity() {
        Map<String, double[]> result = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT e.community, COUNT(DISTINCT e.id) AS total, COUNT(DISTINCT f.elder_id) AS bound
                FROM elder e LEFT JOIN family_elder f ON f.elder_id = e.id
                WHERE e.deleted = 0 GROUP BY e.community
                """)) {
            result.put(String.valueOf(row.get("community")), new double[]{
                    number(row.get("bound")), number(row.get("total"))});
        }
        return result;
    }

    private Map<String, double[]> visitDoneByCommunity(LocalDate start, LocalDate end) {
        Map<String, double[]> result = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT community,
                       SUM(CASE WHEN status = 2 THEN 1 ELSE 0 END) AS done,
                       SUM(CASE WHEN status IN (0, 1, 2) THEN 1 ELSE 0 END) AS total
                FROM elder_visit_task WHERE scheduled_date >= ? AND scheduled_date < ?
                  AND scheduled_date <= CURDATE() GROUP BY community
                """, start, end)) {
            result.put(String.valueOf(row.get("community")), new double[]{
                    number(row.get("done")), number(row.get("total"))});
        }
        return result;
    }

    private Map<String, Map<String, Double>> targetsOf(String period) {
        Map<String, Map<String, Double>> result = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT community, metric, target_value FROM community_kpi_target WHERE period = ?", period)) {
            result.computeIfAbsent(String.valueOf(row.get("community")), key -> new HashMap<>())
                    .put(String.valueOf(row.get("metric")), ((BigDecimal) row.get("target_value")).doubleValue());
        }
        return result;
    }

    /** 指标 VO：值、目标、差距与红黄绿状态 */
    private Map<String, Object> metric(String label, double[] counters, Double target) {
        Double value = rate((long) counters[0], (long) counters[1]);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("label", label);
        item.put("value", value);
        item.put("target", target);
        item.put("numerator", (long) counters[0]);
        item.put("denominator", (long) counters[1]);
        if (value == null || target == null) {
            item.put("gap", null);
            item.put("status", "na");
        } else {
            double gap = Math.round((value - target) * 10) / 10.0;
            item.put("gap", gap);
            item.put("status", gap >= 0 ? "good" : gap >= -5 ? "warn" : "bad");
        }
        return item;
    }

    private static Double rate(long numerator, long denominator) {
        if (denominator <= 0) {
            return null;
        }
        return Math.round(numerator * 1000.0 / denominator) / 10.0;
    }

    private static double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private static double round2(double value) {
        return Math.round(value * 100) / 100.0;
    }

    private static double round4(double value) {
        return Math.round(value * 10000) / 10000.0;
    }

    private static BigDecimal decimalOrNull(Double value) {
        return value == null ? null : BigDecimal.valueOf(value);
    }

    private static YearMonth parsePeriod(String period) {
        if (period != null && !period.isBlank()) {
            try {
                return YearMonth.parse(period.trim());
            } catch (Exception ignored) {
                // 非法周期统一回落到当前月
            }
        }
        return YearMonth.now();
    }

    private String operatorName() {
        AdminUser admin = adminUserService.getById(UserContext.getUserId());
        if (admin == null) {
            return "admin";
        }
        return admin.getRealName() == null || admin.getRealName().isBlank()
                ? admin.getUsername() : admin.getRealName();
    }

    private static boolean blank(Object value) {
        return value == null || String.valueOf(value).isBlank();
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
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

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
