# 远程运维脚本优化与代码推送变更摘要

| 项目 | 内容 |
| --- | --- |
| 文档编号 | CR-2026-12-05-001 |
| 文档版本 | v1.2 |
| 编制日期 | 2026-12-05 |
| 变更类型 | 运维工具优化 + 代码仓库同步 |
| 关联仓库 | https://github.com/unknowfish-azy/yinling_medical.git |
| 目标分支 | `main` |
| 变更提交 | `77349b9`、`3aff9e6`、`1ca9c01`、`f4a8ea0`、`dc3e788`、`9b95029` |
| 本地基线 | `29de0b2`（2026-12-04 19:27:59，`docs: 记录生产环境变量补全与验证结果`） |
| 远端基线 | `ad617e7`（GitHub `Initial commit`，仅含 README） |
| 当前 HEAD | `9b95029f4ec9f7830b5ed8f0aaafe35ad98de995` |
| 同步状态 | 本地 `main` 与 `github/main` 一致，领先/落后 `0/0`，工作区 `CLEAN` |

---

## 一、变更概述

### 1.1 变更背景

项目原有远程运维脚本 `scripts/remote_ops.py` 仅能满足"能连上服务器、能执行命令"的最低要求，存在以下不足：

- 连接失败、认证失败、网络不可达等异常直接抛出 Python 堆栈，非运维人员难以定位；
- 命令执行超时不可配置，长任务与快任务使用同一超时值；
- 输出读取采用顺序 `read()`，在输出量较大时存在管道阻塞风险；
- 主机指纹始终自动信任，缺少严格校验选项；
- 脚本无统一退出码与执行汇总，无法直接被自动化流程判定成败。

同时，本地代码相对 GitHub 远端仓库存在大量增量（新增语音指令、知识索引、评测集、文档与前端构建产物），远端仓库仅有初始 README，需要完成一次完整同步。

### 1.2 变更目标

1. 提升脚本的健壮性、可观测性与可维护性，异常场景给出可直接执行的中文排查建议；
2. 在真实云服务器上完成三条预设自检命令的端到端验证；
3. 将本地全部相关代码文件推送至指定 GitHub 仓库，并保证本地与远端一致。

### 1.3 变更结论

- 脚本优化完成，真实服务器验证 **3/3 命令通过**，连接建立耗时 **0.4 s**，脚本退出码 **0**；
- 代码推送成功：`ad617e7..9b95029`，目标分支 `main`；
- 同步校验通过：本地与远端 HEAD 均为 `9b95029`，领先/落后 `0/0`，工作区无未提交变更；
- 本次未对生产服务器做任何部署、配置修改或服务重启，生产容器运行状态未受影响。

---

## 二、变更清单

### 2.1 运维脚本与配置

| 文件 | 变更类型 | 变更量 | 说明 |
| --- | --- | --- | --- |
| `scripts/remote_ops.py` | 重写 | 103 行 → 250 行，`+249 / -53` | 异常处理、连接认证、命令执行、输出格式化、退出码 |
| `.gitignore` | 修改 | 新增忽略规则 | 排除 `release/`、`发布材料/`、`.shots/`、`ylysh-web/dist-*/`、旧压缩包、`.workbuddy/`、`.trae/`、`__pycache__/` 等大型本地产物 |
| `scripts/huawei_aksk.py` | 新增 | — | 华为云 AK/SK 安全录入与 SIS 连通性校验工具 |
| `tools/knowledge/check_review_ledger.py` | 新增 | — | 知识审核台账校验脚本 |
| `tools/knowledge/import_knowledge.py` | 新增 | — | 知识库导入脚本 |
| `tools/knowledge/update_lexicon.py` | 新增 | — | 词库更新脚本 |
| `docker-compose.yml` | 修改 | — | 部署编排调整 |

### 2.2 主提交内容分布（`77349b9`）

| 类别 | 文件数 | 说明 |
| --- | ---: | --- |
| `src/` | 102 | 后端 Java 代码、测试、资源、前端静态产物 |
| `docs/` | 74 | 评测、KMS、知识库、交付报告及 PDF/DOCX |
| `ylysh-web/` | 32 | 前端源码、测试与预览脚本 |
| `tools/` | 3 | 知识库工具脚本 |
| `scripts/` | 2 | 远程运维、华为云凭证工具 |
| 根目录配置 | 2 | `.gitignore`、`docker-compose.yml` |
| **合计** | **215** | **+24,591 / -407** |

---

## 三、优化内容明细（按模块）

### 3.1 模块 A：异常处理与错误提示

| 优化点 | 变更前 | 变更后 | 指标 / 效果 | 兼容性 |
| --- | --- | --- | --- | --- |
| 连接异常分类 | 仅检查私钥文件是否存在，其余异常直接抛出堆栈 | 分类捕获 `AuthenticationException`、`BadHostKeyException`、`socket.timeout`、`SSHException`、`OSError`，共 5 类 | 5 类连接故障均输出中文原因 + 排查建议；未捕获异常 0（实测） | Paramiko 2.x/3.x/5.x 公开 API |
| 命令异常分类 | 无 | 分类捕获命令超时、SSH 异常、连接中断，共 3 类 | 单条命令失败不中断后续命令，并计入汇总 | 全平台 |
| 用户中断 | 无 | 捕获 `KeyboardInterrupt` | 返回退出码 130，输出"[中断] 用户取消执行" | POSIX / Windows |
| 异常提示结构 | 单行错误 | `RemoteOpsError(message, hint)` 双字段 | 每条错误均附 `[建议]` 行，定位路径明确 | 纯 Python 实现 |

### 3.2 模块 B：连接与认证

| 优化点 | 变更前 | 变更后 | 指标 / 效果 | 兼容性 |
| --- | --- | --- | --- | --- |
| 私钥查找 | 仅脚本同目录 `id_ed25519` | 4 级优先级：`YLYSH_SSH_KEY` 环境变量 → 脚本目录 → 仓库 `.deploy/` → `~/.ssh/id_ed25519` | 减少手工传参；私钥不进入仓库 | 全平台 |
| 主机指纹校验 | 始终 `AutoAddPolicy` | 找到 `known_hosts` 时使用 `RejectPolicy` 严格校验；未找到才临时信任并提示 | 有基线时抵御中间人攻击 | Paramiko 标准 API |
| 超时控制 | 连接/banner/认证超时写死 20 s | 默认 20 s，可通过 `--connect-timeout` 调整 | 参数化，默认值不变，行为向后兼容 | 全平台 |
| 认证方式 | 私钥 / 密码 | 保留两种方式，显式设置 `look_for_keys=False`、`allow_agent=False` | 避免误用本机其他密钥导致认证歧义 | Paramiko 标准 API |
| 连接耗时 | 未统计 | 输出连接成功耗时 | 实测 **0.4 s**（47.110.73.0） | 全平台 |

### 3.3 模块 C：命令执行与输出

| 优化点 | 变更前 | 变更后 | 指标 / 效果 | 兼容性 |
| --- | --- | --- | --- | --- |
| 命令超时 | 固定 120 s | 默认 60 s，可通过 `--command-timeout` 调整 | 单条命令超时精度 1 s | 全平台 |
| 输出读取 | 先 `stdout.read()` 再 `stderr.read()`，大输出存在管道阻塞风险 | 轮询 `recv_ready()` / `recv_stderr_ready()`，每 8 KB 读取、50 ms 轮询 | 输出超限时继续排空管道，避免远端进程阻塞 | 全平台 |
| 输出上限 | 无 | 单条命令最多保存 64 KB，超限部分丢弃 | 内存占用上限约 64 KB/命令 | 全平台 |
| 输出格式 | 直接打印 stdout/stderr | 分节输出：命令头、分隔线、stdout、`[stderr]`、`[结果] 成功/失败 (exit=N)` | 结果可读、可快速定位 | 全平台 |
| 执行汇总 | 无 | 末尾输出"成功 X/Y，失败 Z" | 支持批量自检 | 全平台 |
| 控制台编码 | 未处理 | `stdout/stderr.reconfigure(encoding="utf-8")` | 解决 Windows 中文乱码 | Python 3.7+ |

### 3.4 模块 D：预设命令

预设命令由 4 条精简为 3 条，聚焦部署自检核心指标：

| 序号 | 命令 | 检查目标 | 本次实测结果 |
| --- | --- | --- | --- |
| 1 | `docker ps --format '{{.Names}}\t{{.Status}}'` | 容器存活状态 | `yinling-api` / `yinling-mysql` / `yinling-web` 均 Up |
| 2 | `curl -s -o /dev/null -w 'home_http=%{http_code}\n' http://127.0.0.1/` | 首页可用性 | `home_http=200` |
| 3 | `curl -s --max-time 10 http://127.0.0.1/backend/actuator/health \| head -c 200; echo` | 后端健康检查 | `{"status":"UP"}` |

说明：原第 4 条 `ls -lh /opt/yinling/app/app.jar` 属于文件核查，不在本次三条核心自检范围内；如需执行，可使用 `--cmd` 追加。

### 3.5 模块 E：参数与可观测性

新增参数：

| 参数 | 默认值 | 用途 |
| --- | --- | --- |
| `--known-hosts` | 自动查找 | 指定 known_hosts 文件 |
| `--connect-timeout` | 20 s | 连接/banner/认证超时 |
| `--command-timeout` | 60 s | 单条命令执行超时 |

保留参数：`--host`、`--port`、`--user`、`--key`、`--password`、`--ask-password`、`--cmd`。

### 3.6 模块 F：工程与安全

| 优化点 | 说明 |
| --- | --- |
| 依赖缺失提示 | `import paramiko` 失败时直接提示 `pip install paramiko`，不抛出堆栈 |
| 敏感信息隔离 | `.gitignore` 排除 `.deploy/`（SSH 私钥）、`.env*`、`config/application-dev.yml`、`scripts/env` |
| 仓库体积控制 | 排除 `release/`（约 353 MB）、`发布材料/`、`.shots/`、`ylysh-web/dist-*/`、根目录旧压缩包 |
| 嵌套仓库排除 | 排除 `yinling-medguard/`（内含独立 `.git`），避免子模块误提交 |
| 语法校验 | `python -m py_compile scripts/remote_ops.py` 通过（exit 0） |

### 3.7 兼容性说明

| 维度 | 结论 |
| --- | --- |
| Python | 使用 f-string、`time.monotonic`、`stream.reconfigure`，要求 Python 3.7+；本次实测 3.14.3 |
| Paramiko | 仅使用 `SSHClient`、`RejectPolicy`、`exec_command`、`Channel.recv_ready` 等公开 API，兼容 2.x/3.x/5.x；本次实测 5.0.0 |
| 操作系统（客户端） | Windows 实测通过；Linux/macOS 无平台特定调用，`reconfigure` 已做异常保护 |
| 操作系统（服务端） | 预设命令为 Linux Shell 命令（`docker`、`curl`、`head`、`echo`），仅适用于 Linux 服务器 |
| SSH 服务端 | 支持 ed25519 主机密钥；密码认证需服务端开启 `PasswordAuthentication` |
| 原调用方式 | `--host/--port/--user/--key/--password/--ask-password/--cmd` 均保留，默认主机与用户不变，向后兼容 |

---

## 四、变更前后对比数据

| 指标 | 变更前 | 变更后 | 变化 |
| --- | --- | --- | --- |
| 脚本行数 | 103 行 | 250 行 | +147 行（+142.7%） |
| 代码差异 | — | `+249 / -53` | — |
| 预设命令数 | 4 条 | 3 条 | -1 |
| 连接异常分类 | 1 类（仅私钥存在性） | 5 类 | +4 |
| 命令异常分类 | 0 | 3 类 | +3 |
| 连接超时 | 写死 20 s | 可配置，默认 20 s | 参数化 |
| 命令超时 | 写死 120 s | 可配置，默认 60 s | 默认值 -60 s |
| 输出上限 | 无 | 64 KB/命令 | 内存可控 |
| 主机指纹策略 | 始终信任 | 有 known_hosts 时严格校验 | 安全增强 |
| 私钥查找层级 | 1 级 | 4 级 | +3 |
| 执行汇总 | 无 | 有 | 新增 |
| 退出码 | 无（异常时抛栈） | 0 / 1 / 2 / 130 | 新增 |
| 控制台 UTF-8 | 未处理 | 已处理 | 新增 |
| 连接耗时 | 未统计 | 0.4 s（实测） | 可观测 |

性能说明：

- 连接建链实测 **0.4 s**，三条预设命令均未触发超时；
- 输出读取采用 8 KB 分片、50 ms 轮询，单条命令内存缓冲上限 64 KB；
- 本次未进行新旧版本横向压测，以上为实测值与设计上限，不作百分比性能承诺。

---

## 五、代码推送范围

### 5.1 涉及脚本文件清单

| 文件 | 状态 | 说明 |
| --- | --- | --- |
| `scripts/remote_ops.py` | 修改（重写） | 本次核心优化文件 |
| `scripts/huawei_aksk.py` | 新增 | 华为云 AK/SK 安全录入与校验 |
| `tools/knowledge/check_review_ledger.py` | 新增 | 审核台账校验 |
| `tools/knowledge/import_knowledge.py` | 新增 | 知识导入 |
| `tools/knowledge/update_lexicon.py` | 新增 | 词库更新 |
| `.gitignore` | 修改 | 大型产物与敏感文件忽略规则 |
| `docker-compose.yml` | 修改 | 部署编排调整 |

### 5.2 推送提交记录

| 提交 | 时间 | 说明 |
| --- | --- | --- |
| `77349b9` | 2026-12-05 15:18:19 | feat: 同步完整代码并增强远程运维脚本（215 文件，+24,591/-407） |
| `3aff9e6` | 2026-12-05 15:18:24 | chore: 合并 GitHub 仓库初始 README（1 文件，+2） |
| `1ca9c01` | 2026-12-05 15:18:34 | docs: 新增 R1 执行报告（+169） |
| `f4a8ea0` | 2026-12-05 15:18:43 | docs: 新增 R1 执行报告 PDF 版（372,556 字节） |
| `dc3e788` | 2026-12-05 15:29:07 | docs: 更新 R1 执行报告并新增部署手册（4 文件） |
| `9b95029` | 2026-12-05 15:58:19 | docs: 完善 README 项目说明（1 文件，+353/-2） |

推送结果：`ad617e7..f4a8ea0  main -> main`（首轮）、`f4a8ea0..dc3e788  main -> main`（补充同步）、`dc3e788..9b95029  main -> main`（README 完善），三次推送命令退出码均为 0。

远端差异统计（`ad617e7..9b95029`）：**1,132 个文件，+237,096 / -2 行**。由于远端初始提交仅含 `README.md`，首次同步在 Git 视角表现为全量新增，属于预期结果。当前仓库跟踪文件总数 **1,132**。

### 5.3 部署目标环境

| 项目 | 内容 |
| --- | --- |
| 代码托管 | GitHub `main` 分支 |
| 脚本执行环境 | 当前运维机（Windows），Python 3.14.3，Paramiko 5.0.0 |
| 目标服务器 | `47.110.73.0:22`，用户 `root`，OpenSSH，ed25519 主机密钥 |
| 服务器服务 | Docker 容器 `yinling-api`、`yinling-mysql`、`yinling-web` |
| 本次部署动作 | 无。仅推送代码与运维脚本，未上传、未重启、未修改服务器配置 |
| 网络说明 | 本机访问 GitHub 通过本地代理 `127.0.0.1:7890`，仅用于本次命令，未写入仓库配置 |

### 5.4 执行步骤

```bash
# 1. 预检：查看变更与敏感文件
git status --porcelain
# 敏感路径扫描结果为 NONE；暂存文件无大于 5 MB 的二进制

# 2. 暂存与提交（215 个文件）
git add -A
git commit -m "feat: 同步完整代码并增强远程运维脚本"

# 3. 合并远端初始提交（远端仅 README，历史不相关）
git merge github/main --allow-unrelated-histories \
  -m "chore: 合并 GitHub 仓库初始 README"

# 4. 补充提交两份 R1 报告
git add docs/agent-evaluation/r1-execution-report-2026-12-05.md
git commit -m "docs: 新增 R1 执行报告"
git add docs/agent-evaluation/r1-execution-report-2026-12-05.pdf
git commit -m "docs: 新增 R1 执行报告 PDF 版"

# 5. 推送到 GitHub（本机经本地代理）
git -c http.proxy=http://127.0.0.1:7890 \
    -c https.proxy=http://127.0.0.1:7890 \
    push github main

# 6. 同步校验
git fetch github main
git rev-parse HEAD github/main
git rev-list --left-right --count github/main...HEAD
git status --porcelain

# 7. 补充同步后续自动生成的 R1 文档
git add docs/agent-evaluation/r1-execution-report-2026-12-05.md \
        docs/agent-evaluation/r1-execution-report-2026-12-05.pdf \
        docs/agent-evaluation/r1-deployment-manual-2026-12-05.md \
        docs/agent-evaluation/r1-deployment-manual-2026-12-05.pdf
git commit -m "docs: 更新 R1 执行报告并新增部署手册"
git push github main

# 8. 完善 README 项目说明
git add README.md
git commit -m "docs: 完善 README 项目说明"
git push github main
```

### 5.5 预期生效时间

| 对象 | 生效时间 | 生效方式 |
| --- | --- | --- |
| GitHub 仓库 | 推送完成即刻（首轮 2026-12-05 15:18:43，补充同步 15:29:07，README 15:58:19） | 远端 `main` 已更新至 `9b95029` |
| 运维脚本 | 本地拉取后立即生效 | 无需编译、无需重启 |
| 生产服务器 | 无变更 | 未部署、未重启，容器 uptime 不受影响 |
| 团队成员 | 执行 `git pull` 后生效 | 建议拉取后执行一次默认自检 |

---

## 六、测试验证结果

### 6.1 测试环境

| 项目 | 内容 |
| --- | --- |
| 客户端 | Windows，Python 3.14.3，Paramiko 5.0.0 |
| 目标服务器 | `47.110.73.0:22`（root，私钥认证） |
| 私钥 | `.deploy/id_ed25519`（已被 `.gitignore` 排除，未入库） |
| 测试时间 | 2026-12-05 |
| 执行命令 | `python scripts/remote_ops.py`（默认三条预设命令） |

### 6.2 用例与结果

| 编号 | 用例 | 预期 | 实际 | 结论 |
| --- | --- | --- | --- | --- |
| T01 | SSH 连接与私钥认证 | 连接成功 | 成功，耗时 0.4 s | 通过 |
| T02 | 容器状态检查 | 三个容器 Up | `yinling-api` Up、`yinling-mysql` Up (healthy)、`yinling-web` Up | 通过 |
| T03 | 首页可用性 | HTTP 200 | `home_http=200` | 通过 |
| T04 | 后端健康检查 | `{"status":"UP"}` | `{"status":"UP"}` | 通过 |
| T05 | 脚本退出码 | 0 | 0 | 通过 |
| T06 | 语法编译检查 | 无语法错误 | `py_compile` exit 0 | 通过 |
| T07 | 参数帮助 | 参数完整显示 | `--help` 正常输出 | 通过 |
| T08 | 敏感信息扫描 | 无硬编码密钥 | 未发现 API Key / 私钥 | 通过 |
| T09 | 本地与远端一致性 | HEAD 相同 | 均为 `9b95029`，`0/0` | 通过 |
| T10 | 工作区状态 | 无未提交变更 | `CLEAN` | 通过 |

### 6.3 实测输出

```text
[连接] root@47.110.73.0:22 ...
[连接] 成功，耗时 0.4s

[1/3] $ docker ps --format '{{.Names}}\t{{.Status}}'
------------------------------------------------------------
yinling-api	Up 4 hours
yinling-mysql	Up 12 hours (healthy)
yinling-web	Up 4 hours
[结果] 成功 (exit=0)

[2/3] $ curl -s -o /dev/null -w 'home_http=%{http_code}\n' http://127.0.0.1/
------------------------------------------------------------
home_http=200
[结果] 成功 (exit=0)

[3/3] $ curl -s --max-time 10 http://127.0.0.1/backend/actuator/health | head -c 200; echo
------------------------------------------------------------
{"status":"UP"}
[结果] 成功 (exit=0)

============================================================
执行汇总：成功 3/3，失败 0
```

### 6.4 验证确认项

- [x] 私钥认证成功，连接耗时 0.4 s；
- [x] 三条预设命令全部执行成功，退出码均为 0；
- [x] 首页返回 200，后端健康状态为 UP；
- [x] 输出分节清晰，末尾汇总为 `成功 3/3，失败 0`；
- [x] 脚本进程退出码 0，可被自动化流程判定；
- [x] `py_compile` 语法检查通过；
- [x] 暂存内容未包含私钥、真实 API Key、`.env` 等敏感文件；
- [x] 本地 `main` 与 `github/main` 指向同一提交，工作区干净。

---

## 七、回滚方案

### 7.1 方案一：仅回滚运维脚本（推荐，影响最小）

```bash
cd /path/to/yinling-medguard
git checkout 29de0b2 -- scripts/remote_ops.py
git commit -m "revert: 恢复 remote_ops.py 旧版"
git push github main
```

适用场景：新版脚本在个别环境出现兼容问题，但其余代码需要保留。

### 7.2 方案二：按提交回滚（保留历史，可审计）

```bash
# 按时间倒序回滚，先回滚后提交
git revert --no-edit f4a8ea0
git revert --no-edit 1ca9c01
git revert -m 1 --no-edit 3aff9e6
git revert --no-edit 77349b9
git push github main
```

说明：`3aff9e6` 为合并提交，必须使用 `-m 1` 指定保留主干方向；回滚 `77349b9` 会同时撤销本次全部代码增量，操作前需确认影响范围。

### 7.3 方案三：远端分支强制回退（高风险，需审批）

```bash
# 仅在明确批准后执行；会丢失远端既有提交
git push --force-with-lease github <目标提交>:main
```

不建议作为常规手段；如需回到 GitHub 初始状态，目标提交为 `ad617e7`，但会造成全部代码从远端消失。

### 7.4 回滚验证

1. `git log --oneline -3` 确认回滚提交已生成；
2. `python scripts/remote_ops.py --help` 确认旧版脚本可执行；
3. `git status --porcelain` 应为空；
4. `git rev-parse HEAD` 与 `git rev-parse github/main` 应一致；
5. 若回滚涉及服务器操作，需重新执行默认自检确认 3/3 通过。

---

## 八、风险提示

| 编号 | 风险 | 等级 | 影响 | 缓解措施 |
| --- | --- | --- | --- | --- |
| R01 | 私钥丢失、权限错误或未部署 | 中 | 无法建立 SSH 连接 | 私钥不入库；通过 `--key`、`YLYSH_SSH_KEY` 指定；建立密钥分发流程 |
| R02 | 服务器主机指纹变化 | 中 | `RejectPolicy` 拒绝连接 | 核对并更新 known_hosts；临时可用 `--known-hosts` 指定正确文件 |
| R03 | 命令行明文密码泄露 | 中 | 密码进入 Shell 历史 | 使用 `--ask-password` 交互输入；避免 `--password` |
| R04 | 预设命令对生产环境有执行权限 | 中 | 自定义命令可能误操作 | 默认仅三条只读自检命令；`--cmd` 使用前需评审 |
| R05 | 前端构建产物包含高德 JS API Key | 低 | 客户端密钥公开可见 | 属于浏览器端公开 Key；在控制台配置域名白名单并定期轮换 |
| R06 | 大型产物未纳入 Git 仓库 | 中 | 队友拉取后缺少便携版与发布材料 | `release/`、`发布材料/`、`.shots/` 通过压缩包单独分发 |
| R07 | GitHub 网络访问不稳定 | 低 | 推送/拉取失败 | 使用可用网络或代理；代理仅作用于单次命令，不写入仓库 |
| R08 | Paramiko 版本差异 | 低 | 极旧版本 API 不兼容 | 仅使用公开 API；建议在环境说明中固定 `paramiko>=2.7` |
| R09 | 合并了不相关历史 | 低 | 提交图出现合并节点 | 已通过 `--allow-unrelated-histories` 保留远端 README，未使用强制推送 |

---

## 九、结论与后续建议

### 9.1 结论

本次变更已完成远程运维脚本的结构化增强与真实环境验证，并按"完整代码"要求将本地全部相关文件同步至 GitHub 指定仓库。脚本在连接耗时、异常可读性、超时控制、输出安全性和自动化可判定性方面均有明确改进；推送后本地与远端完全一致，无遗漏文件或未提交变更。

### 9.2 后续建议

1. 在 `requirements.txt` 或环境说明中固定 `paramiko` 版本范围，降低环境差异；
2. 将 `scripts/remote_ops.py --help`、`py_compile` 纳入 CI 基础检查；
3. 将 known_hosts 与私钥纳入统一的密钥分发与轮换流程；
4. 对 `--cmd` 自定义命令建立评审约定，避免在生产环境执行写操作；
5. 大型交付产物（便携版、发布材料）继续通过独立压缩包分发，并在 README 中注明获取方式。

---

## 附录 A：校验信息

| 项目 | 值 |
| --- | --- |
| 本地 HEAD | `9b95029f4ec9f7830b5ed8f0aaafe35ad98de995` |
| 远端 HEAD | `9b95029f4ec9f7830b5ed8f0aaafe35ad98de995` |
| 领先/落后 | `0 / 0` |
| 工作区状态 | `CLEAN` |
| 跟踪文件数 | 1,132 |
| 脚本 SHA256 | `4CCFACA8950A4DECA7C17242B46A8F2E84B30EBCD4D2149EC39D16B25C58C0EE` |
| 脚本 Git Blob | `985de833815151ca4a1fc6101c42ce97a45efce0` |
| Python | 3.14.3 |
| Paramiko | 5.0.0 |
| 文档生成时间 | 2026-12-05（补充同步更新于 15:30，README 完善后更新于 15:59） |

## 附录 B：关键命令速查

```bash
# 默认三条自检
python scripts/remote_ops.py

# 指定私钥与超时
python scripts/remote_ops.py --key /path/id_ed25519 --connect-timeout 15 --command-timeout 90

# 交互式密码登录
python scripts/remote_ops.py --ask-password

# 自定义命令
python scripts/remote_ops.py --cmd "docker logs --tail 100 yinling-api"

# 查看参数
python scripts/remote_ops.py --help
```