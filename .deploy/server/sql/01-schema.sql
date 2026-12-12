-- =============================================================
-- 银铃药守 —— 适老化用药安全与关怀系统
-- 数据库初始化脚本（MySQL 8.0+）
-- =============================================================

CREATE DATABASE IF NOT EXISTS `ylysh_db`
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_general_ci;

USE `ylysh_db`;

-- -------------------------------------------------------------
-- 1. 用药计划表
--    说明：一条记录对应"一位老人、一种药、一个提醒时间点"。
--         若同一种药每日需提醒多次，则拆成多条记录（remind_time 不同）。
-- -------------------------------------------------------------
DROP TABLE IF EXISTS `medication_plan`;

CREATE TABLE `medication_plan`
(
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `elder_id`      BIGINT UNSIGNED NOT NULL COMMENT '老人ID（关联老人表，当前阶段仅存ID）',
    `medicine_name` VARCHAR(128)    NOT NULL COMMENT '药品名称',
    `dosage`        VARCHAR(64)              DEFAULT NULL COMMENT '单次剂量，如 1片 / 5ml',
    `remind_time`   TIME            NOT NULL COMMENT '每日提醒时间，如 08:00:00',
    `status`        TINYINT         NOT NULL DEFAULT 1 COMMENT '状态：0-停用，1-启用，2-已完成',
    `last_remind_date` DATE                  DEFAULT NULL COMMENT '最近一次提醒日期，用于每日重复提醒去重',
    `remark`        VARCHAR(255)             DEFAULT NULL COMMENT '备注（用药禁忌、医嘱等）',
    `stock_quantity` INT                     DEFAULT NULL COMMENT '剩余库存（按最小单位计）',
    `units_per_dose` INT            NOT NULL DEFAULT 1 COMMENT '每次用量（最小单位）',
    `deleted`       TINYINT         NOT NULL DEFAULT 0 COMMENT '逻辑删除：0-未删除，1-已删除',
    `created_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_elder_status` (`elder_id`, `status`),
    KEY `idx_remind_time` (`remind_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='用药计划表';

-- -------------------------------------------------------------
-- 2. 语音上报记录表
--    说明：边缘端（Atlas 200I DK A2）录音上传后写入一条记录，
--         后续由 ASR 转写、内容审核回填 asr_text / moderation_* 字段。
-- -------------------------------------------------------------
DROP TABLE IF EXISTS `voice_report`;

CREATE TABLE `voice_report`
(
    `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `elder_id`          BIGINT UNSIGNED NOT NULL COMMENT '老人ID',
    `plan_id`           BIGINT UNSIGNED          DEFAULT NULL COMMENT '关联的用药计划ID（可为空）',
    `device_sn`         VARCHAR(64)              DEFAULT NULL COMMENT '上报设备编号（Atlas 开发板 SN）',
    `audio_path`        VARCHAR(500)    NOT NULL COMMENT '音频存储路径 / OBS URL',
    `audio_duration`    INT                      DEFAULT NULL COMMENT '音频时长（毫秒）',
    `asr_text`          TEXT                     DEFAULT NULL COMMENT 'ASR 语音识别文本',
    `moderation_result` TINYINT                  DEFAULT NULL COMMENT '内容审核结论：0-通过，1-疑似，2-违规，3-审核失败',
    `moderation_label`  VARCHAR(128)             DEFAULT NULL COMMENT '内容审核命中标签，如 normal/politics/abuse',
    `photo_path`        VARCHAR(500)             DEFAULT NULL COMMENT '服药照片路径（证据链）',
    `evidence_type`     VARCHAR(16)              DEFAULT NULL COMMENT '取证方式：voice-语音，photo-照片，both-双因子',
    `status`            TINYINT         NOT NULL DEFAULT 0 COMMENT '处理状态：0-待确认，1-转写中，2-审核中，3-已确认（老人确认服药），4-失败，5-需关注，6-疑似漏服，7-严重漏服',
    `error_msg`         VARCHAR(255)             DEFAULT NULL COMMENT '失败原因',
    `created_at`        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_elder_created` (`elder_id`, `created_at`),
    KEY `idx_plan_id` (`plan_id`),
    KEY `idx_status` (`status`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='语音上报记录表';

-- ----------------------------
-- 老人信息表：家属端绑定的对象
-- ----------------------------
CREATE TABLE `elder`
(
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `name`       VARCHAR(50)     NOT NULL COMMENT '老人姓名',
    `age`        INT                      DEFAULT NULL COMMENT '年龄',
    `phone`      VARCHAR(20)              DEFAULT NULL COMMENT '联系电话',
    `username`   VARCHAR(50)              DEFAULT NULL COMMENT '老人端登录账号',
    `password`   VARCHAR(100)             DEFAULT NULL COMMENT '老人端登录密码（BCrypt 散列）',
    `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`    TINYINT         NOT NULL DEFAULT 0 COMMENT '逻辑删除：0-未删除，1-已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_elder_username` (`username`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='老人信息表';

-- ----------------------------
-- 家属账号表：密码使用 BCrypt 散列存储
-- ----------------------------
CREATE TABLE `family_user`
(
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `username`   VARCHAR(50)     NOT NULL COMMENT '登录账号',
    `password`   VARCHAR(100)    NOT NULL COMMENT 'BCrypt 密码散列',
    `nickname`   VARCHAR(50)              DEFAULT NULL COMMENT '家属称呼，如“大女儿”',
    `phone`      VARCHAR(20)              DEFAULT NULL COMMENT '手机号',
    `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`    TINYINT         NOT NULL DEFAULT 0 COMMENT '逻辑删除：0-未删除，1-已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='家属账号表';

-- ----------------------------
-- 家属-老人绑定表：一个家属可绑定多个老人
-- ----------------------------
CREATE TABLE `family_elder`
(
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`    BIGINT UNSIGNED NOT NULL COMMENT '家属账号ID',
    `elder_id`   BIGINT UNSIGNED NOT NULL COMMENT '老人ID',
    `relation`   VARCHAR(20)              DEFAULT '家属' COMMENT '关系，如 女儿/儿子',
    `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '绑定时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_elder` (`user_id`, `elder_id`),
    KEY `idx_elder` (`elder_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='家属与老人绑定关系表';
