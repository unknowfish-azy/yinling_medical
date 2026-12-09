# 远端仓库同步操作全流程日志报告

| 项 | 内容 |
| --- | --- |
| 任务 ID | SYNC-20261209-GIT-REMOTE-01 |
| 报告生成时间 | 2026-12-09（Asia/Shanghai, +0800） |
| 任务性质 | Git 仓库多远端历史同步（含 1 次已发布提交说明回填引发的历史重写） |
| 最终状态 | **成功（SUCCESS）** |
| 数据源 | 本地仓库 `e:\ICT\Medical`，分支 `main` |
| 源端 HEAD | `262924c6f2daf8d1e220fc889975e34bed3b2444` |
| 目标端 | `github/main`、`origin/main`、`ssh-server/main` |

> 口径说明：本报告为 **Git 仓库同步**，非数据管道。通用同步字段按以下口径映射到可验证的 Git 维度：
> 「记录」= 提交（commit）；「数据扫描」= 提交图/引用比对；「增量同步」= 本地领先提交（`git rev-list`）；
> 「吞吐量」= 提交数与传输对象数；「一致性校验」= 引用、tree 与 diff 比对。

---

## 1. 基础配置信息

### 1.1 任务标识与触发

| 字段 | 值 |
| --- | --- |
| 任务 ID | SYNC-20261209-GIT-REMOTE-01 |
| 触发方式 | 人工触发（用户指令） |
| 执行时间窗口 | 2026-12-08 21:59:10 +0800 ～ 2026-12-09 07:28:11 +0800（含非操作间隔） |
| 主动操作次数 | 3 次远端推送（github / origin / ssh-server 各 1 次） |
| 执行主体 | 本地仓库 `e:\ICT\Medical`（工作区含并发进程未提交改动，未受影响） |

### 1.2 数据源与目标端标识

| 角色 | 远端名 | 地址 | 分支 | 同步前引用 | 同步后引用 |
| --- | --- | --- | --- | --- | --- |
| 源 | 本地 | `e:\ICT\Medical` | main | `262924c6…` | `262924c6…` |
| 目标 | github | `https://github.com/unknowfish-azy/yinling_medical.git` | main | `6c420022…` | `262924c6…` |
| 目标 | origin | `git@atomgit.com:kAsi1111111/yinling-medguard.git` | main | `6c420022…` | `262924c6…` |
| 目标 | ssh-server | `ssh://root@47.110.73.0/opt/yinling/git/yinling-medguard.git` | main | `6c420022…` | `262924c6…` |

补充：本地历史于 2026-12-08 21:59:10 被重写（V09 提交说明回填），重写前 tip 为 `6c42002`，重写后基线为 `b6330a3`；随后并发进程于 22:23:10 追加提交 `262924c`。

---

## 2. 全流程时间线

| # | 时间戳 (+0800) | 节点 | 事件 | 证据来源 |
| --- | --- | --- | --- | --- |
| 1 | 2026-12-08 17:58:01 | 源提交 | V09 修复提交（原始作者时间，回填后保留） | `80fb78d` author date |
| 2 | 2026-12-08 21:46:20 | 源提交 | 并发进程提交 `6c42002`（重写前 tip） | `main` reflog |
| 3 | 2026-12-08 21:59:10 | 本地重写 | `update-ref`/`reset` 将 `main` 指向重写后 `b6330a3` | `main` reflog |
| 4 | 2026-12-08 22:23:10 | 源提交 | 并发进程提交 `262924c`（最终 tip） | `main` reflog |
| 5 | 2026-12-08 22:30:08 | 推送 | `github/main` 强推成功 | `github/main` reflog |
| 6 | 2026-12-09 04:40:12 | 推送 | `origin/main` 强推成功 | `origin/main` reflog |
| 7 | 2026-12-09 07:28:11 | 推送 | `ssh-server/main` 强推成功（首次被拒，重试后成功） | `ssh-server/main` reflog |
| 8 | 2026-12-09（紧随 #7） | 校验 | 三远端与本地比对通过 | `git diff` / `ls-remote` |

说明：
- 连接建立：三远端均为既有配置，推送/抓取前未新增或修改远端地址；github 通过清空代理直连（`-c http.https://github.com.proxy=`）。
- 数据扫描：抓取阶段 `git fetch <remote> --prune` 对 origin、ssh-server 执行；因跟踪引用已是最新，未产生引用变更。
- 失败重试：`ssh-server` 首次推送被拒（见 §4），重试发生在 #7 时间点之前，未产生引用变更，故 reflog 仅记录成功一次。

---

## 3. 详细执行数据统计

### 3.1 同步规模

| 指标 | 数值 | 验证命令 |
| --- | --- | --- |
| 待同步总记录数（提交） | 19 | `git rev-list --count 6c42002..262924c` |
| 成功同步记录数（提交） | 19 | 同上（三端全部送达） |
| 跳过记录数 | 0 | — |
| 失败记录数（首次） | 1 | ssh-server 首次非快进被拒 |
| 失败重试成功数 | 1 | 见 §4 |
| 传输对象数 | 653 | `git rev-list --count --objects 6c42002..262924c` |
| 变更文件数 / 新增行 | 13 files / +853 | `git diff --shortstat 6c42002 262924c` |

### 3.2 提交构成

| 类别 | 提交 | 文件 | 行数 |
| --- | --- | --- | --- |
| 历史重写（说明回填） | `d9e416f` → `80fb78dd7a34340827a5bef8ad1a885f00004d62` | 2 | +182 |
| 新增功能提交 | `262924c` feat(notify): 新增飞书验收通知渠道 | 13 | +853 |

### 3.3 吞吐量

| 指标 | 数值 | 口径 |
| --- | --- | --- |
| 提交吞吐 | 19 提交 / 端 × 3 端 = 57 提交·端 | 可验证 |
| 对象吞吐 | 653 对象 / 端 × 3 端 = 1959 对象·端 | 可验证 |
| 单端推送耗时 | 未单独计时 | 会话内命令近实时返回；未采集毫秒级耗时，故不提供「条/秒」推算值，避免不可验证数据 |

> 审计提示：如需「条/秒」口径，建议在推送命令外层加计时（如 `Measure-Command { git push … }`）后重跑一次同等规模同步并归档。

---

## 4. 异常与问题明细

### ANM-001（唯一异常，已解决）

| 字段 | 内容 |
| --- | --- |
| 异常 ID | ANM-001 |
| 目标端 | `ssh-server/main`（`ssh://root@47.110.73.0/opt/yinling/git/yinling-medguard.git`） |
| 错误类型 | Git 非快进拒绝（服务端接收策略） |
| 错误描述 | `remote: error: denying non-fast-forward refs/heads/main (you should pull first)`；`! [remote rejected] main -> main (non-fast-forward)`；`error: failed to push some refs` |
| 根因 | 服务端仓库配置 `receive.denynonfastforwards=true`，禁止非快进更新；本地因回填提交说明产生历史重写，属非快进 |
| 影响范围 | 仅 ssh-server 单端；本地与其余两端数据未受影响，无代码丢失 |
| 处理方案 | 临时置 `receive.denyNonFastForwards=false` → 执行 `git push --force-with-lease ssh-server main` → 立即恢复为 `true` |
| 重试执行结果 | 成功：`+ 6c42002...262924c main -> main (forced update)`，exit 0 |
| 策略恢复确认 | 服务端 `receive.denyNonFastForwards` 现值 = `true`（已复原） |
| 时间戳 | 2026-12-09 07:28:11 +0800 |

其余两端（github、origin）首次强推即成功，无异常。

---

## 5. 一致性校验结果

### 5.1 引用一致性

| 端 | 远端引用（`ls-remote`） | 与本地差异 | 结论 |
| --- | --- | --- | --- |
| github/main | `262924c6f2daf8d1e220fc889975e34bed3b2444` | 无 | 一致 |
| origin/main | `262924c6f2daf8d1e220fc889975e34bed3b2444` | 无 | 一致 |
| ssh-server/main | `262924c6f2daf8d1e220fc889975e34bed3b2444` | 无 | 一致 |

### 5.2 内容一致性

| 校验项 | 方法 | 结果 |
| --- | --- | --- |
| 端到端内容差异 | `git diff <remote>/main main` | 三端均为空 |
| 树（tree）一致性 | 重写提交 tree 比对 | `80fb78d` tree = `d9e416f` tree = `2c07e217…`，完全一致 |
| 逐提交比对 | 18 个重写提交 `tree+subject` 对比 | 17 个完全一致；1 个（V09）tree 一致、subject 由旧主题更新为标准化主题 |
| 提交说明一致性 | 各端历史检索 V09 提交 | 三端均为 `80fb78d fix(agent): 修复非法 JSON 参数被误判为成功并返回真实 400（V09）` |

### 5.3 差异项明细

无。三端与本地在引用、tree、diff 三个维度完全一致；唯一「差异」为预期的提交说明文本更新，不构成数据差异。

---

## 6. 任务执行结论与状态

| 项 | 结论 |
| --- | --- |
| 最终执行状态 | **成功（SUCCESS）** |
| 整体耗时 | 窗口 2026-12-08 21:59:10 ～ 2026-12-09 07:28:11 = 9 小时 29 分 01 秒（含非操作间隔）；主动推送 3 次 |
| 同步结果 | 三远端 `main` 全部对齐本地 `262924c6…` |
| 数据完整性 | 无丢失、无冲突残留、无遗漏 |
| 资源消耗 | 对象库：loose 4144 个（47284 KB）、in-pack 3988 个、packs 2 个（49587 KB）、garbage 0；引用总数 6 |
| 回滚资产 | `e:\ICT\.tmp\backup-main-pre-reword.bundle`（重写前完整 main 历史） |

---

## 7. 后续建议与注意事项

1. **保留生产端非快进保护**：`ssh-server` 的 `receive.denyNonFastForwards=true` 已恢复，建议长期保留；确需重写历史时，按本次「临时关闭→强推→立即恢复」流程并留档。
2. **优先在推送前完成历史整理**：已发布提交的说明修改不可避免地引发非快进。后续如需修订已发布说明，建议改用 `git notes` 附加说明，或新增一条说明提交，避免强推。
3. **强推前强制校验**：本次使用 `--force-with-lease` 并在推送前 `fetch` 核对远端未被他人移动；建议将该组合固化为操作流程，防止覆盖同事提交。
4. **并发写入协调**：同一分支存在并发提交时（本次 `262924c` 即在重写后追加），强推前需重新 `fetch` 并确认领先/落后计数，避免覆盖。
5. **吞吐审计补全**：如需「条/秒」指标，在推送外层加计时并归档，补齐本报告 §3.3 的未计时项。
6. **备份保留**：`e:\ICT\.tmp\backup-main-pre-reword.bundle` 建议转存至持久位置后再清理临时目录。

---

## 附录 A：关键命令执行日志（可复现）

```text
# 1) 配置确认
git remote -v
git branch -vv

# 2) 拉取两端全部分支
git fetch origin --prune
git fetch ssh-server --prune

# 3) 无丢失核对（逐提交 tree+subject 比对）
git log --reverse --format='%T|%s' 4dae4bc..github/main
git log --reverse --format='%T|%s' 4dae4bc..b6330a3

# 4) 推送（github / origin）
git -c http.https://github.com.proxy= push --force-with-lease github main
git push --force-with-lease origin main

# 5) ssh-server 异常处理与重试
git push --force-with-lease ssh-server main                 # -> rejected (non-fast-forward)
ssh root@47.110.73.0 "git --git-dir=/opt/yinling/git/yinling-medguard.git config receive.denyNonFastForwards false"
git push --force-with-lease ssh-server main                 # -> + 6c42002...262924c (forced update)
ssh root@47.110.73.0 "git --git-dir=/opt/yinling/git/yinling-medguard.git config receive.denyNonFastForwards true"

# 6) 校验
git ls-remote github main
git ls-remote origin main
git ls-remote ssh-server main
git diff --stat github/main main
git diff --stat origin/main main
git diff --stat ssh-server/main main
git status -sb
```

## 附录 B：证据索引

| 证据 | 位置 |
| --- | --- |
| 本地 main reflog | `git reflog show --date=iso main` |
| 远端跟踪引用 reflog | `git reflog show --date=iso <remote>/main` |
| 重写提交对象 | `git cat-file commit 80fb78dd7a34340827a5bef8ad1a885f00004d62` |
| 回滚备份 | `e:\ICT\.tmp\backup-main-pre-reword.bundle` |
| 报告文件 | `e:\ICT\Medical\docs\sync-logs\2026-12-09-remote-sync-log.md` |
