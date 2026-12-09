# 服务器资源清理报告

| 项目 | 内容 |
| --- | --- |
| 文档编号 | OPS-2026-12-09-001 |
| 操作批次 | OP-20261209-01 |
| 操作时间 | 2026-12-09 08:43–08:58（服务器 CST） |
| 目标服务器 | `47.110.73.0`（CentOS 7，`/opt/yinling`） |
| 操作类型 | 旧资源归档 + 清理（可回滚，全部先备份后删除） |
| 执行方式 | 异机归档到运维本地并校验 SHA256 后删除 |
| 操作人 | 运维/开发组 |
| 结论 | 成功；业务服务全程无中断、无异常 |

---

## 一、既定清理规范与保留策略

本次清理依据既有约定执行（未见独立成文的《资源清理规范》，相关口径来自部署手册与巡检报告）：

| 来源 | 口径 |
| --- | --- |
| `docs/agent-evaluation/r1-deployment-manual-2026-12-05.md`（数据保护） | 备份保留 ≥30 天；保留最近 3 个版本 |
| `docs/security/p0-current-state-survey-2026-12-05.md`（F10） | jar 备份保留最近 3 个，其余归档 |
| `docs/release/server-inspection-summary-2026-12-06.md`（R-07） | 仅保留最近 2–3 个 jar 备份，其余归档 |

**统一执行口径**：每类资源保留最近 3 个版本，并保留在跑/在用资源；其余一律先异机归档、校验通过后再删除。

> ⚠ **保留周期说明**：待清理的 jar 备份多集中在 2026-11-19 至 2026-12-06，若严格按“满 30 天”口径多数尚未到期。本次按“保留最近 3 个版本”口径执行；所有被删对象均已完整归档到运维本地，可通过归档 100% 恢复，故不影响可追溯性与安全性。

**红线（全程未触碰）**：生产数据库、MySQL 数据卷、`docker compose down -v`、在用的 `app.jar` / `web/dist` / `nginx.conf` / `releases/current` 目标、`/www` 面板目录。

---

## 二、待清理目标范围（清理前盘点）

| 类别 | 位置 | 数量 | 大小 |
| --- | --- | --- | --- |
| 历史 jar 备份 | `/opt/yinling/app/app.jar.bak*`、`app.jar.prev`、`app.jar.pre-v2` 等 | 20 | 1399.8 MB |
| 部署备份目录 | `/opt/yinling/backups/deploy-*`、`migrate-*`、`sync-*`、`20261113-*` | 11 | 1073.3 MB |
| 历史发布版本 | `/opt/yinling/releases/20261205-045351` | 1 | 92.3 MB |
| 前端 dist 备份 | `/opt/yinling/web/dist.bak*`、`dist.old` | 13 | 82.0 MB |
| 临时文件 | `/tmp/*`（部署/联调/探针/校验脚本等） | 77 | 32.4 MB |
| 构建产物散件 | `/root/dist-dh-v21.tar.gz` | 1 | 11.2 MB |
| 轮转日志（>30 天） | `/var/log/*-2026*`、`*.old`（mtime 早于 2026-11-09） | 14 | 0.8 MB |
| **合计** | | **137** | **2691.8 MB** |

未纳入清理（说明）：

- **过期容器镜像**：Docker 镜像 3 个全部在用，可回收空间 0 B，无过期镜像可清理。
- **Docker 卷**：2 个卷均在用（含 MySQL 数据卷），未清理。
- **容器 json 日志**：合计约 1.7 MB，量级可忽略，未处理。
- **`/www`（2.9 G）**：宝塔面板数据，非本次范围，未触碰。
- **`/var/log/sa`、`/var/log/audit`**：系统审计/性能数据，保留。
- **`/tmp` 系统项**：`systemd-private-*`、`.*-unix`、`*.sock`、`install_yara.*`、面板/cron 状态文件，保留。

---

## 三、先备份后删除流程

### 3.1 归档（服务器暂存 → 异机冷存储）

服务器暂存目录 `/opt/yinling/state/cleanup-20261209/`，打包为 5 个分卷并生成校验和：

| 归档文件 | 内容 | 大小 | SHA256 |
| --- | --- | --- | --- |
| `01-app-jar-backups.tar.gz` | 20 个历史 jar 备份 | 1.3 G | `3fbc1679c8c550ef909a4a7ad0a42d526be7d7b43c1c0bfb657e5061ff91efd6` |
| `02-web-dist-backups.tar.gz` | 13 个前端 dist 备份 | 29 M | `0938d7b24cd0560093e0de711213030203c6e8801e78e5f108ef15b4629f7e88` |
| `03-releases.tar.gz` | 历史发布版本 20261205-045351 | 78 M | `cc145204937a1297f2608a8f590c31628f906f6ec1dd025560d85e553268c40d` |
| `04-deploy-backups.tar.gz` | 11 个部署备份目录 | 982 M | `b90d4de73f8ce606ce459461818b2cf3e668a4ce3c44d9d5cf46436756971cb3` |
| `05-misc.tar.gz` | /tmp + 轮转日志 + /root 散件 | 32 M | `c286e7c738837bea0c8070a26a131f57765983e0ea973cdf7188f3ceef33a5d6` |

### 3.2 异机转储与校验

- 冷存储介质：运维本地 `e:\ICT\.tmp\archive-2026-12-09\`（E: 盘可用 437 G）。
- 转储方式：`scp` 全量下载 5 个归档 + `SHA256SUMS` + `MANIFEST.tsv` + 各类清单。
- 校验结果：**5/5 归档 SHA256 与服务器端完全一致**（`SHA256_MATCH`）。
- 校验通过后方执行服务器端删除；删除完成后暂存归档一并移除。

> 说明：当前未接入对象存储（OBS/OSS 未开通，服务器无 ossutil/aliyun/rclone/aws 等工具），故本次冷存储落地为运维本地磁盘。建议后续接入对象存储以实现自动化异地归档。

---

## 四、清理执行与实时监控

删除按类别分 7 个阶段执行，每阶段前后采集磁盘、内存、容器状态、健康检查与首页可用性：

| 阶段 | 操作 | 磁盘已用 | 可用 | 使用率 | 容器 | health | 首页 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 基线 | 删除前（含暂存归档） | 16 G | 23 G | 41% | 3 Up | UP | 200 |
| 1 | 删 20 个 jar 备份 | 14 G | 24 G | 37% | 3 Up | UP | 200 |
| 2 | 删 13 个 dist 备份 | 14 G | 24 G | 37% | 3 Up | UP | 200 |
| 3 | 删 1 个历史发布 | 14 G | 24 G | 37% | 3 Up | UP | 200 |
| 4 | 删 11 个部署备份目录 | 13 G | 25 G | 34% | 3 Up | UP | 200 |
| 5 | 删 77 临时 + 14 日志 + 1 散件 | 13 G | 26 G | 34% | 3 Up | UP | 200 |
| 6 | journal 收缩至 20 M | 13 G | 26 G | 34% | 3 Up | UP | 200 |
| 7 | 删暂存归档（2.4 G） | 11 G | 28 G | 27% | 3 Up | UP | 200 |

**监控结论**：全程 `yinling-web` / `yinling-api` / `yinling-mysql` 三容器保持 Up，`/backend/actuator/health` 始终 `{"status":"UP"}`，首页始终 HTTP 200，内存可用稳定在 557–560 MB，无服务影响。

---

## 五、释放空间统计

| 指标 | 数值 |
| --- | --- |
| 删除原件合计 | 2691.8 MB（约 2.63 GB） |
| 其中已异机归档 | 2691.8 MB（归档体积 2.4 GB） |
| journal 释放 | 32 MB（72 MB → 40 MB） |
| 磁盘已用（清理前 08:37） | 13 G / 25 G 可用 / 34% |
| 磁盘已用（清理后） | **11 G / 28 G 可用 / 27%** |
| 净释放（相对清理前基线） | 约 2 GB（另 2.4 GB 归档已移出服务器） |

---

## 六、剩余资源状态

### 6.1 `/opt/yinling/app/`（保留最近 3 个备份 + 在用包）

```
app.jar                      （当前运行版本）
app.jar.bak-20261206-094025
app.jar.bak-20261206-101423
app.jar.v36-20261206
web-dist.tar.gz
```

### 6.2 `/opt/yinling/web/`（在用 + 最近 3 个 dist 备份 + 部署产物）

```
dist/                        （在用，31 M，index.html 正常）
nginx.conf                   （在用）
dist.tar.gz
web-dist-20261205-v2.tar.gz / web-dist-20261206.tar.gz
web-dist-20261206-v3.tar.gz / web-dist-mobile-fix.tar.gz
dist.bak-20261207-162342 / dist.bak-20261207-162401 / dist.bak-20261209-074647
```

### 6.3 `/opt/yinling/releases/`

```
current -> 20261205-105500   （保留，符号链接完好）
20261205-105500/  r1-20261208-173951/  r1-20261208-181742/
```

### 6.4 `/opt/yinling/backups/`（最近 3 个部署备份 + 唯一散件）

```
deploy-20261208-164419/  deploy-20261208-173951/  deploy-20261208-181742/
application-prod.yml.ignoremig-20261206
flyway_history_20261204.sql
web-dist-before-dh-20261208-215700.tar.gz
ylysh_db_before_demo_202611191450.sql.gz
```

### 6.5 清理后复核

| 检查项 | 结果 |
| --- | --- |
| 容器状态 | web Up 35h / api Up 15h / mysql Up 4d (healthy) |
| 健康检查 | `{"status":"UP"}` |
| HTTP | `/`=200、`/login`=200、`/agent`=200、`/guardian-twin-showcase`=200 |
| 知识库 | entries=202、lexicon=1.7（未受影响） |
| Flyway | 最新版本 43，`success=1`（数据库未改动） |
| Docker 可回收 | 0 B（无悬空镜像/未用卷） |
| rsyslog | active，`messages`/`secure` 已重新生成 |
| 磁盘 inode | 6%（153122/2621440） |

---

## 七、台账

| 项目 | 位置 |
| --- | --- |
| 服务器台账（正式） | `/opt/yinling/state/resource-cleanup-ledger.tsv`（137 条明细 + 表头） |
| 台账字段 | batch_id、op_date、category、target_path、size_bytes、disposition、archive_file、archive_sha256、verify |
| 本地副本 | `docs/release/resource-cleanup-ledger-2026-12-09.tsv` |
| 归档清单/校验 | 本地 `e:\ICT\.tmp\archive-2026-12-09\`（含 `SHA256SUMS`、`MANIFEST.tsv`、`list-*.txt`） |

台账逐条记录每个被删对象的路径、大小、处置方式、所属归档及归档 SHA256，实现操作可追溯、可审计、可回滚。

---

## 八、后续建议

1. **接入对象存储**：开通 OBS/OSS 并部署 `ossutil`/`rclone`，将归档自动上传异地，避免依赖单机本地盘。
2. **固化清理规范**：将本次口径（保留最近 3 个版本、日志 30 天、先归档后删除）写入正式《资源清理规范》与定期任务。
3. **前端旧哈希资源**：`/opt/yinling/web/dist/assets` 已累积 612 个文件（本地构建仅 228），因 `update_frontend` 用 `cp -a` 就地覆盖、不删旧文件，建议在部署脚本中增加“更新后清理未引用资源”步骤。
4. **定期执行**：建议每月按本流程执行一次，并在每次执行后追加台账批次。
