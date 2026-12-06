# P0 紧急故障修复 · 上线前检查清单与标准化回滚方案

- 版本：V1.0
- 日期：2026-12-06
- 适用发布：全端 P0-1 ～ P0-6 缺陷修复
- 变更记录：[p0-defect-fix-change-record-20261206.md](./p0-defect-fix-change-record-20261206.md)
- 发布环境：生产（47.110.73.0 / `/opt/yinling`，Docker Compose）
- 回滚时限要求：任一等级回滚可在 **5 分钟内启动**

---

## 一、发布范围与可回滚性

| 编号 | 变更内容 | 变更类型 | 是否可独立回滚 | 回滚方式 |
|---|---|---|---|---|
| P0-1 | HTTPS 模板、443 映射、安全头、HTTP 麦克风提示 | 运维配置 + 前端 | 是 | 还原 `web/nginx.conf` 与 compose 后 reload |
| P0-2 | 老人端 SOS 弹窗层级与底部区隐藏 | 前端 | 是 | 还原 `web/dist` |
| P0-3 | SLA 重派幂等、消息去重、V40 迁移、消息分页 | 后端 + 数据库 + 前端 | 部分 | 前端可独立回滚；后端/数据需按等级 3/4 处理 |
| P0-4 | 抽屉/弹窗宽度、不透明背景、正文滚动、Toast 下移 | 前端 | 是 | 还原 `web/dist` |
| P0-5 | 工单统计互斥、筛选口径、升级状态、接单按钮 | 后端 + 前端 | 部分 | 后端回滚需评估 P0-3 刷屏是否复现 |
| P0-6 | 登录/注册协议勾选与用户协议弹窗 | 前端 | 是 | 还原 `web/dist` |

> 结论：**六项中四项为纯前端变更**，可优先采用「前端单独回滚」把影响面压到最小；后端与 V40 迁移需按第四节的分级策略执行。

---

## 二、上线前 Checklist

图例：✅ 本次已在本地/联调完成；⬜ 需在预发布或生产发布窗口执行。

### 2.1 代码层面

| # | 检查项 | 执行主体 | 验证方法与命令 | 通过标准 | 状态 |
|---|---|---|---|---|---|
| C-1 | 变更点完整性：P0-1～P0-6 每项均有对应代码落点 | 后端/前端负责人 | 对照变更记录逐项核验文件与行号；`git diff --stat` 复核 | 6 项全部有落点，无遗漏、无计划外改动 | ✅ |
| C-2 | 后端编译通过 | 后端负责人 | `mvn -o -q -DskipTests compile` | BUILD SUCCESS，0 错误 | ✅ |
| C-3 | 社区核心逻辑回归 | 后端负责人 | `mvn -o -Dtest=CommunityControllerTest,AdminControllerCockpitTest,EmergencyControllerTest test` | 32 例全通过，0 失败 | ✅ |
| C-4 | 工单统计互斥边界 | 后端负责人 | 用例/手工构造四种组合：PENDING 未超时、PENDING 已超时、OVERDUE 未到新 deadline、DONE | `pending + processing + overdue + done == total`；无工单重复计入 | ✅ |
| C-5 | `deadline` 为空的边界 | 后端负责人 | 构造 `deadline=null` 的工单 | 不抛异常；归入待接单/处理中，不计入超时 | ✅ |
| C-6 | 升级层级边界 | 后端负责人 | 构造 `escalateLevel=normal/street/emergency` 各一单，跑一次巡检 | normal→street、street→emergency、emergency 不再重派且不发消息 | ✅ |
| C-7 | 消息去重幂等 | 后端负责人 | 同一工单同一类型连续触发 3 次通知 | 同一用户仅保留 1 条未读；已读后可再产生 1 条 | ✅ |
| C-8 | 前端构建 | 前端负责人 | `cd ylysh-web && npx vite build` | 构建成功，无语法/类型错误 | ✅ |
| C-9 | 前端回归 | 前端负责人 | `npx vitest run` | 30 个文件、216 例全通过 | ✅ |
| C-10 | 登录协议拦截 | 前端负责人 | 未勾选直接点登录；勾选后再点登录 | 未勾选出现提示且停留原页；勾选后进入隐私确认/登录流程 | ✅（浏览器实测） |
| C-11 | 代码评审记录归档 | 技术负责人 | 评审单需覆盖：统计口径、幂等边界、V40 数据删除范围 | 至少 1 名非作者评审通过并留痕 | ⬜ |

### 2.2 预发布环境验证

| # | 检查项 | 执行主体 | 验证方法与命令 | 通过标准 | 状态 |
|---|---|---|---|---|---|
| S-1 | 功能可用性：家属端登录 | 测试 | `/login` 勾选协议后登录 | 进入 `/home`，无报错 | ⬜ |
| S-2 | 功能可用性：社区工作台 | 测试 | `grid01/123456` 登录 `/community` | 工作台、工单列表、消息中心正常加载 | ⬜ |
| S-3 | 功能可用性：老人端 | 测试 | 老人账号登录 `/elderly`，点 SOS | 弹窗完整可见，「取消」「立即呼救」均可点；底部打卡区不遮挡 | ⬜ |
| S-4 | 性能对比（与基线偏差 ≤5%） | 测试/运维 | 复用 30 并发/60 QPS/600s 脚本 | `/api/risk/prediction` avg ≤ 基线 × 1.05；`/api/record/alerts` avg ≤ 基线 × 1.05；错误率 0 | ⬜ |
| S-5 | 资源水位 | 运维 | 压测期间 `docker stats yinling-api` + Prometheus | CPU 峰值 < 80%；内存 < 640 MiB 上限；无 OOM | ⬜ |
| S-6 | 依赖兼容性 | 后端 | MySQL 8.0、JDK 17、Element Plus 2.9、Vue 3.5 版本核对 | 与生产一致，无版本漂移 | ⬜ |
| S-7 | V40 迁移执行 | DBA/后端 | 预发布库执行启动迁移 | `flyway_schema_history` 出现 `version=40, success=1`；`idx_notify_order_type_read` 存在 | ⬜ |
| S-8 | V40 数据结果 | DBA | 执行 3.3 的去重校验 SQL | 重复未读组数为 0；已读消息条数不变 | ⬜ |
| S-9 | 迁移耗时 | DBA | 记录 V40 `execution_time` | 预发布 ≤ 60s；生产预估不超过 2 倍 | ⬜ |

### 2.3 风险前置检查

| # | 检查项 | 执行主体 | 验证方法与命令 | 通过标准 | 状态 |
|---|---|---|---|---|---|
| R-1 | 影响范围确认 | 产品/技术负责人 | 对照发布范围表逐项确认涉及页面与接口 | 影响面仅限：登录、老人端、社区工作台、工单与消息；无其他模块被动变更 | ⬜ |
| R-2 | 依赖服务兼容 | 运维 | 检查 Nginx、MySQL、后端容器健康状态 | 三个容器均 healthy；无异常重启 | ⬜ |
| R-3 | 数据一致性校验逻辑 | 后端 | 抽查 3 个社区看板与工单列表 | 分项之和 = 全部；已超时数与列表标红数一致 | ⬜ |
| R-4 | 异常分支处理 | 后端 | 断网、超时、并发接单、重复重派各构造一次 | 均返回明确提示，无 500、无脏写 | ⬜ |
| R-5 | V40 不可逆风险确认 | DBA/技术负责人 | 确认备份已完成（3.3 节） | 备份文件存在且可解压；恢复演练在预发布通过 | ⬜ |
| R-6 | 回滚脚本可用性 | 运维 | 在预发布演练第四节 A/B 两级回滚 | 每级 5 分钟内完成并验证通过 | ⬜ |
| R-7 | 前端静态资源可回滚 | 前端/运维 | 确认 `web/dist.bak-*` 已生成 | 备份目录存在且文件数与当前一致 | ⬜ |

### 2.4 上线准备

| # | 检查项 | 执行主体 | 验证方法与命令 | 通过标准 | 状态 |
|---|---|---|---|---|---|
| L-1 | 发布窗口确认 | 项目经理 | 避开用药提醒高峰（07:00–09:00、11:30–13:00、17:30–19:30） | 窗口已书面确认，参与人回复确认 | ⬜ |
| L-2 | 运维操作手册同步 | 运维 | 手册包含发布、验证、回滚三节 | 与本文件命令一致，版本号一致 | ⬜ |
| L-3 | 干系人通知 | 项目经理 | 通知家属端客服、社区运营、值班研发 | 通知记录留痕，明确回滚决策人 | ⬜ |
| L-4 | 监控告警规则 | 运维 | 核对 5xx 率、接口 p95、容器重启、MySQL 连接数、消息表增速告警 | 5 条告警均已启用且通知到值班群 | ⬜ |
| L-5 | 发布账号与权限 | 运维 | 确认发布账号具备 DDL 与应用目录写权限 | 可执行 `docker compose` 与 `mysqldump` | ⬜ |
| L-6 | 备份完成 | 运维 | 执行 3.3 备份命令 | jar、dist、nginx.conf、compose、两张表 dump 全部生成 | ⬜ |

### 2.5 发布执行时序

| 时点 | 动作 | 责任人 |
|---|---|---|
| T-1d | 完成 C/S/R/L 全部检查，评审归档 | 技术负责人 |
| T-2h | 生成备份（3.3），确认回滚脚本可用 | 运维 |
| T-2h | 冻结发布分支，通知干系人 | 项目经理 |
| T-0 | 替换 jar 与 dist → `docker compose up -d --no-deps api` → Nginx reload | 运维 |
| T+2m | 检查容器健康、Flyway V40 记录 | 运维 |
| T+10m | 执行 4.4 回滚验证标准的正向对照（功能 + 数据） | 测试 |
| T+30m | 观察错误率、消息增速，出发布结论 | 技术负责人 |

---

## 三、上线前检查命令（可直接复制）

### 3.1 变更与构建校验

```bash
# 后端
cd /opt/yinling/app && sha256sum app.jar          # 与本地制品比对
# 前端
ls -l /opt/yinling/web/dist/index.html            # 与制品哈希比对
```

### 3.2 发布前数据库预检查

```bash
docker exec -i yinling-mysql mysql -uroot -p"$DB_ROOT_PASSWORD" ylysh_db --table <<'SQL'
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
SHOW INDEX FROM community_notification;
SELECT COUNT(*) AS unread FROM community_notification WHERE read_flag = 0;
SQL
```

通过标准：最大版本为 39；不存在 `idx_notify_order_type_read`；未读总数已记录为基线值。

### 3.3 发布前备份（必须完成）

```bash
TS=$(date +%Y%m%d-%H%M%S)
BK=/opt/yinling/backups/p0-$TS
mkdir -p "$BK"
cp -a /opt/yinling/app/app.jar              "$BK/app.jar"
cp -a /opt/yinling/web/dist                 "$BK/dist"
cp -a /opt/yinling/web/nginx.conf           "$BK/nginx.conf"
cp -a /opt/yinling/docker-compose.yml       "$BK/docker-compose.yml"
docker exec yinling-mysql mysqldump -uroot -p"$DB_ROOT_PASSWORD" \
  --single-transaction --no-create-db ylysh_db community_notification \
  | gzip > "$BK/community_notification.sql.gz"
docker exec yinling-mysql mysqldump -uroot -p"$DB_ROOT_PASSWORD" \
  --single-transaction --no-create-db ylysh_db flyway_schema_history \
  | gzip > "$BK/flyway_schema_history.sql.gz"
echo "$BK" > /opt/yinling/backups/.last_p0_backup
ls -lh "$BK"
```

通过标准：6 个备份对象全部存在，两个 `.gz` 可 `gunzip -t` 通过。

### 3.4 发布命令

```bash
cd /opt/yinling
cp -a releases/current/app.jar app/app.jar.new
mv -f app/app.jar.new app/app.jar
rsync -a --delete releases/current/dist/ web/dist/
docker compose up -d --no-deps api
docker compose exec web nginx -t && docker compose exec web nginx -s reload
```

> HTTPS 切换（P0-1）单独执行：`cp web/nginx-https.conf.example web/nginx.conf` → `nginx -t` → `nginx -s reload`。证书未就绪时不切换，HTTP 下老人端会显示麦克风禁用提示。

### 3.5 发布后验证（正向）

```bash
curl -s --max-time 5 http://127.0.0.1:8080/actuator/health
docker logs --tail 100 yinling-api | grep -Ei "error|exception|flyway|Migrating"
docker exec -i yinling-mysql mysql -uroot -p"$DB_ROOT_PASSWORD" ylysh_db --table <<'SQL'
SELECT version, success, execution_time FROM flyway_schema_history WHERE version = '40';
SHOW INDEX FROM community_notification WHERE Key_name = 'idx_notify_order_type_read';
SELECT COUNT(*) AS duplicate_groups FROM (
  SELECT user_id, order_id, type
  FROM community_notification
  WHERE read_flag = 0 AND order_id IS NOT NULL
  GROUP BY user_id, order_id, type
  HAVING COUNT(*) > 1
) t;
SQL
```

---

## 四、标准化回滚方案

### 4.1 回滚触发条件

满足任一条件即由 **回滚决策人（技术负责人）** 在 5 分钟内下达回滚指令：

| 类别 | 判定标准（满足任一） | 观察窗口 |
|---|---|---|
| 可用性 | 全站或任一核心入口（`/login`、`/community`、`/elderly`）连续不可用 ≥ 3 分钟 | 即时 |
| 错误率 | 5xx 比例 > 1% 且持续 5 分钟；或任一分钟 > 5% | 5 min |
| 性能 | 核心接口 p95 超过基线 2 倍且持续 10 分钟 | 10 min |
| 核心功能 | 老人端无法完成打卡或 SOS、社区无法接单/完成、家属无法登录 | 即时 |
| 数据异常 | 看板分项之和 ≠ 全部（持续存在）；同一工单 SLA 消息单分钟新增 > 10 条；工单状态批量错乱 | 5 min |
| 数据安全 | V40 误删非重复消息，或被删除数据无法接受 | 即时 |
| 传输层 | HTTPS 切换后证书错误、全站 4xx/5xx 或无法访问 | 即时 |

> 说明：单页面样式问题（如 Toast 位置、抽屉宽度）不构成回滚条件，按热修复处理，避免不必要的整体回滚。

### 4.2 分级回滚策略

| 等级 | 适用场景 | 影响面 | 启动时限 | 预计完成 |
|---|---|---|---|---|
| A · 前端回滚 | 登录、老人端、社区界面的样式/交互回归 | 仅静态资源 | ≤ 2 min | 2–3 min |
| B · 运维配置回滚 | HTTPS/安全头导致不可访问 | Nginx + 端口 | ≤ 1 min | 1–2 min |
| C · 应用回滚 | 后端接口逻辑回归，且与 SLA 刷屏无关 | API 容器 | ≤ 3 min | 3–5 min |
| D · 数据回滚 | V40 数据被误删或索引引发锁表 | 数据库 | ≤ 5 min（先停写） | 视数据量 |

**优先级原则**：A → B → C → D。能只回前端就不动后端；能只回配置就不动镜像。

### 4.3 回滚操作步骤

#### A 级：前端回滚（最高优先，2 分钟）

| 步骤 | 执行主体 | 命令 | 预期结果 | 验证节点 |
|---|---|---|---|---|
| A-1 | 运维 | `BK=$(cat /opt/yinling/backups/.last_p0_backup); rsync -a --delete "$BK/dist/" /opt/yinling/web/dist/` | 静态资源恢复为发布前版本 | `ls -l web/dist/index.html` 时间戳变化 |
| A-2 | 运维 | `docker compose exec web nginx -s reload` | Nginx 重新加载 | 命令返回 0 |
| A-3 | 测试 | 硬刷新 `/login`、`/elderly`、`/community` | 页面回到发布前行为 | 登录提交、SOS 弹窗、抽屉均可用 |
| A-4 | 运维 | `curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1/` | 返回 200 | HTTP 200 |

#### B 级：Nginx 配置回滚（1 分钟）

| 步骤 | 执行主体 | 命令 | 预期结果 | 验证节点 |
|---|---|---|---|---|
| B-1 | 运维 | `BK=$(cat /opt/yinling/backups/.last_p0_backup); cp -a "$BK/nginx.conf" /opt/yinling/web/nginx.conf` | 恢复发布前配置 | 文件 diff 为空 |
| B-2 | 运维 | `docker compose exec web nginx -t && docker compose exec web nginx -s reload` | 校验通过并重载 | 返回 0 |
| B-3 | 运维 | `curl -s -o /dev/null -w '%{http_code}\n' https://<域名>/` | 按回滚目标返回 200 或 301 | 状态码符合预期 |

#### C 级：后端应用回滚（3 分钟）

| 步骤 | 执行主体 | 命令 | 预期结果 | 验证节点 |
|---|---|---|---|---|
| C-1 | 运维 | `BK=$(cat /opt/yinling/backups/.last_p0_backup); echo 'SPRING_FLYWAY_IGNORE_MIGRATION_PATTERNS=*:missing' >> /opt/yinling/.env` | 允许旧版本跳过「本地不存在的 V40」校验 | `.env` 存在该键 |
| C-2 | 运维 | `cp -a "$BK/app.jar" /opt/yinling/app/app.jar.new && mv -f /opt/yinling/app/app.jar.new /opt/yinling/app/app.jar` | jar 回退到发布前版本 | `sha256sum` 与备份一致 |
| C-3 | 运维 | `cd /opt/yinling && docker compose up -d --no-deps api` | 容器重建并启动 | `docker ps` 状态 Up |
| C-4 | 运维 | `curl -s http://127.0.0.1:8080/actuator/health` | `{"status":"UP"}` | 30–60s 内返回 UP |
| C-5 | 运维 | `docker logs --tail 50 yinling-api \| grep -Ei "flyway\|error"` | 无 Flyway 校验失败 | 无 `Validate failed` |
| C-6 | 测试 | 抽查工单列表、消息中心、风险看板 | 接口可用 | 无 5xx |

> **C 级回滚后必须做**：旧版本不识别 `escalateLevel=emergency` 的停止条件，SLA 刷屏可能复现。若日志出现「SLA 超时并已自动重派」高频重复，立即执行 4.5 的止血 SQL。

#### D 级：数据库回滚（5 分钟内启动，先停写）

| 步骤 | 执行主体 | 命令 | 预期结果 | 验证节点 |
|---|---|---|---|---|
| D-1 | 运维 | `docker compose stop api` | 停止写入，避免回滚期间新数据混入 | 容器 Exited |
| D-2 | DBA | `gunzip -c "$BK/community_notification.sql.gz" \| docker exec -i yinling-mysql mysql -uroot -p"$DB_ROOT_PASSWORD" ylysh_db` | 恢复发布前消息数据 | `SELECT COUNT(*)` 与发布前基线一致 |
| D-3 | DBA | `docker exec -i yinling-mysql mysql -uroot -p"$DB_ROOT_PASSWORD" ylysh_db -e "DROP INDEX idx_notify_order_type_read ON community_notification;"` | 删除新增索引 | `SHOW INDEX` 不含该索引 |
| D-4 | DBA | `docker exec -i yinling-mysql mysql -uroot -p"$DB_ROOT_PASSWORD" ylysh_db -e "DELETE FROM flyway_schema_history WHERE version='40';"` | 移除 V40 记录 | 查询 version=40 返回空 |
| D-5 | 运维 | `docker compose start api` | 应用恢复 | `/actuator/health` UP |

> D 级仅在「V40 误删数据」或「索引导致锁表」时使用。普通应用回归优先走 A/C，不必回滚数据库。

### 4.4 回滚验证标准

回滚完成后必须同时满足以下四组标准，方可宣布回滚成功：

**① 可用性**
- `/login`、`/community`、`/elderly` 三个入口均返回 200；
- `/actuator/health` 返回 `UP`；
- 容器无重启循环（`docker ps` 中 RestartCount 不增长）。

**② 核心功能**
- 家属端：勾选协议可登录，进入 `/home`；
- 社区端：消息抽屉一次展开、工单列表可分页、可接单与完成；
- 老人端：打卡成功、SOS 二次确认弹窗完整可见且可取消。

**③ 数据状态**
```sql
-- 工单统计互斥（分项之和 = 全部）
SELECT COUNT(*) AS total,
       SUM(status = 0) AS pending,
       SUM(status = 1) AS processing,
       SUM(status = 2) AS done,
       SUM(status = 3) AS overdue
FROM community_work_order;
-- 未读重复组为 0（若回滚到发布前数据，允许存在历史重复，但不得继续增长）
SELECT COUNT(*) FROM (
  SELECT user_id, order_id, type FROM community_notification
  WHERE read_flag = 0 AND order_id IS NOT NULL
  GROUP BY user_id, order_id, type HAVING COUNT(*) > 1
) t;
```
- 回滚后 10 分钟内，消息表总条数增长 ≤ 发布前同口径增速；
- 无工单状态被批量改写。

**④ 监控**
- 5xx 比例 < 0.5%（持续 10 分钟）；
- 核心接口 p95 回到基线 ±5%；
- 无新增 ERROR 日志关键字：`Validate failed`、`NullPointerException`、`Deadlock`。

### 4.5 回滚影响说明与补偿

| 影响项 | 说明 | 处理建议 |
|---|---|---|
| V40 删除的重复未读消息 | D 级回滚可从备份完整恢复；A/C 级回滚不恢复，已删除的重复消息不可找回 | 发布前必须完成 3.3 备份；如业务需要完整审计，先在预发布导出留存 |
| `escalateLevel` 已被提升 | 新版本可能把工单升到 `street/emergency`，旧版本不识别该字段 | 数据本身无害；旧版本会继续按 deadline 处理，需人工复核升级状态 |
| SLA 刷屏复现（C 级回滚） | 旧版本无幂等与升级上限 | 立即执行止血 SQL：<br>`UPDATE community_work_order SET deadline = DATE_ADD(NOW(), INTERVAL 30 DAY) WHERE status IN (0,3) AND deadline < NOW();`<br>事后人工校正 SLA 时限 |
| 前端分页丢失 | 回滚后消息中心回到一次性加载 | 若未读量仍大，先用 `markAllRead` 降低未读，再排期热修 |
| HTTPS 回退 | B 级回滚后回到 HTTP，老人端麦克风不可用 | 页面已显示提示，指导使用「我已吃药（直接确认）」 |
| Flyway 校验 | 旧 jar 不包含 V40，默认 validate 会失败 | 已在 C-1 通过 `SPRING_FLYWAY_IGNORE_MIGRATION_PATTERNS=*:missing` 规避；发布正常后应移除该临时项 |

**补偿操作顺序**：先恢复服务 → 再校验数据 → 最后清理临时配置（`.env` 中的 Flyway 忽略项、止血 SQL 改写的 deadline）。每一步均需在发布群留痕。

---

## 五、5 分钟快速回滚卡片

```bash
# 0. 取出最近一次备份目录
BK=$(cat /opt/yinling/backups/.last_p0_backup); echo "$BK"

# A. 前端回滚（约 60s）
rsync -a --delete "$BK/dist/" /opt/yinling/web/dist/
docker compose -f /opt/yinling/docker-compose.yml exec web nginx -s reload

# B. Nginx 配置回滚（约 30s）
cp -a "$BK/nginx.conf" /opt/yinling/web/nginx.conf
docker compose -f /opt/yinling/docker-compose.yml exec web nginx -t
docker compose -f /opt/yinling/docker-compose.yml exec web nginx -s reload

# C. 后端回滚（约 90s）
grep -q IGNORE_MIGRATION_PATTERNS /opt/yinling/.env || \
  echo 'SPRING_FLYWAY_IGNORE_MIGRATION_PATTERNS=*:missing' >> /opt/yinling/.env
cp -a "$BK/app.jar" /opt/yinling/app/app.jar.new && mv -f /opt/yinling/app/app.jar.new /opt/yinling/app/app.jar
cd /opt/yinling && docker compose up -d --no-deps api

# 验证
curl -s http://127.0.0.1:8080/actuator/health
curl -s -o /dev/null -w 'home=%{http_code}\n' http://127.0.0.1/
```

---

## 六、角色与职责

| 角色 | 职责 |
|---|---|
| 回滚决策人（技术负责人） | 依据 4.1 判定是否回滚，下达指令，宣布回滚完成 |
| 发布执行人（运维） | 执行 A/B/C/D 级命令，保留操作日志 |
| DBA | 执行 D 级数据恢复与索引、历史表处理 |
| 测试 | 执行 4.4 的回滚验证，反馈结论 |
| 项目经理 | 通知干系人、记录时间线、组织复盘 |

---

## 七、发布结论模板

```text
发布时间：____  发布版本：____
检查项完成：C __/11  S __/9  R __/7  L __/6
V40 执行：成功/失败，耗时 __ ms
核心功能：登录 __ 社区 __ 老人端 __
指标：5xx __%  p95 __ms  错误率 __%
消息增速：发布后 10 分钟新增 __ 条（发布前基线 __ 条）
结论：发布成功 / 已回滚（等级 __）/ 部分回滚
遗留问题：____
```