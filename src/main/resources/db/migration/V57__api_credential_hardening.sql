-- =============================================================================
-- V57 密钥中转加固：调用方白名单、失败阈值与审计溯源字段
--
-- 目标库 : MySQL 8.0+（InnoDB / utf8mb4）
-- 用途   :
--   1) allowed_callers：凭证级调用方白名单，令牌泄露后也不能被任意调用方使用；
--   2) consecutive_failures：健康探测连续失败计数，避免单次网络抖动即禁用；
--   3) 审计补充 source_ip / request_path，中转行为可追溯到来源与目标路径。
--
-- 安全约束 :
--   1) 不新增任何明文字段；
--   2) allowed_callers 只存调用方标识，不存密钥；
--   3) 历史数据默认不限制调用方（allowed_callers 为空），失败计数从 0 起算。
--
-- 回滚 : 见 db/rollback/V57__api_credential_hardening.rollback.sql
-- =============================================================================

SET NAMES utf8mb4;

ALTER TABLE `sys_api_credential`
    ADD COLUMN `allowed_callers`      VARCHAR(512) NOT NULL DEFAULT '' COMMENT '允许调用中转的调用方标识（逗号分隔），空=不限制' AFTER `model`,
    ADD COLUMN `consecutive_failures` INT          NOT NULL DEFAULT 0  COMMENT '健康探测连续失败次数，成功清零' AFTER `key_version`;

ALTER TABLE `sys_credential_audit`
    ADD COLUMN `source_ip`    VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '来源IP，中转调用溯源' AFTER `detail`,
    ADD COLUMN `request_path` VARCHAR(255) NOT NULL DEFAULT '' COMMENT '中转目标路径，禁止记录密钥' AFTER `source_ip`;

-- -----------------------------------------------------------------------------
-- 升级后自检（只读）
-- -----------------------------------------------------------------------------
-- SHOW COLUMNS FROM `sys_api_credential`;   -- 确认 allowed_callers / consecutive_failures
-- SHOW COLUMNS FROM `sys_credential_audit`; -- 确认 source_ip / request_path
-- =============================================================================
-- 版本: V57__api_credential_hardening.sql | 生成: 2026-12-15 +08:00
-- =============================================================================
