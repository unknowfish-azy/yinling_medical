-- =============================================================
-- 银铃药守 —— 安全加固升级脚本（MySQL 8.0+）
-- 幂等：重复执行不会报错，也不会覆盖已有业务数据
-- =============================================================

USE `ylysh_db`;

-- -------------------------------------------------------------
-- 1. 设备密钥列
--    HMAC-SHA256 签名密钥，真实设备在产线烧录，
--    网页模拟器通过家属端「设备密钥下发」接口获取。
-- -------------------------------------------------------------
SET @col_exists = (SELECT COUNT(*)
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'iot_device'
                     AND COLUMN_NAME = 'device_secret');
SET @ddl = IF(@col_exists = 0,
              'ALTER TABLE `iot_device` ADD COLUMN `device_secret` VARCHAR(128) DEFAULT NULL COMMENT ''设备密钥：用于上报签名'' AFTER `firmware`',
              'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------
-- 2. IoT 上报 nonce 表
--    每次上报携带唯一 nonce，唯一键拦截重放攻击；
--    定时任务可清理 30 天前的历史 nonce。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `iot_report_nonce`
(
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `device_sn`   VARCHAR(64)     NOT NULL COMMENT '设备序列号',
    `nonce`       VARCHAR(64)     NOT NULL COMMENT '上报随机数',
    `create_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '登记时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_device_nonce` (`device_sn`, `nonce`),
    KEY `idx_create_time` (`create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='IoT 上报 nonce 幂等表';

-- -------------------------------------------------------------
-- 3. 安全审计日志表
--    记录照片查看、设备密钥下发、风险转工单等敏感操作，
--    支持按操作人、动作与时间追溯越权行为。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_log`
(
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`     BIGINT UNSIGNED          DEFAULT NULL COMMENT '操作人ID',
    `username`    VARCHAR(64)              DEFAULT NULL COMMENT '操作人账号/姓名',
    `role`        VARCHAR(20)              DEFAULT NULL COMMENT '操作人角色：family/elder/community',
    `action`      VARCHAR(64)     NOT NULL COMMENT '操作动作，如 record.photo.view',
    `target_type` VARCHAR(32)              DEFAULT NULL COMMENT '对象类型，如 voice_record',
    `target_id`   VARCHAR(64)              DEFAULT NULL COMMENT '对象ID',
    `detail`      VARCHAR(500)             DEFAULT NULL COMMENT '操作详情',
    `ip`          VARCHAR(45)              DEFAULT NULL COMMENT '请求来源 IP',
    `create_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '记录时间',
    PRIMARY KEY (`id`),
    KEY `idx_action_time` (`action`, `create_time`),
    KEY `idx_user_time` (`user_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='安全审计日志表';

-- -------------------------------------------------------------
-- 4. 审计日志关联老人ID
--    家属端只能看到本人操作及绑定老人相关记录，
--    因此每条日志需要冗余 elder_id 用于行级隔离。
-- -------------------------------------------------------------
SET @col_exists = (SELECT COUNT(*)
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'audit_log'
                     AND COLUMN_NAME = 'elder_id');
SET @ddl = IF(@col_exists = 0,
              'ALTER TABLE `audit_log` ADD COLUMN `elder_id` BIGINT UNSIGNED DEFAULT NULL COMMENT ''关联老人ID：用于家属行级数据隔离'' AFTER `target_id`, ADD KEY `idx_elder_time` (`elder_id`, `create_time`)',
              'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
