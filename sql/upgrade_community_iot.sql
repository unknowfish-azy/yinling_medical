-- =============================================================
-- 银铃药守 —— 社区协同 + IoT 设备接入升级脚本（MySQL 8.0+）
-- 幂等：重复执行不会报错，也不会覆盖已有业务数据
-- =============================================================

USE `ylysh_db`;

-- -------------------------------------------------------------
-- 1. 社区工作人员表
--    网格员 / 社区医生使用独立账号体系登录社区工作台，
--    与家属端、老人端令牌通过 role 声明隔离。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `community_user`
(
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `username`   VARCHAR(50)     NOT NULL COMMENT '登录账号',
    `password`   VARCHAR(100)    NOT NULL COMMENT 'BCrypt 密码散列',
    `real_name`  VARCHAR(50)     NOT NULL COMMENT '真实姓名',
    `role`       VARCHAR(20)     NOT NULL COMMENT '角色：grid-网格员，doctor-社区医生',
    `community`  VARCHAR(64)              DEFAULT NULL COMMENT '所属社区',
    `phone`      VARCHAR(20)              DEFAULT NULL COMMENT '联系电话',
    `status`     TINYINT         NOT NULL DEFAULT 1 COMMENT '状态：0-停用，1-启用',
    `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`    TINYINT         NOT NULL DEFAULT 0 COMMENT '逻辑删除：0-未删除，1-已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_community_username` (`username`),
    KEY `idx_role` (`role`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='社区工作人员表';

-- -------------------------------------------------------------
-- 2. 社区工单表
--    SOS、严重漏服、心率异常、设备离线等事件自动生成工单，
--    按风险等级设定 SLA 时限，超时未接单自动升级并重新派单。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `community_work_order`
(
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `order_no`      VARCHAR(32)     NOT NULL COMMENT '工单号，如 WO202611100001',
    `elder_id`      BIGINT UNSIGNED          DEFAULT NULL COMMENT '老人ID',
    `elder_name`    VARCHAR(50)              DEFAULT NULL COMMENT '老人姓名（冗余，便于列表展示）',
    `elder_phone`   VARCHAR(20)              DEFAULT NULL COMMENT '老人联系电话',
    `source`        VARCHAR(20)     NOT NULL COMMENT '来源：sos-呼救，missed-漏服，heart-心率异常，device-设备异常，manual-手动创建',
    `title`         VARCHAR(128)    NOT NULL COMMENT '工单标题',
    `content`       VARCHAR(500)             DEFAULT NULL COMMENT '事件详情',
    `risk_level`    VARCHAR(10)     NOT NULL DEFAULT 'medium' COMMENT '风险等级：high/medium/low',
    `assignee_id`   BIGINT UNSIGNED          DEFAULT NULL COMMENT '处理人ID（community_user.id）',
    `assignee_name` VARCHAR(50)              DEFAULT NULL COMMENT '处理人姓名',
    `assignee_role` VARCHAR(20)              DEFAULT NULL COMMENT '处理人角色：grid/doctor',
    `status`        TINYINT         NOT NULL DEFAULT 0 COMMENT '状态：0-待接单，1-处理中，2-已完成，3-已超时',
    `sla_minutes`   INT             NOT NULL DEFAULT 60 COMMENT 'SLA 时限（分钟）',
    `deadline`      DATETIME                 DEFAULT NULL COMMENT 'SLA 截止时间',
    `accept_time`   DATETIME                 DEFAULT NULL COMMENT '接单时间',
    `finish_time`   DATETIME                 DEFAULT NULL COMMENT '完成时间',
    `finish_remark` VARCHAR(500)             DEFAULT NULL COMMENT '处理结果备注',
    `create_time`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_no` (`order_no`),
    KEY `idx_status_deadline` (`status`, `deadline`),
    KEY `idx_assignee_status` (`assignee_id`, `status`),
    KEY `idx_elder` (`elder_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='社区协同工单表';

-- -------------------------------------------------------------
-- 3. IoT 设备表
--    智能药盒负责开盒检测，智能手环负责心率/跌倒/SOS 上报。
--    真实设备与网页模拟器共用同一套上报协议。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `iot_device`
(
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `device_sn`   VARCHAR(64)     NOT NULL COMMENT '设备序列号',
    `elder_id`    BIGINT UNSIGNED          DEFAULT NULL COMMENT '绑定老人ID',
    `device_type` VARCHAR(20)     NOT NULL COMMENT '设备类型：box-智能药盒，band-智能手环',
    `device_name` VARCHAR(64)              DEFAULT NULL COMMENT '设备名称',
    `model`       VARCHAR(64)              DEFAULT NULL COMMENT '型号',
    `status`      TINYINT         NOT NULL DEFAULT 1 COMMENT '在线状态：0-离线，1-在线',
    `battery`     INT                      DEFAULT 100 COMMENT '电量百分比',
    `firmware`    VARCHAR(32)              DEFAULT NULL COMMENT '固件版本',
    `last_seen`   DATETIME                 DEFAULT NULL COMMENT '最近一次上报时间',
    `created_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_device_sn` (`device_sn`),
    KEY `idx_elder` (`elder_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='IoT 设备表';

-- -------------------------------------------------------------
-- 4. IoT 事件表
--    设备上报的原始事件流水：开盒、心率、体温、跌倒、SOS、离线。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `iot_event`
(
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `device_sn`  VARCHAR(64)     NOT NULL COMMENT '设备序列号',
    `elder_id`   BIGINT UNSIGNED          DEFAULT NULL COMMENT '老人ID',
    `event_type` VARCHAR(20)     NOT NULL COMMENT '事件类型：box_open-开盒，heart_rate-心率，temp-体温，fall-跌倒，sos-呼救，offline-离线',
    `value_int`  INT                      DEFAULT NULL COMMENT '数值型指标（心率/体温等）',
    `value_text` VARCHAR(255)             DEFAULT NULL COMMENT '文本说明',
    `level`      VARCHAR(10)     NOT NULL DEFAULT 'normal' COMMENT '事件级别：normal/warning/danger',
    `handled`    TINYINT         NOT NULL DEFAULT 0 COMMENT '是否已联动处理：0-否，1-是',
    `create_time` DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上报时间',
    PRIMARY KEY (`id`),
    KEY `idx_device_time` (`device_sn`, `create_time`),
    KEY `idx_elder_type` (`elder_id`, `event_type`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='IoT 设备事件流水表';

-- -------------------------------------------------------------
-- 5. 演示账号与演示设备（密码均为 123456）
-- -------------------------------------------------------------
INSERT INTO `community_user` (`username`, `password`, `real_name`, `role`, `community`, `phone`)
SELECT 'grid01', '$2a$10$AkLfvAo4GxjbRiwmrmp3HOWbrErSdKIvhsaTYPrI7zPTzFaND6gCm', '张敏', 'grid', '朝阳社区', '13900000001'
WHERE NOT EXISTS(SELECT 1 FROM `community_user` WHERE `username` = 'grid01');

INSERT INTO `community_user` (`username`, `password`, `real_name`, `role`, `community`, `phone`)
SELECT 'doctor01', '$2a$10$AkLfvAo4GxjbRiwmrmp3HOWbrErSdKIvhsaTYPrI7zPTzFaND6gCm', '陈医生', 'doctor', '朝阳社区', '13900000002'
WHERE NOT EXISTS(SELECT 1 FROM `community_user` WHERE `username` = 'doctor01');

INSERT INTO `iot_device` (`device_sn`, `elder_id`, `device_type`, `device_name`, `model`, `status`, `battery`, `firmware`, `last_seen`)
SELECT 'BOX-WXL-001', 1, 'box', '王秀兰的智能药盒', 'MedBox S1', 1, 86, 'v2.3.1', NOW()
WHERE NOT EXISTS(SELECT 1 FROM `iot_device` WHERE `device_sn` = 'BOX-WXL-001');

INSERT INTO `iot_device` (`device_sn`, `elder_id`, `device_type`, `device_name`, `model`, `status`, `battery`, `firmware`, `last_seen`)
SELECT 'BAND-WXL-001', 1, 'band', '王秀兰的智能手环', 'CareBand W2', 1, 72, 'v1.8.0', NOW()
WHERE NOT EXISTS(SELECT 1 FROM `iot_device` WHERE `device_sn` = 'BAND-WXL-001');

INSERT INTO `iot_device` (`device_sn`, `elder_id`, `device_type`, `device_name`, `model`, `status`, `battery`, `firmware`, `last_seen`)
SELECT 'BOX-LJG-001', 2, 'box', '李建国的智能药盒', 'MedBox S1', 1, 91, 'v2.3.1', NOW()
WHERE NOT EXISTS(SELECT 1 FROM `iot_device` WHERE `device_sn` = 'BOX-LJG-001');

INSERT INTO `iot_device` (`device_sn`, `elder_id`, `device_type`, `device_name`, `model`, `status`, `battery`, `firmware`, `last_seen`)
SELECT 'BAND-LJG-001', 2, 'band', '李建国的智能手环', 'CareBand W2', 1, 64, 'v1.8.0', NOW()
WHERE NOT EXISTS(SELECT 1 FROM `iot_device` WHERE `device_sn` = 'BAND-LJG-001');

INSERT INTO `iot_device` (`device_sn`, `elder_id`, `device_type`, `device_name`, `model`, `status`, `battery`, `firmware`, `last_seen`)
SELECT 'BOX-ZGF-001', 3, 'box', '张桂芳的智能药盒', 'MedBox S1', 1, 78, 'v2.3.1', NOW()
WHERE NOT EXISTS(SELECT 1 FROM `iot_device` WHERE `device_sn` = 'BOX-ZGF-001');

INSERT INTO `iot_device` (`device_sn`, `elder_id`, `device_type`, `device_name`, `model`, `status`, `battery`, `firmware`, `last_seen`)
SELECT 'BAND-ZGF-001', 3, 'band', '张桂芳的智能手环', 'CareBand W2', 1, 59, 'v1.8.0', NOW()
WHERE NOT EXISTS(SELECT 1 FROM `iot_device` WHERE `device_sn` = 'BAND-ZGF-001');

-- IoT 自动告警会把"心率异常：132 bpm（设备自动告警）"这类说明写入 event_type，
-- 原 varchar(20) 长度不足会触发 Data too long，这里统一放宽到 64。
ALTER TABLE `emergency_event`
    MODIFY COLUMN `event_type` varchar(64) DEFAULT 'SOS' COMMENT '事件类型';
