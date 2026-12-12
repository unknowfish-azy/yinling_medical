# 部署与演示检查清单

> 适用：本地演示、容器化演示、华为云生产部署
> 相关文件：`Dockerfile`、`docker-compose.yml`、`nginx.conf`、`src/main/resources/application-prod.yml`

---

## 一、运行方式

### 1. 本地开发（dev）

```bash
# 后端（8080），需本机 MySQL 8，库名 ylysh_db
mvn spring-boot:run

# 前端（5173），代理 /api → 8080
cd ylysh-web && npm ci && npm run dev
```

dev 特性：自动写入演示数据、演示账号（`wang` / `li` / `elder1..3` / `grid01` / `doctor01`，密码均 `123456`）、详细 SQL 日志、OpenAPI 文档开启。

### 2. 容器演示

```bash
docker compose up --build
# 前端 http://localhost，后端 http://localhost:8080
```

默认仍为 `dev` profile。演示机器无需安装 JDK / Node / MySQL。

### 3. 生产（prod）

```bash
export SPRING_PROFILES_ACTIVE=prod
export JWT_SECRET="$(openssl rand -base64 48)"   # 至少 32 位，禁止默认值
export DB_URL="jdbc:mysql://<内网地址>:3306/ylysh_db?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
export DB_USERNAME="ylysh"
export DB_PASSWORD="<强密码>"
java -jar target/yinling-medguard-1.0.0-SNAPSHOT.jar
```

prod 特性：演示数据初始化关闭、Swagger 默认关闭、健康检查不展示细节、日志写入 `./logs` 并按 50MB 滚动保留 14 天、数据库与 JWT 缺失即启动失败。

---

## 二、环境变量

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | 是 | `dev` / `prod` |
| `JWT_SECRET` | prod 必填 | ≥32 位随机串；缺失或使用默认值会启动失败 |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | prod 必填 | 生产数据库连接 |
| `HUAWEI_AK` / `HUAWEI_SK` | 否 | 华为云 SIS/OCR/Moderation；缺失时相关能力自动降级 |
| `HUAWEI_PROJECT_ID` | 否 | SIS 接口路径需要 |
| `HUAWEI_SMS_ENABLED` | 否 | `true` 且配置齐全时才走真实短信，否则回退留痕模拟通道 |
| `HUAWEI_SMS_APP_KEY` / `APP_SECRET` / `SIGN_NAME` / `TEMPLATE_ID` | 否 | 华为云短信凭据；模板正文约定为 `${1}` |
| `IOT_SIGNATURE_REQUIRED` | 否 | 默认 `true`；仅本地联调设备时临时设 `false` |
| `SWAGGER_ENABLED` | 否 | prod 下临时开启在线接口文档，默认 `false` |
| `RISK_MODEL_PATH` | 否 | 风险模型 JSON 路径，默认 `./model/risk-model.json` |
| `AGENT_LLM_*` | 否 | 大模型润色，未配置时使用本地规则编排 |

---

## 三、数据库版本管理（Flyway）

- 迁移脚本：`src/main/resources/db/migration/`，当前 `V1__baseline.sql` 为完整基线（18 张表）。
- 已有库：首次启动自动建立 `flyway_schema_history` 并把基线记为 V1，**不会重复建表、不会清空数据**。
- 空库：直接执行 V1 建表，再按 V2、V3… 增量升级。
- 后续改表：新增 `V2__xxx.sql`，不要直接改 V1。
- 校验失败处理：先备份，再用 `flyway repair` 或人工核对 `flyway_schema_history`，禁止直接删除历史表。

---

## 四、部署后验收

```bash
# 1. 健康检查（不需要令牌）
curl http://localhost:8080/actuator/health
# 期望 {"status":"UP"}，probe 可接入 K8s/负载均衡

# 2. 指标抓取
curl http://localhost:8080/actuator/prometheus | head

# 3. 接口契约（仅 dev 或 SWAGGER_ENABLED=true）
curl -I http://localhost:8080/swagger-ui.html

# 4. 三端隔离
curl -i http://localhost:8080/api/community/orders   # 无令牌 → 401
```

功能回归建议顺序：

1. 家属登录 → 看板 / 用药记录 / 效果评估 / AI 模型中心；
2. 老人端登录 → 待确认提醒 / 语音确认 / 服药照片；
3. 社区登录 → 工作台 / 关怀名单 / 工单接单完成转派 / 考核看板 / 预警中心；
4. 社区建单 → 家属收到通知与 SSE 事件 → 工单完成后查看效果评估的"干预前后对比"；
5. AI 模型中心 → 训练 → 独立评测，确认返回 `metrics.auc` 与 `calibration`。

---

## 五、外部资源待办（仓库内无法完成）

| 事项 | 现状 | 上线前动作 |
| --- | --- | --- |
| 公网域名与 HTTPS 证书 | 未提供 | 申请域名、证书，Nginx 开启 443 并跳转 |
| 华为云短信签名/模板 | 代码已实现，未配置真实凭据 | 控制台申请签名与模板（需审核），配置环境变量并做真实号码验证 |
| 真实 IoT 设备 / IoTDA | 已有 HMAC 接入协议与模拟上报工具 | 烧录设备密钥，配置 IoTDA 转发到 `/api/iot/report` |
| ModelArts 训练 | 当前为应用内离线训练 | 如需云上训练，导出样本到 OBS，配置训练作业并回传模型 JSON |
| 对象存储 | 当前为服务器本地目录 | 迁移到 OBS，开启私有桶 + 临时签名 URL |
| 监控告警 | 已有 Prometheus 指标 | 接入云监控/Grafana，配置健康检查与错误率告警 |
| 数据库备份 | 未在仓库内实现 | 使用云数据库自动备份 + 定期恢复演练 |

---

## 六、演示前 10 分钟检查

- [ ] MySQL 已启动，`ylysh_db` 可连接，Flyway 启动无报错；
- [ ] 后端 8080、前端 5173 可访问，`/actuator/health` 为 UP；
- [ ] 演示账号可登录（家属、老人、社区各一个）；
- [ ] 社区工作台有可操作工单，效果评估中心有数据；
- [ ] AI 模型中心可训练/评测（或已加载模型文件）；
- [ ] 浏览器允许 SSE 长连接，社区端能收到实时事件；
- [ ] 华为云能力未配置时，页面显示降级提示而不是报错；
- [ ] 准备离线截图/录屏，防止现场网络异常。

---

## 七、回滚

1. 应用：保留上一个镜像 tag，`docker compose` 或 K8s 回滚到旧版本；
2. 数据库：Flyway 只做向前迁移，回滚需使用备份恢复；因此每个 `V*.sql` 上线前必须在预发库演练；
3. 模型：`model/risk-model.json` 可直接替换为上一版本文件，服务重启后自动加载；
4. 配置：环境变量变更通过配置中心/部署平台回滚，不改代码。

---

## 八、数据库保护门禁（部署必做）

1. `r1_deploy.sh backup` 会调用 `db_guard.sh snapshot`，把 12 张关键表的**精确行数**写入部署前备份目录；
2. `verify` 阶段新增 `V12`：逐表与基线比对，任一张表行数下降即判定 FAIL，本次部署视为失败；
3. 手动检查与复现：

```bash
bash /opt/yinling/db_guard.sh preflight                  # 容器可用 + 人员表非空
bash /opt/yinling/db_guard.sh snapshot /tmp/db-base.txt  # 记录基线
bash /opt/yinling/db_guard.sh compare  /tmp/db-base.txt  # 部署后比对，下降退出码 5
```

4. **禁止事项**（违反即可能造成不可逆数据丢失）：
   - `docker compose down -v`、删除数据卷 `yinling_mysql-data`；
   - 直接执行 `DELETE` / `TRUNCATE` / `DROP` 清理脚本；
   - Flyway `clean`（已在 `application.yml` 设置 `clean-disabled: true`）；
   - 在业务库上直接跑演示重置接口（`/api/demo/reset-*`）或未评审的 SQL。
5. 恢复流程：`CONFIRM_DB_RESTORE=YES bash /opt/yinling/r1_deploy.sh rollback-db <备份目录>`，
   恢复后必须重跑 `V12` 行数比对与三类账号登录冒烟（家属 / 社区 / 管理）；
6. 备份与日志保留：每日自动备份 + 每次部署前备份至少保留 30 天；binlog 保留 30 天
   （`binlog_expire_logs_seconds=2592000`），用于按时间点恢复。
