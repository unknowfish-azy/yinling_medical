# Phase 0 · Phase 1 前端重构 PR 拆解

> 目标：把 Phase 1（双空间前端重构）拆成可交给编码智能体逐项执行的 PR，含文件范围、验收条件与回滚。
> 前提：仅批准 Phase 0 审计；Phase 1 需先冻结本清单，再动代码。**本轮未改任何仓库代码。**

## 0. 总则

- 每个 PR 必须：只改清单内文件；通过全量前端单测 + 构建 + a11y；不破坏老人端既有行为；可独立回滚。
- 未确认 CareSubject 后端模型前，**只做前端主体抽象**，不引入新后端接口。
- 改造期间保留旧 localStorage key 与旧路由 meta，作为兼容兜底。

## PR-1 · 前端主体抽象层（低风险）

**目标**：引入 `careSubject` 抽象，把「当前照护对象」从 `elderId` 解耦，但行为等价。

**文件范围**
- 新增 `ylysh-web/src/stores/careSubject.js`
- 新增 `ylysh-web/src/composables/useCareSubject.js`
- 修改 `ylysh-web/src/composables/useCareContext.js`（`:144` 改用主体层）
- 修改 `ylysh-web/src/api/request.js`（`:7-14` 补齐 `/api/evidence/` 判定）

**验收**
- `subjectType='elder'` 时所有取值与旧 `activeElderId` 完全一致。
- `useCareContext.refreshContext()` 行为不变。
- 新增单测：主体层取值/切换/默认回退。

**回滚**：删除新增文件，`useCareContext.js`/`request.js` 还原。

## PR-2 · GuardianSpace 主体适配（中风险）

**目标**：`GuardianSpace.vue` 不再直接依赖 `getElderUser()`/`elderId`。

**文件范围**
- 修改 `ylysh-web/src/views/GuardianSpace.vue`：
  - `:23-26` import 调整
  - `:31-39` 身份来源改主体层
  - `:127/184/221/259/308` 接口参数改主体层
  - `:221` `triggerSos` 参数适配
  - `:241` sessionId 前缀适配
  - `:325` 退出登录保留
- 修改 `ylysh-web/tests/guardian-space.test.js` 对应 mock 与断言

**验收**
- 35 项（现有）GuardianSpace 用例全绿。
- 老人端三键行为与文案不变。
- 3D 降级、语音、适老化工具条不受影响。

**回滚**：还原 `GuardianSpace.vue` 与测试；主体层可保留。

## PR-3 · GuardianModeSettings 与 careModes 服务端化（中风险）

**目标**：守护模式从 localStorage 演示配置升级为「服务端优先 + 本地兜底」。

**文件范围**
- 修改 `ylysh-web/src/config/careModes.js`：保留 key 读取，新增远程读写（先做接口预留，后端未就绪时降级本地）
- 修改 `ylysh-web/src/views/GuardianModeSettings.vue`（`:11,14,16,23,37`）
- 修改 `ylysh-web/tests/care-modes.test.js`、`guardian-mode-settings.test.js`
- 新增 API 模块 `ylysh-web/src/api/careMode.js`（若后端接口未就绪则先 mock/降级）

**验收**
- 无服务端时行为与现状一致（本地兜底）。
- 有服务端时读写同步，多设备一致。
- 相关用例全绿。

**回滚**：还原三文件；删除新增 API 模块。

## PR-4 · 路由 meta 演进（低风险）

**目标**：`/guardian`、`/elderly` 的 `requiresElder` 抽象为 `requiresSubject`，保留旧值。

**文件范围**
- 修改 `ylysh-web/src/router/index.js`（`:274-284`、`:307-346`）
- 修改 `ylysh-web/tests/app-shell.test.js` 等路由相关用例

**验收**
- 无老人登录时跳转行为不变。
- 家属/社区登录访问 `/guardian` 的行为不变（不放宽）。

**回滚**：还原路由与用例。

## 不在 Phase 1 的事

- 后端 `care_subject` 表与迁移（Phase 2）。
- `AuthorizationService` 角色常量与拦截器端隔离改造（Phase 2，风险高）。
- SOS 设备身份/限流（先出专项方案，独立评审）。
- 生产数据迁移与回滚演练。

## 交付顺序建议

`PR-1 → PR-2 →（观察）→ PR-3 → PR-4`。每个 PR 单独评审、单独灰度；PR-2 完成前不合并 PR-3。

## 验收总门槛

1. `npx vitest run` 全量通过（含新增用例）。
2. `npm run build` 成功。
3. `npm run a11y:check` 无新增违规。
4. 老人端既有 35 个测试文件无回归。
5. 无新增 `/api/**` 调用指向未定义接口。
