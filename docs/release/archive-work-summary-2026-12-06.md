# 文档归档与代码同步工作变更摘要

| 项目 | 内容 |
| --- | --- |
| 文档编号 | ARC-2026-12-06-001 |
| 归档时间 | 2026-12-06 10:14（+0800） |
| 代码仓库 | https://github.com/unknowfish-azy/yinling_medical.git |
| 分支 | `main` |
| 版本区间 | `1f3e3a7`（基线）→ `6ed15ad`（当前） |
| 执行人 | git 身份 `unknownfish`（项目维护人）；操作通过 paramiko 远程采集 + 本地 git 完成 |
| 审批状态 | 待团队负责人确认（本摘要未包含书面审批记录） |
| 用途 | 项目变更记录存档 / 团队同步告知 |

---

## 一、操作范围与版本标识

| 操作 | 起始版本 | 目标版本 | 说明 |
| --- | --- | --- | --- |
| 代码同步（功能变更） | `1f3e3a7` | `0e9d3cd` | 129 个文件，+3,754 / -4,682 |
| 一致性核对记录 | — | `adf812c` | 新增本地与 GitHub/AtomGit 核对报告 |
| 文档归档 | `adf812c` | `6ed15ad` | 新增 `docs/release/` 并归档 5 份摘要 |

相关前序提交（同批次工作，非本次归档范围）：

| 提交 | 时间 | 说明 |
| --- | --- | --- |
| `8f1701c` | 2026-12-06 09:03 | feat: M-02 OCR 字段确认与药品标准化 |
| `8c94bd6` | 2026-12-06 09:10 | fix: OCR 已确认字段空值重复提交保持幂等 |
| `1f3e3a7` | 2026-12-06 09:41 | docs: 新增 2026-12-06 服务器检查摘要 |

---

## 二、文档归档清单

### 2.1 归档内容

| 序号 | 归档文件名 | 来源（原仓库外文件） | 大小/行数 |
| --- | --- | --- | --- |
| 1 | `docs/release/code-sync-change-summary-2026-12-06.md` | 代码同步变更摘要-2026-12-06.md | 约 120 行 |
| 2 | `docs/release/code-push-change-summary-2026-12-05.md` | 代码推送变更摘要-2026-12-05.md | 约 110 行 |
| 3 | `docs/release/ocr-classifier-change-summary-2026-12-05.md` | 代码推送变更摘要-OCR分类器-2026-12-05.md | 约 90 行 |
| 4 | `docs/release/remote-ops-script-change-summary-2026-12-05.md` | 远程运维脚本优化与代码推送变更摘要-2026-12-05.md | 约 190 行 |
| 5 | `docs/release/concurrent-change-conflict-record-2026-12-06.md` | 并发改动冲突处理记录-2026-12-06.md | 约 100 行 |

### 2.2 存储位置与命名规则

| 项目 | 规则 |
| --- | --- |
| 存储位置 | `docs/release/`（仓库内，纳入版本管理） |
| 命名规则 | 小写英文短横线 + 日期后缀，与 `docs/` 现有文档一致（如 `docs/release/production-sync-report-2026-12-05.md`） |
| 版本号规则 | 文件名末位日期即版本日期；同主题多版本按日期递进，不覆盖历史文件 |
| 归档时间节点 | 2026-12-06 10:14 完成归档并提交 `6ed15ad` |

### 2.3 归档方式变更

| 项目 | 变更前 | 变更后 |
| --- | --- | --- |
| `.gitignore` | `release/`（匹配任意层级，导致 `docs/release/` 被忽略） | `/release/`（仅排除根目录便携版产物） |
| 提交 | 新增 `.gitignore` 修改 + 5 个文档 | `6ed15ad`，6 个文件 |

---

## 三、代码同步变更明细

### 3.1 总览

| 类别 | 数量 | 说明 |
| --- | --- | --- |
| 新增文件（A） | 30 | 含实体 3、Mapper 3、服务 3、迁移 2、回滚 2、测试 4、前端脚本 1、文档 12 |
| 修改文件（M） | 30 | 含控制器 6、服务 3、实体 1、测试 5、前端 7、文档 6、CI 1、`index.html` 1 |
| 删除文件（D） | 69 | 全部为 `src/main/resources/static/assets/` 下旧哈希构建产物 |
| 合计 | 129 | +3,754 / -4,682 |

### 3.2 新增文件清单（30）

```
docs/p0-baseline/PRODUCTION-MIGRATION-INTEGRATION-PLAN.md
docs/p0-baseline/a11y-report.json
docs/p0-baseline/reports/RELEASE-CHECKLIST.md
docs/p0-baseline/reports/U-02-TEST-REPORT.md
docs/p0-baseline/reports/U-03-U-04-TEST-REPORT.md
docs/p0-baseline/reports/U-05-TEST-REPORT.md
docs/p0-baseline/reviews/README.md
docs/p0-baseline/reviews/U-01-design-review.md
docs/p0-baseline/reviews/U-02-design-review.md
docs/p0-baseline/reviews/U-03-design-review.md
docs/p0-baseline/reviews/U-04-design-review.md
docs/p0-baseline/reviews/U-05-design-review.md
src/main/java/com/example/ylysh/entity/CaregiverAuthorization.java
src/main/java/com/example/ylysh/entity/DataAccessLog.java
src/main/java/com/example/ylysh/entity/OperationIdempotency.java
src/main/java/com/example/ylysh/mapper/CaregiverAuthorizationMapper.java
src/main/java/com/example/ylysh/mapper/DataAccessLogMapper.java
src/main/java/com/example/ylysh/mapper/OperationIdempotencyMapper.java
src/main/java/com/example/ylysh/service/AuthorizationService.java
src/main/java/com/example/ylysh/service/DoseUndoService.java
src/main/java/com/example/ylysh/service/IdempotencyService.java
src/main/resources/db/migration/V34__operation_idempotency.sql
src/main/resources/db/migration/V35__caregiver_authorization.sql
src/main/resources/db/rollback/V34__operation_idempotency.rollback.sql
src/main/resources/db/rollback/V35__caregiver_authorization.rollback.sql
src/test/java/com/example/ylysh/controller/VoiceRecordControllerIdempotencyTest.java
src/test/java/com/example/ylysh/service/AuthorizationServiceTest.java
src/test/java/com/example/ylysh/service/DoseUndoServiceTest.java
src/test/java/com/example/ylysh/service/IdempotencyServiceTest.java
ylysh-web/scripts/a11y-check.mjs
```

关键变更说明：
- **操作幂等**：V34 迁移 + `OperationIdempotency` 实体/Mapper + `IdempotencyService`，按幂等键去重并写 `DataAccessLog` 审计。
- **照护授权**：V35 迁移 + `CaregiverAuthorization` 实体/Mapper + `AuthorizationService`，校验绑定关系与权限级别。
- **撤销服务**：`DoseUndoService` 支持服药/给药撤销与留痕。
- **无障碍**：`ylysh-web/scripts/a11y-check.mjs` + `a11y-report.json`。

### 3.3 修改文件清单（30）

```
.github/workflows/ci.yml
docs/evaluation/adversarial-report.json
docs/evaluation/baseline-report.json
docs/evaluation/baseline-report.md
docs/evaluation/baseline-report.svg
docs/p0-baseline/P0-CHECKLIST.md
docs/p0-baseline/P0-GAP-MATRIX.md
src/main/java/com/example/ylysh/controller/CommunityController.java
src/main/java/com/example/ylysh/controller/DoseTaskController.java
src/main/java/com/example/ylysh/controller/ElderNurseController.java
src/main/java/com/example/ylysh/controller/MedicationEventController.java
src/main/java/com/example/ylysh/controller/RecordController.java
src/main/java/com/example/ylysh/controller/VoiceRecordController.java
src/main/java/com/example/ylysh/entity/MedicationEvent.java
src/main/java/com/example/ylysh/service/DoseTaskService.java
src/main/java/com/example/ylysh/service/ElderNurseService.java
src/main/java/com/example/ylysh/service/MedicationEventService.java
src/main/resources/static/index.html
src/test/java/com/example/ylysh/controller/CommunityControllerTest.java
src/test/java/com/example/ylysh/controller/DoseTaskControllerPermissionTest.java
src/test/java/com/example/ylysh/controller/MedicationEventControllerTest.java
src/test/java/com/example/ylysh/controller/RecordControllerTest.java
src/test/java/com/example/ylysh/migration/FlywayMigrationTest.java
ylysh-web/package-lock.json
ylysh-web/package.json
ylysh-web/src/api/elderNurse.js
ylysh-web/src/api/record.js
ylysh-web/src/components/ElderLocationCard.vue
ylysh-web/src/views/ElderlyConfirm.vue
ylysh-web/src/views/RecordList.vue
```

关键变更说明：
- 6 个控制器接入幂等键校验与授权判断；未授权请求返回 403。
- `DoseTaskService`、`ElderNurseService`、`MedicationEventService`、`MedicationEvent` 配合幂等与撤销链路调整。
- 前端 3 个组件/页面与 2 个 API 模块适配；`package.json` 依赖与脚本更新。
- CI 新增 37 行 P0 功能状态校验。

### 3.4 删除文件清单（69）

全部位于 `src/main/resources/static/assets/`，为前端重新构建后失效的旧哈希资源（文件名格式 `<模块>-<hash>.js|css`），包括 `AdminConsole`、`AdminLoginView`、`AdminTrendChart`、`AgentAssistant`、`AgentAvatar`、`AgentGraphMini`、`AiRobot`、`AlertBoard`、`AuditLog`、`AuthShell`、`Avatar3D`、`BigScreen`、`CaregiverSupport`、`CaseArchivePanel`、`CloudCenter`、`CommunityCare`、`CommunityLoginView`、`CommunityWorkbench`、`Dashboard`、`DepthCenter`、`DeviceSimulator`、`DrugLibrary`、`EdaTaskCenter`、`EffectCenter`、`ElderBind-B`、`ElderLoginView`、`ElderlyConfirm`（js/css）、`EmergencyBoard`、`FamilyCare`、`FamilyReminder`、`HealthTrack`、`HomeIndex-B`、`KnowledgeGraph`、`KnowledgeQuiz`、`KnowledgeReview`、`LocationTrajectory`、`LoginView`、`MedicalCaseArchive`、`MedicalReport`、`MedicationSafety`、`ModelCenter`、`NotifySettings`、`PlanManage`、`RecordList`（js/css）、`RehearsalPractice`、`TrajectoryMap`、`TravelPack`、`WeeklyReport`、`admin`、`agent`、`auth`、`care`、`caseDoc`、`community`、`elderNurse`、`element-plus`、`familyExt`、`home`、`index`（js/css）、`kg`、`location`、`markdown`、`report`、`risk`、`statistics`、`useSpeech` 共 69 个。

---

## 四、执行流程与验证结果

### 4.1 执行流程

| 步骤 | 操作 | 命令/方式 | 结果 |
| --- | --- | --- | --- |
| 1 | 全量状态扫描 | `git status --porcelain --untracked-files=all` | 99 修改 + 30 新增 |
| 2 | 敏感信息扫描 | 正则匹配私钥/AK/SK/口令 | 未发现 |
| 3 | 大文件检查 | 变更文件 >2 MB 筛查 | 无 |
| 4 | 测试验证 | `mvn -B test` | 退出码 0，编译与测试通过 |
| 5 | 暂存 | `git add -A` | 129 个文件 |
| 6 | 提交 | `git commit` | `0e9d3cd` |
| 7 | 文档归档 | 移动并重命名 5 份摘要至 `docs/release/` | 5 个文件 |
| 8 | 修正忽略规则 | `.gitignore`：`release/` → `/release/` | 1 个文件 |
| 9 | 提交 | `git commit` | `6ed15ad` |
| 10 | 推送 | `git push github main` | 退出码 0 |
| 11 | 远端校验 | `git fetch` + `git ls-tree` | 通过 |

### 4.2 验证结果

| 验证项 | 结果 |
| --- | --- |
| 编译与测试 | `mvn -B test` 退出码 0，无编译错误 |
| 评测门禁 | `failedGates = 0`，verdict = 全部达标 |
| 检索评测 | 60 用例，Hit@1/3/5 = 100%，MRR = 1.0，P95 = 5.86 ms |
| 工具选择 | 190 用例，通过率 100%，禁用工具违规 0 |
| 任务完成 | 20/20，完成率 100% |
| 事实一致性 | 24 用例，通过率 100%，漏判率 0 |
| 推送结果 | `1f3e3a7..0e9d3cd`、`adf812c..6ed15ad` 均退出码 0，无冲突 |

### 4.3 一致性校验结论

| 校验项 | 结果 |
| --- | --- |
| 本地 HEAD | `6ed15ad` |
| 远端 `github/main` | `6ed15ad` |
| 领先/落后 | 0 / 0 |
| `docs/release/` 远端文件 | 5 个，与本地一致 |
| 工作区状态 | 提交后 `CLEAN`（其余进行中的代码改动不属本次范围） |

---

## 五、历史问题、遗留事项与维护建议

### 5.1 本次解决的历史问题

| 问题 | 解决方式 |
| --- | --- |
| `docs/release/` 被 `.gitignore` 的 `release/` 规则误忽略，文档无法入库 | 规则改为 `/release/`，仅排除根目录产物 |
| 变更摘要散落在仓库外，无版本追溯 | 统一归档至 `docs/release/` 并按规范命名 |
| 重复提交导致重复执行（重复确认、重复建单） | V34 幂等表 + `IdempotencyService` 去重 |
| 无授权人员可操作老人数据 | V35 授权表 + `AuthorizationService` 校验 |
| 前端无障碍缺陷无检查手段 | 新增 a11y 检查脚本与报告 |

### 5.2 遗留注意事项

1. 工作区仍有其他进行中的代码改动（控制器、前端页面等），未纳入本批提交，需另行确认后再入库。
2. `docs/evaluation/*` 与部分评测报告由测试流程自动刷新，每次 `mvn test` 可能产生新改动。
3. AtomGit 远端凭据失效，`origin/main` 落后 24 个提交，需更新令牌后才能同步。
4. 服务器侧存在高危项（CentOS 7 EOL），见 `docs/release/server-inspection-summary-2026-12-06.md`，与本次代码同步无关但需跟进。

### 5.3 后续维护建议

| 优先级 | 建议 |
| --- | --- |
| P1 | 后续变更摘要统一产出到 `docs/release/`，命名沿用「主题-日期」规则 |
| P1 | 提交前固定执行敏感扫描与大文件检查，避免误提交 |
| P2 | 每次 `mvn test` 后检查 `docs/evaluation` 是否产生预期外改动 |
| P2 | 更新 AtomGit 访问令牌并同步 `origin/main`，保持双远端一致 |
| P3 | 为文档归档建立索引（如 `docs/release/README.md`），便于检索 |

---

## 六、执行人员、完成时间与审批确认

| 项目 | 内容 |
| --- | --- |
| 执行人 | git 身份 `unknownfish`（项目维护人）；远程采集使用 `.deploy/id_ed25519` |
| 操作时间 | 2026-12-06 09:41–10:14（+0800） |
| 完成时间 | 2026-12-06 10:14:40（提交 `6ed15ad`） |
| 审批确认 | 待团队负责人确认；本摘要未附书面审批记录 |
| 可追溯标识 | 提交 `0e9d3cd`、`adf812c`、`6ed15ad`；文档 `ARC-2026-12-06-001` |
