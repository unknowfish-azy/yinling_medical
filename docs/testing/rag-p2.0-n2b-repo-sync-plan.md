# N2-B 阶段执行计划：代码仓库同步至 GitHub 与 SSH 服务器

- 版本：v1.0（2026-12-11）
- **执行状态：已完成（2026-12-11）**——三端 `main` 均为 `38ff78e`，标签 `release-2026.12.11-rag-p2.0` = `55fd583 → 2bcf8c2`；执行记录见 [dual-push-log-2026-12-11.md](file:///e:/ICT/Medical/docs/release/dual-push-log-2026-12-11.md)
- 执行偏差：SSH 裸库不支持 `--atomic`（E7），已按预案降级为分步推送，最终结果一致
- 命名说明：本计划针对**多远程仓库同步**，与 [rag-p2.0-n2-execution-plan.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n2-execution-plan.md)（管理端运维接口点验，当前阻塞于管理员账号）互不阻塞，可并行
- 同步源：本地 `main` = `2bcf8c2`，标签 `release-2026.12.11-rag-p2.0` = `55fd583`
- 目标端：`github`（HTTPS）、`ssh-server`（SSH，自建裸库）

---

## 一、前置依赖、阶段目标与验收标准

### 1.1 前置依赖（缺一不可）

| 编号 | 条件 | 当前状态 | 校验命令 |
|---|---|---|---|
| P1 | 本地 `main` 已提交且与 `origin/main` 一致 | ✅ 0 ahead / 0 behind | `git rev-list --count origin/main..HEAD` |
| P2 | 本地标签为附注标签且指向正确提交 | ✅ `55fd583 → 2bcf8c2` | `git rev-parse release-2026.12.11-rag-p2.0^{commit}` |
| P3 | 两端 `main` 均为本地 HEAD 的祖先（可快进） | ✅ 两端均 yes | `git merge-base --is-ancestor <远程SHA> HEAD` |
| P4 | 两端读权限可用 | ✅ `ls-remote` 成功 | `git ls-remote github` / `ssh-server` |
| P5 | 两端写权限可用 | ⚠️ 待 dry-run 确认 | `git push --dry-run` |
| P6 | 同步窗口内无他人推送 | ⚠️ 执行前复查 | `git fetch` 后比对 SHA |
| P7 | 已备份当前三端引用清单 | ⚠️ S1 执行 | 见 S1 |

> 当前差距：GitHub `main` 落后 5 个提交、缺 2 个标签；SSH `main` 落后 6 个提交、缺 1 个标签。

### 1.2 阶段目标

| 编号 | 目标 |
|---|---|
| G1 | 三端 `refs/heads/main` 指向同一提交 `2bcf8c2` |
| G2 | 三端标签 `release-2026.12.11-rag-p2.0` 指向同一标签对象 `55fd583`，解引用均为 `2bcf8c2` |
| G3 | 既有标签（`release-2026.12.04-ag`、`release-2026.12.09-v1.2`）在两端齐全一致 |
| G4 | 全程不产生新提交、不改写历史、不使用 force |
| G5 | 同步结果写入可追溯日志 |

### 1.3 验收标准

| 编号 | 验收项 | 阈值 | 取证 |
|---|---|---|---|
| V1 | `main` 一致性 | 三端 SHA 全部等于 `2bcf8c2` | `git ls-remote` 输出留档 |
| V2 | 新标签一致性 | 三端标签对象 = `55fd583`，`^{}` = `2bcf8c2` | 同上 |
| V3 | 既有标签完整性 | 两端各含 2 个既有标签，SHA 与本地一致 | 同上 |
| V4 | 本地完整性 | `git fsck --no-progress` 无错误 | 命令输出 |
| V5 | 历史未改写 | `git rev-parse HEAD` 仍为 `2bcf8c2` | 命令输出 |
| V6 | 可追溯 | 同步日志含三端 SHA、执行人、命令、结果 | 日志文件 |
| V7 | 无凭据残留 | 无令牌/密码写入脚本、日志、临时文件 | 检查清单 |

---

## 二、分步操作流程（含命令与校验）

### S1 冻结与基线采集（窗口起点）

```powershell
# 记录三端当前引用，作为回滚与追溯基线
git ls-remote origin main "refs/tags/release-*" | Out-File .tmp\sync_base_origin.txt -Encoding utf8
git ls-remote github main "refs/tags/release-*" | Out-File .tmp\sync_base_github.txt -Encoding utf8
git ls-remote ssh-server main "refs/tags/release-*" | Out-File .tmp\sync_base_ssh.txt -Encoding utf8
git rev-parse HEAD | Out-File .tmp\sync_base_local.txt -Encoding utf8
```

**校验**：4 个基线文件均非空；`.tmp` 已在 `.gitignore` 中，不入库。

### S2 本地预检

```powershell
git status --short            # 允许存在未提交改动，但不得再提交，避免夹带
git log --oneline -1          # 应为 2bcf8c2
git fsck --no-progress        # 无 error/fatal
git rev-list --count origin/main..HEAD   # 必须为 0
```

**校验规则**：任一不满足即停止，不得进入推送。

### S3 快进判定（防覆盖他人提交）

```powershell
git fetch github main; git fetch ssh-server main
git merge-base --is-ancestor (git rev-parse github/main) HEAD
git merge-base --is-ancestor (git rev-parse ssh-server/main) HEAD
```

**校验规则**：两条命令退出码必须为 0（祖先关系成立）。任一为 1 说明远程有新提交，进入 E1 预案，**禁止 force**。

### S4 写权限 dry-run

```powershell
git push --dry-run github main
git push --dry-run ssh-server main
```

**校验规则**：输出应为 `Everything up-to-date` 或以 `->` 展示将要更新的引用；出现 `Permission denied`/`403`/`denied` 即进入 E4 预案。

### S5 推送 GitHub（分支 + 新标签原子提交）

```powershell
git push --atomic github main release-2026.12.11-rag-p2.0
```

**原子性说明**：`--atomic` 保证**同一远程内**分支与标签「全部成功或全部失败」，不会出现「分支成功、标签失败」的中间态。

**校验规则**：输出包含 `main -> main` 与 `[new tag]`；退出码 0。

### S6 校验 GitHub

```powershell
git ls-remote github main refs/tags/release-2026.12.11-rag-p2.0 "refs/tags/release-2026.12.11-rag-p2.0^{}"
```

**通过标准**：三行分别为 `2bcf8c2`、`55fd583`、`2bcf8c2`。

### S7 推送 SSH 服务器（分支 + 全部缺失标签）

```powershell
git push --atomic ssh-server main release-2026.12.11-rag-p2.0
```

**校验规则**：同 S5；若该端已存在 `release-2026.12.09-v1.2`，无需重复推送（已一致）。

### S8 校验 SSH 服务器

```powershell
git ls-remote ssh-server main refs/tags/release-2026.12.11-rag-p2.0 "refs/tags/release-2026.12.11-rag-p2.0^{}"
```

**通过标准**：同上三行 SHA 一致。

### S9 三端汇总对账

```powershell
$targets = @("origin","github","ssh-server")
foreach ($r in $targets) {
  $h = (git ls-remote $r main).Split("`t")[0]
  $t = (git ls-remote $r refs/tags/release-2026.12.11-rag-p2.0).Split("`t")[0]
  "{0,-12} main={1} tag={2}" -f $r, $h, $t
}
```

**通过标准**：三行完全一致，且 `main=2bcf8c2`、`tag=55fd583`。

### S10 既有标签补差（仅在 V3 不通过时执行）

```powershell
# 逐个小批量补推，避免一次性推送全部标签带来不可控影响
git push --atomic github release-2026.12.09-v1.2
```

**校验规则**：补推后重跑 S9 与 V3。

### S11 记录同步日志

在 `docs/release/dual-push-log-2026-12-11.md` 追加一条记录，字段固定：

| 字段 | 示例 |
|---|---|
| 执行时间 | 2026-12-11 20:5x |
| 执行人 / 复核人 | 后端开发 / 安全复核 |
| 源提交 | `2bcf8c2`（tree `929baad`） |
| 标签 | `release-2026.12.11-rag-p2.0` = `55fd583` |
| 远端结果 | origin / github / ssh-server 均为 `2bcf8c2` |
| 命令 | S5、S7 的完整命令 |
| 异常 | 无 / 见 E* 处置 |

### S12 收尾

- 删除 `.tmp\sync_base_*.txt`（或保留至验收结束）；
- 确认未产生新提交：`git rev-parse HEAD` 仍为 `2bcf8c2`；
- 关闭同步窗口，通知相关方。

---

## 三、两端配置细节、分支策略与权限校验

### 3.1 GitHub 端

| 项 | 配置 |
|---|---|
| 地址 | `https://github.com/unknowfish-azy/yinling_medical.git` |
| 认证 | HTTPS 凭据管理器（PAT 或已缓存凭据），**禁止**将 token 写入脚本或 URL |
| 写权限要求 | 目标仓库 `Write` 及以上；受保护分支需允许推送（若 main 受保护，需确认允许直接推送或走 PR） |
| 分支策略 | 只推 `main`，不推 `--all`、不推临时分支 |
| 标签策略 | 只推附注标签；已发布标签不改写 |
| 校验 | 推送前 `--dry-run`；推送后 `ls-remote` 三行比对 |

### 3.2 SSH 服务器端

| 项 | 配置 |
|---|---|
| 地址 | `ssh://root@47.110.73.0/opt/yinling/git/yinling-medguard.git`（裸库） |
| 认证 | SSH 密钥（已可用），不得在脚本中传递密码 |
| 写权限要求 | 裸库目录对 `root` 可写；`receive-pack` 未被 `git-shell` 限制 |
| 服务端钩子 | 可能启用 `pre-receive`（origin 端存在 `Git Hooks Checking`），**服务端钩子无法用 `--no-verify` 绕过** |
| 容量要求 | 推送前确认磁盘余量（`ssh root@47.110.73.0 "df -h /opt"`），余量需大于本次增量体积 |
| 分支/标签策略 | 同 GitHub |
| 校验 | 同上；额外确认钩子输出 `PASSED` |

### 3.3 权限校验矩阵

| 端 | 读 | 写 | 校验方式 | 失败处置 |
|---|---|---|---|---|
| origin | ✅ | ✅ | 已完成推送 | — |
| github | ✅ | 待确认 | `push --dry-run` | E4 |
| ssh-server | ✅ | 待确认 | `push --dry-run` | E4 |

---

## 四、异常处理预案与回滚机制

| 编号 | 异常 | 判定 | 处置 | 是否允许 force |
|---|---|---|---|---|
| E1 | 非快进被拒（`non-fast-forward`） | S3 祖先判定为 false，或 push 报 rejected | 停止；`git fetch` 后比对差异，确认他人提交则走合并/评审，不在同步窗口内擅自合并 | **禁止** |
| E2 | 服务端钩子拒绝 | 输出含 `pre-receive hook declined` | 按钩子提示修正（提交信息格式/文件大小/密钥签名），修正需新提交并重跑全量回归 | **禁止** |
| E3 | 标签已存在且指向不同对象 | `! [rejected] ... would clobber existing tag` | 停止；双人确认是否应改标签；已发布标签默认**不覆盖**，改发新标签 | **禁止** |
| E4 | 凭据/权限失败 | `Permission denied`、`403`、`denied` | 由运维补齐 PAT 或 SSH 密钥；恢复后重跑 S4，不重跑已成功的端 | — |
| E5 | 网络中断（部分成功） | 命令超时/断开 | 先 `ls-remote` 判断实际状态；只补推缺失的引用（分支或标签），已成功的端不重复操作 | — |
| E6 | 磁盘不足 | `fatal: write error: No space left` | 清理裸库临时包（`git gc`）或扩容后重推 | — |
| E7 | 两端节奏不一致（一端成功一端失败） | S9 对账不一致 | 保持成功端不动，按 E* 处置失败端；**最终以三端 SHA 一致作为完成判据** | — |

### 4.1 回滚机制

| 场景 | 回滚动作 | 授权要求 |
|---|---|---|
| 误推了**错误提交** | 不改写历史，追加 `git revert` 新提交并同步三端 | 双人复核 |
| 误推了**错误标签** | 删除该标签并重发（`git push <remote> :refs/tags/<tag>`），必须记录原因 | 双人复核 + 日志 |
| 推送中途失败 | 不回滚已成功端，按缺失引用补推 | 单人可执行 |
| 需要完全回到推送前 | 仅按 S1 基线核对，**不对远程做 reset**（远程历史不可回退） | 禁止 |

### 4.2 原子性与可复现性

- **单端原子**：`--atomic` 保证分支与标签同批生效；
- **跨端准原子**：以「三端 SHA 一致」为终态判据，任一端失败只补推缺失引用，不重做已成功端；
- **可复现**：S1~S9 全部为幂等命令，重复执行结果一致；
- **不改历史**：全程禁止 `--force`、`--force-with-lease`、`--mirror`。

---

## 五、责任人、耗时窗口与交付物

| 环节 | 责任人（角色） | 耗时窗口 | 交付物 |
|---|---|---|---|
| S1~S4 基线与预检 | 后端开发 | ≤10 分钟 | 4 个基线文件 |
| S5~S6 GitHub 推送与校验 | 后端开发 + 复核人 | ≤10 分钟 | 推送输出 + `ls-remote` 结果 |
| S7~S8 SSH 推送与校验 | 后端开发 + 复核人 | ≤10 分钟 | 同上 |
| S9 三端对账 | 复核人 | ≤5 分钟 | 对账表 |
| S10 标签补差（可选） | 后端开发 | ≤5 分钟 | 补推记录 |
| S11 同步日志 | 后端开发 | ≤5 分钟 | `dual-push-log-2026-12-11.md` |
| S12 收尾与确认 | 项目负责人 | ≤5 分钟 | 完成通知 |

**窗口约束**：整体在**单一维护窗口**内完成；窗口内不提交新代码、不做其他推送，保证「源提交固定」这一前提。

---

## 六、追溯与质量门禁

| 门禁 | 时点 | 通过标准 |
|---|---|---|
| Q1 | S4 后 | 两端 dry-run 均无权限错误 |
| Q2 | S6 后 | GitHub 三行 SHA 正确 |
| Q3 | S8 后 | SSH 三行 SHA 正确 |
| Q4 | S9 后 | 三端完全一致 |
| Q5 | S11 后 | 日志字段齐全、可据以复现 |

**可追溯要素**：执行时间、执行人/复核人、源提交与 tree、标签对象与解引用、三端引用、完整命令、异常编号与处置。任一要素缺失即视为 Q5 不通过。

---

## 附录 A：一键校验脚本（只读，不推送）

```powershell
$local = git rev-parse HEAD
$tag   = git rev-parse release-2026.12.11-rag-p2.0
foreach ($r in @("origin","github","ssh-server")) {
  $m = (git ls-remote $r main).Split("`t")[0]
  $t = (git ls-remote $r refs/tags/release-2026.12.11-rag-p2.0).Split("`t")[0]
  $d = (git ls-remote $r "refs/tags/release-2026.12.11-rag-p2.0^{}").Split("`t")[0]
  $ok = ($m -eq $local) -and ($t -eq $tag) -and ($d -eq $local)
  "{0,-12} main={1} tag={2} deref={3} => {4}" -f $r, $m.Substring(0,7), $t.Substring(0,7), $d.Substring(0,7), $(if($ok){"OK"}else{"MISMATCH"})
}
```

## 附录 B：执行前检查清单

- [ ] 本地无未提交的 RAG 相关改动待提交
- [ ] `git fsck` 无错误
- [ ] 两端写权限 dry-run 通过
- [ ] 两端磁盘余量充足
- [ ] 同步窗口内无他人推送计划
- [ ] 复核人已到场
- [ ] 基线文件已生成
- [ ] 同步日志模板已准备