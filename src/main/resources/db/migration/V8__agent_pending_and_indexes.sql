-- 待确认写操作：转社区工单等写操作落库，确认接口按 id 原子执行，刷新页面不丢失
CREATE TABLE IF NOT EXISTS agent_pending_action (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL COMMENT '发起操作的家属于户',
    elder_id BIGINT NOT NULL COMMENT '目标老人',
    tool_name VARCHAR(64) NOT NULL COMMENT '待执行工具名',
    parameters TEXT NULL COMMENT '工具参数 JSON',
    status VARCHAR(16) NOT NULL DEFAULT 'pending' COMMENT 'pending/executing/executed/partial/dismissed',
    idempotency_key VARCHAR(64) NOT NULL COMMENT '幂等键',
    created_at DATETIME NOT NULL,
    expires_at DATETIME NOT NULL,
    executed_at DATETIME NULL,
    result_summary VARCHAR(500) NULL,
    UNIQUE KEY uk_pending_idem (idempotency_key),
    KEY idx_pending_user_status (user_id, status, expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '智能体待确认写操作';

-- 查询性能：训练与预警列表按老人 + 时间扫描，索引已存在时跳过，保证迁移幂等
SET @idx := (SELECT COUNT(*) FROM information_schema.statistics
             WHERE table_schema = DATABASE() AND table_name = 'voice_report'
               AND index_name = 'idx_voice_elder_created');
SET @sql := IF(@idx = 0,
    'CREATE INDEX idx_voice_elder_created ON voice_report (elder_id, created_at)',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @idx := (SELECT COUNT(*) FROM information_schema.statistics
             WHERE table_schema = DATABASE() AND table_name = 'agent_alert'
               AND index_name = 'idx_alert_status_scan');
SET @sql := IF(@idx = 0,
    'CREATE INDEX idx_alert_status_scan ON agent_alert (status, scan_date)',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
