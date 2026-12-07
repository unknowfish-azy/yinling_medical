# 绑定挂载 inode 漂移检测与周期看护 技术验证报告

| 项 | 内容 |
| --- | --- |
| 报告名称 | 绑定挂载 inode 漂移检测与周期看护技术验证报告 |
| 报告版本 | v1.1 |
| 编制日期 | 2026-12-08 |
| 编制人 | Trae Agent |
| 验证对象 | `Medical/.deploy/server/r1_deploy.sh`（提交 `aff227c`，762 行，md5 `d34d798e7d528af9cd4726a540b910aa`） |
| 验证环境 | 生产服务器 `47.110.73.0`（CentOS Linux 7.9.2009 / kernel 3.10.0-1160.119.1.el7）；Docker Server 26.1.4；Docker Compose v2.27.1；容器 `yinling-web` |
| 关联文档 | [PHASE_2_DEPLOY_SYNC_REPORT.md](file:///e:/ICT/Medical/docs/v2/PHASE_2_DEPLOY_SYNC_REPORT.md) §8.3 / §8.5 |
| 结论摘要 | 17/17 验证场景通过；生产环境内容一致性 100%；周期看护 timer 已上线运行 |

> **数据总来源说明**：本报告全部数值来自 2026-12-07 22:01–22:31（CST）在 `47.110.73.0` 上的实际命令采集（`date +%s%3N`、`curl -w`、`systemctl show`、`sha256sum`、`stat`），以及本地 WSL 桩测试输出。每条数据均在正文标注来源命令或采集节点，未做任何推测性补充。

---

## 1. 概述与范围

### 1.1 背景

银铃药守前端静态资源通过 **bind mount** 挂载进 `yinling-web` 容器：宿主 `/opt/yinling/web/dist` → 容器 `/usr/share/nginx/html`。当运维执行**整目录替换**（`rm -rf` + `mv`）时，宿主路径指向新 inode，而容器挂载仍绑定旧 inode，导致容器内文件不可读或服务旧版内容（详见 §4.1）。

在 §8.3 一次性自愈（`web-mount`）基础上，本轮扩展为**「周期采样 + 持久化基准快照」**的常驻看护，实现历史漂移与未授权内容变更的自动发现与处置。

### 1.2 验证范围

| 覆盖 | 内容 |
| --- | --- |
| 功能 | 基准固化、单次采样、常驻循环、systemd timer 调度、preflight 门禁 |
| 场景 | 初始化、一致静默、inode/挂载漂移、内容漂移（cp 覆盖）、restart 不误报、删基准重初始化 |
| 非功能 | 执行耗时、内容一致性、调度周期、服务可用性 |

### 1.3 不在本次范围

- 后端 jar 同步与数据库迁移（既有暂缓项，见 §3.3 P10b / §6 O4）。
- 统计学意义的检测准确率评测（原因见 §3.1）。

---

## 2. 测试场景梳理

本模块 100% 覆盖已执行的全部验证用例：本地桩测试 7 例（T1–T7）、真机验证 10 例（S1–S9，含 S4b）。每例含场景描述、前置依赖、标准操作步骤、实际执行结果、异常情况记录。

### 2.1 本地桩测试（WSL，docker stub）

**环境**：WSL bash；`APP_DIR=/tmp/yltest`；stub `docker` 脚本模拟 `docker exec sha256sum`、`docker inspect -f`、`docker compose up -d --force-recreate`。
**统计口径**：每场景独立执行，以退出码与输出文本判定；来源为本地桩测试会话输出。

| 编号 | 场景描述 | 前置依赖条件 | 标准操作步骤 | 实际执行结果 | 异常情况记录 |
| --- | --- | --- | --- | --- | --- |
| T1 | 无基准初始化 | 基准/状态文件不存在 | 执行 `mount-baseline-save` → `mount-watch-once` | PASS：固化基准并输出「看护初始化基准快照」，rc=0 | 无 |
| T2 | 一致态静默 | 基准=实时 | 执行 `mount-watch-once` | PASS：无输出，rc=0 | 无 |
| T3 | 改内容触发漂移 | 容器视图 ≠ 宿主内容 | 修改宿主 `index.html` → `mount-watch-once` | PASS：检测 `inode-mount` 漂移 → 桩重建 → 复核一致 → 刷新基准，rc=0 | 开发期曾出现 `case "$(live_vs_baseline_drift)"` 捕获 stdout 导致分支永不命中，已修复为 `rc=$?` 判定 |
| T4 | cp 覆盖不误报 | 宿主与容器视图同步变化 | `cp` 覆盖 `index.html`（sha 变、inode 变、内容同步）→ `mount-watch-once` | PASS：走 `watch-baseline` 刷新基准，未触发重建，rc=0 | 早期 inode 判据版本会误报并尝试重建；改为内容 sha 判据后消除 |
| T5 | 仅 assets 更新 | `assets/a.js` 内容变化 | 修改 assets → `mount-watch-once` | PASS：清单指纹变化 → 刷新基准，rc=0 | 无 |
| T6 | 删基准重初始化 | 基准被删除 | `rm baseline` → `mount-watch-once` | PASS：重新初始化基准，rc=0 | 开发期 `_state_set` 首次运行出现重定向告警（`No such file or directory`），已改为 `[ -f "$WSTATE" ]` 保护 |
| T7 | 稳定态复检 | 基准=实时 | 再次 `mount-watch-once` | PASS：无输出，rc=0 | 无 |

**本地结论**：T1–T7 全绿；`wsl bash -n` 语法校验通过。

### 2.2 真机验证（47.110.73.0）

**环境**：见封面；远端脚本 762 行，远端 `bash -n` 通过。
**统计口径**：每场景独立执行；结果以退出码、命令输出与 http 状态码判定；来源为服务器命令输出（采集时间 22:01–22:31 CST）。

| 编号 | 场景描述 | 前置依赖条件 | 标准操作步骤 | 实际执行结果 | 异常情况记录 |
| --- | --- | --- | --- | --- | --- |
| S1 | 无基准初始化 | 删除 `web-mount-baseline.tsv` 与 `web-mount-watch.state` | `mount-watch-once` | PASS：固化基准并「看护初始化基准快照」，rc=0 | 无 |
| S2 | 一致态静默 | 基准=实时 | `mount-watch-once` | PASS：无输出，rc=0 | 无 |
| S3 | inode/挂载漂移（整目录替换） | 备份目标目录，制造宿主 sha 与容器内容差异 | `cp -a dist /tmp/dist.s3target` → 追加注释 → `mv dist /tmp/dist.oldmount` → `mv target dist` → `mount-watch-once` | PASS：检出 host=`69d4c9b6…` ≠ container=`f78bbb21…`；`inode-mount` 漂移 → 重建 → host=container=`69d4c9b6…`、dev/ino=64769/1059891 一致、http=200、基准刷新、`last_recreate` 更新为 22:08:55 | 执行前需确认 120s 重建冷却已过期（上次重建 22:01:26），否则重建被冷却拦截；本次冷却已过期，无异常 |
| S4 | 内容漂移（cp 覆盖恢复） | S3 后系统处于漂移内容 | `cp -a /tmp/dist.orig/index.html` 恢复原始内容（挂载同步、横向 sha 一致）→ `mount-watch-once` | PASS：走 `watch-baseline` 分支刷新基准，未误触发重建，rc=0 | 首次执行时因纵向漂移仍调用重建、被 120s 冷却拦截导致 exit 30；经修正判定语义（横向一致仅刷新基准）后复测通过 |
| S4b | 稳定态复检 | S4 后基准=实时 | `mount-watch-once` | PASS：无输出，rc=0 | 无 |
| S5 | 删基准重初始化 | 删除基准 | `mount-watch-once` | PASS：重新初始化，rc=0 | 无 |
| S6 | restart 不误报 | 容器运行中 | `docker restart yinling-web` → `mount-watch-once` | PASS：无输出，rc=0（restart 不重挂载，内容不变） | 无 |
| S7 | 常驻循环 | 容器正常 | `MOUNT_WATCH_INTERVAL=2 timeout 5 … mount-watch` | PASS：正常启动，无漂移误报 | 无 |
| S8 | systemd timer 调度 | 已创建 unit | `systemctl enable --now` + 立即 `start` service | PASS：timer `active`；service `Result=success`、`ExecMainStatus=0` | 无 |
| S9 | preflight 门禁 | 系统正常 | `bash r1_deploy.sh check` | PASS：P05b/P05c 通过；整体 PASS=25 / FAIL=1 | 唯一 FAIL 为既有 P10b（生产 Flyway=40，后端 jar 未同步），与本次改动无关；已在 §6 O4 记录 |

**真机结论**：S1–S9 全绿。

---

## 3. 可量化验证指标体系

### 3.1 指标口径与采集环境说明

| 项 | 说明 |
| --- | --- |
| 采集环境（软件） | CentOS Linux 7.9.2009；kernel 3.10.0-1160.119.1.el7；Docker Server 26.1.4；Docker Compose v2.27.1 |
| 采集环境（硬件/主机） | 生产服务器 `47.110.73.0`；本地校验环境为 WSL bash |
| 采集时间 | 2026-12-07 22:01–22:31 CST |
| 耗时测量工具与口径 | `date +%s%3N` 毫秒级 shell 计时，含 `docker exec` 往返；样本量 5，取算术平均 |
| 可用性测量工具与口径 | `curl -w '%{http_code} %{time_total}'`；样本量 3，取观测值 |
| 调度测量工具与口径 | `systemctl list-timers` / `systemctl show`，读取 `NextElapseUSecRealtime`、`LastElapseUSecRealtime`、`ExecMainStartTimestamp`、`ExecMainExitTimestamp` |
| 场景通过率口径 | PASS 场景数 / 总场景数（确定性规则验证，非统计抽样） |
| 误报口径 | 正常态被判定为漂移的次数 |
| 漏报口径 | 注入漂移未被检出的次数 |

> **重要说明**：本系统为**确定性规则系统**（sha/清单比对），无标注数据集、无随机抽样，故不提供统计学意义的准确率/误报率/漏报率；以工程口径计数与阈值达标判定替代，确保结论可复现、可校验。

### 3.2 功能正确性指标

| 指标 | 基准参考值 | 实际测量值 | 相对偏差率 | 达标判定 | 数据来源 |
| --- | --- | --- | --- | --- | --- |
| 场景通过率（真机 S1–S9） | 10/10 | 10/10 | 0% | 达标 | 真机会话输出 |
| 场景通过率（本地 T1–T7） | 7/7 | 7/7 | 0% | 达标 | 本地桩测试输出 |
| 内容一致性（宿主 vs 容器 sha256） | 完全一致 | `f78bbb21…` = `f78bbb21…` | 0% | 达标 | `sha256sum`（22:30 采集） |
| 挂载 dev/ino 一致性（S3 重建后） | 一致 | 64769 / 1059891 两侧一致 | 0% | 达标 | `docker exec stat -c` |
| 误报次数（正常态判漂移） | 0 | 0（S2/S4b/S6/S7） | 0% | 达标 | 场景复检输出 |
| 漏报次数（注入漂移未检出） | 0 | 0（S3 检出并修复） | 0% | 达标 | S3 输出 |
| 基准快照时效（P05c） | ≤7 天 | 0 天 | 0% | 达标 | `stat -c %Y`（22:30 采集） |

### 3.3 性能与调度指标

| 指标 | 基准参考值 | 实际测量值 | 相对偏差率 | 达标判定 | 数据来源 |
| --- | --- | --- | --- | --- | --- |
| `mount-watch-once` 单次耗时 | ≤200 ms | 均值 134.8 ms（131/139/130/139/135） | −32.6% | 达标 | `date +%s%3N` 5 次采样 |
| 容器重建耗时（S3） | ≤60 s | 约 3 s（22:08:52 重建 → 22:08:55 复核一致） | −95.0% | 达标 | 场景日志时间戳 |
| http 首包延迟 | ≤100 ms | 1 ms（3 次均 0.001 s） | −99.0% | 达标 | `curl -w` 3 次采样 |
| http 状态码 | 200 | 200 | 0% | 达标 | `curl` |
| timer 调度周期 | 60 s | 60 s（Last 22:30:06 → Next 22:31:06） | 0% | 达标 | `systemctl list-timers` |
| timer 单次执行耗时 | ≤5 s | 1 s（22:30:06 → 22:30:07） | −80.0% | 达标 | `systemctl show` |
| preflight 本次相关项 | FAIL=0 | FAIL=0（整体 PASS=25/FAIL=1，P10b 既有） | — | 达标 | `r1_deploy.sh check` |

> 相对偏差率 = (实际测量值 − 基准参考值) / 基准参考值；负值表示优于阈值。

### 3.4 一致性溯源数据（生产快照 2026-12-07 22:30 CST）

| 项 | 值 | 来源 |
| --- | --- | --- |
| 宿主 `index.html` sha256 | `f78bbb218b11d6a76893369eca27c9246e590fed249ff363973f39f421543d7e` | `sha256sum` |
| 容器 `index.html` sha256 | `f78bbb218b11d6a76893369eca27c9246e590fed249ff363973f39f421543d7e` | `docker exec sha256sum` |
| assets 文件数 | 232 | `find … | wc -l` |
| assets 清单哈希 | `09c8adc40a1ba19a05bde7eab73eaa09f78d5bc38628c9c1748516125a89bc9b` | 基准文件内容 |
| 基准文件 | `state/web-mount-baseline.tsv`，157 B，mtime `1796652575` | `stat -c` |
| 状态文件 | `last_recreate=2026-12-07 22:08:55`；`last_fingerprint=283b5e894806a8b56e60ed0f6cc11b3a45d566ac377335eca845505bc6c07990` | 状态文件内容 |
| 容器 | created `2026-12-07T14:08:52Z`（=22:08:52 CST）；started `14:08:53Z`；`RestartCount=0` | `docker inspect` |

---

## 4. 核心原理差异对比

### 4.1 判据方案对比：inode 判据 vs 内容 sha 判据

| 对比维度 | 方案 A：`(st_dev, st_ino)` inode 判据 | 方案 B：内容 sha256 判据（本项目最终采用） |
| --- | --- | --- |
| 底层实现逻辑 | 同一文件系统内 `(dev, ino)` 唯一标识 inode；比对挂载绑定 inode 与路径解析 inode | 比对宿主与容器内文件内容哈希；内容一致即视为同步 |
| 完整执行流程 | `stat -c '%d %i'`（宿主/容器）→ 不等即漂移 → 重建 | `sha256sum index.html` + assets 清单 → 不等即漂移 → 重建 |
| 适用场景边界 | ext4/XFS 单 fs 场景可靠；**btrfs subvolume、overlayfs 下退化**（subvolume 独立 `st_dev`、overlay 虚拟 inode） | 跨 fs/跨容器运行时通用；但无法识别内容相同的 inode 变化（视为正常） |

**差异点实际影响范围**：

| 差异点 | 性能影响 | 稳定性影响 | 兼容性影响 |
| --- | --- | --- | --- |
| 方案 A 的 inode 比对 | `stat` 开销极低 | `cp -a`/覆盖类操作导致**误报**，触发不必要重建，**中断在线老人端访问** | ext4/XFS 可靠；btrfs/overlayfs 不可靠 |
| 方案 B 的内容 sha 比对 | 需读取文件计算哈希，开销略高（实测采样均值 134.8 ms，仍远低于阈值） | 内容变化才告警，**低误报**；inode 变化不告警，避免部署期误重建 | 跨 fs/容器运行时通用 |
| 判据切换的净效果 | 采样耗时仍达标 | 消除部署期误报，提升在线稳定性 | 覆盖 btrfs/overlayfs 场景 |

### 4.2 理论原理 vs 工程实现对比

| 维度 | 理论原理 | 工程实现（`r1_deploy.sh`） |
| --- | --- | --- |
| 底层实现逻辑 | inode 唯一性 + 挂载绑定语义 | 内容 sha256 为准，inode 辅助信号 |
| 完整执行流程 | 挂载绑定 inode ≠ 路径当前 inode → 判定漂移 | 容器 sha ≠ 宿主 sha → 判定漂移 → 重建 → 复核 → 刷新基准 |
| 适用场景边界 | 通用挂载语义 | 面向前端静态资源 bind mount 场景，含冷却/瞬态/原子写等工程约束 |
| 稳定性机制 | 无 | 120s 重建冷却、5×2s 瞬态等待、基准原子写、防重建风暴闭环 |

### 4.3 不同文件系统下的实现差异

| 文件系统 | inode 语义 | 对检测的影响 | 本项目适配 |
| --- | --- | --- | --- |
| ext4 | inode 号稳定，删除重建换号；`st_dev` 标识 fs | inode 比对可靠，但覆盖类操作可能换号 | sha 兜底，inode 仅辅助 |
| XFS | inode 64 位，分配器复用 | 同 fs 内唯一；跨导出需注意 | 同上 |
| btrfs | **每个 subvolume 独立 `st_dev`**；快照/回滚改变 inode | inode 判据易误判 | 必须以 sha 为准 |
| overlayfs（容器镜像层） | 上下层合并，inode 由虚拟层决定 | 容器内 `stat` 语义与宿主不同 | 以容器内 `sha256sum` 为准 |

---

## 5. 结论总结

1. **功能验证通过**：本地 T1–T7 与真机 S1–S9 共 17 个场景全部 PASS，覆盖初始化、静默、漂移、恢复、重初始化、restart、常驻循环、timer 调度与 preflight 门禁。
2. **内容一致性达标**：生产环境宿主与容器 `index.html` sha256 完全一致（`f78bbb21…`），assets 232 文件清单哈希一致（§3.4）。
3. **判据选型正确**：采用内容 sha256 为准后，`cp -a` 覆盖类正常操作不再误报（S4），同时 S3 的整目录替换漂移被准确检出并自动修复。
4. **性能可接受**：单次采样均值 134.8 ms、重建约 3 s、http 1 ms、timer 周期 60 s，均优于参考阈值（§3.3）。
5. **工程闭环完整**：重建冷却、瞬态等待、基准原子写、重建后刷新基准共同规避了重建风暴与半写读取风险。
6. **数据可复现**：全部数值标注采集环境、时间节点与统计口径，来源可追溯（§3.1、§3.4）。

---

## 6. 改进建议与后续行动

| 编号 | 类型 | 说明 | 建议行动 | 优先级 |
| --- | --- | --- | --- | --- |
| O1 | 待优化 | inode 判据已降为辅助，未参与最终判定 | 如需底层观测能力，可另存 `(dev, ino)` 到状态文件供审计，不参与重建决策 | 低 |
| O2 | 待优化 | 纵向指纹仅覆盖 `index.html` 与 `assets` 清单，未含权限/软链特征 | 评估是否纳入 `stat` 模式位，防止权限类漂移 | 中 |
| O3 | 待优化 | 无统计意义的准确率评测（缺标注数据集） | 建立漂移注入的回归用例集，长期统计误报/漏报 | 中 |
| O4 | 后续行动 | 后端 jar 与生产 Flyway 未同步（P10b，Flyway=40） | 另行授权数据库迁移窗口或提供 `--skip-flyway` 独立子命令 | 高（既有项） |
| O5 | 后续行动 | 部署期连续变更触发 120s 冷却会延迟修复 | 内容 sha 一致即免重建已在纵向分支实现；冷却仅作用于真漂移重建，维持现状 | 低 |
| O6 | 后续行动 | 本报告数据来源为单次采集 | 后续每次发版后复采 §3.4 溯源数据并追加到报告附录 | 低 |

---

## 附录 A：验证命令清单（可复现）

```bash
# 本地语法校验（WSL）
wsl bash -n /mnt/e/ICT/Medical/.deploy/server/r1_deploy.sh

# 真机核心命令
bash /opt/yinling/r1_deploy.sh mount-baseline-save
bash /opt/yinling/r1_deploy.sh mount-watch-once
bash /opt/yinling/r1_deploy.sh check
systemctl status yinling-mount-watch.timer
docker exec yinling-web sha256sum /usr/share/nginx/html/index.html
sha256sum /opt/yinling/web/dist/index.html
```

## 附录 B：关联提交与文件

| 项 | 值 |
| --- | --- |
| 脚本提交 | `aff227c`（GitHub / AtomGit / ssh-server / 本地一致） |
| 前序报告提交 | `3a4360d`（`PHASE_2_DEPLOY_SYNC_REPORT.md` §8.5） |
| 脚本文件 | [r1_deploy.sh](file:///e:/ICT/Medical/.deploy/server/r1_deploy.sh) |
| systemd unit | `/etc/systemd/system/yinling-mount-watch.service`、`/etc/systemd/system/yinling-mount-watch.timer` |
| 状态/基准 | `/opt/yinling/state/web-mount-baseline.tsv`、`/opt/yinling/state/web-mount-watch.state` |

---

*本报告所有数据均来自 2026-12-07 的实际验证采集，未做任何推测性补充。*
