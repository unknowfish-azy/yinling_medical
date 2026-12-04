-- 回滚脚本：V14__eda_task_runtime.sql
--
-- 用法（手工执行，禁止自动 downgrade）：
--   mysql -h <host> -u <user> -p <db> < src/main/resources/db/rollback/V14__eda_task_runtime.rollback.sql
--
-- 执行前必须先备份，否则回放证据与审计留痕不可恢复：
--   mysqldump -h <host> -u <user> -p <db> \
--     eda_task eda_task_attempt eda_task_step eda_task_event > eda-task-backup-$(date +%Y%m%d).sql
--
-- 顺序：先删从表再删主表（本组表未建外键，靠顺序保证语义正确）。
-- 适用场景：迁移失败需要退回旧镜像、且该环境尚未对外提供服务。
-- 已产生真实任务的环境不建议回滚——表可以重建，历史无法重建。

DROP TABLE IF EXISTS `eda_task_event`;
DROP TABLE IF EXISTS `eda_task_step`;
DROP TABLE IF EXISTS `eda_task_attempt`;
DROP TABLE IF EXISTS `eda_task`;

-- 回滚后 flyway_schema_history 中的 V14 记录需手工删除，
-- 否则重新部署到旧版本时 Flyway 会因「已应用但脚本缺失」而校验失败：
--   DELETE FROM flyway_schema_history WHERE version = '14';
