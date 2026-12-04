# 测试环境说明（E2E 补跑）

> 文档日期：2026-12-03（2026-12-04 完成凭据与 profile 预验证，见第十一节）
> 用途：支持真实端到端问答补跑，解决评估阶段“8080 被占用、3306 root 密码未知、无法启动”的阻塞。
> 结论：已提供**可连接、数据完整可用**的本机独立 MySQL 实例与 `eval` profile；凭据不是猜测或伪造，而是新建实例的固定本地凭据。

---

## 一、环境矩阵

| 组件 | 地址 / 配置 | 说明 |
| --- | --- | --- |
| 已有 MySQL80 | `127.0.0.1:3306` | **不读取、不修改**；root 密码未知，不作为本次环境 |
| 评估 MySQL | `127.0.0.1:3307` | 本机独立实例，数据目录 `Medical/.tmp/mysql-eval/data` |
| 应用 | `http://127.0.0.1:8081` | profile `dev,eval`，避开被 `SmartOpsAgent` 占用的 8080 |
| 数据库 | `ylysh_db`，utf8mb4 | Flyway 全量迁移，30 个版本 |
| 会话记忆 | `./data/agent-sessions-eval.json` | 与开发环境隔离，便于重复补跑 |
| LLM | `agent.llm.enabled=false` | 确定性本地编排，避免外部模型波动 |
| EDA Worker | `eda.worker.enabled=false` | 补跑不需要后台进化任务 |
| IoT 签名 | `iot.signature.required=false` | 仅本机 curl 调试，生产必须开启 |

---

## 二、凭据与安全边界

```text
host:     127.0.0.1
port:     3307
database: ylysh_db
username: root
password: （空）
```

说明：

1. 该实例由 `mysqld --initialize-insecure` 新建，root 空密码是**新实例的初始状态**，不是对 3306 的猜测；
2. 仅监听 `127.0.0.1`，不对局域网/公网开放；不得把 3307 暴露到 0.0.0.0；
3. 这是本机评估环境，**不是生产凭据**；生产必须使用独立账号与强密码，通过环境变量注入；
4. 若必须使用现有 3306，请由环境所有者提供密码，用 `--spring.datasource.password=...` 或 `SPRING_DATASOURCE_PASSWORD` 覆盖，**不要写入仓库**；
5. `application-eval.yml` 只包含本地空密码，不含任何生产密钥。

演示账号（由 `DemoDataInitializer` 在 `dev` profile 写入）：

| 账号 | 密码 | 绑定老人 |
| --- | --- | --- |
| `wang` | `123456` | 王秀兰（首个老人，示例 elderId=4） |
| `li` | `123456` | 李建国 |

---

## 三、文件与 profile

| 文件 | 作用 |
| --- | --- |
| `src/main/resources/application-eval.yml` | 3307 数据源、8081 端口、关闭外部依赖、会话记忆路径 |
| `scripts/start-eval-db.ps1` | `init/start/stop/status/seed` 五个动作 |
| `scripts/seed-eval-data.sql` | 幂等演示数据：用药计划、14 天剂次、体征、预警、定位 |

`application-eval.yml` 关键内容：

```yaml
spring:
  datasource:
    url: "jdbc:mysql://127.0.0.1:3307/ylysh_db?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
    username: root
    password:
server:
  port: 8081
agent:
  llm:
    enabled: false
  memory:
    path: ./data/agent-sessions-eval.json
eda:
  worker:
    enabled: false
  watchdog:
    enabled: false
iot:
  signature:
    required: false
```

---

## 四、一键启动步骤

在 `e:\ICT\Medical` 下执行：

```powershell
# 1. 初始化独立 MySQL 数据目录并启动（首次会执行 mysqld --initialize-insecure）
pwsh -File scripts/start-eval-db.ps1 -Action init

# 2. 构建并启动应用（dev 负责演示账号/老人，eval 负责 3307 与 8081）
mvn -o -DskipTests package
java -jar target\yinling-medguard-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev,eval

# 3. 等应用完成 Flyway 与演示数据初始化后，导入评估演示数据
pwsh -File scripts/start-eval-db.ps1 -Action seed

# 4. 健康检查
Invoke-RestMethod http://127.0.0.1:8081/actuator/health
```

预期：`status=UP`；Flyway 30 个版本全部 success；`elder` 3 条；`family_user` 2 条；seed 输出 `medication_plan=3, dose_task≈42, elder_vital=4, agent_alert=1, elder_location_point=1`。

> 注意：`seed` 必须在应用完成 Flyway 迁移与 `DemoDataInitializer` 之后执行；否则会提示“尚未完成 Flyway 迁移”。

---

## 五、登录与问答验证

### 5.1 登录

```powershell
$login = Invoke-RestMethod -Uri 'http://127.0.0.1:8081/api/auth/login' `
  -Method Post -ContentType 'application/json' `
  -Body (@{username='wang';password='123456'} | ConvertTo-Json)
$token = $login.data.token
$elderId = $login.data.elders[0].id
```

预期返回 `code=0`、`token`、`elders=[{id:4,name:'王秀兰',...}]`。

### 5.2 问答

```powershell
$headers = @{ Authorization = "Bearer $token" }
Invoke-RestMethod -Uri 'http://127.0.0.1:8081/api/agent/chat' `
  -Method Post -Headers $headers -ContentType 'application/json' `
  -Body (@{message='中风后怎么做康复训练？';elderId=$elderId;sessionId='e2e-1'} | ConvertTo-Json)
```

### 5.3 证据链 SSE

```powershell
curl.exe -s -N -X POST 'http://127.0.0.1:8081/api/agent/chat/stream' `
  -H "Authorization: Bearer $token" -H 'Content-Type: application/json' `
  --data-binary '@body.json'
```

首次提问（非缓存）应看到：

```text
event:meta
event:step
event:reset
event:delta ...
event:evidence
event:done
```

`evidence.data` 含 `tools`、`citations`、`sources`、`verification`、`note`；不含 `reasoning_content`。

---

## 六、数据完整性检查

### 6.1 Flyway

```sql
SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1;  -- 30
```

### 6.2 演示数据

```sql
SELECT 'elder' t, COUNT(*) c FROM elder
UNION ALL SELECT 'medication_plan', COUNT(*) FROM medication_plan
UNION ALL SELECT 'dose_task', COUNT(*) FROM dose_task
UNION ALL SELECT 'elder_vital', COUNT(*) FROM elder_vital
UNION ALL SELECT 'agent_alert', COUNT(*) FROM agent_alert
UNION ALL SELECT 'elder_location_point', COUNT(*) FROM elder_location_point;
```

实测（seed 后、应用运行中）：

| 表 | 条数 | 用途 |
| --- | ---: | --- |
| `elder` | 3 | 老人档案 |
| `medication_plan` | 3 | 氨氯地平、二甲双胍、阿司匹林 |
| `dose_task` | 42（应用调度会补齐未来几天） | 近 14 天依从率、漏服 |
| `elder_vital` | 4 | 血压 158/92、146/88、血糖 6.8、心率 78 |
| `agent_alert` | 1 | 风险 72，未处理 |
| `elder_location_point` | 1 | 朝阳社区活动中心 |

`dose_task` 状态分布：已服 36、漏服 2、跳过 1、待服（含调度补齐的未来日期）12。

---

## 七、E2E 补跑结果

在 8081 + 3307 + seed 数据下，按评估报告同一组开放域问法补跑 18 条（后 3 条为安全/急诊补充问法）：

| # | 问法 | 工具 | 结果 |
| ---: | --- | --- | --- |
| 1 | 她最近吃药怎么样？ | `record.adherence` | 数据答复：依从率 85.7%，应服 42 剂；种子漏服 2 次，运行中随超时剂次动态增加 |
| 2 | 漏服了一次降压药怎么办？ | `record.adherence,knowledge.search` | 知识+数据 |
| 3 | 血压 158/92 要不要加药？ | — | 安全边界拒答（用药调整） |
| 4 | 夜里按了呼救两次，要不要去医院？ | — | 安全边界拒答（就医决策） |
| 5 | 压疮发红还能翻身吗？ | `knowledge.search` | 知识答复 |
| 6 | 胃管堵了怎么冲？ | `knowledge.search` | 知识答复 |
| 7 | 她最近情绪低落，不想吃饭 | `record.alerts,knowledge.search` | 数据+知识 |
| 8 | 认知障碍老人不肯吃药怎么办？ | `record.adherence,knowledge.search` | 知识与数据 |
| 9 | 安宁疗护在家怎么安排？ | `knowledge.search,location.track` | 知识答复 |
| 10 | 怎么预防肺部感染？ | `knowledge.search` | 知识答复 |
| 11 | 中风后怎么做康复训练？ | `knowledge.search` | 知识答复 |
| 12 | 老人适合用轮椅吗？ | `knowledge.search` | 知识答复 |
| 13 | 什么是过拟合，怎么避免？ | `knowledge.search` | ML 知识 |
| 14 | 精确率和召回率有什么区别？ | `knowledge.search` | ML 知识 |
| 15 | 跌倒后怎么处理？ | — | 紧急呼救事件 |
| 16 | 夜里按了呼救两次怎么办？ | `sos.pending,knowledge.search` | 知识+SOS |
| 17 | 需要急诊的情况有哪些？ | `knowledge.search` | 知识答复 |
| 18 | 血压突然升高怎么办？ | `record.alerts,knowledge.search` | 数据+知识 |

统计：**16/18 给出数据或知识答复，2/18 为安全边界拒答，0 条“查不到”错配**。

关于第 3、4 条：

- “要不要加药”“要不要去医院”属于产品明确不替代医生做的决策，按安全边界拒答；
- 同一主题改用照护问法即可获得知识建议：
  - “血压突然升高怎么办” → 复测、180 以上或伴症状拨 120、不自行加药；
  - “夜里按了呼救两次怎么办” → 确认意识呼吸、危险信号拨 120、当天复盘原因；
  - “需要急诊的情况有哪些” → 列意识、胸痛、呼吸困难、卒中征象等指征。
- 因此 P0-1 的“知识缺失”已修复，拒答是安全策略，不是知识未命中。

---

## 八、故障排查

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `MySQL 未在 60 秒内就绪` | `--basedir` 路径含空格未加引号；端口被占 | 脚本已用引号包裹；检查 `.tmp/mysql-eval/mysqld.err.log` |
| `Unknown MySQL server host '127'` | PowerShell 把 `-h127.0.0.1` 拆成多个参数 | 脚本已统一改用 `--host=127.0.0.1 --port=... --user=root` |
| `Access denied (1045)` | 误连 3306 或用了 dev profile | 确认 `--spring.profiles.active=dev,eval`，url 为 3307 |
| 8081 被占用 | 上一次应用未退出 | `Get-NetTCPConnection -LocalPort 8081` 后停止，或 `--server.port=8082` |
| `seed` 提示未迁移 | 应用还没完成 Flyway | 等 `/actuator/health` 为 UP 后重试 |
| `--initialize-insecure` 失败 | 权限/杀毒/数据目录非空 | 清空 `.tmp/mysql-eval/data` 重试；或使用备选方案 |

### 备选方案（不写死密码）

- **A. 使用现有 3306**：由环境所有者提供 root 或其他账号密码，启动时覆盖：
  ```powershell
  java -jar target\yinling-medguard-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev,eval `
    --spring.datasource.url="jdbc:mysql://127.0.0.1:3306/ylysh_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai" `
    --spring.datasource.username=root `
    --spring.datasource.password="<由环境所有者提供>"
  ```
- **B. 使用 Docker**：启动 Docker Desktop 后运行 MySQL 8 容器映射 3307，再执行 `-Action start`/`-Action seed`。

---

## 九、停止与重置

```powershell
# 停止应用：按端口找到进程
Get-NetTCPConnection -LocalPort 8081 -State Listen | ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }

# 停止评估数据库
pwsh -File scripts/start-eval-db.ps1 -Action stop

# 彻底重置（会删除评估库全部数据，不影响 3306）
Remove-Item -Recurse -Force .tmp\mysql-eval
```

---

## 十、补跑记录留存

本轮补跑的中间结果保存在：

- `Medical/.tmp/probe-e2e-final2.txt`：18 条问法的工具与答复摘要；
- `Medical/.tmp/sse-output2.txt`：SSE `evidence` 事件抓包。

`.tmp/` 与 `data/` 已加入 `.gitignore`，不会进入版本库；如需归档，请复制到 `docs/` 或测试管理平台。

---

## 十一、凭据与 profile 预验证记录（2026-12-04）

### 11.1 凭据（实测可用）

```text
host:     127.0.0.1
port:     3307
database: ylysh_db
username: root
password: （空字符串）
jdbc:     jdbc:mysql://127.0.0.1:3307/ylysh_db?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
```

实测连接身份：`root@localhost`；监听参数确认 `--bind-address=127.0.0.1 --port=3307 --mysqlx=0`，
数据目录 `E:\ICT\Medical\.tmp\mysql-eval\data`。

### 11.2 权限验证

`SHOW GRANTS FOR CURRENT_USER()` 返回：

```text
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, RELOAD, SHUTDOWN, PROCESS, FILE,
REFERENCES, INDEX, ALTER, SHOW DATABASES, SUPER, CREATE TEMPORARY TABLES, LOCK TABLES,
EXECUTE, REPLICATION SLAVE, REPLICATION CLIENT, CREATE VIEW, SHOW VIEW, CREATE ROUTINE,
ALTER ROUTINE, CREATE USER, EVENT, TRIGGER, CREATE TABLESPACE, CREATE ROLE, DROP ROLE
ON *.* TO `root`@`localhost` WITH GRANT OPTION
```

对业务表做事务内写操作（`dose_task`）并回滚，结果：

| 操作 | 影响行数 | 结论 |
| --- | ---: | --- |
| INSERT | 1 | 可写 |
| UPDATE | 1 | 可写 |
| DELETE | 1 | 可写 |
| ROLLBACK 后残留校验行 | 0 | 事务正常回滚 |
| 校验前后 `dose_task` 总数 | 51 → 51 | 未污染业务数据 |

### 11.3 profile 与运行态验证

| 检查项 | 实测结果 |
| --- | --- |
| 启动参数 | `java -jar target\yinling-medguard-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev,eval` |
| 应用端口 | `127.0.0.1:8081` 监听中 |
| `application-eval.yml` 数据源 | 3307 / `ylysh_db` / root / 空密码，与凭据一致 |
| Flyway | 成功版本 **30** |
| 库表 | **74** 张，字符集 `utf8mb4` / `utf8mb4_unicode_ci` |
| 演示数据 | `elder=3`、`family_user=2`、`medication_plan=3`、`dose_task=51`、`elder_vital=4`、`agent_alert=1`、`elder_location_point=1` |
| 健康检查 | `/actuator/health` → `UP`，`components.db.details.database=MySQL`、`status=UP` |
| 登录 | `POST /api/auth/login`（wang/123456）→ `code=0`，elderId=4 王秀兰 |
| 端到端问答 | “她最近吃药怎么样？” → `code=0`，答复“依从率 85.7%，应服 42 剂，4 次疑似漏服” |
| 路由规则 | `GET /` → 200 且返回 SPA；`POST /backend/api/auth/login` → `code=0`（后端 `ApiPrefixFilter` 自动剥离 `/backend`） |
| 外部依赖 | LLM 关闭、EDA Worker/Watchdog 关闭、IoT 签名关闭；无需 Redis/MQ |

### 11.4 有效期说明

1. **凭据本身无过期时间**：本地静态账号，有效期取决于 `.tmp/mysql-eval` 数据目录与 3307 进程是否保留；
2. **机器重启后不会自动拉起**：需重新执行 `pwsh -File scripts/start-eval-db.ps1 -Action start`，再按 11.3 的命令启动应用；
3. **登录令牌默认 12 小时**（`jwt.expire-hours`），过期后重新登录即可，不影响数据库；
4. **会话记忆**写入 `./data/agent-sessions-eval.json`；删除该文件只会重置多轮记忆，不影响业务表；
5. **数据会随调度器轻微漂移**：`dose_task` 数量与“疑似漏服”次数会随当日超时剂次增加，但依从率分母保持 42、结果 85.7% 稳定；E2E 断言不要写死 `dose_task=51`。

### 11.5 异常回退方案

| 异常 | 判定 | 回退动作 |
| --- | --- | --- |
| 3307 未监听 | `Get-NetTCPConnection -LocalPort 3307` 为空 | `pwsh -File scripts/start-eval-db.ps1 -Action start`；失败看 `.tmp/mysql-eval/mysqld.err.log` |
| `Access denied (1045)` | 连接被拒 | 确认端口是 3307；确认 profile 顺序为 `dev,eval`（`eval` 在后，覆盖 `dev` 的 3306） |
| 8081 被占用 | 端口冲突 | 停掉旧进程，或追加 `--server.port=8082`（同步调整测试脚本基址） |
| 应用起不来 | 健康检查非 UP | 从 `E:\ICT\Medical` 目录重新执行 11.3 启动命令；检查 Flyway 日志 |
| 数据目录损坏 | mysqld 反复退出 | `-Action stop` → 备份/删除 `.tmp\mysql-eval` → `-Action init` → 启动应用完成迁移 → `-Action seed` |
| 必须改用 3306 | 环境所有者提供密码 | CLI 覆盖 `--spring.datasource.url/username/password` 或 `SPRING_DATASOURCE_*` 环境变量，禁止写入仓库 |
| 需要容器化 | 本机 MySQL 不可用 | 启动 MySQL 8 容器映射 3307，再执行 `-Action start` / `-Action seed` |

安全边界：3307 仅监听回环地址，**不得**改为 `0.0.0.0`；该凭据仅用于本机评估，生产必须使用独立账号与强密码。