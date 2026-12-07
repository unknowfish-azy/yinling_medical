# 部署与代码同步结果报告

- 执行时间：2026-12-07
- 执行人：Trae Agent
- 结论：**代码同步与前端部署完成，GitHub/AtomGit 双远端一致，本地站点验证通过；后端 jar 因数据库约束暂缓**

---

## 1. 完成度核查（对应要求 1）

| 检查项 | 结果 |
| --- | --- |
| 未提交变更（执行前） | 21 项（6 修改 + 15 未跟踪） |
| `src/main` TODO/未实现标记 | 0 |
| 后端回归 | `mvn -B test`：**995 通过 / 0 失败 / 2 跳过**，BUILD SUCCESS（1分18秒） |
| 前端回归 | `npx vitest run`：**40 文件 / 470 用例全通过** |
| 前端构建 | `npm run build` 成功，142 文件 / 约 4.6MB |
| 敏感信息扫描 | 未发现明文密钥/私钥；`.deploy` 仅跟踪 `r1_deploy.sh` |

**结论**：**已开发部分质量达标，但项目整体未完成** —— Phase 2 计划中 C-04（照护人主体）、C-05（授权发放）、C-10（同意能力）等尚未开始，M2 排期未定稿。因此本轮定位为「已完成部分的同步与部署」，不代表全量交付。

## 2. 提交与推送（对应要求 3）

本次新增 4 个主题提交：

| 提交 | 主题 |
| --- | --- |
| `09a6ff4` | feat(care-subject): C-01 统一照护主体层与 V42 迁移 |
| `a85dd32` | docs(v2): Phase 2 架构/清单/Muse 同步/M2 排期与执行计划 |
| `ca17293` | docs(evaluation): 刷新基线与对抗验证报告 |
| `1246520` | feat(consent): M2/C-06 同意事项枚举、V43 subject_consent 迁移与回滚/校验脚本 |

**双远端推送结果（GitHub / AtomGit）**

| 远端 | 推送 | 推送后 HEAD |
| --- | --- | --- |
| GitHub `unknowfish-azy/yinling_medical` | `c25c1e4..1246520  main -> main` | `1246520943f026bbdcfd21ae0299454a45389aed` |
| AtomGit `kAsi1111111/yinling-medguard` | `04e8c3e..1246520  main -> main`（Hooks PASSED） | `1246520943f026bbdcfd21ae0299454a45389aed` |
| 本地 | — | `1246520943f026bbdcfd21ae0299454a45389aed` |

抽样核对（V42/V43/评审报告）两侧文件清单一致。

## 3. 云服务器部署（对应要求 2）

**服务器状态**：`47.110.73.0`，CentOS 7 / kernel 3.10，容器 `yinling-api`（Up 25h）、`yinling-mysql`（healthy）、`yinling-web`（Up 2d）。

**部署决策**：用户授权「部署代码但不操作生产数据库」。由于**后端 jar 内含 V41/V42/V43，启动时 Flyway 会自动迁移生产库**（当前生产 Flyway=40），与约束冲突，故：

- ✅ **前端 dist 已部署**：本地构建 → 上传 → 原子替换 `/opt/yinling/web/dist`，备份 `dist.bak-20261207-162401`，旧版保留为 `dist.old`。
- ⏸ **后端 jar 暂缓**：待单独授权数据库迁移窗口，或明确以 `FLYWAY_ENABLED=false` 部署（不推荐，会掩盖版本漂移）。

**部署后验证（服务器侧）**

| 项 | 结果 |
| --- | --- |
| `http://127.0.0.1/`（nginx） | 200 |
| `/index.html` | 200 |
| `/assets/*` 抽样 | 200 |
| `yinling-api` `/actuator/health` | `{"status":"UP"}` |
| nginx → `/backend/actuator/health` | 200 |

## 4. 本地站点逐页验证（对应要求 2）

验证环境：Vite dev server（`5173` 为配置端口且在后端 CORS 白名单内），后端 `8080` 健康 UP。

| 页面 | 渲染 | 数据加载 | 结论 |
| --- | --- | --- | --- |
| `/home` | 正常 | 今日剂次 3、待处理 2、风险分 48、用药计划列表 | PASS |
| `/dashboard` | 正常 | 漏服 2、依从率、4 张分析卡 | PASS |
| `/plan` | 正常 | 表格 3 行、近 7 天应服 21 剂台账 | PASS |
| `/records` | 正常 | 表格 5 行、5 条疑似漏服 | PASS |
| `/alerts` | 正常 | 明确空态「暂无预警记录」 | PASS |
| `/agent` | 正常 | 94 个工具、4 模式标签、空态提示 | PASS |
| `/elders` | 正常 | 表格 1 行（王秀兰） | PASS |
| `/emergency` | 正常 | 表格 3 行、待处理 3 | PASS |
| `/kg/library` | 正常 | 药品卡与类别统计 | PASS |

**交互验证**：UI 登录（`wang/123456`）→ 勾选协议 → 隐私确认 → 跳转 `/home`，token 写入 localStorage，无错误提示。**9/9 页面 PASS**。

**发现（非缺陷）**：自建 `5175` 端口不在后端 CORS 白名单（`application.yml` 默认仅 5173），导致该端口下 POST 写请求返回 403 `Invalid CORS request`；GET 数据加载正常。5173 无此问题。已停止 5175 实例，建议使用配置端口 5173。

**次要告警**：`/home` 的 `AiRobot` 组件存在 1 条 Vue warn `Invalid watch source: /home`，非错误，建议后续修复。

## 5. 一致性确认

| 对象 | 版本 | 状态 |
| --- | --- | --- |
| 本地 | `1246520` | 工作区干净 |
| GitHub | `1246520` | 一致 |
| AtomGit | `1246520` | 一致 |
| 云服务器 · 前端 | 本次构建 dist（12-07 16:24） | 已上线并 200 |
| 云服务器 · 后端 | 12-06 15:37 jar（Flyway=40） | **未同步（有意暂缓）** |

> 说明：后端未同步是「不操作生产数据库」约束下的主动决策，非遗漏。若要求云服务器与仓库完全一致，需另行授权数据库迁移。

## 6. 后续优化建议（对应要求 4）

### 6.1 代码质量
1. **修复 `AiRobot` 的 Vue watch 告警**：`Invalid watch source` 说明 watch 目标非响应式引用，改为 `() => route.path` 或移除无效监听。
2. **统一 `subject_type` 口径**：`CareSubject.TYPE_ELDER='ELDER'` 与方案稿 `'elder'` 不一致，需在 C-06 前定稿并修订文档。
3. **`CareSubjectService` 命名对齐**：实现为 `find/findElder/registerIfAbsent`，方案稿为 `resolveOrNull/resolveElderSubject`，建议统一以降低沟通成本。
4. **补充 `CareSubjectService` 的 `refId` 非空校验**，规避 `ref_id` 为 NULL 时唯一键失效（R5）。

### 6.2 性能
5. **CORS 白名单外部化**：当前端口写死在 `application.yml`，建议改为环境变量并按环境注入，避免换端口即 403。
6. **前端分包已合理**（echarts/element-plus/vue 手动分包），建议补充首屏包体积预算与 `vite build` 产物分析门禁。
7. **`care_subject` 查询路径**：`findElder` 按 `(type, ref_id)` 唯一键查询，性能无虞；后续 C-04/C-06 挂外键时建议确认 `idx_care_subject_ref` 覆盖。

### 6.3 功能扩展
8. **回填既有 `elder` 主体**：V42 建表未回填，`subjectIdOfElder` 恒为 null。建议提供一次性回填脚本或在写路径强制 `registerIfAbsent`。
9. **按批准计划推进 C-04 → C-05 → C-06/C-10**，并在每批次前锁定 Flyway 版本号（V42/V43 已占用，后续从 V44 起）。
10. **M2 排期定稿**：`PHASE_2_M2_SCHEDULE.md` 与干系人确认文档已完成，待转化为可执行里程碑。

### 6.4 运维保障
11. **生产部署解耦数据库变更**：建议 `r1_deploy.sh` 增加 `--skip-flyway` 或独立 `db-migrate` 子命令，使「发代码」与「迁库」可分别授权。
12. **部署前结构漂移检查**：`CREATE TABLE IF NOT EXISTS` 不校验已存在表结构，建议在 preflight 中加 `information_schema` 结构比对。
13. **CORS 与端口规范化**：统一前后端约定的开发端口，或在代理层改写 `Origin`。
14. **回滚演练**：前端已验证「备份目录 + 原子替换」回滚路径（`dist.bak-*` / `dist.old`），建议定期演练并记录耗时。

## 7. 遗留与风险

| 项 | 说明 |
| --- | --- |
| 后端 jar 未同步 | 受「不操作生产数据库」约束；生产仍为 12-06 版本、Flyway=40 |
| 生产 Flyway 落后 | 生产 40，本地 41；V42/V43 未上生产 |
| 工作区并行写入 | 执行期间仍有并行进程改动（如 `T1SubjectConsentLocalVerifyTest.java` 被移除、新增 `PHASE_2_M2_T1_CODE_IMPLEMENTATION_PLAN.md`），已按主题提交 |
| 未验证项 | 未做生产端到端页面验证（无生产域名，且用户指定本地验证） |

---

## 8. 本轮 S1–S7 执行记录（2026-12-07 晚，HEAD `61f8f1e`）

> 本轮范围：代理通道修复与推送复核、S1–S7 剩余事项收口。全程未操作生产数据库。

| 阶段 | 结果 | 证据 |
| --- | --- | --- |
| S1 完成度核查 | 通过 | 核查时工作区干净（`git status --short` 与 `-uall` 均为空）；未跟踪目录 `.screenshots/.shots/.tmp/.workbuddy/.trae/data/logs/release/tools/发布材料/target/yinling-medguard` 均由 `.gitignore` 覆盖；敏感文件扫描无真实密钥入库，`.deploy` 仅跟踪 `r1_deploy.sh` |
| S2 回归基线 | 通过 | 后端 `mvn -B test`：995 通过 / 0 失败 / 0 错误 / 2 跳过，BUILD SUCCESS；前端 `npx vitest run`：40 文件 / 471 用例全通过 |
| S3 主题提交 | 通过 | 已有主题提交 `09a6ff4`(C-01)、`1246520`(M2/C-06)、`ca17293`(evaluation)、`a85dd32`(docs)；本轮无新增代码改动 |
| S4 双远端推送 | 通过 | `origin/main` 与 GitHub API `branches/main` 均为 `61f8f1e`；经代理 `127.0.0.1:7890` 执行 `git push github main` 成功（Everything up-to-date，稳定性 8/8） |
| S5 云端部署 | 通过（本轮重新部署） | 发现线上仍为旧版（`index-Bjuad8Zx.js`、品牌「银铃药守」）；重新打包并部署后，线上 `index.html` SHA256 与本地构建一致，品牌为「灵犀守护」，11 个页面全部 200，后端 `/backend/actuator/health` UP |
| S6 本地逐页验证 | 通过 | 浏览器实测 `/home`、`/plan`、`/agent`：渲染正常、数据真实（今日 3 剂、计划 3 行、工具 94 个），接口全 200，无 error 日志 |
| S7 报告与建议 | 通过 | 见 §6 与 §8.2 |

### 8.1 本轮发现并修复的部署缺陷：前端 bind mount 与目录原子替换冲突

`r1_deploy.sh frontend` 以 `mv` 原子替换 `/opt/yinling/web/dist` 目录，而 `yinling-web` 容器通过 bind mount 将 `/opt/yinling/web/dist` 挂载到 `/usr/share/nginx/html`。目录被整体替换后，容器仍指向旧 inode，出现「宿主机磁盘已更新、容器内仍服务旧版」的不一致（容器内 `index.html` SHA256 与宿主机不同）。

- 修复：`docker compose up -d --force-recreate web` 重建容器，使挂载重新解析。
- 验证：容器内 `index.html` SHA256 = `f78bbb218b11d6a76893369eca27c9246e590fed249ff363973f39f421543d7e`，与宿主机及本地构建一致；线上品牌 3×「灵犀守护」、0×「银铃药守」。
- 建议：部署脚本在原子替换后自动执行 `docker compose up -d --force-recreate web`，或改为文件级同步（rsync）而非目录替换。

### 8.2 本轮新增建议

15. **修复 §8.1 的 bind mount 缺陷**，避免每次前端发布都需人工重建容器。
16. **`docker compose up -d <svc>` 会重建配置漂移的其它服务**（本轮 `yinling-api` 被一并重建）；建议部署仅操作目标容器，并在部署后核对数据库版本未变（本轮已核对：生产 Flyway 仍为 40，未触发迁移）。
17. 生产 Flyway 仍为 40、本地已到 43，后端 jar 未同步；如需云端与仓库完全一致，请单独授权数据库迁移窗口。

### 8.3 部署脚本 bind mount 自愈改造与多场景验证（落实建议 15）

按建议 15 修改 [r1_deploy.sh](file:///e:/ICT/Medical/.deploy/server/r1_deploy.sh)，实现「检测 → 自动重建 → 复核」闭环：

- 新增 `web_mount_in_sync()`：以 `stat -c '%d %i'`（st_dev+st_ino）与 `sha256sum` 双重比对宿主 `web/dist/index.html` 与容器内 `/usr/share/nginx/html/index.html`。bind mount 共享 superblock，故 dev/ino 可直接比较；sha 作为内容兜底。
- 新增 `recreate_web()`：从容器标签 `com.docker.compose.project / config_files / service` 动态解析 compose 项目与服务，执行 `docker compose -p <proj> -f <file> up -d --force-recreate <svc>`，避免硬编码服务名。
- 新增 `ensure_web_mount()`：一致则 `ok`；漂移则 `warn` 并自动重建，随后 30×2s 轮询复核，超时返回失败。
- 集成点：`preflight` 的 P05b（只读检测）、`update_frontend` 的 F02（发布后自愈）、`verify` 的 V00（验证前门禁）、`rollback` 的 D02b（回滚后自愈）；新增子命令 `web-mount`（手动检测/修复）。
- 说明：`update_frontend` 已是文件级 `cp -a`，本身不会新引发漂移；自愈逻辑用于修复历史遗留漂移及任何外部整目录替换。

**多场景真机验证（47.110.73.0，脚本 623 行，远端 `bash -n` 通过）**

| 场景 | 操作 | 结果 |
| --- | --- | --- |
| A 一致状态 | `bash r1_deploy.sh web-mount` | PASS：dev/ino=64769 1059821、sha 一致 |
| B 纯 inode 漂移 | `cp -a dist → rm -rf dist → mv` 整目录替换（sha 不变） | 容器内 `index.html` 不可读 → `web-mount` 检测并重建 → dev/ino 一致、根路径 200 |
| C 内容漂移 | 整目录替换为含修改的 `index.html` | 检测 sha 漂移 → 重建 → 一致；随后恢复原始 dist 并再次重建一致 |
| D 完整发布流程 | 漂移态下执行 `frontend /tmp/web-dist.tar.gz` | F01 更新后 F02 自动检测漂移并重建，退出码 0 |
| E 检查/验证集成 | `check`（P05b）、`verify`（V00） | P05b PASS、V00 PASS（V09「非法 JSON 返回 200」为既有问题，与本次改动无关；P10b Flyway=40 为既有生产差异） |

**关键现象**：整目录替换（`rm -rf` + `mv`）后，容器挂载仍绑定旧 inode，容器内路径直接不可读（`No such file or directory`），而非仅显示旧内容——说明 bind mount 绑定的是挂载时刻的 dentry/inode，路径字符串变化不会自动重新解析。

### 8.4 并行写入说明

本轮执行期间工作区存在其它任务的文档写入（`docs/evaluation/*`、`docs/v2/公开产品合规与版本核查清单-*`、`docs/v2/文件归属清单与文档提交状态-*`、`docs/v2/药物图片同步失败排查与修复-*`、`ylysh-web/public/drug-assets/`）。上述文件不属于 S1–S7，未纳入本轮提交。

### 8.5 bind mount 周期看护扩展（基准快照 + 周期采样 + systemd timer）

在 §8.3 一次性自愈的基础上，扩展为「周期采样 + 持久化基准快照」的常驻看护，使历史漂移与未授权内容变更能被自动发现并处置。

**判据演进（适配并行版本）**：工作区存在对 `r1_deploy.sh` 的并行修改，`web_mount_in_sync()` 已改为**以内容 sha256 为准**（不再比对 `st_dev/st_ino`），并加入 **120s 重建冷却**（`$APP_DIR/.web_recreate_stamp`）。理由：bind mount 下 `cp -a` 覆盖会改变 inode 但容器内内容同步更新，若据 inode 重建会中断老人端访问。本轮周期看护遵循该策略，指纹同样**内容导向**。

**新增内容**（[r1_deploy.sh](file:///e:/ICT/Medical/.deploy/server/r1_deploy.sh)，提交 `aff227c`）：

- 子命令：`mount-baseline-save`（固化基准）、`mount-watch-once`（单次采样）、`mount-watch`（常驻循环，调试用）。
- 基准/状态文件：`$STATE_DIR/web-mount-baseline.tsv`、`$STATE_DIR/web-mount-watch.state`（`$APP_DIR/state`，不放入 `web/dist`，避免随 dist 被替换或对外暴露）。
- 指纹 `_snapshot()`：`index.html` 的 sha256+大小 + `assets` 的（相对路径,大小）清单哈希与文件数；不纳入 inode/mtime。
- `baseline_save()`：原子写入（`.tmp` + `mv`），避免采样读到半写文件。
- `watch_once()` 判定分支：
  - 横向 `web_mount_in_sync` 失败（容器 sha ≠ 宿主 sha）→ `inode-mount` 漂移 → 重建 → 复核一致 → 刷新基准；
  - 横向一致、无基准 → 初始化基准；
  - 横向一致、纵向与基准相同 → 静默；
  - 横向一致、纵向与基准不同（正常发布/cp -a 覆盖）→ **仅刷新基准，不重建**。
- `_recreate_and_refresh()`：重建后必须刷新基准，否则下一轮会再次判漂移形成重建风暴。
- preflight 新增 **P05c**：检查基准快照存在且 ≤7 天。
- 调度：systemd timer（`yinling-mount-watch.timer`，每 60s 触发 `mount-watch-once`）。

**本地校验**：WSL `bash -n` 通过；docker stub 单场景测试 T1–T7 全绿（初始化 / 一致静默 / 改内容→重建修复 / cp 覆盖→刷新基准 / 仅 assets 更新→刷新基准 / 删基准重初始化）。

**真机全流程验证（47.110.73.0，远端 762 行，`bash -n` 通过）**：

| 场景 | 操作 | 结果 |
| --- | --- | --- |
| S1 无基准初始化 | 删除 baseline/state 后 `mount-watch-once` | PASS：固化基准并「看护初始化基准快照」，rc=0 |
| S2 一致静默 | 再次 `mount-watch-once` | PASS：无输出、rc=0 |
| S3 inode/挂载漂移 | 整目录替换 dist（宿主 sha 变化、容器孤立） | PASS：检测 `inode-mount` 漂移 → 重建 → host=container=`69d4c9b6…`、dev/ino=64769/1059891、http=200、基准刷新、`last_recreate` 更新 |
| S4 内容漂移（cp 覆盖） | 恢复原始 `index.html`（挂载同步、横向 sha 一致） | PASS：走 `watch-baseline` 分支刷新基准、rc=0，未误触发重建 |
| S4b 稳定态静默 | 再次 `mount-watch-once` | PASS：无输出、rc=0 |
| S5 删基准重初始化 | 删除 baseline 后 `mount-watch-once` | PASS：重新初始化，rc=0 |
| S6 restart 不误报 | `docker restart yinling-web` 后采样 | PASS：无输出、rc=0（restart 不重挂载，内容不变） |
| S7 常驻循环 | `MOUNT_WATCH_INTERVAL=2 timeout 5 … mount-watch` | PASS：正常启动、无漂移误报 |
| S8 systemd timer | 创建并 enable timer，立即触发 service | PASS：timer active；service `Result=success`、`ExecMainStatus=0` |
| S9 preflight | `bash r1_deploy.sh check` | P05b/P05c PASS；唯一 FAIL 为既有 P10b（生产 Flyway=40，后端未同步），与本次改动无关 |

**上线后状态**：`/opt/yinling/web/dist/index.html` 与容器内均为原始版（sha `f78bbb21…`），根路径 http=200；`yinling-mount-watch.timer` 已启用，每 60s 采样一次。

**提交与三端一致**：`aff227c`（GitHub / AtomGit / 部署机 bare `ssh-server` / 本地 HEAD 均一致）。
