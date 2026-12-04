-- 回滚脚本：V15__eda_evolution.sql
--
-- 用法（手工执行，禁止自动 downgrade）：
--   mysql -h <host> -u <user> -p <db> < src/main/resources/db/rollback/V15__eda_evolution.rollback.sql
--
-- 执行前必须先备份。这张表存的是「哪个候选版本在哪次评测里赢过基线」，
-- 删掉之后历史结论无法复算，只能重跑：
--   mysqldump -h <host> -u <user> -p <db> \
--     eda_candidate eda_promotion eda_eval_run > eda-evolution-backup-$(date +%Y%m%d).sql
--
-- 注意：回滚本表不会改回运行期行为，但会让 EdaConfigResolver 查不到 ACTIVE 晋级记录，
-- 灰度中的候选随之失效、全部任务落回 baseline。这也是「一键回滚」的兜底路径。

DROP TABLE IF EXISTS `eda_eval_run`;
DROP TABLE IF EXISTS `eda_promotion`;
DROP TABLE IF EXISTS `eda_candidate`;

-- 回滚后同上，需手工清掉本次迁移记录：
--   DELETE FROM flyway_schema_history WHERE version = '15';
