package com.example.ylysh.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 存活与就绪探针。
 * <p>
 * {@code /healthz} 只回答"进程还在不在"，不查数据库——数据库故障时不该把容器杀掉重启；
 * {@code /readyz} 查数据库连接与迁移状态，未就绪返回 503，让流量先别打进来。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class HealthController {

    private final JdbcTemplate jdbcTemplate;

    @Value("${spring.application.name:app}")
    private String appName;

    @Value("${eda.worker.enabled:true}")
    private boolean workerEnabled;

    private final long startedAt = System.currentTimeMillis();

    @GetMapping("/healthz")
    public Map<String, Object> healthz() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("app", appName);
        body.put("uptimeSeconds", (System.currentTimeMillis() - startedAt) / 1000);
        body.put("worker", workerEnabled ? "enabled" : "disabled");
        body.put("time", LocalDateTime.now());
        return body;
    }

    @GetMapping("/readyz")
    public ResponseEntity<Map<String, Object>> readyz() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("app", appName);
        body.put("time", LocalDateTime.now());
        Map<String, Object> checks = new LinkedHashMap<>();
        boolean ready = true;

        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            checks.put("database", "UP");
        } catch (Exception e) {
            checks.put("database", "DOWN");
            ready = false;
            log.warn("就绪检查失败：数据库不可用，{}", e.getMessage());
        }

        try {
            Integer pending = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0", Integer.class);
            checks.put("migration", pending != null && pending == 0 ? "UP" : "PENDING");
            if (pending != null && pending > 0) {
                ready = false;
            }
        } catch (Exception e) {
            // 迁移表尚未建立时不算故障，交给数据库检查兜底
            checks.put("migration", "UNKNOWN");
        }

        body.put("status", ready ? "UP" : "DOWN");
        body.put("checks", checks);
        return ResponseEntity.status(ready ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }
}
