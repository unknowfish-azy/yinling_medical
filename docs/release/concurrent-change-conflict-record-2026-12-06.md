# 并发改动冲突处理记录

| 项目 | 内容 |
| --- | --- |
| 文档编号 | CR-2026-12-06-004 |
| 处理日期 | 2026-12-06 |
| 处理范围 | 工作区并发改动整合（含 CI、评测报告、安全/KMS、P0 基线文档） |
| 处理结论 | **不存在真实冲突**，为多来源并发改动的整合提交 |
| 关联提交 | `98270cf` |
| 仓库 | https://github.com/unknowfish-azy/yinling_medical.git |
| 分支 | `main` |

---

## 一、冲突扫描结果

### 1.1 扫描方式与结论

| 检查项 | 命令/方法 | 结果 |
| --- | --- | --- |
| 未合并文件 | `git ls-files -u` | 无 |
| 冲突标记 | 全库检索 `<<<<<<<` / `=======` / `>>>>>>>` | 无匹配 |
| 合并/变基状态 | 检查 `.git/MERGE_HEAD`、`REBASE_HEAD`、`rebase-merge`、`rebase-apply` | 均不存在 |
| 暂存区冲突 | `git diff --check` | 无空白/冲突异常 |

**结论：当前工作区不存在需要手工解决的文本级冲突或合并冲突。**

### 1.2 实际存在的是"多来源并发改动"

| 来源 | 表现 | 涉及文件 |
| --- | --- | --- |
| 本地未提交修改 | 已跟踪文件被修改未暂存 | `ci.yml`、`docs/evaluation/*`（5 个） |
| 新增未跟踪文件 | 另一路工作产生的新文件 | `security/kms/*`（6 个）、`docs/p0-baseline/*`（9 个）、`docs/security/*`（3 个）、`scripts/*`（4 个）等 |
| 远端仓库状态差异 | `origin` 与 `github` 两个远端进度不一致 | `origin/main=c7d0658`（落后 24 个提交，且 AtomGit 凭据已失效无法拉取），`github/main=98270cf`（与本地一致） |

说明：本地分支领先 `origin/main` 23 个提交，是因为历史推送均发往 `github` 远端，`origin`（AtomGit）未同步；并非合并冲突。

---

## 二、改动来源分类与判定

### 2.1 本地未提交修改（5 个已跟踪文件）

| 文件 | 改动内容 | 判定 |
| --- | --- | --- |
| `.github/workflows/ci.yml` | 新增"校验 P0 功能状态"步骤，调用 `scripts/p0-feature-status.ps1 -Check` | 保留：与新增脚本配套，CI 完整性需要 |
| `docs/evaluation/baseline-report.md` | 刷新生成时间与检索延迟指标（P95 4.0→5.0 ms） | 保留：评测产物自然刷新 |
| `docs/evaluation/baseline-report.json` | 同步数值 | 保留 |
| `docs/evaluation/baseline-report.svg` | 同步图表 | 保留 |
| `docs/evaluation/adversarial-report.json` | 同步对抗性评测结果 | 保留 |

### 2.2 新增未跟踪文件（23 个）

| 分类 | 文件 | 判定 |
| --- | --- | --- |
| 安全/KMS 代码 | `security/kms/SecretProvider`、`KmsSecretProvider`、`KmsSecretProperties`、`KmsSecretConfiguration`、`KmsSecretException` | 保留：新增能力，与既有代码无同名/同职责重复 |
| 安全/KMS 测试 | `KmsSecretProviderTest` | 保留 |
| P0 基线文档 | `docs/p0-baseline/` 下 9 份（清单、状态、差距矩阵、路线图、发布清单、执行报告、2 份 JSON） | 保留：过程文档，无冲突 |
| 安全文档 | `db-least-privilege.md`、`kms-integration-design-2026-12-05.md`、`kms-resource-request-template-2026-12-05.md` | 保留 |
| 架构文档 | `yinling-2.0-implementation-tasks-2026-12-05.md` | 保留 |
| 脚本 | `apply-db-least-privilege.ps1`、`verify-db-privileges.sql`、`db-least-privilege.sql`、`p0-feature-status.ps1` | 保留：与 CI 步骤、最小权限方案配套 |

### 2.3 远端拉取类变更

本轮未产生需要合并的远端新提交（`github/main` 与本地一致）。`origin` 远端落后属历史推送目标差异，非冲突，本次不处理其同步。

---

## 三、冲突处理方案与执行

由于无文本冲突，处理策略为**全量整合 + 依赖配套校验**，而非选择性取舍：

| 序号 | 处理动作 | 说明 |
| --- | --- | --- |
| 1 | 校验 CI 引用一致性 | `ci.yml` 引用的 `scripts/p0-feature-status.ps1` 已随本次提交入库，引用可达 |
| 2 | 校验重复实现 | 全库检索 `Secret/Kms/KeyStore` 命名，仅新增的 5 个 KMS 类，无重复实现 |
| 3 | 安全扫描 | 新增文件未发现私钥、AK/SK、真实密钥串、`.env`、`application-dev` |
| 4 | 依赖配套校验 | 无 `pom.xml`/迁移/配置变更，KMS 代码不引入新依赖或新环境变量 |
| 5 | 全量暂存 | `git add -A`，共 28 个文件 |
| 6 | 提交 | `98270cf` `feat: 新增 KMS 密钥托管接入与数据库最小权限脚本` |
| 7 | 推送 | `7a33cf5..98270cf` 推送至 `github/main`，退出码 0 |
| 8 | 同步校验 | 本地 HEAD 与 `github/main` 均为 `98270cf`，工作区 `CLEAN` |

**未发现需要排除的覆盖性修改**：所有改动分属不同文件与不同职责，无相互覆盖。

---

## 四、验证结果

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| 编译 | `mvn -B test` | 退出码 0，BUILD SUCCESS |
| 测试 | 同上 | 862 用例全绿（失败 0、错误 0、跳过 2） |
| CI 脚本 | `pwsh -NoProfile -File scripts/p0-feature-status.ps1 -Check` | 退出码 0，输出：25 项，BLOCKED 1 / DOCUMENTED 11 / IMPLEMENTED 8 / IN_PROGRESS 3 / PLANNED 2 |
| 语法/逻辑断裂 | 全量测试 + 编译通过 | 无 |
| 同步状态 | `git rev-parse HEAD` vs `github/main` | 一致 |

---

## 五、遗留事项与建议

1. **`origin`（AtomGit）远端落后 24 个提交且凭据失效**：`git fetch origin` 返回 `Authentication failed`，暂无法同步；需先更新 AtomGit 访问令牌，再执行 `git push origin main`。本次未处理，以免误推。
2. **CI 步骤依赖 PowerShell 环境**：`p0-feature-status.ps1` 需在 Windows Runner 或安装 `pwsh` 的环境执行，已在 GitHub Actions 的 `pwsh` 步骤中使用。
3. **评测基线文档会随测试刷新**：`docs/evaluation/*` 在每次 `mvn test` 后可能产生差异，建议约定统一时点生成，减少无意义变更。
4. **KMS 接入尚需真云验证**：当前为代码与单测就绪，未做真实 KMS 凭证联调。
