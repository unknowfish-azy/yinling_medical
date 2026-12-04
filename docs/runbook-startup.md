# 启动脚本使用说明（银铃药守后端）

适用：`e:\ICT\Medical`（Spring Boot 3.3.5 + JDK 17 + MySQL 8 + Flyway）。
目标：一条命令完成「加载配置 → 校验依赖 → 校验数据库凭据 → 启动 → 健康检查」，敏感信息全部来自环境变量/本地 env 文件。

## 1. 文件清单

| 文件 | 用途 |
| --- | --- |
| `scripts/start-app.ps1` | Windows / PowerShell 启动器 |
| `scripts/start-app.sh` | Linux / macOS 启动器 |
| `scripts/env.example` | 配置模板（可提交，无真实密钥） |
| `scripts/tools/DbCheck.java` | 启动前 JDBC 凭据校验工具（JDK 单文件模式运行） |
| `scripts/stop-app.ps1` | Windows 停止旧实例（按端口） |

## 2. 前置条件

1. JDK 17+，且 `JAVA_HOME` 指向它（脚本会校验主版本，低于 17 直接退出）。
2. 已构建产物：`target/yinling-medguard-1.0.0-SNAPSHOT.jar`；
   缺失时加 `-Build` / `--build` 自动执行 `mvn -DskipTests package`。
3. MySQL 8 已启动，且已完成 `CREATE DATABASE ylysh_db`（Flyway 负责建表）。
4. 本机 `~/.m2` 中存在 MySQL 驱动 jar（`mysql-connector-j-*.jar`）。
   找不到时脚本会跳过凭据预检，并在警告中说明；此时凭据由启动时的 Flyway 校验。

## 3. 快速开始

### 3.1 Linux / macOS

```bash
cd /path/to/Medical
cp scripts/env.example scripts/env
chmod 600 scripts/env                 # 仅本人可读
chmod +x scripts/start-app.sh         # 首次执行需要
vi scripts/env                        # 填入数据库密码与 JWT_SECRET

# 生成 JWT 密钥
openssl rand -base64 48

./scripts/start-app.sh
```

### 3.2 Windows（PowerShell 7 或 5.1）

```powershell
cd e:\ICT\Medical
Copy-Item scripts\env.example scripts\env
notepad scripts\env                   # 填入真实值
.\scripts\start-app.ps1
```

首次使用如提示禁止运行脚本：

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
```

### 3.3 自定义配置路径

```bash
./scripts/start-app.sh --env-file /etc/ylysh/prod.env
```

```powershell
.\scripts\start-app.ps1 -EnvFile D:\cfg\prod.env
```

## 4. 配置项说明

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `APP_PROFILE` | 否 | 默认 `prod`；本地演示可用 `dev`（dev 不强制 JWT_SECRET） |
| `SERVER_PORT` | 否 | 默认 8080 |
| `DB_URL` | 二选一 | 完整 JDBC 串，优先级高于拆分参数（云数据库推荐） |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | 二选一 | 拆分方式，脚本自动拼接 JDBC URL |
| `DB_USERNAME` / `DB_PASSWORD` | 是 | 数据库账号，禁止写进代码或提交仓库 |
| `DB_PARAMS` | 否 | 默认 `useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true` |
| `DB_POOL_SIZE` / `DB_POOL_MIN_IDLE` | 否 | Hikari 连接池，默认 20 / 5 |
| `JWT_SECRET` | prod 必填 | ≥32 位随机串，脚本会拒绝 `change-me`/`replace...` 等占位符 |
| `JAVA_OPTS` | 否 | 例如 `-Xms512m -Xmx1024m -Dfile.encoding=UTF-8` |
| `LOG_FILE` | 否 | 默认 `./logs/yinling-medguard.log` |
| `HUAWEI_*` | 否 | 不配置则语音/OCR 等能力降级，不影响启动 |
| `AGENT_LLM_*` | 否 | 不配置则智能体走本地规则引擎 |

**优先级**：当前进程环境变量 > 指定的 `--env-file` > `scripts/env` > 根目录 `.env`。
脚本不会覆盖已存在的环境变量，便于容器/CI 注入。

## 5. 执行流程与退出码

```
1 加载环境变量 → 2 校验配置 → 3 检查 JDK → 4 检查 jar
→ 5 检查端口 → 6 数据库连通性+凭据 → 7 启动 → 8 健康检查
```

| 退出码 | 含义 | 处理建议 |
| --- | --- | --- |
| 0 | 启动成功，`/actuator/health` 为 UP | — |
| 1 | 配置缺失/占位符未替换/JWT 不合规 | 对照第 4 节补全 `scripts/env` |
| 2 | JDK 版本、jar 缺失、端口占用 | 安装 JDK 17 / 加 `--build` / 停旧实例 |
| 3 | 数据库连不上或账号密码错误 | 检查网络、账号权限、密码 |
| 4 | 进程启动后健康检查失败 | 查看脚本打印的日志尾部 |

数据库预检做了两层：先 TCP 探测主机端口，再用 `DbCheck.java` 以真实账号执行 `SELECT 1`，连接串包含目标库名，因此「库不存在」也会在此阶段暴露。密码通过 `DB_CHECK_PASSWORD` 环境变量传给子进程，不进入命令行参数，避免进程列表泄漏。

## 6. 安全要求

1. `scripts/env` 与 `.env` 已在 `.gitignore` 中；`scripts/env.example` 可入库。
2. 文件权限：Linux/macOS `chmod 600 scripts/env`；Windows 可用
   `icacls scripts\env /inheritance:r /grant:r "%USERNAME%:R"`。
3. 生产环境推荐由密钥管理服务（Vault / KMS / 容器 Secret）注入，不落盘。
4. 数据库使用最小权限账号（Flyway 需要 DDL 权限）：

```sql
CREATE USER 'ylysh_app'@'%' IDENTIFIED BY '<强密码>';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
  ON ylysh_db.* TO 'ylysh_app'@'%';
FLUSH PRIVILEGES;
```

5. `JWT_SECRET` 轮换会使已签发 token 全部失效，需在低峰期执行。

## 7. 启动后验证

```bash
# 健康检查
curl -s http://127.0.0.1:8080/actuator/health

# 登录（dev 演示账号）
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"wang","password":"123456"}' | jq -r '.data.token')

# 智能体模型与双模型路由状态
curl -s -H "Authorization: Bearer $TOKEN" \
  http://127.0.0.1:8080/api/agent/llm/status | jq '.data.models, .data.routing'
```

## 8. 停止与日志

```bash
kill "$(cat logs/app.pid)"          # Linux/macOS
```

```powershell
.\scripts\stop-app.ps1 -Port 8080   # Windows
```

日志：`logs/app-<时间戳>.out.log`、`logs/app-<时间戳>.err.log`、`logs/app.pid`。

## 9. 常见问题

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `Access denied for user` | 密码错误或账号无该库权限 | 用 `mysql -u<user> -p` 手工验证，再核对 `scripts/env` |
| `Unknown database 'ylysh_db'` | 库未创建 | `CREATE DATABASE ylysh_db DEFAULT CHARSET utf8mb4;` |
| `JWT_SECRET 必须是...` | 未填或仍是占位符 | `openssl rand -base64 48` 生成后填入 |
| `端口 8080 已被占用` | 旧实例未停 | Windows 用 `stop-app.ps1`；Linux 用 `kill $(cat logs/app.pid)` |
| `未找到 java` / 版本过低 | `JAVA_HOME` 未设置或指向旧 JDK | 设置 `JAVA_HOME` 后重开终端 |
| 跳过凭据预检 | `~/.m2` 无 MySQL 驱动 | 执行 `mvn -DskipTests package` 拉取依赖，或手工放驱动 jar |
| 启动后 health 非 UP | 数据库/Redis 依赖异常 | 看 `logs/app-*.out.log` 尾部 40 行 |

## 10. systemd 示例（Linux 生产）

```ini
[Unit]
Description=yinling-medguard
After=network.target mysql.service

[Service]
Type=simple
User=ylysh
WorkingDirectory=/opt/ylysh
EnvironmentFile=/etc/ylysh/prod.env
ExecStart=/usr/bin/java -Xms512m -Xmx1024m -jar /opt/ylysh/target/yinling-medguard-1.0.0-SNAPSHOT.jar --spring.profiles.active=prod
SuccessExitStatus=143
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

使用 systemd 时无需启动脚本，但建议保留 `DbCheck` 作为部署流水线的前置校验。