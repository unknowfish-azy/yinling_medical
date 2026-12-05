-- V32 用药方案版本化回滚脚本（高风险，仅维护窗口执行）
-- 会永久删除 medication_plan_version 全部历史，请先完成备份：
--   mysqldump -uroot -p --single-transaction --databases ylysh_db > ylysh_db_before_u32.sql
--
-- 执行顺序：
--   1. 本脚本
--   2. DELETE FROM flyway_schema_history WHERE version = '32';（仅手工回退时需要）
--   3. 重启应用，确认 Flyway 校验通过

DROP TABLE IF EXISTS medication_plan_version;

ALTER TABLE medication_plan
    DROP COLUMN effective_to,
    DROP COLUMN effective_from,
    DROP COLUMN version;