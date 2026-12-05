# 数据库最小权限配置与审计

- 版本：2026-12-05
- 目标库：`ylysh_db`
- 当前状态：`ylysh_app` 拥有 `ALL PRIVILEGES ON ylysh_db.*`；存在 `root@'%'`
- 目标状态：运行账号只读/写业务数据；迁移账号独立；备份账号仅本机；root 仅本机破窗
- 执行状态：脚本就绪，生产落地需变更窗口；本文件不替代变更审批

## 一、账号与权限边界

| 账号 | 来源 | 允许权限 | 禁止权限 | 用途 |
| --- | --- | --- | --- | --- |
| `ylysh_app` | 应用容器 | `SELECT/INSERT/UPDATE/DELETE ON ylysh_db.*` | DDL、DROP、GRANT、全局权限 | 业务运行 |
| `ylysh_flyway` | 迁移窗口 | `SELECT/INSERT/UPDATE/DELETE/CREATE/ALTER/DROP/INDEX/REFERENCES ON ylysh_db.*` | GRANT、全局权限、业务连接 | Flyway 迁移 |
| `ylysh_backup` | 本机 only | `SELECT/LOCK TABLES/SHOW VIEW/EVENT/TRIGGER ON ylysh_db.*` | 写、DDL、远程 | 备份 |
| `root` | 本机 only | 全部 | 远程登录 | 破窗运维 |

边界规则：

1. 应用运行账号不得执行 DDL；`ALTER/DROP/TRUNCATE` 一律由迁移账号在变更窗口执行。
2. Flyway 账号不得长期作为应用数据源；只在启动迁移时使用。
3. 备份账号只允许 `localhost`，不得从应用容器或公网连接。
4. `root@'%'` 必须移除；破窗使用 `root@localhost` 或云控制台。
5. 任何权限变更必须留变更单、执行人、前后 `SHOW GRANTS` 证据。

## 二、落地前置条件

> **关键顺序**：先让 Flyway 使用 `ylysh_flyway`，再回收 `ylysh_app` 的 DDL；否则应用启动执行迁移会失败。

1. 完成全量备份，并验证备份文件非空。
2. 在 `.env` 或密钥系统增加：
   - `SPRING_FLYWAY_USER=ylysh_flyway`
   - `SPRING_FLYWAY_PASSWORD=<强密码>`
   - `DB_APP_PASSWORD=<强密码>`
   - `DB_FLYWAY_PASSWORD=<强密码>`
   - `DB_BACKUP_PASSWORD=<强密码>`
3. 确认应用当前没有待执行迁移，或有迁移窗口。
4. 在预发先执行本流程，确认应用可启动、V32 可迁移。
5. 记录变更前 `SHOW GRANTS`。

## 三、执行步骤

### 3.1 备份

```bash
ssh root@47.110.73.0
cd /opt/yinling
TS=$(date +%Y%m%d-%H%M%S)
docker exec yinling-mysql sh -c \
  'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --routines --triggers ylysh_db' \
  | gzip > backups/pre-db-grants-$TS.sql.gz
test -s backups/pre-db-grants-$TS.sql.gz && echo "backup ok"
```

### 3.2 干跑

在受控终端设置环境变量后执行：

```powershell
$env:MYSQL_ROOT_PASSWORD = "<root 密码>"
$env:DB_APP_PASSWORD = "<应用密码>"
$env:DB_FLYWAY_PASSWORD = "<迁移密码>"
$env:DB_BACKUP_PASSWORD = "<备份密码>"
pwsh -NoProfile -File scripts/apply-db-least-privilege.ps1 -DryRun
```

干跑只输出脱敏 SQL，不连接数据库。

### 3.3 应用

```powershell
pwsh -NoProfile -File scripts/apply-db-least-privilege.ps1 -Container yinling-mysql
```

脚本通过容器内 `MYSQL_PWD` 执行，不把密码写入 SQL 文件；临时 SQL 在结束后删除。

### 3.4 重启与迁移

```bash
cd /opt/yinling
docker compose up -d --force-recreate api
docker compose logs --tail=100 api | grep -E "Flyway|Migrating|Successfully applied|ERROR"
curl -fsS http://127.0.0.1:8080/actuator/health
```

若 `SPRING_FLYWAY_USER` 未生效，先修正配置再继续，不得回退为 `ylysh_app` 执行 DDL。

## 四、审计校验

```bash
docker exec -i yinling-mysql sh -c \
  'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4' \
  < scripts/verify-db-privileges.sql
```

通过标准：

| 检查 | 期望 |
| --- | --- |
| `ylysh_app` 权限 | 仅 `SELECT/INSERT/UPDATE/DELETE`，无 `ALL`、无 DDL |
| `ylysh_flyway` 权限 | 仅 `ylysh_db.*` 的必要 DDL/DML，无 `GRANT` |
| `ylysh_backup` 主机 | 仅 `localhost` |
| `remote_root_count` | `0` |
| 应用连接身份 | `information_schema.processlist` 中业务连接为 `ylysh_app` |
| 应用健康 | `/actuator/health` 为 `UP` |
| Flyway | `SELECT MAX(version) FROM flyway_schema_history WHERE success=1` 符合清单 |

补充查询：

```sql
SELECT user, host, command, db
FROM information_schema.processlist
WHERE db = 'ylysh_db';
```

## 五、回滚

仅在应用无法启动且确认由权限引起时使用：

```sql
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
    ON ylysh_db.* TO 'ylysh_app'@'%';
```

回滚后必须：

1. 记录回滚原因与时间；
2. 恢复 `SPRING_FLYWAY_USER` 配置前状态；
3. 24 小时内重新安排变更，不得长期保留 DDL 权限；
4. 若误删远程 root，需通过云控制台或本机 root 恢复，禁止直接开放 `root@'%'` 长期使用。

## 六、风险与注意事项

| 风险 | 影响 | 控制 |
| --- | --- | --- |
| Flyway 仍用 `ylysh_app` | 启动迁移失败 | 先配置 `SPRING_FLYWAY_*` 并预发验证 |
| 运行账号仍有未发现的 DDL 依赖 | 功能报错 | 预发全链路回归；日志监控 `Access denied` |
| `DROP root@'%'` 影响现有运维脚本 | 远程运维中断 | 改用本机/云控制台；保留破窗流程 |
| 密码进入命令历史 | 泄露 | 使用受控终端、临时环境变量、执行后清理 |
| 权限回收未审计 | 无法追责 | 保存前后 `SHOW GRANTS` 与变更单 |

## 七、责任与验收

| 角色 | 职责 |
| --- | --- |
| OPS | 备份、执行、重启、恢复演练 |
| SEC | 权限边界评审、审计抽查 |
| BE | 确认应用无 DDL 依赖、Flyway 配置 |
| QA | 预发与生产核心链路回归 |
| RM | 变更窗口、回滚批准 |

验收证据：

- [ ] 变更前/后 `SHOW GRANTS`
- [ ] 备份文件与大小
- [ ] `verify-db-privileges.sql` 输出
- [ ] 应用健康检查与核心链路
- [ ] Flyway 版本
- [ ] 变更单与执行人签字