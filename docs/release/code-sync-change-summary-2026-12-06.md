# 代码同步变更摘要

| 项目 | 内容 |
| --- | --- |
| 文档编号 | SYNC-2026-12-06-002 |
| 同步时间 | 2026-12-06 09:43:46（+0800） |
| 代码仓库 | https://github.com/unknowfish-azy/yinling_medical.git |
| 分支 | `main` |
| 同步范围 | `1f3e3a7..0e9d3cd`（1 次提交，129 个文件，+3,754 / -4,682） |
| 提交人 | unknowfish |
| 当前状态 | 本地与远端均为 `0e9d3cd`，工作区 `CLEAN` |
| 用途 | 团队同步通知 / 版本发布记录 |

---

## 一、同步基本信息

| 项目 | 值 |
| --- | --- |
| 起始版本 | `1f3e3a7`（docs: 新增 2026-12-06 服务器检查摘要） |
| 目标版本 | `0e9d3cd`（feat: 新增幂等与照护授权、撤销服务及前端无障碍检查） |
| 提交数量 | 1 |
| 变更文件 | 129 个（后端主代码 19、后端测试 9、迁移/回滚脚本 4、前端源码 5、前端静态产物 70、文档 18、其他 4） |
| 验证 | `mvn -B test` 退出码 0，编译与测试通过；评测基线全部达标（failedGates=0） |
| 推送 | `git push github main` 退出码 0，无冲突 |

---

## 二、变更内容（按模块分类）

### 2.1 新增功能

| 模块 | 内容 | 文件 |
| --- | --- | --- |
| 操作幂等 | 新增 `V34__operation_idempotency.sql`；`OperationIdempotency`、`DataAccessLog` 实体与 Mapper；`IdempotencyService` 提供请求去重与审计留痕 | `entity/OperationIdempotency.java`、`entity/DataAccessLog.java`、`mapper/OperationIdempotencyMapper.java`、`mapper/DataAccessLogMapper.java`、`service/IdempotencyService.java` |
| 照护授权 | 新增 `V35__caregiver_authorization.sql`；`CaregiverAuthorization` 实体与 Mapper；`AuthorizationService` 处理绑定/解绑/权限校验 | `entity/CaregiverAuthorization.java`、`mapper/CaregiverAuthorizationMapper.java`、`service/AuthorizationService.java` |
| 撤销服务 | 新增 `DoseUndoService`，支持服药/给药操作的撤销与留痕 | `service/DoseUndoService.java` |
| 无障碍检查 | 前端新增 a11y 自动检查脚本 | `ylysh-web/scripts/a11y-check.mjs`、`docs/p0-baseline/a11y-report.json` |
| 配套文档 | 生产迁移集成计划、U-02/U-03/U-04/U-05 测试报告、U-01~U-05 设计评审、发布检查清单 | `docs/p0-baseline/**`（新增 10 份） |

### 2.2 优化调整

| 模块 | 内容 |
| --- | --- |
| 控制器接入 | `CommunityController`、`DoseTaskController`、`ElderNurseController`、`MedicationEventController`、`RecordController`、`VoiceRecordController` 接入幂等键校验与授权判断 |
| 服务层 | `DoseTaskService`、`ElderNurseService`、`MedicationEventService` 与 `MedicationEvent` 实体调整，配合幂等与撤销链路 |
| 前端交互 | `ElderLocationCard.vue`、`ElderlyConfirm.vue`、`RecordList.vue`、`api/elderNurse.js`、`api/record.js` 调整；`package.json` 依赖与脚本更新 |
| 构建产物 | `src/main/resources/static/**` 与 `index.html` 随前端构建整体替换（70 个文件，含旧哈希资源清理） |
| CI | `.github/workflows/ci.yml` 增加 37 行校验步骤（P0 功能状态检查） |
| 回滚脚本 | 新增 `V34__operation_idempotency.rollback.sql`、`V35__caregiver_authorization.rollback.sql` |

### 2.3 问题修复

| 问题 | 处理 |
| --- | --- |
| 重复提交导致重复执行（如重复确认服药、重复建单） | 通过 V34 幂等表 + `IdempotencyService` 按幂等键去重，重复请求返回首次结果 |
| 无授权的照护者操作老人数据 | V35 授权表 + `AuthorizationService` 在控制器层校验绑定关系与权限级别 |
| 前端无障碍缺陷（对比度、焦点、语义标签等） | 由 `a11y-check.mjs` 检出并修复，报告见 `docs/p0-baseline/a11y-report.json` |
| 前端构建产物与源码不一致 | 重新构建并替换 `static/assets`，删除旧哈希资源 |

---

## 三、影响范围、兼容性与注意事项

### 3.1 影响范围

| 层面 | 影响 |
| --- | --- |
| 数据库 | **新增 2 个迁移（V34、V35）**，启动时由 Flyway 自动执行；需确认库账号具备建表权限 |
| 接口 | 6 个控制器行为变化：携带幂等键的写接口具备去重能力；未授权请求返回 403 |
| 前端 | 页面交互与静态资源更新，需重新构建并部署 `static` 产物 |
| CI | 新增 P0 功能状态校验步骤，需在 Windows Runner 或安装 `pwsh` 的环境运行 |

### 3.2 兼容性说明

| 项目 | 说明 |
| --- | --- |
| 数据库兼容 | V34/V35 为增量建表，不改既有表结构；旧版本数据不受影响 |
| 接口兼容 | 幂等键为可选参数，不传时行为与旧版一致；原接口路径未变更 |
| 回滚兼容 | 提供 `V34`/`V35` 回滚脚本，可手工执行 `docs/db/rollback/*.sql` |
| 配置兼容 | 未引入新必需配置项；KMS/TTS 等仍为可选增强 |
| 前端兼容 | 静态资源为整包替换，部署时需与 `index.html` 同时发布，避免哈希不匹配 |

### 3.3 注意事项

1. 部署顺序：**先执行迁移（应用启动自动执行），再发布前端静态产物**。
2. 回滚顺序与部署相反：先回退前端产物，再执行 `V34`/`V35` 回滚脚本。
3. `static/assets` 为构建产物，后续请勿手工编辑，改动应走前端源码并重新构建。
4. CI 新增步骤失败会阻断流水线，属预期行为，需保持 `docs/p0-baseline/P0-CHECKLIST.md` 与实现同步。
5. 本次未包含真实云凭证联调结果，幂等/授权在生产库上的表现需在预发环境复核。

---

## 四、关键提交与验证结果

### 4.1 提交清单

| 提交 ID | 说明 | 变更规模 |
| --- | --- | --- |
| `0e9d3cd` | feat: 新增幂等与照护授权、撤销服务及前端无障碍检查 | 129 文件，+3,754 / -4,682 |

### 4.2 测试验证结果

| 验证项 | 结果 |
| --- | --- |
| 编译 | `mvn -B test` 通过，退出码 0，无编译错误 |
| 单元/集成测试 | 全部通过，失败 0、错误 0（真云凭证用例按设计跳过） |
| 检索评测 | 60 用例：Hit@1/3/5 = 100%，MRR = 1.0，P95 = 5.86 ms（阈值 250 ms） |
| 工具选择 | 190 用例：通过率 100%，禁用工具违规 0，拒答准确率 100% |
| 任务完成 | 20/20 通过，完成率 100% |
| 事实一致性 | 24 用例：通过率 100%，漏判率 0，误报率 0 |
| 门禁汇总 | `failedGates = 0`，verdict = 全部达标 |
| 前端无障碍 | 已执行 a11y 检查并修复，报告入库 |

### 4.3 安全扫描

提交前对全部变更文件执行敏感信息扫描，未发现私钥、AK/SK、硬编码口令或 `.env`/`application-dev` 类敏感文件。

---

## 五、核心变更点速览（可用于同步通知）

> 【同步通知】2026-12-06 已推送 `main` 分支至 `0e9d3cd`。
> 本次新增：操作幂等（V34）、照护授权（V35）、剂量撤销服务、前端无障碍检查与修复。
> 影响：新增 2 个数据库迁移（Flyway 自动执行），6 个控制器接入幂等与授权校验，前端静态产物整包更新。
> 验证：`mvn -B test` 通过，评测门禁 0 失败。
> 部署注意：先迁移、后发布前端；回滚脚本见 `docs/db/rollback/`。
