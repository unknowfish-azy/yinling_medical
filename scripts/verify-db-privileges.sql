-- 数据库最小权限审计查询（只读）
-- 期望：
-- 1) ylysh_app 仅有 SELECT/INSERT/UPDATE/DELETE；
-- 2) ylysh_flyway 有 DDL，但不应长期用于业务连接；
-- 3) ylysh_backup 仅本机，只有 SELECT/LOCK TABLES/SHOW VIEW/EVENT/TRIGGER；
-- 4) 不存在 root@'%'。

SELECT user, host FROM mysql.user
WHERE user IN ('ylysh_app', 'ylysh_flyway', 'ylysh_backup', 'root')
ORDER BY user, host;

SHOW GRANTS FOR 'ylysh_app'@'%';
SHOW GRANTS FOR 'ylysh_flyway'@'%';
SHOW GRANTS FOR 'ylysh_backup'@'localhost';

SELECT grantee, privilege_type
FROM information_schema.schema_privileges
WHERE table_schema = 'ylysh_db'
ORDER BY grantee, privilege_type;

SELECT COUNT(*) AS remote_root_count
FROM mysql.user
WHERE user = 'root' AND host = '%';