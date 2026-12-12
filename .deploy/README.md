# .deploy 部署说明

本目录存放**目标机本地部署脚本与手工 SQL**，不纳入版本库（`.gitignore` 排除，目录内含 SSH 私钥）。

## 目录结构

| 路径 | 用途 |
| --- | --- |
| `server/r1_deploy.sh` | 目标机（47.110.73.0）部署命令集：check / backup / switch / verify / rollback / all |
| `server/docker-compose.yml` | 容器编排（api / mysql / web） |
| `server/nginx.conf` | 反向代理配置 |
| `server/sql/*.sql` | 手工初始化 / 一次性升级脚本（**非 Flyway 管理**） |

> 版本化数据库迁移的唯一入口是 `src/main/resources/db/migration`（V1–V40），由应用启动时 Flyway 自动执行。`server/sql/` 仅用于历史环境的一次性初始化或补升级。

## server/sql 执行上下文要求

### 1. 目标库与连接上下文

- 目标库：`ylysh_db`（MySQL 8.0）。
- 每个脚本**已内置** `USE \`ylysh_db\`;`，可直接执行，无需外部选库；也可显式 `mysql ... ylysh_db < 脚本`。
- 缺失 `USE` 会导致 `ERROR 1046 No database selected`（03/08/09 曾因此失败，已修复）。

### 2. 执行顺序与依赖关系

必须按文件名顺序执行，禁止乱序：

| 顺序 | 脚本 | 前置依赖 | 说明 |
| --- | --- | --- | --- |
| 1 | `01-schema.sql` | 无 | 全量建表，含 `DROP TABLE`（仅初始化执行） |
| 2 | `02-sos-table.sql` | 01 | 需 `elder` 表 |
| 3 | `03-upgrade-agent.sql` | 01 | 添加 `elder.community`、`elder.nurse_id` |
| 4 | `04-upgrade-features.sql` | 01 | 需 `elder` 表 |
| 5 | `05-upgrade-location.sql` | **03** | 依赖 `elder.community` 列 |
| 6 | `06-upgrade-community-iot.sql` | 01 | 需 `community` 表 |
| 7 | `07-upgrade-security.sql` | 01 | 需 `elder` / `family_member` / `community` |
| 8 | `08-upgrade-notify.sql` | 无 | 独立建 `notify_preference` / `notify_log` |
| 9 | `09-upgrade-evidence.sql` | 01 | 需 `voice_report` 表 |

### 3. 变量作用域

- `04` / `05` / `07` 使用会话级变量 `@col_exists` / `@ddl` 配合 `PREPARE` 实现幂等加列。
- 会话变量仅在**单一数据库连接**内有效，禁止跨连接拆分执行；用 `mysql < 文件` 单连接执行即满足。

### 4. 事务边界

- 脚本仅含 DDL 与初始化 DML，**未使用** `START TRANSACTION` / `COMMIT` / `ROLLBACK`。
- MySQL DDL 会隐式提交，无法包裹事务；脚本不具备原子回滚能力。执行前请先备份（`r1_deploy.sh backup`）。
- `01-schema.sql` 含 `DROP TABLE`，重复执行会清空对应表，**仅首次初始化**使用。

### 5. 权限要求

| 脚本 | 所需权限 |
| --- | --- |
| `01-schema.sql` | `CREATE`（建库建表）、`DROP`、`INDEX`、`INSERT` |
| 其余脚本 | `ALTER`、`CREATE`、`INDEX`、`INSERT` |

生产执行须使用具备上述权限的账号（部署脚本通过 `DB_ROOT_PASSWORD` 读取 root 凭证）。

## 执行方式

```bash
# 目标机容器内（推荐）
for f in .deploy/server/sql/*.sql; do
  docker exec -i yinling-mysql mysql -uroot -p"$DB_ROOT_PASSWORD" \
    --default-character-set=utf8mb4 < "$f"
done

# 或本地客户端
mysql --host=127.0.0.1 --port=3307 --user=root --default-character-set=utf8mb4 \
  < .deploy/server/sql/01-schema.sql
```

验证：按序执行 9 个脚本后应全部成功，库内应建成 18 张表（可用 `information_schema.tables` 核对）。
