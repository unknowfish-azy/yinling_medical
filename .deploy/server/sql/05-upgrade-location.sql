-- =============================================================
-- 银铃药守 —— 老人定位与一天轨迹升级脚本（MySQL 8.0+）
-- 幂等：重复执行不会报错，也不会覆盖已有业务数据
-- =============================================================

USE `ylysh_db`;

-- -------------------------------------------------------------
-- 1. 老人住址与家庭坐标
--    作为「离家距离」「电子围栏中心」的基准点
-- -------------------------------------------------------------
SET @col_exists = (SELECT COUNT(*)
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'elder'
                     AND COLUMN_NAME = 'home_lng');
SET @ddl = IF(@col_exists = 0,
              'ALTER TABLE `elder` ADD COLUMN `home_lng` DECIMAL(10, 6) DEFAULT NULL COMMENT ''家庭住址经度（GCJ-02）'' AFTER `community`',
              'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_exists = (SELECT COUNT(*)
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'elder'
                     AND COLUMN_NAME = 'home_lat');
SET @ddl = IF(@col_exists = 0,
              'ALTER TABLE `elder` ADD COLUMN `home_lat` DECIMAL(10, 6) DEFAULT NULL COMMENT ''家庭住址纬度（GCJ-02）'' AFTER `home_lng`',
              'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_exists = (SELECT COUNT(*)
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'elder'
                     AND COLUMN_NAME = 'home_address');
SET @ddl = IF(@col_exists = 0,
              'ALTER TABLE `elder` ADD COLUMN `home_address` VARCHAR(128) DEFAULT NULL COMMENT ''家庭住址文字描述'' AFTER `home_lat`',
              'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------
-- 2. 定位点流水表
--    手环 / 手机 / 网页模拟器上报的原始定位点，按老人 + 时间建索引，
--    一天轨迹查询与停留点分析都基于此表。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `elder_location_point`
(
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `elder_id`    BIGINT UNSIGNED NOT NULL COMMENT '老人ID',
    `device_sn`   VARCHAR(64)              DEFAULT NULL COMMENT '来源设备序列号',
    `lng`         DECIMAL(10, 6)  NOT NULL COMMENT '经度（GCJ-02）',
    `lat`         DECIMAL(10, 6)  NOT NULL COMMENT '纬度（GCJ-02）',
    `accuracy`    INT                      DEFAULT NULL COMMENT '定位精度（米）',
    `speed`       DECIMAL(6, 2)            DEFAULT NULL COMMENT '速度（米/秒）',
    `source`      VARCHAR(16)     NOT NULL DEFAULT 'gps' COMMENT '定位来源：gps/wifi/lbs/manual',
    `address`     VARCHAR(128)             DEFAULT NULL COMMENT '地址描述（逆地理编码或设备上报）',
    `battery`     INT                      DEFAULT NULL COMMENT '上报时设备电量',
    `record_time` DATETIME        NOT NULL COMMENT '定位时间',
    `create_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间',
    PRIMARY KEY (`id`),
    KEY `idx_elder_time` (`elder_id`, `record_time`),
    KEY `idx_device_time` (`device_sn`, `record_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='老人定位点流水表';

-- -------------------------------------------------------------
-- 3. 电子围栏表
--    越界后自动通知家属并生成社区工单，用于走失预警场景。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `elder_geofence`
(
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `elder_id`    BIGINT UNSIGNED NOT NULL COMMENT '老人ID',
    `name`        VARCHAR(64)     NOT NULL COMMENT '围栏名称，如「日常活动范围」',
    `center_lng`  DECIMAL(10, 6)  NOT NULL COMMENT '围栏中心经度',
    `center_lat`  DECIMAL(10, 6)  NOT NULL COMMENT '围栏中心纬度',
    `radius`      INT             NOT NULL DEFAULT 800 COMMENT '围栏半径（米）',
    `enabled`     TINYINT         NOT NULL DEFAULT 1 COMMENT '是否启用：0-否，1-是',
    `create_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_elder` (`elder_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='老人电子围栏表';

-- -------------------------------------------------------------
-- 4. 定位隐私设置表
--    定位属于敏感个人信息：老人可一键关闭上报，并保留授权人与授权时间；
--    定位点按 retain_days 定期清理。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `elder_location_setting`
(
    `elder_id`     BIGINT UNSIGNED NOT NULL COMMENT '老人ID（主键）',
    `enabled`      TINYINT         NOT NULL DEFAULT 1 COMMENT '是否允许定位上报：0-否，1-是',
    `retain_days`  INT             NOT NULL DEFAULT 30 COMMENT '定位点保留天数',
    `consent_by`   VARCHAR(64)              DEFAULT NULL COMMENT '授权人（家属/老人本人）',
    `consent_time` DATETIME                 DEFAULT NULL COMMENT '授权时间',
    `update_time`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`elder_id`)
) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_general_ci COMMENT ='老人定位隐私设置表';

-- -------------------------------------------------------------
-- 5. 演示数据：补齐老人家庭坐标，并给每位老人建一个默认围栏
-- -------------------------------------------------------------
UPDATE `elder`
SET `home_lng`     = 116.481500,
    `home_lat`     = 39.990500,
    `home_address` = '北京市朝阳区朝阳公园路 8 号'
WHERE `home_lng` IS NULL
  AND `deleted` = 0;

INSERT INTO `elder_geofence` (`elder_id`, `name`, `center_lng`, `center_lat`, `radius`, `enabled`)
SELECT e.`id`, '日常活动范围', e.`home_lng`, e.`home_lat`, 800, 1
FROM `elder` e
WHERE e.`home_lng` IS NOT NULL
  AND e.`deleted` = 0
  AND NOT EXISTS(SELECT 1 FROM `elder_geofence` g WHERE g.`elder_id` = e.`id`);
