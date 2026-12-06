# 本地 / GitHub / atomgit 一致性核对报告

- 核对时间：2026-12-06 09:44（Asia/Shanghai）
- 核对基线：`main @ 0e9d3cd48144799a81a50703e7fcbb1353721466`
- 核对方式：引用（ref）级 + 树对象（tree）级 + 文件清单摘要三重校验
- 总体结论：**GitHub 完全一致；atomgit 无法读取，核对阻塞（非不一致）**

## 1. 基线快照

| 项目 | 值 |
| --- | --- |
| 本地 `HEAD` | `0e9d3cd48144799a81a50703e7fcbb1353721466` |
| 本地 `HEAD^{tree}` | `039fb34060b13d2c4e4e4a38c667d3e43c20dc0b` |
| 跟踪文件数 | 1190 |
| 文件清单摘要（`ls-tree -r` 的 git blob 哈希） | `24f854d2d397ff646cea87e598baaa1dbce44851` |
| 工作区状态 | 干净（`git status --porcelain` 0 行） |
| 本地分支 | 仅 `main` |
| 本地标签 | `release-2026.12.04-ag`（annotated：`4d39664` → 提交 `0496583`） |

说明：核对期间并行任务仍在提交，`HEAD` 由 `8c94bd6` 推进到 `0e9d3cd`。本报告固定以 **09:44 的 `0e9d3cd`** 为基线，任何后续提交都需重跑第 6 节命令。

## 2. 分支与提交记录

### 2.1 分支引用

| 远端 | 分支 | 引用 | 与本地关系 |
| --- | --- | --- | --- |
| GitHub | `main` | `0e9d3cd48144799a81a50703e7fcbb1353721466` | 完全一致 |
| GitHub | 其他分支 | 无 | 无遗漏 |
| atomgit | `main` | 本地缓存 `c7d0658`（无法刷新） | 落后 29 个提交，**阻塞** |

`git rev-list --left-right --count HEAD...github/main` = `0	0`，即双向差集均为 0，不存在单向缺失提交。

### 2.2 本次交付提交（均已存在于 GitHub）

| Commit | 提交信息 | 说明 |
| --- | --- | --- |
| `8f0d10d` | feat: 新增用药事件模型与状态机（M-01） | 用药事实事件模型 |
| `8f1701c` | feat: M-02 OCR 字段确认与药品标准化 | 本会话主交付 |
| `8c94bd6` | fix: OCR 已确认字段空值重复提交保持幂等 | M-02 幂等修复 |
| `1f3e3a7` | docs: 新增 2026-12-06 服务器检查摘要 | 生产检查记录 |
| `0e9d3cd` | feat: 新增幂等与照护授权、撤销服务及前端无障碍检查 | 并行任务交付 |

由于引用相等（`HEAD == github/main`），GitHub 上 29 个待同步提交的 commit ID、提交信息与本地逐条一致，无需再逐条比对。

## 3. 标签同步

| 标签 | 本地 | GitHub | 结果 |
| --- | --- | --- | --- |
| `release-2026.12.04-ag` | tag `4d39664` → 提交 `0496583` | tag `4d39664` → 提交 `0496583` | 一致（本次已补推） |

**发现并按修复建议处理**：核对开始时 GitHub 上没有任何标签（`git ls-remote --tags github` 为空）。已执行 `git push github release-2026.12.04-ag`，补推后 tag 对象与解引用提交均与本地一致。

atomgit 的标签状态无法读取，需在推送时一并带上（见 5.2）。

## 4. 代码结构与文件哈希

| 校验项 | 本地 | GitHub | 结论 |
| --- | --- | --- | --- |
| 树对象哈希 | `039fb34` | `039fb34` | 一致 |
| 文件数量 | 1190 | 1190 | 一致 |
| 清单摘要 | `24f854d` | `24f854d` | 一致 |
| 文件级差异 | — | `git diff --name-only HEAD github/main` = 0 行 | 无差异 |

树对象哈希对目录、文件名、文件内容（blob）与权限递归取哈希。树哈希一致即可证明：文件集合、路径结构、每个文件的 blob 哈希全部一致，不存在缺失文件或内容差异。

## 5. 不一致项、阻塞项与处理

### F-1（已修复）GitHub 标签缺失

- 差异位置：GitHub 远端 `refs/tags/*` 为空
- 影响：按标签发布/回溯时找不到 `release-2026.12.04-ag`
- 修复：已补推标签，复核通过

### F-2（阻塞）atomgit 无法读取与核对

- 证据：
  - 匿名访问 `https://atomgit.com/gcw_MHx0kdXV/yinling-medguard` 返回 **403**
  - 本地无 atomgit 凭据（Git Credential Manager 无记录），`git ls-remote origin` 等待登录超时
  - 本地缓存 `origin/main = c7d0658`，落后本地 **29** 个提交
- 结论：**不能判定为不一致**，属于“无法验证”，需要先完成远端更新与凭据持久化
- 修复步骤：

```powershell
cd e:\ICT\Medical
git push origin main --tags          # 推送 main 与全部标签，弹窗勾选保存凭据
git fetch origin --prune --tags
git rev-list --left-right --count HEAD...origin/main   # 期望：0    0
git rev-parse "HEAD^{tree}" "origin/main^{tree}"       # 期望：两个哈希相同
git ls-remote --tags origin                            # 期望：4d39664 与 0496583
```

### F-3（提示）核对基线随并行任务推进

- 核对开始于 `8c94bd6`，结束于 `0e9d3cd`；并行任务在此期间提交并推送 GitHub
- 处理：以最新 `HEAD` 为基线重跑第 6 节命令；若后续仍有提交，结论需重新生成

### F-4（提示）数据库迁移顺序

- 仓库现有迁移：`V32 → V33 → V34(幂等) → V35(照护授权) → V36(OCR 确认)`
- 生产仍为 Flyway `31`，部署时必须从 `V32` 起按序执行，不可只部署 `V36`
- 本报告不涉及生产变更，仅提示部署顺序

## 6. 可重复执行的核对命令

```powershell
cd e:\ICT\Medical

# 1) 基线
git rev-parse HEAD
git rev-parse "HEAD^{tree}"
git ls-tree -r --name-only HEAD | Measure-Object -Line
(git ls-tree -r HEAD | Out-String | git hash-object --stdin)

# 2) GitHub（已配置仓库级代理 http.https://github.com.proxy）
git fetch github --prune --tags
git rev-list --left-right --count HEAD...github/main
git diff --name-only HEAD github/main
git ls-remote --heads github
git ls-remote --tags github

# 3) atomgit（需先完成推送并保存凭据）
git fetch origin --prune --tags
git rev-list --left-right --count HEAD...origin/main
git rev-parse "origin/main^{tree}"
git ls-remote --heads origin
git ls-remote --tags origin
```

## 7. 结论

1. GitHub 远端的 `main`、标签、文件结构与文件内容与本地基线 `0e9d3cd` **完全一致**。
2. GitHub 标签缺失问题已在核对过程中修复并复核通过。
3. atomgit 因仓库 403 与凭据缺失无法读取，核对 **阻塞**；完成 `git push origin main --tags` 后按第 6 节命令即可闭环。
4. 工作区干净，本次核对不包含任何未提交内容。