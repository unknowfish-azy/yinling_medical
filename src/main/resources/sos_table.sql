-- =============================================================
-- 银铃药守 —— SOS 紧急呼叫事件表
-- =============================================================

USE `ylysh_db`;

CREATE TABLE IF NOT EXISTS `emergency_event`
(
    `id`           BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    `elder_id`     BIGINT               DEFAULT NULL COMMENT '老人ID（历史数据可为空）',
    `elderly_name` VARCHAR(50)          DEFAULT NULL COMMENT '老人姓名',
    `event_type`   VARCHAR(20)          DEFAULT 'SOS' COMMENT '事件类型',
    `status`         TINYINT              DEFAULT 0 COMMENT '处理状态：0-未处理，1-已处理',
    `notify_level`   TINYINT              DEFAULT 1 COMMENT '通知级别：1-已通知家属，2-已升级第二联系人',
    `ack_time`       DATETIME             DEFAULT NULL COMMENT '家属已读时间',
    `ack_by`         VARCHAR(50)          DEFAULT NULL COMMENT '点击我已知晓的家属称呼',
    `escalate_time`  DATETIME             DEFAULT NULL COMMENT '升级时间',
    `second_contact` VARCHAR(64)          DEFAULT NULL COMMENT '第二联系人',
    `create_time`    DATETIME             DEFAULT CURRENT_TIMESTAMP COMMENT '触发时间',
    `handle_time`    DATETIME             DEFAULT NULL COMMENT '处理时间',
    `handle_by`      VARCHAR(50)          DEFAULT NULL COMMENT '处理人家属称呼',
    `handle_remark`  VARCHAR(255)         DEFAULT NULL COMMENT '处理备注',
    PRIMARY KEY (`id`),
    KEY `idx_status_create_time` (`status`, `create_time`),
    KEY `idx_elder_id` (`elder_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT = '紧急呼救事件记录';
