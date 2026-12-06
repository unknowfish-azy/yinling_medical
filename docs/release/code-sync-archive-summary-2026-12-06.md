# 代码同步与文档归档变更摘要

| 项目 | 内容 |
| --- | --- |
| 文档编号 | SYNC-ARC-2026-12-06-001 |
| 归档时间 | 2026-12-06 10:26（+0800） |
| 代码仓库 | https://github.com/unknowfish-azy/yinling_medical.git |
| 分支 | `main` |
| 同步区间 | `1f3e3a7`（基线）→ `1534d4e`（当前） |
| 提交数量 | 4 |
| 变更规模 | 259 个文件（去重），两次功能提交合计 +10,820 / -4,791 |
| 当前状态 | 本地与远端均为 `1534d4e`，工作区 `CLEAN` |
| 审批人 | `unknownfish <cn18569802632@gmail.com>`（随提交 `Approved-by` 记录） |
| 用途 | 项目版本管理存档 / 干系人同步 |

---

## 一、代码同步信息

### 1.1 时间范围与分支

| 项目 | 值 |
| --- | --- |
| 时间范围 | 2026-12-06 09:41:58 – 10:26:28（+0800） |
| 仓库 | `unknowfish-azy/yinling_medical` |
| 分支 | `main` |
| 基线版本 | `1f3e3a7`（docs: 新增 2026-12-06 服务器检查摘要） |
| 目标版本 | `1534d4e`（feat: 新增隐私授权与隐私政策、优化认证与记录链路） |

### 1.2 提交记录清单

| 提交 ID | 时间 | 说明 | 规模 |
| --- | --- | --- | --- |
| `0e9d3cd` | 09:43:46 | feat: 新增幂等与照护授权、撤销服务及前端无障碍检查 | 129 文件，+3,754 / -4,682 |
| `adf812c` | 09:44:56 | docs: 新增本地与 GitHub/AtomGit 一致性核对报告 | 1 文件，+135 |
| `6ed15ad` | 10:14:40 | docs(release): 归档变更摘要与冲突处理记录 | 6 文件 |
| `1534d4e` | 10:26:28 | feat: 新增隐私授权与隐私政策、优化认证与记录链路 | 130 文件，+7,066 / -109 |

### 1.3 核心变更点

| 功能域 | 变更点 | 提交 |
| --- | --- | --- |
| 操作幂等 | V34 迁移 + `OperationIdempotency` / `DataAccessLog` 实体与 Mapper + `IdempotencyService`，按幂等键去重并留痕 | `0e9d3cd` |
| 照护授权 | V35 迁移 + `CaregiverAuthorization` 实体与 Mapper + `AuthorizationService`，校验绑定与权限 | `0e9d3cd` |
| 撤销服务 | `DoseUndoService` 支持服药/给药撤销与留痕 | `0e9d3cd` |
| 无障碍 | `ylysh-web/scripts/a11y-check.mjs` + `docs/p0-baseline/a11y-report.json` | `0e9d3cd` |
| 隐私授权 | V37 迁移 + `U37` 回滚脚本；`AuthControllerPrivacyTest` | `1534d4e` |
| 隐私政策 | 新增 `PrivacyPolicyView`、`PrivacyConsentDialog`、`PrivacyPolicyContent`、`constants/privacyPolicy.js` 与前端测试 | `1534d4e` |
| 认证与记录链路 | `AuthController`、`RecordController`、`FamilyUser`、`DailyBriefComposer`、`HomeOverviewService` 等调整 | `1534d4e` |
| 前端构建 | `src/main/resources/static/**` 重建（`1534d4e` 删除 8 个旧 CSS、新增 88 个新哈希资源） | `0e9d3cd`、`1534d4e` |
| CI | `.github/workflows/ci.yml` 增加 P0 功能状态校验 | `0e9d3cd` |

---

## 二、文档归档信息

### 2.1 覆盖范围

| 类别 | 内容 |
| --- | --- |
| 变更摘要 | 代码同步、代码推送、OCR 分类器、远程运维脚本 4 份 |
| 过程记录 | 并发改动冲突处理记录 1 份 |
| 归档工作记录 | 文档归档与代码同步工作变更摘要 1 份 |
| 其他入库文档 | 服务器检查摘要、部署报告、压测方案、生产迁移执行/集成报告、一致性核对报告 |

### 2.2 归档文件清单（`docs/release/`）

| 文件 | 归档版本标识 | 说明 |
| --- | --- | --- |
| `code-sync-change-summary-2026-12-06.md` | 2026-12-06 | 幂等/授权/撤销与 a11y 同步摘要 |
| `code-push-change-summary-2026-12-05.md` | 2026-12-05 | 代码推送变更摘要 |
| `ocr-classifier-change-summary-2026-12-05.md` | 2026-12-05 | OCR 分类器变更摘要 |
| `remote-ops-script-change-summary-2026-12-05.md` | 2026-12-05 | 远程运维脚本优化与推送 |
| `concurrent-change-conflict-record-2026-12-06.md` | 2026-12-06 | 并发改动整合记录 |
| `archive-work-summary-2026-12-06.md` | 2026-12-06 | 文档归档与代码同步工作记录 |

### 2.3 存储路径与版本标识

| 项目 | 规则 |
| --- | --- |
| 存储路径 | `docs/release/`（纳入版本管理） |
| 命名规则 | 小写英文短横线 + 日期后缀，与 `docs/` 既有规范一致 |
| 版本标识 | 文件名末位日期为归档版本日期；同主题按日期递进、不覆盖历史 |
| 归档时间节点 | 2026-12-06 10:14（`6ed15ad`）完成首批归档；本摘要随下一批提交入库 |
| 配套变更 | `.gitignore`：`release/` → `/release/`，仅排除根目录便携版产物 |

---

## 三、解决的核心问题与新增能力

| 类型 | 内容 |
| --- | --- |
| 问题修复 | 重复提交导致重复执行（V34 幂等去重）；无授权操作老人数据（V35 授权校验）；前端无障碍缺陷（a11y 检查）；前端构建产物与源码不一致（重建并替换） |
| 新增功能 | 隐私授权（V37）与隐私政策页面/授权弹窗；剂量撤销服务；OCR 结构化识别（前序批次）；操作幂等审计留痕 |
| 优化项 | 6 个控制器接入幂等与授权；CI 增加 P0 校验；变更摘要统一归档与命名规范 |
| 工程规范 | `docs/release/` 纳入版本管理；提交携带 `Approved-by` 审批人信息 |

---

## 四、协作方、操作节点与验证结果

### 4.1 协作方与操作节点

| 节点 | 时间 | 执行人/角色 | 操作 |
| --- | --- | --- | --- |
| 服务器采集 | 09:38–09:41 | 运维/开发（paramiko，`.deploy/id_ed25519`） | 40 项检查，产出服务器摘要 |
| 代码同步 | 09:43 | `unknownfish` | 提交并推送 `0e9d3cd` |
| 一致性核对 | 09:44 | `unknownfish` | 提交 `adf812c`（GitHub/AtomGit 核对） |
| 文档归档 | 10:14 | `unknownfish` | 归档 5 份摘要，修正 `.gitignore`，提交 `6ed15ad` |
| 隐私授权提交 | 10:26 | `unknownfish`（审批人：本人） | 提交并推送 `1534d4e` |

### 4.2 验证结果

| 验证项 | 结果 |
| --- | --- |
| 敏感信息扫描 | 两批提交前均执行，未发现私钥/AK/SK/硬编码口令 |
| 大文件检查 | 变更文件均 < 2 MB |
| 编译测试 | `mvn -B test` 退出码 0（`0e9d3cd`、`1534d4e` 两批） |
| 评测门禁 | `failedGates = 0`，verdict = 全部达标 |
| 检索评测 | 60 用例，Hit@1/3/5 = 100%，MRR = 1.0，P95 = 5.86 ms |
| 工具选择 | 190 用例，通过率 100%，禁用工具违规 0 |
| 任务完成 | 20/20，完成率 100% |
| 事实一致性 | 24 用例，通过率 100%，漏判率 0 |
| 推送 | `1f3e3a7..0e9d3cd`、`adf812c..6ed15ad`、`6ed15ad..1534d4e` 均退出码 0，无冲突 |
| 一致性校验 | 本地 HEAD = 远端 `github/main` = `1534d4e`；工作区 `CLEAN` |

---

## 五、后续待跟进事项

| 优先级 | 事项 | 说明 |
| --- | --- | --- |
| P1 | 本摘要提交入库 | 当前为未跟踪文件，需提交并推送（含 `Approved-by`） |
| P1 | 数据库迁移执行 | V34/V35/V37 需在目标环境按序执行（Flyway 自动），并保留回滚脚本 |
| P1 | 部署顺序 | 先迁移、后发布前端静态产物；回滚顺序相反 |
| P2 | AtomGit 凭据 | `origin/main` 落后 24 个提交，需更新访问令牌后同步 |
| P2 | 服务器高危项 | CentOS 7 EOL，见 `docs/release/server-inspection-summary-2026-12-06.md` |
| P2 | 评测报告漂移 | `docs/evaluation/*` 由测试自动刷新，每次 `mvn test` 可能产生改动 |
| P3 | 文档索引 | 建议在 `docs/release/README.md` 建立归档索引 |

### 注意事项

1. 生产环境执行 V34/V35/V37 前，先在预发环境验证幂等键与授权校验行为。
2. 前端静态产物须与 `index.html` 同时发布，避免哈希资源 404。
3. CI 新增 P0 校验失败会阻断流水线，需保持 `P0-CHECKLIST.md` 与实现同步。
4. 本摘要不含书面审批文件，审批信息以提交 `Approved-by` 记录为准。
