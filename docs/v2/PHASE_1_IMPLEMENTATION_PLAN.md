# Phase 1 实施计划：双空间前端体验

> 依据：`docs/v2/audit/*.md`（A–I 九维审计，基线 `main` @ `26949f7`）
> 既有输入：`docs/v2/phase-1-pr-plan.md`、`docs/v2/guardian-ui-inventory.md`、`docs/v2/elder-coupling-inventory.md`
> 本计划为**待批准**文档；未经明确批准不得进入实施

## 1. 总则

### 1.1 目标

实现「成人管理空间」与「被守护者数字守护空间」的双空间体验，在不破坏现有长者业务的前提下，为多人群（长者/儿童/青少年/认知支持）预留**前端抽象层**。

### 1.2 硬边界（本阶段不做）

- 不新建后端表、不写 Flyway 迁移（`care_subject` 等属 Phase 2）。
- 不改 `AuthorizationService`、`AuthInterceptor`、SOS/设备鉴权（属独立专项，见 `audit/sos-device-security.md`）。
- 不改 `GuardianSpace.vue` 的**业务行为**（用药确认、SOS、语音问答语义必须等价）。
- 不在前端模拟后端权限；不新增模拟数据冒充真实设备数据。
- 不把 Agent、数字孪生、3D 开发混入本阶段。
- 不提交数据库重构 + 前端重写 + Agent 改造的混合提交。

### 1.3 基线

- 审计开始时 HEAD `26949f7`；审计期间仓库有外部文档提交推进至 `04e8c3e`（`docs(v2): 新增 Phase 0 审计与 Flyway 版本核验报告`），**无业务代码变更**，审计结论仍适用于该基线。
- 后端：`mvn -B test` → 964 通过 / 2 跳过 / 0 失败（实测）。
- 前端：`npx vitest run` → 36 文件 / 446 用例，实测 1 例偶发超时（复跑 11/11 通过）。
- 工作区状态：`docs/evaluation/*` 有未提交改动（外部进程产生，非本阶段）；`docs/v2/audit/`、`docs/v2/PHASE_1_IMPLEMENTATION_PLAN.md` 为本阶段新增；`ylysh-web/tests/guardian-mocks.test.js` 已不在未提交列表。

### 1.4 交付顺序与依赖

```
P1-1 主体抽象层 ──► P1-2 GuardianSpace 适配 ──► P1-5 双空间导航/状态组件 ──► 阶段门禁
                  └► P1-3 模式服务端化准备（依赖 P1-1，可与 P1-2 并行）
P1-4 路由 meta 演进（依赖 P1-1，低风险可先做）
P1-6 质量加固（贯穿，最后收口）
```

---

## 2. 任务清单

### P1-1 前端主体抽象层（低风险）

| 项 | 内容 |
| --- | --- |
| 任务目标 | 引入 `careSubjectId` 抽象，屏蔽「当前被守护者」的单一 elder 假设 |
| 优先级 | P0（Phase 1 前置） |
| 依赖 | 无 |
| 新增文件 | `ylysh-web/src/stores/careSubject.js`、`ylysh-web/src/composables/useCareSubject.js`、`ylysh-web/tests/care-subject.test.js` |
| 修改文件 | `ylysh-web/src/composables/useCareContext.js`（约 L144）、`ylysh-web/src/api/request.js`（补 `/api/evidence/` 老人 token 分支，约 L7-14） |
| 修改内容 | `careSubject.js` 暴露 `subjectType`（默认 `'elder'`）、`subjectId`、`subjectLabel`；`useCareSubject()` 组合 `useCareContext()`，当 `subjectType==='elder'` 时 `subjectId` 必须与旧 `activeElderId` **完全一致**（含空值语义）；`request.js` 增加 `resolveToken(url)` 纯函数并补 `/api/evidence/` 分支 |
| API 影响 | 无新增接口；仅修正请求头分流 |
| 数据库影响 | 无 |
| 权限影响 | 无（不改变任何鉴权行为） |
| 测试方案 | 纯函数单测：`resolveToken` 各前缀 × 各角色；`useCareSubject` 默认 elder 映射等价性；回归 `tests/care-modes.test.js`、`guardian-space.test.js` |
| 验收标准 | ①新增测试全绿；②`npx vitest run` 无新增失败；③`subjectId` 与旧 `activeElderId` 取值一致率 100%（用例断言） |
| 回滚方案 | 单提交回滚；新增文件删除、`useCareContext.js`/`request.js` 还原即可（改动为叠加式，无数据迁移） |

### P1-2 GuardianSpace 适配（中风险）

| 项 | 内容 |
| --- | --- |
| 任务目标 | `GuardianSpace.vue` 由直接读 `activeElderId` 改为读 `useCareSubject()`，保持业务行为不变 |
| 优先级 | P0 |
| 依赖 | P1-1 |
| 修改文件 | `ylysh-web/src/views/GuardianSpace.vue`（约 :23-26/31-39/127/184/221/259/308/241/325）、`ylysh-web/tests/guardian-space.test.js` |
| 修改内容 | 用 `careSubjectId` 替换 `activeElderId` 的读取点；`triggerSos`/用药确认/语音问答调用参数不变；三键（播报/文字/对比）行为与文案不变 |
| API 影响 | 无（请求参数语义不变） |
| 数据库影响 | 无 |
| 权限影响 | 无 |
| 测试方案 | 既有 35 项 `guardian-space.test.js` 用例必须全绿；新增「主体切换后请求参数正确」用例；`offline-sos.test.js` 回归 |
| 验收标准 | ①`guardian-space.test.js` 全绿；②SOS/用药确认/语音问答三入口行为等价（用例覆盖）；③无未定义接口调用 |
| 回滚方案 | 单提交回滚；替换为可逆的读取层改造 |

### P1-3 模式服务端化准备（中风险）

| 项 | 内容 |
| --- | --- |
| 任务目标 | 为 Phase 2 的 `care_subject_mode` 预留前端读取通道，当前以服务端未就绪时**降级到 localStorage**，不改变现有行为 |
| 优先级 | P1 |
| 依赖 | P1-1（可并行） |
| 新增文件 | `ylysh-web/src/api/careMode.js`、`ylysh-web/tests/care-mode-api.test.js` |
| 修改文件 | `ylysh-web/src/config/careModes.js`（`readCareMode`/`saveCareMode`）、`ylysh-web/src/views/GuardianModeSettings.vue`（约 :11/14/16/23/37） |
| 修改内容 | `readCareMode` 优先尝试服务端 GET（未就绪/404 时回落 localStorage）；`saveCareMode` 本地写入不变，服务端就绪后再双写；**不新增后端端点** |
| API 影响 | 无新增后端接口；前端预留可选 GET（若后端未提供则降级） |
| 数据库影响 | 无 |
| 权限影响 | 无 |
| 测试方案 | 单测：服务端可用/不可用两种分支下模式读写结果一致；`care-modes.test.js`、`guardian-mode-settings.test.js` 回归 |
| 验收标准 | 无服务端时行为与现状**逐字节一致**（用例断言）；有服务端时读取优先级正确 |
| 回滚方案 | 单提交回滚；降级分支保证无破坏 |

### P1-4 路由 meta 演进（低风险）

| 项 | 内容 |
| --- | --- |
| 任务目标 | 统一角色枚举，`requiresElder` 演进为 `requiresSubject` 并保留旧值兼容 |
| 优先级 | P2（可先做） |
| 依赖 | P1-1 |
| 修改文件 | `ylysh-web/src/router/index.js`（约 :274-284/307-346）、路由相关测试 |
| 修改内容 | 定义 `ROLE` 枚举；`meta.requiresSubject` 与 `requiresElder` 同时存在且语义一致；守卫读取统一枚举 |
| API 影响 | 无 |
| 数据库影响 | 无 |
| 权限影响 | 无（仅前端展示层路由标记；**不得**据此认为后端放行） |
| 测试方案 | 路由用例：各角色访问各路由的允许/拒绝矩阵；`/admin`、`/model`、`/cloud`、`/device` 仍要求 admin |
| 验收标准 | 既有路由行为不变；新增枚举有单测 |
| 回滚方案 | 单提交回滚 |

### P1-5 双空间导航与状态组件（中风险）

| 项 | 内容 |
| --- | --- |
| 任务目标 | 成人管理空间与被守护者空间导航分离；补统一 `Empty`/`Loading` 状态，改善加载/错误/空态与无障碍 |
| 优先级 | P1 |
| 依赖 | P1-2 |
| 新增文件 | `ylysh-web/src/components/StateBlock.vue`（Loading/Empty/Error 三态）、`ylysh-web/tests/state-block.test.js` |
| 修改文件 | `ylysh-web/src/App.vue`（导航区）、`ylysh-web/src/views/GuardianSpace.vue`（状态展示）、`ylysh-web/src/views/GuardianModeSettings.vue`（加载/错误态） |
| 修改内容 | 导航按空间分组；列表/卡片接入 `StateBlock`；**禁止**新增模拟数据；未接入设备时显式「未接入设备·不推断未采集数据」 |
| API 影响 | 无 |
| 数据库影响 | 无 |
| 权限影响 | 无 |
| 测试方案 | `StateBlock` 单测；`guardian-space.test.js` 状态文案回归；`npm run a11y:check` |
| 验收标准 | 三态文案与既有承诺一致；a11y 门禁通过；无新增 mock 数据 |
| 回滚方案 | 单提交回滚（组件为新增，页面改为可逆替换） |

### P1-6 质量加固与遗留收口（低风险）

| 项 | 内容 |
| --- | --- |
| 任务目标 | 处理审计发现的测试基线遗留，稳定 CI |
| 优先级 | P1 |
| 依赖 | 无（最后收口） |
| 修改文件 | `ylysh-web/vitest.config.js` 或 `tests/setup`（`testTimeout`/防抖）、`ylysh-web/tests/guardian-mocks.test.js`（确认并提交或还原）、必要时 `docs/agent-evaluation/optimization-plan-2026-12-05.md:574`（修正 300 题路径） |
| 修改内容 | 将偶发超时用例改为确定性等待或提高超时；`guardian-mocks.test.js` 改动需先确认归属再决定提交/还原；修正文档与实物不一致 |
| API 影响 | 无 |
| 数据库影响 | 无 |
| 权限影响 | 无 |
| 测试方案 | `npx vitest run` 连续 2 次全绿；`npm run build` |
| 验收标准 | 无偶发失败；工作区干净（除计划内文件） |
| 回滚方案 | 单提交回滚 |

---

## 3. 阶段门禁（Phase 1 完成定义）

全部满足方可提交验收：

1. `npx vitest run` 全绿（或失败可复跑证明为偶发，并记录）。
2. `npm run build` 成功。
3. `npm run a11y:check` 通过。
4. 后端 `mvn -B test` 不受影响（前端阶段原则上不跑，但合并前需确认 964 基线）。
5. 无未定义接口调用；无新增 mock 数据；无权限行为变化。
6. 每个任务独立提交，提交信息含任务编号（如 `feat(phase1): P1-1 主体抽象层`）。

## 4. 明确延后项（不在 Phase 1）

| 项 | 证据 | 建议阶段 |
| --- | --- | --- |
| `care_subject`/`care_relationship`/`care_subject_mode` 建表与迁移 | `audit/multi-population-domain.md` E-R1 | Phase 2 |
| `AuthorizationService`/`AuthInterceptor`/`MCP` 权限收口 | `audit/backend-architecture.md` B-R5、`audit/agent-architecture.md` D-R1 | Phase 2（MCP 权限可提前专项） |
| SOS 设备身份/签名/限流/审计 | `audit/sos-device-security.md` G-R1~R3 | 独立专项（T0/T1 优先） |
| 用药计划审核闸门、漏服/重复给药规则、专业人员审核 | `audit/medication-safety.md` F-R1~R3 | 独立专项（Phase 1 后） |
| 数字孪生统一状态层 | `audit/digital-twin.md` H-R1~R3 | Phase 3 |
| 300 题/100 项/工具安全集完整门禁化 | `audit/quality-baseline.md` I-R3~R4 | Phase 2 质量专项 |
| `DEMO_MODE` 生产关闭、prod 配置入库、密钥治理 | `audit/infrastructure-audit.md` A-R1~A-R2 | 工程加固专项 |

## 5. 风险与回滚总表

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 抽象层改变取值语义 | 老人端请求错位 | P1-1 强制 `subjectId===activeElderId` 断言 |
| `GuardianSpace` 行为回归 | 用药确认/SOS 失效 | 既有 35 用例 + 三入口等价用例 |
| 前端隐藏被误认为权限 | 越权 | 计划明确「前端不模拟权限」，后端 401/403 兜底 |
| 构建产物/工作区漂移 | 基线不可信 | P1-6 收口，合并前 `git status` 干净 |
| 混入后端改造 | 阶段失控 | 总则 1.2 硬边界 + 提交粒度约束 |

整体回滚：每个任务独立提交，可按提交号 `git revert`；无数据库/权限变更，回滚无残留。

## 6. 下一步

- 等待审查本计划与 `docs/v2/audit/*.md`。
- 批准后按 P1-1 → P1-2 → P1-5 与 P1-3/P1-4 并行推进，P1-6 收口。
- Phase 2 需先解决 `care_subject` 统一主体与授权底座，再扩展儿童/青少年/特殊支持人群。
