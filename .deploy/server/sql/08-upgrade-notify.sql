-- 家属多通道通知：偏好设置 + 发送日志（按业务键去重）
USE `ylysh_db`;

CREATE TABLE IF NOT EXISTS notify_preference (
    user_id        BIGINT       NOT NULL COMMENT '家属账号ID，对应 family_user.id',
    channels       VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '启用通道，逗号分隔：feishu,sms',
    feishu_webhook VARCHAR(255) DEFAULT NULL COMMENT '飞书群机器人 Webhook',
    phone          VARCHAR(32)  DEFAULT NULL COMMENT '接收短信的手机号',
    quiet_start    VARCHAR(5)   DEFAULT '22:00' COMMENT '免打扰开始 HH:mm',
    quiet_end      VARCHAR(5)   DEFAULT '07:00' COMMENT '免打扰结束 HH:mm',
    min_severity   VARCHAR(16)  NOT NULL DEFAULT 'warning' COMMENT '最低推送级别 info/warning/critical',
    updated_at     DATETIME     DEFAULT NULL,
    PRIMARY KEY (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '家属通知偏好';

CREATE TABLE IF NOT EXISTS notify_log (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    user_id    BIGINT       NOT NULL,
    channel    VARCHAR(32)  NOT NULL COMMENT 'feishu / sms',
    biz_key    VARCHAR(128) NOT NULL COMMENT '业务唯一键，如 sos:12、missed:88',
    title      VARCHAR(128) DEFAULT NULL,
    content    VARCHAR(1000) DEFAULT NULL,
    status     TINYINT      NOT NULL DEFAULT 2 COMMENT '1-成功 0-失败 2-发送中/跳过/模拟',
    reason     VARCHAR(255) DEFAULT NULL,
    created_at DATETIME     DEFAULT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_notify_dedupe (biz_key, channel, user_id),
    KEY idx_notify_user (user_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '通知发送日志';
