# 绑定挂载 inode 漂移检测方案 落地实施指南

| 项 | 内容 |
| --- | --- |
| 文档名称 | 绑定挂载 inode 漂移检测方案落地实施指南 |
| 文档版本 | v1.0 |
| 编制日期 | 2026-12-08 |
| 编制人 | Trae Agent |
| 依据文档 | [BIND_MOUNT_DRIFT_WATCH_TECHNICAL_REPORT.md](file:///e:/ICT/Medical/docs/v2/BIND_MOUNT_DRIFT_WATCH_TECHNICAL_REPORT.md)（v1.1，提交 `6aad288`） |
| 适用对象 | 研发工程师、运维工程师、SRE |
| 落地对象 | `Medical/.deploy/server/r1_deploy.sh`（提交 `aff227c`，762 行，md5 `d34d798e7d528af9cd4726a540b910aa`） |
| 验证基线 | 生产服务器 `47.110.73.0`（CentOS 7.9.2009 / kernel 3.10.0-1160.119.1.el7；Docker 26.1.4；Compose v2.27.1）；17/17 场景通过（报告 §2） |
| 文档用途 | 直接指导研发与运维团队完成该方案的工程化部署、参数配置、异常处置与长期运维 |

> **编写原则**：本指南所有命令、参数、阈值、文件路径均来自已验证的 `r1_deploy.sh` 实现与 2026-12-07 的真机验证采集（报告 §3、§4）。凡属建议值（非验证结论）均明确标注「建议」及其依据，不得与验证数据混淆。

---

## 0. 方案原理速览（部署前必读）

### 0.1 检测对象

银铃药守前端静态资源通过 **bind mount** 挂载进 `yinling-web` 容器：

```
宿主 /opt/yinling/web/dist  →  容器 /usr/share/nginx/html
```

当运维执行**整目录替换**（`rm -rf` + `mv`）时，宿主路径指向新 inode，而容器挂载仍绑定旧 inode，导致容器内文件不可读或服务旧版内容（报告 §4.1）。

### 0.2 双判据机制

| 判据 | 比对内容 | 判定 | 处置 |
| --- | --- | --- | --- |
| 横向判据 | 宿主 `dist/index.html` sha256 vs 容器 `/usr/share/nginx/html/index.html` sha256 | 不等 → **inode/挂载漂移** | 自动重建容器 → 复核 → 刷新基准 |
| 纵向判据 | 实时指纹（index sha+size + assets 清单哈希+文件数）vs 基准快照 | 横向一致且指纹不等 → **内容已更新**（正常发布/cp 覆盖） | 仅刷新基准，**禁止重建** |

> **关键设计**：判据以**内容 sha256 为准**，inode 仅作辅助信号。原因：bind mount 下 `cp -a` 覆盖会改变 inode 但容器内内容同步更新，若据 inode 判定会误报并中断老人端访问（报告 §4.1、场景 S4）。

### 0.3 核心闭环

```
周期采样（timer 60s）
  → 横向 sha 比对
      ├─ 不一致 → inode-mount 漂移 → 重建（120s 冷却）→ 复核一致 → 刷新基准
      └─ 一致 → 纵向指纹比对
            ├─ 无基准 → 初始化基准
            ├─ 一致   → 静默
            └─ 不一致 → 刷新基准（不重建）
```

---

## 1. 前置依赖与环境适配要求

### 1.1 软件依赖清单

| 依赖 | 版本/要求 | 验证基线 | 检查命令 |
| --- | --- | --- | --- |
| Bash | ≥4.0 | CentOS 7 自带 4.2.46 | `bash --version` |
| Docker Engine | ≥20.10（推荐 26.x） | 26.1.4 | `docker version --format '{{.Server.Version}}'` |
| Docker Compose | v2.x（推荐 v2.27+） | v2.27.1 | `docker compose version` |
| systemd | ≥219（CentOS 7 自带） | systemd 219 | `systemctl --version` |
| `sha256sum` | 容器内与宿主均可用 | coreutils 8.22 | `sha256sum --version` |
| `stat`、`find`、`awk`、`mv` | coreutils/findutils/gawk | 同左 | `stat --version` |

> **容器内依赖**：`yinling-web` 镜像内必须存在 `sha256sum` 与 `stat`（nginx 官方镜像基于 Alpine/Alpine-nginx 时默认含 `sha256sum`；若为精简镜像需先行验证，见 §4.3 F5）。

### 1.2 目录与文件依赖

| 路径 | 要求 | 说明 |
| --- | --- | --- |
| `$APP_DIR` = `/opt/yinling` | 存在且可写 | 部署根目录 |
| `$APP_DIR/web/dist/index.html` | **必须存在** | 横向判据的锚点文件；缺失将判漂移 |
| `$STATE_DIR` = `/opt/yinling/state` | 存在且持久 | 存基准与状态；**禁止放入 `web/dist`**（会随 dist 被替换或对外暴露） |
| `$BASELINE` = `/opt/yinling/state/web-mount-baseline.tsv` | 初始不存在由脚本创建 | 内容指纹快照，157 B 量级 |
| `$WSTATE` = `/opt/yinling/state/web-mount-watch.state` | 初始不存在由脚本创建 | 存 `last_fingerprint`、`last_recreate` |
| `$APP_DIR/.web_recreate_stamp` | 脚本自动创建 | 重建冷却时间戳（秒级 epoch） |
| `r1_deploy.sh` | 部署于 `/opt/yinling/r1_deploy.sh` | systemd unit 调用路径 |

### 1.3 容器元数据依赖

`recreate_web()` 通过 `docker inspect` 读取 `yinling-web` 的 compose 标签动态解析重建参数，**不硬编码服务名**：

```
com.docker.compose.project
com.docker.compose.project.config_files
com.docker.compose.service
```

部署前必须确认三个标签均非空：

```bash
docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}'                                        yinling-web
docker inspect -f '{{index .Config.Labels "com.docker.compose.project.config_files"}}'                          yinling-web
docker inspect -f '{{index .Config.Labels "com.docker.compose.service"}}'                                        yinling-web
```

若任一为空，`recreate_web()` 将输出 `无法解析 yinling-web 的 compose 元数据` 并返回失败（报告 §4.2）。

### 1.4 权限要求

| 操作 | 所需权限 | 说明 |
| --- | --- | --- |
| 读取 `web/dist`、写 `state/` | root 或属主可写 | 建议 root |
| `docker exec` / `docker compose` | docker 组或 root | 建议 root |
| `systemctl enable/start` | root | timer 管理 |
| 读取容器标签 | docker 访问权限 | — |

### 1.5 操作系统适配

`preflight` 会校验系统与内核（P01/P01b），不匹配将给出告警但不阻断只读检测。

| 操作系统 | 适配状态 | 说明 |
| --- | --- | --- |
| CentOS Linux 7（7.9.2009） | **已验证** | 验证基线；P01 通过 |
| CentOS Linux 8 / Stream | 需复核 | P01 文案为 `CentOS Linux release 7`，8 会判 FAIL；需调整 P01 或确认可接受 |
| Ubuntu 20.04/22.04 LTS | 需复核 | 无 `/etc/centos-release`，P01 会 FAIL；脚本核心功能（sha/timer）不受影响 |
| Debian 11/12 | 需复核 | 同上 |
| 其他 Linux（kernel 3.10/4/5/6） | 需复核 | P01b 接受 3.10/4/5/6；核心功能依赖 `docker`+`systemd`，与发行版无关 |

> **结论**：检测核心（sha256 比对 + systemd timer）**与发行版无关**；P01 的 CentOS 7 文案是部署基线校验项，非运行阻断项。在非 CentOS 环境落地时，应先修正 P01 判定逻辑或明确接受该 FAIL。

### 1.6 存储介质与文件系统适配

**本方案以内容 sha256 为准，故文件系统差异不影响判定正确性**（报告 §4.3）。inode 仅作辅助观测，不参与重建决策。

| 文件系统/介质 | inode 语义 | 对本方案影响 | 适配要求 |
| --- | --- | --- | --- |
| ext4（本地 SSD/HDD） | inode 号稳定，删除重建换号 | 无影响（sha 为准） | 直接可用 |
| XFS（本地 SSD/HDD） | 64 位 inode，分配器复用 | 无影响 | 直接可用 |
| btrfs | 每个 subvolume 独立 `st_dev`；快照/回滚改 inode | inode 判据会误判，**必须 sha 为准** | 已满足（脚本采用 sha） |
| overlayfs（容器镜像层） | 上下层合并，inode 由虚拟层决定 | 容器内 `stat` 语义与宿主不同 | 已满足（用容器内 `sha256sum`） |
| NFS / 网络存储 | inode 语义依实现，可能跨节点不一致 | 无影响（sha 为准） | 确认 `docker exec` 可用、文件读取延迟可接受 |
| 分布式/共享存储 | 同上 | 无影响 | 见 §1.7 集群约束 |

### 1.7 集群规模适配

| 规模 | 适配方式 | 约束 |
| --- | --- | --- |
| 单节点（1 台服务器） | **已验证** | 每节点独立部署脚本、`state/`、timer |
| 多节点 / 多实例 | 每节点独立部署，**不共享 `state/` 目录** | 基准与状态为本节点本地语义，跨节点共享会导致指纹误判 |
| 跨节点内容一致性 | 本方案**不覆盖** | 本方案只保证「本节点容器 ↔ 本节点宿主」一致；跨节点一致性需另行方案（如对象存储校验、发布流水线的全局摘要） |
| 大规模（>50 节点） | 建议由配置管理（Ansible/Salt）统一下发脚本与 unit | 统一 `MOUNT_WATCH_INTERVAL` 等参数，避免逐台手工 |

### 1.8 前置检查清单（部署前逐项确认）

```bash
# 1) 脚本语法
bash -n /opt/yinling/r1_deploy.sh

# 2) 锚点文件
test -s /opt/yinling/web/dist/index.html && echo OK

# 3) state 目录
mkdir -p /opt/yinling/state && test -w /opt/yinling/state && echo OK

# 4) 容器状态
docker inspect -f '{{.State.Running}}' yinling-web

# 5) compose 标签（三行均应非空）
docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.project.config_files"}} {{index .Config.Labels "com.docker.compose.service"}}' yinling-web

# 6) 容器内工具
docker exec yinling-web sha256sum /usr/share/nginx/html/index.html

# 7) 全量前置检查（含 P05b/P05c）
bash /opt/yinling/r1_deploy.sh check
```

---

## 2. 分阶段实施步骤

### 2.0 阶段总览

| 阶段 | 目标 | 入口条件 | 出口判据 | 建议时间窗口 |
| --- | --- | --- | --- | --- |
| 一、预部署校验 | 确认环境满足依赖，不改动运行态 | 脚本已下发至 `/opt/yinling/r1_deploy.sh` | §1.8 七项全 OK；`check` 无新增 FAIL | 发布前 1 个工作日 |
| 二、灰度上线 | 单节点启用周期看护并观察 | 阶段一出口达成 | timer `active`；连续 ≥3 个周期无异常；手动采样符合预期 | 低峰窗口，观察 ≥30 分钟 |
| 三、全量推广 | 多节点复制并验收 | 阶段二出口达成 | 每节点阶段一/二出口均达成；文档归档 | 按批次推进，每批观察 ≥30 分钟 |

> **建议时间窗口依据**：单次采样实测均值 134.8 ms、timer 单次执行 1 s、容器重建约 3 s（报告 §3.3），故观察 30 分钟足以覆盖约 30 个采样周期，可验证调度稳定性。

### 2.1 阶段一：预部署校验

| 步骤 | 操作 | 命令 | 通过标准 |
| --- | --- | --- | --- |
| 1.1 备份现有脚本 | 备份旧版 `r1_deploy.sh`（若存在） | `cp -a /opt/yinling/r1_deploy.sh /opt/yinling/r1_deploy.sh.bak-$(date +%Y%m%d-%H%M%S)` | 备份文件存在 |
| 1.2 下发新脚本 | 上传含 `mount-*` 子命令的脚本至 `/opt/yinling/r1_deploy.sh` | `scp r1_deploy.sh root@<host>:/opt/yinling/r1_deploy.sh` | 文件到位 |
| 1.3 语法校验 | 远端语法检查 | `bash -n /opt/yinling/r1_deploy.sh` | 无输出（退出码 0） |
| 1.4 全量前置检查 | 执行 `check` | `bash /opt/yinling/r1_deploy.sh check` | P05b/P05c 通过；无**新增** FAIL |
| 1.5 确认容器标签 | 执行 §1.8 第 5 项 | 见 §1.8 | 三字段非空 |
| 1.6 初始化基准 | 固化基准快照 | `bash /opt/yinling/r1_deploy.sh mount-baseline-save` | 输出 `基准快照已固化（sha=…）` |
| 1.7 手动单次采样 | 验证一致态静默 | `bash /opt/yinling/r1_deploy.sh mount-watch-once` | 无输出，退出码 0 |

**阶段一出口判据**：
- `bash -n` 通过；
- `check` 中 P05b、P05c 为 PASS；
- `mount-baseline-save` 成功；
- `mount-watch-once` 在一致态下静默返回（rc=0）。

### 2.2 阶段二：灰度上线

| 步骤 | 操作 | 命令/内容 | 通过标准 |
| --- | --- | --- | --- |
| 2.1 创建 service unit | 写入 `/etc/systemd/system/yinling-mount-watch.service` | 见 §2.5 模板 | 文件到位 |
| 2.2 创建 timer unit | 写入 `/etc/systemd/system/yinling-mount-watch.timer` | 见 §2.5 模板 | 文件到位 |
| 2.3 重载并启用 | 重载 systemd 并启用 timer | `systemctl daemon-reload && systemctl enable --now yinling-mount-watch.timer` | timer `enabled` + `active` |
| 2.4 立即触发一次 | 手动启动 service 验证 | `systemctl start yinling-mount-watch.service` | `Result=success`、`ExecMainStatus=0` |
| 2.5 观察调度 | 查看 timer 与 service 状态 | `systemctl list-timers yinling-mount-watch.timer --no-pager`；`systemctl show yinling-mount-watch.service -p Result -p ExecMainStatus` | 周期 60 s；执行成功 |
| 2.6 灰度观察 | 连续观察 ≥30 分钟 | `journalctl -u yinling-mount-watch.service -f` | 无 `inode-mount` 误报；无重建失败 |

**阶段二出口判据**：
- timer `active`，周期 60 s（`OnUnitActiveSec=1min`）；
- service 最近执行 `Result=success`；
- 连续 ≥3 个周期无漂移告警、无重建失败；
- 宿主与容器 `index.html` sha256 一致。

### 2.3 阶段三：全量推广

| 步骤 | 操作 | 命令 | 通过标准 |
| --- | --- | --- | --- |
| 3.1 批次划分 | 按节点清单分批（建议每批 ≤5 节点） | — | 批次清单确认 |
| 3.2 逐节点执行阶段一 | 对每台执行 §2.1 | 同 §2.1 | 阶段一出口达成 |
| 3.3 逐节点执行阶段二 | 对每台执行 §2.2 | 同 §2.2 | 阶段二出口达成 |
| 3.4 批次观察 | 每批观察 ≥30 分钟 | 同 §2.2 步骤 2.6 | 无异常 |
| 3.5 归档 | 更新部署文档与节点台账 | — | 文档记录各节点 timer 状态 |

**阶段三出口判据**：全部目标节点 timer `active`、基准存在且 ≤7 天、无未处置告警。

### 2.4 时间节点建议

| 动作 | 实测耗时 | 建议窗口 | 依据 |
| --- | --- | --- | --- |
| 单次采样 | 均值 134.8 ms | 随时 | 报告 §3.3（5 次采样） |
| timer 单次执行 | 1 s | 随时 | 报告 §3.3（systemctl show） |
| 容器重建 + 复核 | 约 3 s | 低峰 | 报告 §3.3（S3 时间戳） |
| 重建冷却 | 120 s | — | 脚本硬编码，见 §3.2 |
| 灰度观察 | — | ≥30 分钟 | 覆盖约 30 个周期 |
| 全量每批观察 | — | ≥30 分钟 | 同上 |

### 2.5 systemd unit 模板（与生产验证一致）

`/etc/systemd/system/yinling-mount-watch.service`：

```ini
[Unit]
Description=Yinling web bind mount watchdog (one-shot)
After=docker.service
Requires=docker.service

[Service]
Type=oneshot
ExecStart=/bin/bash /opt/yinling/r1_deploy.sh mount-watch-once
```

`/etc/systemd/system/yinling-mount-watch.timer`：

```ini
[Unit]
Description=Run yinling web bind mount watchdog every minute

[Timer]
OnBootSec=2min
OnUnitActiveSec=1min
AccuracySec=10s
Unit=yinling-mount-watch.service

[Install]
WantedBy=timers.target
```

> 上述内容与生产验证环境（47.110.73.0）实际文件一致（2026-12-08 采集）。

---

## 3. 核心配置参数说明

### 3.1 参数总表

| 参数 | 默认值 | 作用域 | 配置方式 | 验证基线 |
| --- | --- | --- | --- | --- |
| `APP_DIR` | `/opt/yinling` | 全局 | 环境变量 | 生产实测 |
| `STATE_DIR` | `/opt/yinling/state` | 全局 | 环境变量 | 生产实测 |
| `BASELINE` | `$STATE_DIR/web-mount-baseline.tsv` | 全局 | 派生 | 157 B |
| `WSTATE` | `$STATE_DIR/web-mount-watch.state` | 全局 | 派生 | — |
| `MOUNT_WATCH_INTERVAL` | `60` | 常驻循环 | 环境变量 | 60 s（timer 实测） |
| `MOUNT_WATCH_RETRY` | `30` | 复核重试 | 环境变量 | 30 次 × 2 s = 60 s |
| 重建冷却 | `120` | `recreate_web()` | **硬编码** | 生产实测 |
| 基准时效阈值 | `7` 天 | `preflight` P05c | **硬编码** | 生产实测 |
| 瞬态等待 | `5 × 2 s = 10 s` | `ensure_web_mount()` | **硬编码** | 代码实现 |
| 复核等待 | `30 × 2 s = 60 s` | `_recreate_and_refresh()` / `ensure_web_mount()` | 硬编码 | 代码实现 |

### 3.2 参数取值依据与调整建议

| 参数 | 当前值 | 取值依据 | 调整建议 | 调整后的影响 |
| --- | --- | --- | --- | --- |
| `MOUNT_WATCH_INTERVAL` | 60 s | 生产 timer `OnUnitActiveSec=1min`；实测单次执行 1 s，占用比 1.7% | 高敏感场景可降至 30 s；一般场景维持 60 s | 降低→发现延迟减半、Docker API 调用翻倍；升高→发现延迟增大 |
| `MOUNT_WATCH_RETRY` | 30 | 复核窗口 60 s，覆盖实测重建约 3 s 的 20 倍余量 | 维持；若容器启动慢（>30 s）可增至 60 | 增大→慢启动场景更稳健，但故障时最长等待翻倍 |
| 重建冷却 | 120 s | 避免部署期连续 `--force-recreate` 反复中断老人端访问（报告 §4.2） | 维持；发布频繁期可临时上调 | 上调→部署期中断风险更低，但连续漂移修复延迟增大 |
| 基准时效阈值 | 7 天 | P05c 门禁 | 维持；发布频繁可缩至 3 天 | 缩小→基准失效更早暴露，但正常发布后需及时刷新基准 |
| 瞬态等待 | 10 s | 容忍 bind mount 传播/更新期间的瞬态不可读 | 网络存储可增至 20 s | 增大→误报更少，但漂移检测延迟增大 |

> **调参原则**：先维持默认值运行一个观察周期（≥30 分钟），确认无误报/漏报后再按实际 SLA 调整。禁止在未观察的情况下同时调整多个参数。

### 3.3 阈值设置建议

| 阈值类 | 推荐值 | 说明 |
| --- | --- | --- |
| 内容一致性 | 宿主 sha256 == 容器 sha256（完全相等） | 不采用模糊阈值；内容不同即漂移 |
| 指纹一致性 | 实时指纹 == 基准指纹（完全相等） | 指纹 = `index.html sha+size` + `assets 清单哈希+文件数` |
| 基准时效 | ≤7 天 | 由 P05c 门禁 |
| 单次采样耗时 | ≤200 ms | 实测均值 134.8 ms（报告 §3.3），超阈应排查磁盘/容器 |
| 重建耗时 | ≤60 s | 实测约 3 s |
| http 首包 | ≤100 ms | 实测 1 ms |

### 3.4 检测周期建议

- **生产默认**：60 s（已验证）。
- **高敏感场景**（如发布频繁期）：30 s。
- **低敏感场景**（如纯静态展示节点）：120 s。
- **约束**：周期应 ≥ 单次采样耗时（134.8 ms）的 10 倍，避免采样重叠；timer 为 oneshot 串行执行，不会并发。

### 3.5 告警规则配置

> **现状说明**：脚本通过 `warn`/`ok` 输出文本并写入部署日志（`$APP_DIR/logs/deploy-<TS>.log`）与 systemd journal，**未内置外部告警通道**（邮件/短信/webhook）。以下为接入建议，标注为「建议」，非现有实现。

**告警级别定义（建议）**：

| 级别 | 触发条件 | 建议响应 |
| --- | --- | --- |
| P0 紧急 | 横向漂移且重建失败（`重建后仍漂移`） | 立即人工介入；检查容器/compose/磁盘 |
| P1 高 | 横向漂移已自动重建成功 | 30 分钟内确认；核查是否计划内发布 |
| P2 中 | 纵向漂移（内容更新，已刷新基准） | 记录；确认发布行为 |
| P3 低 | P05c 基准超期、P05b 只读检测失败 | 当日内处理 |

**接入建议（任选其一）**：
1. **journal 采集**：`journalctl -u yinling-mount-watch.service` 输出接日志平台（ELK/Loki），对 `inode-mount`、`重建后仍漂移`、`需人工介入` 关键字告警。
2. **包装脚本**：在 `mount-watch-once` 外包裹一层，解析输出后调用 webhook（企业微信/钉钉/飞书）。
3. **定时巡检**：独立 cron 读取 `state/web-mount-watch.state` 的 `last_recreate` 与 `last_fingerprint`，异常时告警。

**告警抑制建议**：横向漂移已自动修复（重建成功）时，建议抑制重复告警，仅保留一条修复记录。

---

## 4. 异常处置流程

### 4.1 漂移等级定义

| 等级 | 类型 | 触发条件（脚本判定） | 自动处置 | 是否需人工 |
| --- | --- | --- | --- | --- |
| L1 | 横向 inode/挂载漂移 | 容器 `index.html` sha ≠ 宿主 sha | 重建容器 → 复核 → 刷新基准 | 成功则否；失败则需人工 |
| L2 | 纵向内容漂移 | 横向一致，实时指纹 ≠ 基准 | 仅刷新基准 | 否（属正常发布） |
| L3 | 基准缺失/失效 | 基准不存在或 >7 天未更新 | `mount-watch-once` 重新初始化 | 否（P05c 会告警） |
| L4 | 重建失败/冷却拦截 | `recreate_web()` 返回失败 | 记录，下一轮重试 | 是 |

### 4.2 L1 横向 inode/挂载漂移（标准处置）

**现象**：日志出现 `检测到 inode-mount 漂移（fingerprint=…）`，随后 `重建容器：docker compose …`。

**自动处置流程**（脚本已完成，无需人工）：
1. `_emit_watch` 记录漂移并更新 `last_fingerprint`；
2. `recreate_web()` 执行重建（受 120 s 冷却约束）；
3. `_recreate_and_refresh()` 每 2 s 复核，一致后 `baseline_save()` 刷新基准、记录 `last_recreate`。

**人工核查步骤**：
```bash
# 1) 确认修复结果
docker exec yinling-web sha256sum /usr/share/nginx/html/index.html
sha256sum /opt/yinling/web/dist/index.html
# 两者应完全一致

# 2) 确认服务可用
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1/

# 3) 查看状态
cat /opt/yinling/state/web-mount-watch.state
```

**修复命令（自动失败时手动执行）**：
```bash
bash /opt/yinling/r1_deploy.sh web-mount
```

**验证**：`web-mount` 输出 `bind mount 一致（sha=…）`，退出码 0。

### 4.3 常见故障与处理

| 编号 | 故障现象（日志/输出） | 根因 | 处理步骤 | 验证 |
| --- | --- | --- | --- | --- |
| F1 | `冷却中（距上次重建 Ns < 120s）` | 120 s 重建冷却未过期 | 等待 120 s 后重试；确认是否为部署期连续变更 | 冷却过期后 `web-mount` 成功 |
| F2 | `重建后仍漂移（等待 60s）需人工介入` | 容器重建后挂载仍不一致 | ① `docker ps -a \| grep yinling-web` 查状态；② `docker inspect yinling-web` 查挂载；③ `docker compose -p <proj> -f <file> up -d --force-recreate yinling-web`；④ 仍失败查磁盘/inode | 两侧 sha 一致 |
| F3 | `看护基准快照不存在` / P05c FAIL | 基准被删或从未初始化 | `bash /opt/yinling/r1_deploy.sh mount-baseline-save` | P05c PASS |
| F4 | P05b FAIL（`bind mount 漂移或不可读`） | 只读检测发现漂移 | 同 F2 | P05b PASS |
| F5 | 容器内 `sha256sum` 不可读/命令缺失 | 镜像缺 coreutils 或挂载瞬态不可读 | ① `docker exec yinling-web sha256sum --version`；② 缺失则在镜像安装 coreutils 或改用其它校验方式；③ 瞬态则等待后重试 | 容器内可正常计算 sha |
| F6 | `无法解析 yinling-web 的 compose 元数据` | 容器缺 compose 标签或标签为空 | 按 §1.3 检查三个标签；确认容器由 compose 启动 | 三标签非空 |
| F7 | timer 未触发 | unit 未启用/未加载 | `systemctl daemon-reload && systemctl enable --now yinling-mount-watch.timer`；`systemctl status yinling-mount-watch.timer` | `active` |
| F8 | service `Result=timeout`/`failed` | 单次采样超时或异常 | `journalctl -u yinling-mount-watch.service -n 50` 查因；手动 `mount-watch-once` | `Result=success` |

### 4.4 L2/L3/L4 处置

- **L2（纵向内容漂移）**：属正常发布或 `cp -a` 覆盖，脚本已刷新基准，**无需处理**；仅需确认变更来源为计划内发布。
- **L3（基准缺失/失效）**：执行 `mount-baseline-save` 或等待下一次 `mount-watch-once` 自动初始化（返回码 2 分支）。
- **L4（重建失败）**：按 F2/F6 排查；若为冷却拦截（F1），等待后重试；连续失败升级人工。

### 4.5 应急回滚

| 场景 | 回滚动作 | 命令 |
| --- | --- | --- |
| 看护误报导致反复重建 | 临时停用 timer，保留手动采样 | `systemctl stop yinling-mount-watch.timer` |
| 脚本异常需回退 | 恢复备份脚本 | `cp -a /opt/yinling/r1_deploy.sh.bak-<TS> /opt/yinling/r1_deploy.sh` |
| 容器异常 | 重建容器 | `bash /opt/yinling/r1_deploy.sh web-mount` |
| 前端内容回滚 | 恢复备份 dist 后重建 | 恢复 `dist.bak-*` → `web-mount`（见 `PHASE_2_DEPLOY_SYNC_REPORT.md` §8.1） |

---

## 5. 效果验证与运维监控规范

### 5.1 上线后有效性校验（必做）

**校验命令与合格判据**（对照报告 §3.2/§3.3）：

| 校验项 | 命令 | 合格判据 |
| --- | --- | --- |
| 内容一致性 | `sha256sum /opt/yinling/web/dist/index.html` 与 `docker exec yinling-web sha256sum /usr/share/nginx/html/index.html` | 两者 sha256 完全一致 |
| 服务可用性 | `curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1/` | 200 |
| 基准存在且新鲜 | `bash /opt/yinling/r1_deploy.sh check` 查看 P05c | PASS，基准 ≤7 天 |
| 单次采样耗时 | 手工 `time bash /opt/yinling/r1_deploy.sh mount-watch-once` | ≤200 ms |
| timer 周期 | `systemctl list-timers yinling-mount-watch.timer --no-pager` | 60 s |
| service 执行结果 | `systemctl show yinling-mount-watch.service -p Result -p ExecMainStatus` | `success` / `0` |

**校验频次**：

| 阶段 | 频次 |
| --- | --- |
| 上线后首 24 小时 | 每 4 小时一次 |
| 稳定运行期 | 每日一次（可由 cron 自动化） |
| 每次前端发布后 | 立即一次 |

### 5.2 长期监控指标体系

| 指标 | 采集方式 | 基准值 | 告警阈值（建议） | 责任 |
| --- | --- | --- | --- | --- |
| 内容一致性 | `sha256sum` 双侧比对 | 完全一致 | 不等即告警（P1） | 运维 |
| 采样耗时 | `time mount-watch-once` | ≤200 ms | >500 ms 告警 | 运维 |
| 重建次数 | 统计 `state` 中 `last_recreate` 变化 | 0（非发布期） | 非发布期 >0 告警（P1） | 运维 |
| 冷却拦截次数 | journal 关键字 `冷却中` | 0 | 连续 ≥3 次告警（P2） | 运维 |
| timer 执行结果 | `systemctl show -p Result` | `success` | 非 success 告警（P0） | 运维 |
| 基准时效 | `stat -c %Y` 计算 | ≤7 天 | >7 天告警（P3，P05c） | 运维 |
| http 首包 | `curl -w '%{time_total}'` | ≤100 ms | >500 ms 告警（P2） | 运维 |
| http 状态码 | `curl -o /dev/null -w '%{http_code}'` | 200 | 非 200 告警（P0） | 运维 |

### 5.3 运维日常操作规范

| 周期 | 操作 | 命令/内容 |
| --- | --- | --- |
| 每日 | 查看 timer 与 service 状态 | `systemctl list-timers yinling-mount-watch.timer --no-pager`；`systemctl show yinling-mount-watch.service -p Result` |
| 每日 | 检查 journal 告警关键字 | `journalctl -u yinling-mount-watch.service --since yesterday \| grep -E 'inode-mount\|重建后仍漂移\|需人工介入'` |
| 每周 | 核对基准时效 | `bash /opt/yinling/r1_deploy.sh check`（P05c） |
| 每次发布后 | 刷新基准并复核 | `bash /opt/yinling/r1_deploy.sh mount-baseline-save`；`web-mount` |
| 每月 | 复核参数与阈值适用性 | 对照 §3.2 调整建议；记录变更 |

### 5.4 记录与审计

| 记录载体 | 内容 | 保留建议 |
| --- | --- | --- |
| `$STATE_DIR/web-mount-baseline.tsv` | 内容指纹快照 | 随节点长期保留 |
| `$STATE_DIR/web-mount-watch.state` | `last_fingerprint`、`last_recreate` | 随节点长期保留 |
| `$APP_DIR/logs/deploy-<TS>.log` | 每次部署/看护输出 | 按日志策略轮转 |
| systemd journal | `yinling-mount-watch.service` 全部输出 | 按 journal 配置保留 |

---

## 附录 A：命令速查

```bash
# 前置检查
bash -n /opt/yinling/r1_deploy.sh
bash /opt/yinling/r1_deploy.sh check

# 基准与采样
bash /opt/yinling/r1_deploy.sh mount-baseline-save
bash /opt/yinling/r1_deploy.sh mount-watch-once
bash /opt/yinling/r1_deploy.sh mount-watch          # 常驻循环（调试用）

# 手动检测/修复
bash /opt/yinling/r1_deploy.sh web-mount

# 状态查看
cat /opt/yinling/state/web-mount-baseline.tsv
cat /opt/yinling/state/web-mount-watch.state
systemctl status yinling-mount-watch.timer

# 一致性核查
sha256sum /opt/yinling/web/dist/index.html
docker exec yinling-web sha256sum /usr/share/nginx/html/index.html
```

## 附录 B：文件清单

| 文件 | 作用 |
| --- | --- |
| `/opt/yinling/r1_deploy.sh` | 部署与看护主脚本 |
| `/etc/systemd/system/yinling-mount-watch.service` | 单次采样 oneshot |
| `/etc/systemd/system/yinling-mount-watch.timer` | 60 s 周期调度 |
| `/opt/yinling/state/web-mount-baseline.tsv` | 内容指纹基准 |
| `/opt/yinling/state/web-mount-watch.state` | 看护状态 |
| `/opt/yinling/.web_recreate_stamp` | 重建冷却时间戳 |

## 附录 C：与验证报告的对应关系

| 本指南章节 | 依据报告章节 | 说明 |
| --- | --- | --- |
| §0 原理速览 | 报告 §4.1、§4.2 | 双判据与闭环来自实现与验证 |
| §1.5/§1.6 适配 | 报告 §4.3 | 文件系统差异结论 |
| §2.2 阶段出口 | 报告 §3.2、§3.3 | 判据与实测值 |
| §2.5 unit 模板 | 生产实际文件（2026-12-08 采集） | 与验证环境一致 |
| §3 参数 | 报告 §3.3、§3.4 与脚本实现 | 参数默认值来自脚本 |
| §4 异常处置 | 报告 §2.2 场景 S3/S4/S4b | 漂移/恢复/误报处理 |
| §5 监控 | 报告 §3.2、§3.3 | 指标口径一致 |

---

*本指南所有命令、参数与阈值均来自已验证实现；标注「建议」的告警接入与阈值调整项为工程落地建议，非验证结论。*
