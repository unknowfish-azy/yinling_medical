-- =============================================================================
-- V55 第三方 API 凭证管理：密文存储 + 操作审计
--
-- 目标库 : MySQL 8.0+（InnoDB / utf8mb4）
-- 用途   : 管理层密钥中台落库。密钥一律以 AES-256-GCM 密文存储，库内禁止明文；
--          中转服务按 credential_id 取密文解密后注入 Authorization，密钥不出管理层。
--
-- 安全约束 :
--   1) secret_cipher / dek_cipher 均为 Base64(IV||密文||Tag)，无任何明文；
--   2) secret_mask 仅用于展示，形如 sk-28a7****37；
--   3) 删除凭证时必须同时清空 dek_cipher 与 secret_cipher，使密文不可解；
--   4) 审计明细 detail 禁止写入密钥明文。
--
-- 回滚 : 见 db/rollback/V55__api_credential.rollback.sql
-- =============================================================================

SET NAMES utf8mb4;

-- 凭证主表
CREATE TABLE IF NOT EXISTS `sys_api_credential` (
    `id`            BIGINT       PRIMARY KEY AUTO_INCREMENT,
    `name`          VARCHAR(64)  NOT NULL                COMMENT '凭证名称（管理员可读）',
    `provider`      VARCHAR(32)  NOT NULL DEFAULT 'custom' COMMENT 'official=官方模型 / custom=私有模型',
    `channel`       VARCHAR(32)  NOT NULL DEFAULT 'llm'  COMMENT '渠道：llm/feishu/huawei/...',
    `endpoint`      VARCHAR(512) NOT NULL DEFAULT ''      COMMENT '第三方接口地址（自定义 URL）',
    `model`         VARCHAR(128) NOT NULL DEFAULT ''      COMMENT '模型标识',
    `secret_cipher` VARCHAR(1024) NOT NULL                COMMENT 'AES-256-GCM 密文（Base64，含 IV）',
    `dek_cipher`    VARCHAR(512) NOT NULL                 COMMENT '被 KEK 包裹的 DEK（Base64，含 IV）',
    `secret_mask`   VARCHAR(64)  NOT NULL                 COMMENT '密钥掩码，如 sk-28a7****37',
    `key_version`   INT          NOT NULL DEFAULT 1       COMMENT '密钥版本，轮换时递增',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'DISABLED' COMMENT 'ACTIVE/DISABLED/DELETED',
    `last_used_at`  DATETIME     NULL                    COMMENT '最近一次中转调用时间',
    `remark`        VARCHAR(255) NOT NULL DEFAULT ''      COMMENT '备注',
    `created_by`    VARCHAR(64)  NOT NULL DEFAULT 'system' COMMENT '创建人',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY `idx_channel_status` (`channel`, `status`),
    KEY `idx_provider` (`provider`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='第三方 API 凭证（密文存储）';

-- 操作审计表
CREATE TABLE IF NOT EXISTS `sys_credential_audit` (
    `id`            BIGINT      PRIMARY KEY AUTO_INCREMENT,
    `credential_id` BIGINT      NOT NULL                COMMENT '凭证ID',
    `action`        VARCHAR(24) NOT NULL                COMMENT 'CREATE/UPDATE/ENABLE/DISABLE/DELETE/TEST/RELAY',
    `operator`      VARCHAR(64) NOT NULL DEFAULT 'system' COMMENT '操作人',
    `result`        VARCHAR(16) NOT NULL                COMMENT 'SUCCESS/FAIL',
    `detail`        VARCHAR(512) NOT NULL DEFAULT ''     COMMENT '明细（禁止明文）',
    `created_at`    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY `idx_credential` (`credential_id`),
    KEY `idx_action` (`action`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='凭证操作审计';

-- -----------------------------------------------------------------------------
-- 升级后自检（只读）
-- -----------------------------------------------------------------------------
-- SHOW COLUMNS FROM `sys_api_credential`;   -- 确认无明文字段
-- SELECT COUNT(*) FROM `sys_api_credential`; -- 期望 0（未初始化）
-- =============================================================================
-- 版本: V55__api_credential.sql | 生成: 2026-12-14 +08:00
-- =============================================================================
