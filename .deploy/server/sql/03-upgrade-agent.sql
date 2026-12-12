-- 主动巡检 + 社区数据隔离升级脚本
-- 适用：已部署的 ylysh_db，执行一次即可
USE `ylysh_db`;

-- 1. 老人归属社区（默认与演示社区账号一致），用于社区端数据隔离
ALTER TABLE elder
    ADD COLUMN community VARCHAR(50) NOT NULL DEFAULT '朝阳社区' AFTER phone,
    ADD KEY idx_elder_community (community);

-- 2. 主动巡检预警
CREATE TABLE IF NOT EXISTS agent_alert (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    elder_id      BIGINT       NOT NULL COMMENT '老人ID',
    elder_name    VARCHAR(50)  NOT NULL COMMENT '老人姓名',
    risk_score    INT          NOT NULL COMMENT '风险分',
    risk_level    VARCHAR(16)  NOT NULL COMMENT '风险等级 high/medium',
    factors       VARCHAR(500) DEFAULT NULL COMMENT '主要风险因素',
    suggestion    VARCHAR(500) DEFAULT NULL COMMENT '建议动作',
    status        TINYINT      NOT NULL DEFAULT 0 COMMENT '0-待确认，1-已转工单，2-已忽略',
    work_order_id BIGINT       DEFAULT NULL COMMENT '转单后的工单ID',
    scan_date     DATE         NOT NULL COMMENT '巡检日期',
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    handled_at    DATETIME     DEFAULT NULL,
    handled_by    BIGINT       DEFAULT NULL COMMENT '处理人（家属账号ID）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_alert_elder_date (elder_id, scan_date),
    KEY idx_alert_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='主动巡检预警';
