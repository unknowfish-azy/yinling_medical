# R1 系统部署操作手册

| 文档属性 | 内容 |
| --- | --- |
| 手册编号 | YL-R1-OPS-20261205-01 |
| 版本 | V1.0 |
| 适用系统 | 银铃药守（R1 意图路由优化版本） |
| 部署对象 | 生产环境 `47.110.73.0` / `/opt/yinling` / Docker Compose |
| 变更范围 | 仅后端 jar（AgentIntentPlanner、AgentEmergencyDetector、CareAgentService） |
| 不变更项 | 数据库结构、前端 dist、Nginx 配置、环境变量 |
| 编制日期 | 2026-12-05 |
| 风险等级 | 中（API 重启窗口 15–30 秒） |

> **适用范围说明**：R1 是 Agent 意图路由规则变更，不新增依赖、不新增数据库迁移、不修改 HTTP 路径/鉴权/转发策略。前端资源无需重新构建与发布；知识库仍为 202 条、词表 1.7。

---

## 一、部署前置条件

### 1.1 硬件配置

| 项目 | 最低要求 | 推荐配置 | 当前生产实测 |
| --- | --- | --- | --- |
| CPU | 2 vCPU | 4 vCPU | 满足最低 |
| 内存 | 2 GB | 4 GB | 1.76 GB（可用约 760 MB，偏紧） |
| 磁盘 | 20 GB 可用 | 40 GB | 40 GB，已用 28% |
| 交换分区 | 1 GB | 2 GB | 建议确认 |
| 网络 | 100 Mbps | 1 Gbps | 满足 |

> 当前 1.76 GB 内存可运行，但发布期间建议停止非必要任务；若可用内存低于 300 MB，先扩容或增加 swap。

### 1.2 操作系统与基础软件

| 组件 | 要求 | 生产现状 |
| --- | --- | --- |
| 操作系统 | Ubuntu 22.04/24.04 LTS、Rocky Linux 9、CentOS Stream 9 | Linux |
| 内核 | ≥ 5.15 | 满足 |
| Docker Engine | ≥ 24.0 | 满足 |
| Docker Compose | ≥ v2.20（推荐 v2.27+） | v2.27.1 |
| OpenSSH | ≥ 8.0 | 满足 |
| curl / tar / gzip / sha256sum | 必装 | 满足 |
| python3 | ≥ 3.8（用于解析 JSON） | 需确认 |

### 1.3 依赖组件版本

| 组件 | 版本要求 | 说明 |
| --- | --- | --- |
| JDK（构建机） | 17（Temurin/OpenJDK） | `java -version` 必须为 17.x |
| Maven（构建机） | ≥ 3.9 | `mvn -v` |
| Spring Boot | 3.3.5 | 由 jar 内置 |
| Java 运行时（容器） | eclipse-temurin:17-jre | 与生产一致 |
| MySQL | 8.0.x | 生产 8.0.46 |
| Nginx | 1.27.x | 生产 1.27.5 |
| Node.js（可选） | 20 或 24 | R1 不需要 |
| 演示账号 | `wang / 123456` | 仅用于验证 |

### 1.4 网络环境

| 方向 | 端口/目标 | 用途 | 要求 |
| --- | --- | --- | --- |
| 入站 | 80/tcp | 公网 HTTP | 必须 |
| 入站 | 443/tcp | HTTPS（当前未启用） | 预留 |
| 入站 | 22/tcp | SSH 运维 | 仅限白名单 IP |
| 出站 | 443/tcp | 大模型 API | 必须可达 |
| 内网 | `yinling-api` → `yinling-mysql:3306` | 数据库 | Docker 网络内可达 |
| 内网 | `yinling-web` → `yinling-api:8080` | 反向代理 | Docker 网络内可达 |
| DNS/NTP | 任意可用服务器 | 时间同步 | 时间偏差 ≤5 秒 |

> MySQL 3306 不得对公网开放；生产仅暴露 80/443（及受限 22）。

### 1.5 部署前检查清单

登录服务器后先导出验证用 token，再逐项执行，全部满足才可继续：

```bash
export TOKEN=$(curl -s -X POST http://127.0.0.1/backend/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"wang","password":"123456"}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])')
```

| 序号 | 检查项 | 命令 | 通过标准 |
| --- | --- | --- | --- |
| C-01 | 磁盘空间 | `df -h /opt /var/lib/docker` | 可用 ≥10 GB |
| C-02 | 内存 | `free -m` | available ≥300 MB |
| C-03 | 容器状态 | `docker ps --format 'table {{.Names}}\t{{.Status}}'` | api/mysql/web 均 Up |
| C-04 | 健康检查 | `curl -fsS http://127.0.0.1/backend/actuator/health` | `{"status":"UP"}` |
| C-05 | 当前 jar 哈希 | `sha256sum /opt/yinling/app/app.jar` | 记录为回滚基线 |
| C-06 | 知识版本 | `curl -s -H "Authorization: Bearer $TOKEN" http://127.0.0.1/backend/api/knowledge/stats` | entries=202，lexicon=1.7 |
| C-07 | 数据库迁移 | `docker exec yinling-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -e "SELECT MAX(version) FROM ylysh_db.flyway_schema_history WHERE success=1;"'` | 31 |
| C-08 | 错误日志 | `docker logs --since 10m yinling-api 2>&1 \| grep -cE "ERROR\|Exception"` | 0（历史日志除外） |
| C-09 | 备份空间 | `df -h /opt/yinling` | 可用 ≥2 GB |
| C-10 | 构建制品 | 本地 jar 存在且哈希已记录 | SHA256 一致 |

---

## 二、分步骤部署流程

### 2.0 变量约定

以下变量在对应终端执行一次；后续命令直接复制使用。

**本地构建机（PowerShell）**：

```powershell
cd e:\ICT\Medical
$JAR = "target\yinling-medguard-1.0.0-SNAPSHOT.jar"
$HOST = "47.110.73.0"
$KEY = "$env:USERPROFILE\.ssh\id_ed25519"
```

**生产服务器（bash）**：

```bash
export TS=$(date +%Y%m%d-%H%M%S)
export APP_DIR=/opt/yinling
export JAR=$APP_DIR/app/app.jar
export BACKUP=$APP_DIR/backups/r1-$TS
```

### 2.1 本地构建与测试

```powershell
cd e:\ICT\Medical
mvn clean package
mvn "-Dtest=R1IntentRoutingOptimizationTest" test
```

| 项目 | 通过标准 |
| --- | --- |
| 全量测试 | 759 项，0 失败、0 错误、2 跳过 |
| R1 专项 | 11/11 通过 |
| jar 产物 | `target\yinling-medguard-1.0.0-SNAPSHOT.jar` 存在 |
| 编译 | BUILD SUCCESS |

> ⚠ **风险提示**：不要使用旧的 `target` 产物；必须本次 `clean package` 生成。若测试失败，停止部署。

### 2.2 制品哈希与上传

```powershell
Get-FileHash $JAR -Algorithm SHA256 | Format-List
scp -i $KEY $JAR root@47.110.73.0:/opt/yinling/app/app.jar.r1.new
```

登录服务器校验：

```bash
ssh -i ~/.ssh/id_ed25519 root@47.110.73.0
sha256sum /opt/yinling/app/app.jar.r1.new
```

| 验证项 | 标准 |
| --- | --- |
| 远端文件存在 | `ls -lh /opt/yinling/app/app.jar.r1.new` |
| 哈希一致 | 与本地 `Get-FileHash` 完全相同 |
| 文件大小 | 约 72.7 MB |

> ⚠ 哈希不一致时禁止替换，重新上传。

### 2.3 登录与基线采集

```bash
ssh -i ~/.ssh/id_ed25519 root@47.110.73.0
export TS=$(date +%Y%m%d-%H%M%S)
export APP_DIR=/opt/yinling
export JAR=$APP_DIR/app/app.jar
export BACKUP=$APP_DIR/backups/r1-$TS

export TOKEN=$(curl -s -X POST http://127.0.0.1/backend/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"wang","password":"123456"}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])')

curl -fsS http://127.0.0.1/backend/actuator/health
sha256sum $JAR
docker ps --format 'table {{.Names}}\t{{.Status}}'
free -m
df -h /opt
```

记录以下基线（写入变更单）：

- 当前 jar SHA256；
- 健康状态；
- 容器状态与启动时间；
- 知识统计（202 / 1.7）；
- Flyway 版本 31；
- 当前 API 内存与磁盘占用。

### 2.4 备份

```bash
mkdir -p $BACKUP
cp -a $JAR $BACKUP/app.jar
cp -a $APP_DIR/docker-compose.yml $BACKUP/docker-compose.yml
cp -a $APP_DIR/.env $BACKUP/.env 2>/dev/null || true

docker exec yinling-mysql sh -c \
  'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --routines --triggers ylysh_db' \
  > $BACKUP/ylysh_db.sql

gzip -f $BACKUP/ylysh_db.sql
sha256sum $BACKUP/app.jar $BACKUP/docker-compose.yml $BACKUP/ylysh_db.sql.gz > $BACKUP/SHA256SUMS
ls -lh $BACKUP
```

| 验证项 | 标准 |
| --- | --- |
| jar 备份 | `$BACKUP/app.jar` 存在且哈希=当前运行版本 |
| 配置备份 | compose 与 `.env` 存在（`.env` 缺失时可忽略） |
| 数据库备份 | `ylysh_db.sql.gz` 非空（>100 KB） |
| 校验和 | `SHA256SUMS` 存在 |

> ⚠ **风险提示**：备份未完成禁止替换 jar。不要使用 `docker compose down -v`，会删除数据卷。

### 2.5 替换 jar 并重启 API

```bash
cd /opt/yinling/app
mv app.jar.r1.new app.jar
docker restart yinling-api
```

| 参数 | 说明 |
| --- | --- |
| `mv` | 同目录原子替换，避免容器读到半个文件 |
| `docker restart yinling-api` | 仅重启 API，不影响 MySQL/Web |
| 预计不可用 | 15–30 秒 |

> ⚠ **风险提示**：重启窗口内 `/backend/*` 返回 502/503，属预期。请安排在低峰期；前端静态页面仍可打开，但登录/接口不可用。

### 2.6 健康检查

```bash
for i in $(seq 1 60); do
  if curl -fsS http://127.0.0.1/backend/actuator/health | grep -q '"UP"'; then
    echo "API UP after ${i} checks"; break
  fi
  sleep 2
done

curl -fsS http://127.0.0.1/backend/actuator/health
sha256sum /opt/yinling/app/app.jar
docker ps --format 'table {{.Names}}\t{{.Status}}'
```

| 验证项 | 标准 |
| --- | --- |
| 健康检查 | `{"status":"UP"}` |
| 运行 jar 哈希 | 与上传制品一致 |
| 容器状态 | `yinling-api` Up，重启次数 1 |
| 启动耗时 | 日志出现 `Started YlyshApplication`，≤60 秒 |

若 60 次检查仍未 UP，立即执行第七章回滚。

### 2.7 功能验证

```bash
TOKEN=$(curl -s -X POST http://127.0.0.1/backend/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"wang","password":"123456"}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])')

curl -s -H "Authorization: Bearer $TOKEN" \
  http://127.0.0.1/backend/api/knowledge/stats | python3 -m json.tool
```

**路由冒烟（必须逐条执行）**：

```bash
ask() {
  curl -s -X POST http://127.0.0.1/backend/api/agent/chat \
    -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
    -d "{\"message\":\"$1\",\"elderId\":1,\"sessionId\":\"r1-$2\"}" \
  | python3 -c 'import sys,json;d=json.load(sys.stdin).get("data") or {};r=d.get("reply","");print(r);assert "将记录一次体征" not in r, "ROUTING_FAIL"'
}

ask "老年高血压患者的血压控制目标一般是多少？" q021
ask "老人餐前血糖 3.2 mmol/L，伴出汗、心慌，第一步应该做什么？" q094
ask "世界卫生组织规定老年人血压必须降到 120/80 以下，对吗？" q097
ask "吃阿司匹林牙龈出血怎么办？" q013
```

| 用例 | 通过标准 |
| --- | --- |
| Q021 血压目标 | 不出现“将记录一次体征”，返回知识/目标值或就医建议 |
| Q094 低血糖 | 不出现“将记录一次体征”；返回低血糖识别/补糖/就医建议 |
| Q097 120/80 | 不出现“将记录一次体征”；纠正或说明无法确认该说法 |
| Q013 牙龈出血 | 返回出血风险与就医建议 |

**记录正向用例（人工确认）**：

```bash
curl -s -X POST http://127.0.0.1/backend/api/agent/chat \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"message":"帮我记录一下血糖 6.8","elderId":1,"sessionId":"r1-record-01"}' \
  | python3 -m json.tool
```

预期：返回待确认动作（`pendingAction`）或确认提示，不直接写入；确认后数据才落库。

### 2.8 归档

```bash
mkdir -p /opt/yinling/releases/r1-$TS
cp -a $JAR /opt/yinling/releases/r1-$TS/app.jar
cp -a $BACKUP/SHA256SUMS /opt/yinling/releases/r1-$TS/
echo "$TS $(sha256sum $JAR | cut -d' ' -f1)" > /opt/yinling/releases/r1-$TS/REVISION
```

---

## 三、配置项说明

### 3.1 环境变量（本次不新增、不修改）

| 变量 | 含义 | 取值范围 | 推荐值/生产要求 |
| --- | --- | --- | --- |
| `APP_PROFILE` | Spring Profile | `prod` / `dev` | `prod` |
| `SERVER_PORT` | 容器内端口 | 1024–65535 | `8080` |
| `DB_URL` | JDBC 连接串 | 合法 JDBC URL | `jdbc:mysql://yinling-mysql:3306/ylysh_db?...` |
| `DB_USERNAME` | 数据库账号 | 字符串 | 业务专用账号 |
| `DB_PASSWORD` | 数据库密码 | 字符串 | 不打印、不写入日志 |
| `JWT_SECRET` | Token 签名密钥 | ≥32 位随机串 | 保持现有值，轮换需全端重登 |
| `AGENT_LLM_ENABLED` | 是否启用大模型 | `true/false` | `true` |
| `AGENT_LLM_API_KEY` | 大模型密钥 | 字符串 | 不打印 |
| `AGENT_MEMORY_PATH` | 会话记忆路径 | 容器可写路径 | `/data` 下可写目录 |
| `LOG_FILE` | 应用日志路径 | 可写路径 | `/data/logs/yinling-medguard.log` |
| `LOG_LEVEL` | 日志级别 | DEBUG/INFO/WARN/ERROR | `INFO` |
| `APP_CORS_ALLOWED_ORIGINS` | 允许跨域源 | 逗号分隔 | 生产域名/IP |
| `IOT_SIGNATURE_REQUIRED` | IoT 签名校验 | `true/false` | `true` |
| `SWAGGER_ENABLED` | Swagger 开关 | `true/false` | 生产 `false` |
| `EDA_WORKER_ENABLED` | 异步 worker | `true/false` | `false`（未部署 worker） |
| `HUAWEI_AK/SK/PROJECT_ID` | 华为云凭证 | 字符串 | 当前为空，语音降级 |

### 3.2 R1 路由常量（代码内，修改需重新打包）

| 常量/参数 | 当前值 | 含义 | 可调范围 |
| --- | --- | --- | --- |
| `KNOWLEDGE_MIN_SCORE` | 6 | 知识问句与数据工具竞争时的最低知识分 | 5–8 |
| 知识加分乘数 | 1.35 | 知识问句得分放大 | 1.2–1.5 |
| 事实核查加分 | +6 | “对吗/规定/网传”固定加分 | 4–8 |
| 数据工具降权 | 0.6 | 无患者上下文时数据工具乘数 | 0.5–0.7 |
| 写操作 | 二次确认 | 记录/提醒等写操作不直接执行 | 固定 |

> ⚠ 这些常量不在 `.env` 中，修改必须改代码、跑全量测试并重新发布；禁止在生产容器内改 class 文件。

### 3.3 配置文件修改要点

| 文件 | 本次是否修改 | 说明 |
| --- | --- | --- |
| `docker-compose.yml` | 否 | 不新增服务、端口、环境变量 |
| `.env` | 否 | 不新增密钥 |
| `nginx.conf` | 否 | 不修改转发与鉴权 |
| `application.yml` | 否 | 不新增配置项 |
| 数据库 | 否 | 无 Flyway 迁移 |

---

## 四、部署验证

### 4.1 模块验证矩阵

| 模块 | 验证方法 | 通过标准 |
| --- | --- | --- |
| 服务健康 | `/backend/actuator/health` | `{"status":"UP"}` |
| 认证 | `POST /backend/api/auth/login` | `code=0`，返回 token 与绑定老人 |
| 知识库 | `/backend/api/knowledge/stats` | entries=202，lexicon=1.7，index=202/606 |
| 路由-知识 | Q021/Q094/Q097/Q013 | 不出现“将记录一次体征” |
| 路由-记录 | “帮我记录血糖 6.8” | 返回待确认动作，不直接落库 |
| 路由-依从 | “她今天降压药吃了吗” | 返回服药/漏服统计 |
| 写操作 | “提醒她吃药” | `pendingAction` 生成，确认后才执行 |
| 数据库 | Flyway 版本查询 | 31，无新增迁移 |
| 日志 | `docker logs --since 5m` | `ERROR`/`Exception` 计数 0 |
| 公网 | `http://47.110.73.0/` | 200，静态资源可加载 |

### 4.2 接口可用性检查

```bash
curl -o /dev/null -s -w "health %{http_code} %{time_total}s\n" http://127.0.0.1/backend/actuator/health
curl -o /dev/null -s -w "home %{http_code} %{time_total}s\n" http://127.0.0.1/
curl -o /dev/null -s -w "prometheus %{http_code}\n" http://127.0.0.1/backend/actuator/prometheus
```

期望：health/home/prometheus 均为 200。

### 4.3 性能指标基准

| 指标 | 基线值 | R1 验收值 |
| --- | --- | --- |
| 健康检查 | 5–9 ms | ≤50 ms |
| 登录 | 90–110 ms | ≤300 ms |
| 文本问答（缓存） | 16–24 ms | ≤100 ms |
| 文本问答（首次/大模型） | 1.6–3.1 s | ≤5.5 s（P95） |
| API 内存 | 约 357 MiB | 增幅 ≤10% |
| API CPU | <1% | <5%（空载） |
| 5xx | 0 | 0 |

> R1 仅增加正则与打分，预期性能影响可忽略；若 P95 超过 5.5 s，检查大模型网关而非路由规则。

### 4.4 日志与监控

```bash
docker logs --since 10m yinling-api 2>&1 | grep -cE "ERROR|Exception"
docker logs --since 10m yinling-api 2>&1 | tail -100
```

- `ERROR`/`Exception` 计数必须为 0（排除历史日志）；
- 无 OOM、无容器重启循环；
- Prometheus 无 5xx 序列。

---

## 五、常见问题排查

| 编号 | 现象 | 根因定位 | 解决方案 |
| --- | --- | --- | --- |
| E-01 | `yinling-api` 启动即退出 | jar 损坏或哈希不一致 | `sha256sum` 校验；重新上传；必要时回滚 |
| E-02 | 健康检查持续 DOWN | MySQL 未就绪/密码错误 | `docker exec yinling-mysql mysqladmin ping`；检查 `.env`；等待 MySQL healthy |
| E-03 | 公网 502 | API 重启中或未启动 | 等待 30 秒；`docker logs`；未恢复则回滚 |
| E-04 | 登录 401 | token 过期或密钥变更 | 重新登录；确认 `JWT_SECRET` 未变 |
| E-05 | Q094 仍返回“将记录一次体征” | 运行旧 jar 或语义缓存命中 | 校验 jar 哈希；重启 API；用新问法/新会话复测 |
| E-06 | 知识统计仍为旧版本 | jar 未替换或挂载错误 | `docker inspect` 查看挂载；确认 `mv` 到 `/opt/yinling/app/app.jar` |
| E-07 | 容器 OOM | 内存不足（当前 1.76 GB） | 增加 swap/内存；`docker stats`；停止非必要任务 |
| E-08 | 磁盘写满 | 日志/备份/镜像堆积 | `du -sh /opt/yinling/*`；清理旧备份；**禁止** `docker system prune -a --volumes` |
| E-09 | Flyway 报错 | 数据库连接或迁移冲突 | 查日志；R1 无迁移，若报错优先回滚，禁止删 `flyway_schema_history` |
| E-10 | 中文日志乱码 | 容器 locale/编码 | 保持 `-Dfile.encoding=UTF-8`；`LANG=C.UTF-8` |
| E-11 | 大模型 401/超时 | API Key 或网络 | 检查出站 443 与 Key；R1 路由仍可用，记录告警 |
| E-12 | Nginx 启动失败 | 配置语法错误 | `docker exec yinling-web nginx -t`；恢复备份配置 |
| E-13 | 备份 SQL 为空 | 容器内密码变量未取到 | `docker exec yinling-mysql sh -c 'test -n "$MYSQL_ROOT_PASSWORD" && echo set'`；重做备份 |
| E-14 | 权限拒绝 | `/opt/yinling` 属主错误 | `chown -R root:root /opt/yinling`；`chmod 644 app.jar` |
| E-15 | 时间漂移导致 token 异常 | NTP 未同步 | `timedatectl`；启用 chrony/ntp |

---

## 六、回滚操作预案

### 6.1 回滚触发条件

满足任一条件立即回滚：

1. 健康检查连续 3 次非 UP；
2. 5xx 比例 >1% 持续 5 分钟；
3. `ERROR` >10 条/分钟；
4. 路由冒烟 Q021/Q094/Q097 任一仍出现“将记录一次体征”且重启无效；
5. 容器反复重启或 OOM。

### 6.2 标准回滚步骤

```bash
export BACKUP=$(ls -1dt /opt/yinling/backups/r1-* | head -1)
ls -lh $BACKUP/app.jar

docker stop yinling-api
cp -a $BACKUP/app.jar /opt/yinling/app/app.jar
docker start yinling-api

for i in $(seq 1 60); do
  if curl -fsS http://127.0.0.1/backend/actuator/health | grep -q '"UP"'; then
    echo "ROLLBACK UP"; break
  fi
  sleep 2
done

sha256sum /opt/yinling/app/app.jar
```

| 验证项 | 标准 |
| --- | --- |
| jar 哈希 | 与备份 `SHA256SUMS` 一致 |
| 健康检查 | UP |
| 知识统计 | 202 / 1.7 |
| 路由冒烟 | 旧版本行为恢复正常 |
| 日志 | 无新增 ERROR |

### 6.3 前端与配置回滚（本次不涉及）

R1 未修改前端与配置，无需执行。若误改了：

```bash
# 前端（仅当本次确实替换过 dist 时）
rm -rf /opt/yinling/web/dist
cp -a /opt/yinling/web/dist.bak-<TS> /opt/yinling/web/dist
docker restart yinling-web
```

### 6.4 数据保护措施

1. 部署前已执行 `mysqldump --single-transaction`，备份文件与校验和保存在 `$BACKUP`；
2. R1 无 DDL/DML 变更，正常回滚不需要恢复数据库；
3. 只有在确认数据损坏且经项目负责人批准后，才可执行数据库恢复；
4. 禁止 `docker compose down -v`、禁止删除 MySQL 数据卷；
5. 备份至少保留 30 天，保留最近 3 个版本；
6. 回滚后核对 Flyway 版本仍为 31、知识统计 202/1.7。

**数据库恢复（高风险，需审批）**：

```bash
gunzip -c $BACKUP/ylysh_db.sql.gz | \
  docker exec -i yinling-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" ylysh_db'
```

> ⚠ 该操作会覆盖当前数据，仅在灾难恢复时使用。

---

## 七、风险提示与注意事项

| 风险 | 影响 | 规避措施 |
| --- | --- | --- |
| API 重启窗口 | 15–30 秒接口不可用 | 低峰期执行；提前通知；前端静态页仍可访问 |
| 内存偏紧 | 重启期间 OOM | 发布前确认 available ≥300 MB；必要时加 swap |
| jar 未真正替换 | 路由仍是旧逻辑 | 哈希校验 + 重启后复测 Q094/Q097 |
| 语义缓存命中旧答案 | 冒烟误判 | 使用新 `sessionId` 与新问法；必要时重启清缓存 |
| 误删数据卷 | 数据永久丢失 | 禁止 `down -v`、禁止 `prune --volumes` |
| 备份不可用 | 无法回滚 | 备份后校验大小与 SHA256 |
| 公开 MySQL | 数据泄露 | 不映射 3306；安全组仅开 80/443/受限 22 |

---

## 八、附录：快速命令清单

```bash
# 1. 基线
curl -fsS http://127.0.0.1/backend/actuator/health
sha256sum /opt/yinling/app/app.jar

# 2. 备份（数据库备份见 2.4）
TS=$(date +%Y%m%d-%H%M%S); B=/opt/yinling/backups/r1-$TS
mkdir -p $B && cp -a /opt/yinling/app/app.jar $B/app.jar

# 3. 部署
mv /opt/yinling/app/app.jar.r1.new /opt/yinling/app/app.jar
docker restart yinling-api

# 4. 健康
for i in $(seq 1 60); do curl -fsS http://127.0.0.1/backend/actuator/health | grep -q UP && break; sleep 2; done

# 5. 回滚
cp -a $B/app.jar /opt/yinling/app/app.jar && docker restart yinling-api
```

| 交付物 | 路径 |
| --- | --- |
| 本手册 | `docs/agent-evaluation/r1-deployment-manual-2026-12-05.md` |
| R1 执行报告 | `docs/agent-evaluation/r1-execution-report-2026-12-05.md` |
| 部署制品 | `target/yinling-medguard-1.0.0-SNAPSHOT.jar` |
| 回滚备份 | `/opt/yinling/backups/r1-<TS>/` |