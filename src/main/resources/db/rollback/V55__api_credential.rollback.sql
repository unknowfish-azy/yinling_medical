-- =============================================================================
-- V55 回滚：删除第三方 API 凭证管理相关表
--
-- 对应升级: V55__api_credential.sql
-- 说明    : Flyway 社区版无 undo，需手工执行；执行前请确认不再需要凭证数据。
-- =============================================================================

SET NAMES utf8mb4;

DROP TABLE IF EXISTS `sys_credential_audit`;
DROP TABLE IF EXISTS `sys_api_credential`;
