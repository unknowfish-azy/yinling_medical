-- 银铃药守数据库最小权限配置
-- 目标库：ylysh_db
-- 占位符由 scripts/apply-db-least-privilege.ps1 注入；不要直接把明文密码提交到仓库。
-- 执行身份：MySQL root（仅破窗/变更窗口使用）

-- 1. 业务运行账号：只保留 DML，禁止 DDL/DROP
CREATE USER IF NOT EXISTS 'ylysh_app'@'%' IDENTIFIED BY '${APP_PASSWORD}';
ALTER USER 'ylysh_app'@'%' IDENTIFIED BY '${APP_PASSWORD}';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'ylysh_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON ylysh_db.* TO 'ylysh_app'@'%';

-- 2. Flyway 迁移账号：仅迁移窗口使用，保留必要 DDL
CREATE USER IF NOT EXISTS 'ylysh_flyway'@'%' IDENTIFIED BY '${FLYWAY_PASSWORD}';
ALTER USER 'ylysh_flyway'@'%' IDENTIFIED BY '${FLYWAY_PASSWORD}';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'ylysh_flyway'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
    ON ylysh_db.* TO 'ylysh_flyway'@'%';

-- 3. 备份账号：仅本机，只读 + 锁表
CREATE USER IF NOT EXISTS 'ylysh_backup'@'localhost' IDENTIFIED BY '${BACKUP_PASSWORD}';
ALTER USER 'ylysh_backup'@'localhost' IDENTIFIED BY '${BACKUP_PASSWORD}';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'ylysh_backup'@'localhost';
GRANT SELECT, LOCK TABLES, SHOW VIEW, EVENT, TRIGGER
    ON ylysh_db.* TO 'ylysh_backup'@'localhost';

-- 4. 移除远程 root；保留 root@localhost 作为本机破窗账号
DROP USER IF EXISTS 'root'@'%';

FLUSH PRIVILEGES;