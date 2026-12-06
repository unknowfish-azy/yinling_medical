# 生产环境迁移与全链路联调执行报告

| 项目 | 内容 |
| --- | --- |
| 报告编号 | YL-OPS-MIG-20261206-RPT-01 |
| 执行日期 | 2026-12-06 |
| 执行环境 | `47.110.73.0` / `/opt/yinling` / Docker Compose |
| 关联计划 | [PRODUCTION-MIGRATION-INTEGRATION-PLAN.md](file:///e:/ICT/Medical/docs/p0-baseline/PRODUCTION-MIGRATION-INTEGRATION-PLAN.md) |
| 执行结论 | **生产已切换到新版本应用与前端，数据库处于 Flyway 36，服务健康，回归通过；存在 1 起需归档说明的非计划自动变更** |

---

## 一、结论摘要

| 检查项 | 结果 |
| --- | --- |
| 数据库 Schema | Flyway **36**，V32～V36 全部 `success=1` |
| 运行应用 | 新版本 jar，SHA256 `82837551…65e6b0` |
| 前端 | 新 dist 已上线，134 个文件，`index.html` 已更新 |
| 服务健康 | `{"status":"UP"}`，公网与 Nginx 均 200 |
| 生产回归 | 39 项断言全部通过 |
| 新版本写路径联调 | 生产库副本上 27 项断言全部通过 |
| 5xx | 0 个 5xx 指标序列 |
| 错误日志 | 仅 1 条验证脚本故意构造的非法 JSON WARN，无真实异常 |
| 容器 | 3 个容器全部 Up，0 重启，0 OOM |
| 资源 | API 391 MB / CPU 0.59%，宿主可用 627 MB，磁盘剩余 27 GB |
| 回滚资产 | 旧 jar、旧 dist、Flyway 兼容配置均已备份并校验 |
| 遗留问题 | 无阻塞问题；华为云 ASR/TTS、外部告警仍为既有未接入状态 |

---

## 二、执行时间线与关键事件

| 时间（CST） | 事件 | 说明 |
| --- | --- | --- |
| 09:36 | 生产基线采集 | Flyway 31；`elder=3 / medication_plan=10 / dose_task=267` |
| 09:38 | 全量备份完成 | `/opt/yinling/backups/migrate-20261206-093847`，SHA256 校验通过 |
| **09:40** | **非计划自动变更** | 新 jar 曾短暂启动并执行 V32～V36；随后 jar 被替换回旧版本，API 于 09:40:41 重启 |
| 09:43 | 非计划配置覆盖 | 出现 `config/application-prod.yml`（忽略 missing 迁移），用于让旧 jar 在 36 库上启动；现已不存在 |
| 09:49 | 本次 Stage-0 | 预迁移校验、清理临时库 `ylysh_migrate_20261206094030`、移除空目录 `app.jar.new`、建立切换备份 |
| 09:50 | Stage-1 canary | 新 jar 对生产 36 库只读冒烟，Flyway 校验 37 个迁移通过 |
| 09:52 | Stage-2 联调 | 生产库副本 `ylysh_it_20261206095228` 上完成 27 项写路径断言，事后已删除副本 |
| 09:54 | Stage-3 切换 | 原子替换 jar + 原地同步前端，健康门禁 18 秒通过，启动耗时 14.67 秒 |
| 09:55 | Stage-4 回归 | 生产主实例 39 项断言通过，5xx=0，健康 10/10 |
| 09:56 | Stage-5 观察 | 60 秒健康 12/12，无 OOM、无长事务，数据量不变 |
| 09:57 | 收尾 | 清理临时目录，公网首页/健康检查 200 |

### 2.1 关于 09:40 非计划变更

- 事实：生产 Flyway 在 09:40:48 由新 jar 启动时完成 V32～V36 迁移；随后运行 jar 被换回旧版本（旧版无 V32～V36 脚本），因此依赖一份 `ignore-migration-patterns: "*:missing"` 覆盖配置才可继续启动。
- 证据：`flyway_schema_history` 记录时间 09:40:48；API 日志显示 09:40:56 `Started YlyshApplication`，09:43:56 旧版本再次启动；`app.jar.bak-20261206-094025` 与旧 jar 同哈希。
- 影响：数据库已前移到 36，原计划“从 31 迁移”不再适用；旧应用在新库上运行约 13 分钟。
- 处置：本次以“已迁移库 + 新应用正式上线”为目标继续执行；09:43 的覆盖配置已不存于生产，新版本启动时 Flyway 严格校验 37 个迁移通过。
- 建议：`/opt/yinling/switch_main.sh` 未被 cron/systemd 调度，属人工触发脚本；建议归档或加锁，禁止再以 `app.jar.new` 作为自动触发入口。

---

## 三、阶段执行与校验证据

### 3.1 Stage-0 迁移前校验

| 校验项 | 结果 |
| --- | --- |
| 主应用健康 | UP |
| Flyway | 36，V32～V36 全部 success |
| 核心表可读 | `elder=3 / medication_plan=10 / dose_task=267 / family_elder=4 / emergency_event=16 / agent_pending_action=22` |
| 新 jar SHA256 | `82837551…65e6b0`，与构建产物一致，压缩结构完整 |
| 新 jar 迁移脚本 | 含 `V32`～`V36`（`BOOT-INF/classes/db/migration/`） |
| 备份可恢复性 | SQL gzip 可解压，含 74 条 `CREATE TABLE`，SHA256SUMS 全部 OK |
| 临时库清理 | 已删除 `ylysh_migrate_20261206094030` 并回收授权 |
| 空目录清理 | 已移除 `app.jar.new` 空目录 |
| 切换备份 | `/opt/yinling/backups/deploy-20261206-20261206-094908` |

> 说明：Stage-0 日志中的 2 条 FAIL 为脚本断言写法问题（`pipefail` 与 `head -30` 截断），经二次核验新 jar 已含 V36、备份 SQL 含完整建表语句，非真实问题。

### 3.2 Stage-1 新版本 canary（对生产 36 库）

| 项目 | 结果 |
| --- | --- |
| 启动 | 健康 34 秒，`Started YlyshApplication` |
| Flyway | `Successfully validated 37 migrations`；`Current version: 36`；`up to date` |
| 只读接口 | 登录、老人列表、用药计划、剂次看板、风险预测、语音状态全部 200 |
| 新路由 | `/api/voice/undo`、`/api/voice/confirm-text`、`/api/ocr/recognitions/pending` 均返回 401（已注册） |
| 日志错误 | 0 |
| 资源 | 峰值 334 MB / 512 MB 限额，无 OOM |

### 3.3 Stage-2 全链路联调（生产库副本，零生产写入）

为避免污染真实用药与审计数据，写路径联调在**生产库逐字节副本**上执行，使用同一新 jar。

| 编号 | 场景 | 结果 |
| --- | --- | --- |
| U01 | 老人确认用药 | 通过 |
| U02 | 同幂等键重复提交 | 返回 `idempotent=true` 回放 |
| U03 | 无幂等键重复确认 | 不报错、不重复副作用 |
| U04 | 确认事件数 | 仅 1 条 |
| U05/U06 | 记录与剂次状态 | 记录=已确认(3)，剂次=已服(1) |
| U07 | 幂等表 | 1 条 |
| U08/U09 | 撤销、重复撤销 | 成功；第二次 `alreadyRevoked=true` |
| U10/U11 | 撤销后状态 | 记录=待确认(0)，剂次=待服(0) |
| U12 | 纠正事件 | 仅 1 条 |
| U13 | 家属调用撤销 | 403 |
| U14/U15 | 跨老人确认 | 拒绝并写入 `audit_log` |
| U16 | 未绑定老人数据读取 | 拒绝 |
| U17 | 缺少字段 | 业务错误 |
| U18/U19 | OCR 待确认队列、异常 ID | 通过 |

合计 **27/27 通过**，实例错误日志 0；联调后副本库与授权已删除。

### 3.4 Stage-3 生产切换

| 步骤 | 结果 |
| --- | --- |
| 前置校验 | 新 jar / 前端包 SHA 一致，回滚基线存在，健康 UP，磁盘充足 |
| jar 切换 | 原子替换，运行 SHA `82837551…65e6b0` |
| 健康门禁 | 18 秒 UP |
| 启动耗时 | 14.67 秒 |
| Flyway | 严格校验 37 个迁移；当前版本 36 |
| 接口冒烟 | 登录与 5 个核心读接口全部 200 |
| 新路由 | `/api/voice/undo` 已注册 |
| 前端 | 解压后原地同步，`index.html` 哈希更新，134 个文件一致 |
| 静态资源 | 新哈希资源经 Nginx 200 |
| 重启后错误 | 0 |

合计 **22/22 通过**。

### 3.5 Stage-4 生产全链路回归

覆盖：健康检查、首页、家属登录、老人列表、用药计划、剂次看板/明细、风险预测、预警、智能体角色/LLM/人设、语音状态/目录、语音问答/导航/帮助/重复/空输入/唤醒、语音写操作确认与取消、文本问答与事实校验、诊断安全拒答、OCR 队列、未登录 401、非法 JSON。

- 断言：**39/39 通过**
- Prometheus：200，**0 个 5xx 序列**
- 30 秒健康检查：**10/10**
- 数据库：连接 6，运行线程 2，慢查询 0，长事务 0
- 错误日志：唯一 1 条为验证脚本故意提交的非法 JSON WARN

### 3.6 Stage-5 稳定性与一致性

| 项目 | 结果 |
| --- | --- |
| 容器 | api/mysql/web 全部 Up，restart=0，OOM=false |
| 60 秒健康采样 | 12/12 全部 200，耗时 5～8 ms |
| 数据量 | `elder=3`、`dose_task=267` 与迁移前一致 |
| 新表 | `medication_plan_version=10`；其余新表按预期为 0 或审计数据 |
| 回滚资产 | 旧 jar（`77053178…`）、旧 dist、兼容配置均存在 |
| 公网 | 首页 200、健康检查 200（服务器侧与本地外网均验证） |
| 临时资源 | 副本库、canary、`dist.new`、临时数据目录均已清理 |

---

## 四、性能指标

| 场景 | 观测值 |
| --- | --- |
| 健康检查 | 5～11 ms |
| 登录 | 102 ms |
| 老人列表 / 用药计划 | 17～23 ms |
| 剂次看板 / 明细 | 26～37 ms |
| 风险预测 | 82 ms |
| 语音状态 / 目录 | 5～16 ms |
| 语音导航 / 帮助 / 重复 | 6～13 ms |
| 语音问答（含大模型） | 1.85 s |
| 文本问答（新问题） | 11.76 s |
| 语音写操作（生成待确认） | 319 ms |

> 文本新问题 11.76 s 为大模型首次推理耗时，属既有外部依赖波动；建议纳入持续观测。

---

## 五、系统运行状态确认

| 维度 | 状态 |
| --- | --- |
| 应用 | `yinling-api` Up，新版本，健康 UP |
| 数据库 | `yinling-mysql` Up(healthy)，Flyway 36，无长事务 |
| 前端 | `yinling-web` Up，新 dist 已生效 |
| CPU / 内存 | API 0.59% / 391 MB；MySQL 0.68% / 333 MB |
| 宿主 | 可用内存 627 MB，磁盘 27 GB 可用（30% 使用） |
| 网络 | 公网首页与健康检查 200 |
| 日志 | 无真实 ERROR/Exception/OOM |

**结论：生产环境稳定可用。**

---

## 六、回滚预案

### 6.1 应用回滚（推荐，约 30 秒）

```bash
BK=/opt/yinling/backups/deploy-20261206-20261206-094908
cp -a $BK/app.jar /opt/yinling/app/app.jar
# 旧 jar 不含 V32-V36，需恢复 Flyway 兼容配置后才能启动
cp -a $BK/application-prod.yml /opt/yinling/config/application-prod.yml
docker restart yinling-api
curl -s http://127.0.0.1/backend/actuator/health
```

### 6.2 前端回滚

```bash
BK=/opt/yinling/backups/deploy-20261206-20261206-094908
rm -rf /tmp/dist.rollback && mkdir -p /tmp/dist.rollback
tar -xzf $BK/web-dist.tar.gz -C /tmp/dist.rollback
rsync -a --delete /tmp/dist.rollback/dist/ /opt/yinling/web/dist/
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1/
```

### 6.3 数据库回滚（最后手段）

- 备份：`/opt/yinling/backups/migrate-20261206-093847/ylysh_db.sql.gz`
- 仅在应用回滚仍无法恢复时使用；需先停止 API，恢复后再启动，并接受迁移窗口内的数据丢失。

### 6.4 回滚资产校验

| 资产 | 值 |
| --- | --- |
| 旧 jar SHA256 | `7705317809d8563761e46b5d0d5d93c29ccd47829f2c4366e84682470a4851b7` |
| 新 jar SHA256 | `82837551cf120632ccfbfa8a58be7f20377462f8b1d2f843a2385fe05f65e6b0` |
| 备份清单 | `SHA256SUMS` 全部 OK |

---

## 七、遗留事项与建议

1. **非计划变更归档**：09:40 的自动迁移/重启未走本次变更流程，建议确认触发人/脚本归属，并将 `/opt/yinling/switch_main.sh` 归档或加锁，禁止 `app.jar.new` 作为隐式发布入口。
2. **华为云 ASR/TTS 未配置**：浏览器语音识别正常，设备端云端识别仍为降级状态，属既有配置状态。
3. **外部告警未接入**：Prometheus 指标可用，但未配置 Alertmanager 规则；建议补充 5xx、健康检查失败、容器重启、JVM 内存与磁盘阈值告警。
4. **长稳观察**：本次完成迁移窗口内的分钟级监控；建议按计划继续 7 天观察，重点关注文本问答大模型耗时与内存曲线。
5. **生产写路径验证方式**：确认/撤销写路径在生产库副本上完成，避免污染真实用药记录；上线后如出现真实确认操作，可按同一套断言复测。

---

## 八、操作日志与证据索引

| 阶段 | 日志路径（生产机） |
| --- | --- |
| 预迁移校验 | `/opt/yinling/logs/migrate-20261206-preflight-20261206-094908.log` |
| canary | `/opt/yinling/logs/migrate-20261206-canary-20261206-095013.log` |
| 副本联调 | `/opt/yinling/logs/migrate-20261206-integration-20261206-095228.log` |
| 生产切换 | `/opt/yinling/logs/migrate-20261206-switch-20261206-095402.log` |
| 生产回归 | `/opt/yinling/logs/migrate-20261206-e2e-20261206-095514.log` |
| 切换后检查 | `/opt/yinling/logs/migrate-20261206-postcheck-20261206-095624.log` |
| 全量备份 | `/opt/yinling/backups/migrate-20261206-093847/` |
| 切换备份 | `/opt/yinling/backups/deploy-20261206-20261206-094908/` |

---

## 九、最终确认

- 数据库：Flyway 36，V32～V36 全部成功，核心数据量与迁移前一致。
- 应用：新版本 jar 已上线，健康 UP，启动与运行无异常。
- 前端：新 dist 已生效，静态资源可访问。
- 联调：生产回归 39 项、副本写路径 27 项、切换 22 项，全部通过。
- 监控：无 5xx、无 OOM、无长事务、无真实错误日志。
- 回滚：资产完整、命令明确、兼容配置已留存。

**生产环境当前稳定可用，无遗留阻塞问题。**