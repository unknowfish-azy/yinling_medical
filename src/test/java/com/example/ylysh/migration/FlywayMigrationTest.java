package com.example.ylysh.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 MySQL 迁移集成测试：验证 V1 -> 最新版本的 Flyway 脚本可以完整执行。
 * <p>
 * 本机没有 Docker 时由 Testcontainers 自动跳过，不影响日常构建；
 * 有 Docker 的 CI 环境会拉起 mysql:8.0，能提前发现 SQL 语法、索引与分区问题。
 */
@Testcontainers(disabledWithoutDocker = true)
class FlywayMigrationTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("ylysh_test")
            .withUsername("test")
            .withPassword("test");

    @Test
    void migratesAllVersionsAndCreatesPlatformTables() throws Exception {
        Flyway flyway = Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .load();
        MigrateResult result = flyway.migrate();

        assertThat(result.migrationsExecuted).isGreaterThan(0);
        try (Connection connection = DriverManager.getConnection(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
             Statement statement = connection.createStatement()) {
            for (String table : List.of("shedlock", "alert_rule", "iot_event_hourly", "notify_preference",
                    "operation_idempotency", "caregiver_authorization", "data_access_log", "care_subject",
                    "subject_consent", "knowledge_graph_node", "knowledge_graph_edge",
                    "rag_retrieval_trace", "knowledge_media_asset", "knowledge_media_chunk")) {
                try (ResultSet rs = statement.executeQuery(
                        "SELECT COUNT(*) FROM information_schema.tables "
                                + "WHERE table_schema = DATABASE() AND table_name = '" + table + "'")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getInt(1)).as("表 " + table + " 应存在").isEqualTo(1);
                }
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT COUNT(*) FROM alert_rule WHERE enabled = 1")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).as("应内置默认告警规则").isGreaterThan(0);
            }
        }
    }
}
