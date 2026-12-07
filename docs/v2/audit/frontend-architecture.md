# 灵犀守护（银铃药守）V2.0 前端架构审计报告

- 审计对象：`e:\ICT\Medical\ylysh-web`（Vue 3 + Vite 6 + Element Plus + vue-router + three.js）
- 分支 / HEAD：`main` / `04e8c3e`
- 审计类型：Phase 0 只读审计（未修改任何业务代码）
- 审计范围：Vue 页面结构、路由与守卫、API 封装（`src/api`）、状态管理（`src/stores`）、权限控制、组件复用、响应式布局、表单校验、错误提示、空/加载状态、老年人无障碍
- 既有口径参考：`docs/v2/guardian-ui-inventory.md`、`docs/v2/elder-coupling-inventory.md`、`docs/v2/api-inventory.md`、`docs/v2/phase-1-pr-plan.md`
- 证据标注约定：`文件路径 · 组件/方法 · 行号`

---

## 0 结论摘要表

| # | 维度 | 状态口径 | 核心结论 | 最高优先级 |
|---|------|----------|----------|-----------|
| 1 | 技术栈一致性 | 部分实现 | 实际无 Pinia 依赖，`src/stores/elder.js` 为手写模块级单例，与任务描述不符 | P2 |
| 2 | 路由与守卫 | 部分实现 | 四端 token 分域 + `standalone` 独立布局已落地；守卫只校验 localStorage token「存在性」 | P1 |
| 3 | API 封装 | 已实现 | axios 单例 + 四域 token 选择 + 统一文案 + 401 分流；`isElderApi` 白名单遗漏 `/api/evidence/` | P1 |
| 4 | 状态管理 | 已实现（非 Pinia） | `stores/elder.js` 模块级单例 + `useCareContext` 组合式单例，响应式可用但无 DevTools/时间旅行 | P2 |
| 5 | 权限与主体模型 | 仅有前端展示（模拟门禁） | 无角色字段、无权限指令、无动态路由；`/admin`、`/community`、`/guardian-modes` 均仅凭 token 存在性放行 | P1 |
| 6 | GuardianSpace 长者模式 | 已实现 | 三键单任务、字号三档、高对比、语音、二次确认、弱网轮询、数据来源可见，适老化较扎实 | — |
| 7 | GuardianSpace 多人群 | 仅有前端展示 / 仅模拟数据 | child/youth/support 仅主题色 + 文案 + 安全提示，无独立登录主体、无权限、无后端策略，配置仅存 localStorage | P1 |
| 8 | elder 概念耦合 | 部分实现（架构债） | 复核 26 个文件命中 elder 语义（既有清单 29 个），核心 8 个文件 | P1 |
| 9 | 组件复用 | 部分实现 | `Avatar3D` / `useSpeech` / `useCareContext` / `CareContextPanel` 复用良好；`GuardianSpace` 与 `ElderlyConfirm` 存在逻辑重复 | P2 |
| 10 | 响应式布局 | 已实现 | 55 个文件含 `@media`；GuardianSpace 720px 三列转单列 | P2 |
| 11 | 表单校验 | 部分实现 | 24 个文件使用 `el-form` + rules；老人端核心确认页无表单校验（以语音为主） | P2 |
| 12 | 错误提示 | 已实现 | `friendlyMessage` 统一翻译 + `ElMessage`；`silentError` 抑制；个别 catch 静默 | P2 |
| 13 | 空/加载状态 | 部分实现 | B 端 18 个文件用 `el-empty`；老人端 `GuardianSpace` 无骨架/空态，`loading` 仅影响按钮文案 | P1 |
| 14 | 老年人无障碍 | 部分实现 | 三档字号/高对比/语音/`prefers-reduced-motion` 已覆盖；确认层无焦点管理；`ElderlyConfirm` 无 `aria-live` | P1 |

**一句话结论**：长者端的「数字守护空间」在交互与适老化层面是**真正实现**而非皮肤切换；但「多人群守护」目前是**纯前端视觉/文案演示**，且平台整体仍是**前端模拟权限 + 后端兜底**的权限模型，`elder` 语义已渗透到 26 个文件，是 Phase 1 需要优先收敛的三条主线。

---

## 1 目录与技术栈

### 1.1 依赖核对（`ylysh-web/package.json`）

| 依赖 | 是否在用 | 说明 |
|------|----------|------|
| vue / vue-router | 是 | 组合式 API + `<script setup>` |
| element-plus | 是 | 全量引入（`main.js`），未按需裁剪 |
| axios | 是 | `src/api/request.js` 单例 |
| three | 是 | 数字人 3D 形象（`Avatar3D.vue`、`src/three/agentAvatar3d.js`） |
| echarts | 是 | 看板/报表 |
| **pinia** | **否** | `package.json` 无该依赖，全仓无 `createPinia/defineStore`（Grep 无命中） |

- 结论：任务描述中的「Pinia」与实际不符。`src/stores/elder.js:5-11` 注释明确写着「只用 Vue 响应式做单例，**不引入 Pinia**：状态很小，够用且不增加依赖」。
- 影响：状态管理没有 Pinia DevTools、模块化与 SSR 友好性；但当前规模下不构成阻塞。

### 1.2 目录职责

| 目录 | 职责 | 关键文件 |
|------|------|----------|
| `src/api` | 按域拆分 + 统一 `request.js` | `request.js`、`elder.js`、`record.js`、`elderNurse.js`、`emergency.js`、`family.js` |
| `src/stores` | 状态 | 仅 `elder.js`（模块级单例） |
| `src/composables` | 跨页逻辑复用 | `useCareContext.js`、`useSpeech.js`、`useLipSync.js` 等 |
| `src/config` | 静态配置 | `careModes.js`（多人群）、`pageTheme` 相关 |
| `src/utils` | 工具 | `auth.js`（四域 token）、`pageTheme.js` |
| `src/components` | 通用组件 | `Avatar3D.vue`、`SosAlertWatcher.vue`、`CareContextPanel.vue` |
| `src/views` | 页面 | `GuardianSpace.vue`（938 行）、`GuardianModeSettings.vue`、`ElderlyConfirm.vue` 等 |

---

## 2 路由与守卫

### 2.1 路由结构（`src/router/index.js`，353 行）

采用 `createWebHistory` + 静态路由表（`:288-291`），无动态 `addRoute`。页面通过 `meta` 声明布局与门禁：

| meta 标记 | 含义 | 典型路由 | 行号 |
|-----------|------|----------|------|
| `standalone: true` | 不套家属看板布局 | `/login`、`/elder-login`、`/admin/login`、`/community/login`、`/admin`、`/community`、`/screen`、`/guardian`、`/elderly` | `:8-54`、`:274-284` |
| `requiresAdmin` | 管理员 token | `/admin`、`/model`、`/cloud`、`/device` | `:39-42`、`:242-263` |
| `requiresCommunity` | 社区 token | `/community` | `:45-48` |
| `requiresElder` | 老人端 token | `/guardian`、`/elderly` | `:274-284` |
| `requiresFamily` | 家属 token | `/screen` | `:51-54` |
| 无 meta | 家属 token（兜底分支） | 其余 28 个功能页、`/guardian-modes` | `:57-260`、`:267-270` |

### 2.2 全局守卫（`src/router/index.js:307-346`，`router.beforeEach`）

```js
// :307-330 摘要
if (to.meta.requiresAdmin && !getAdminToken())      return { path: '/admin/login', ... }
if (to.meta.requiresAdmin) return true
if (to.meta.requiresCommunity && !getCommunityToken()) return { path: '/community/login', ... }
if (to.meta.requiresElder && !getElderToken())      return { path: '/elder-login', ... }
if (to.meta.requiresFamily && !getToken())          return { path: '/login', ... }
if (to.meta.standalone) return true
if (!getToken()) return { path: '/login', ... }
```

- 现状：四端 token 分域（`utils/auth.js:1-15`：`ylysh_token` / `ylysh_elder_token` / `ylysh_community_token` / `ylysh_admin_token`），守卫按 token「非空」放行。
- 问题 1（P1）：**守卫只做存在性检查**，不校验 token 有效性、不解析角色、不做权限点判断。`getElderToken()` 仅 `localStorage.getItem(...) || ''`（`utils/auth.js:50-52`），因此前端门禁可被「手动写入 localStorage」绕过 UI 层；真正的门禁依赖后端 401/403（`request.js:101-123`）。
- 问题 2（P1）：`/guardian-modes`（`:267-270`）**无 `requiresElder`**，落到兜底分支只要求家属 token。任何家属都能为「当前激活老人」切换守护模式，且该配置会写入 localStorage 并被 `/guardian` 读取，属于跨主体配置入口，缺少二次确认/审计。
- 问题 3（P2）：守卫中 `requiresAdmin` 页面若已带 token 直接 `return true`，不校验该 token 是否属于管理员角色字段；社区/老人同理。角色与 token 域强绑定是隐含约定，前端无显式模型。

### 2.3 其他路由行为

- 页面标题统一在 `afterEach` 注入（`:348-351`）。
- View Transitions 渐进增强（`:297-305`），并在 `prefers-reduced-motion` 时跳过（`:299`），无障碍友好。
- `App.vue:995-1002`：`standalone` 页面走独立 `<router-view>`，不加载家属侧栏/上下文栏；`App.vue:75` 的 `iosThemeEnabled` 明确排除 `standalone` 与 `requiresAdmin`，避免老人端被家属端主题污染。

---

## 3 API 封装与状态管理

### 3.1 请求封装（`src/api/request.js`，128 行）

**已实现**，设计较完整：

- axios 单例：`baseURL: API_BASE`、`timeout: 15000`（`:59-63`）。
- 四域 token 选择链（`:65-89`）：
  - `isAdminApi`（`/api/admin/`）→ `getAdminToken()`
  - `isElderApi`（`/api/voice/`、`/api/avatar/`、`/api/elder/`、`/api/record/pending`）→ `getElderToken()`
  - `isCommunityApi`（`/api/community/`）→ `getCommunityToken()`
  - 其余 → `getToken()`
  - 特例：社区端访问 `/api/model/`（`:72-73`）、管理端平台页 `/model`、`/cloud`、`/device`（`:75-77`）单独走社区/管理员 token。
- 统一错误文案 `friendlyMessage`（`:45-57`）：超时、断网、401/403/404/5xx 分类翻译。
- 响应拦截（`:91-126`）：非 `silentError` 时 `ElMessage.error`（`:97-99`）；401 按域清凭证并跳对应登录页（`:101-123`）。

**问题**：

- （P1）`isElderApi` 白名单遗漏 `/api/evidence/`。`ElderlyConfirm.vue` 的证据链上传（`verifyEvidence`/`uploadEvidence`，见既有 `api-inventory.md`）不带老人 token，会落入家属 token 分支，导致老人端证据上传 401/403。此问题与 `phase-1-pr-plan.md` PR-1 的判断一致，需一并修复。
- （P2）`isElderApi` 用 URL 字符串 `includes` 匹配，新增老人端接口需同步登记，易漏配（当前已漏 `/api/evidence/`），建议改为「接口归属表」或后端下发的白名单。
- （P2）`silentError` 只抑制 `ElMessage`，但 `error.friendlyMessage` 仍会挂到 error 上（`:94-95`），调用方需自行处理；`GuardianSpace` 的 `loadPending` 即依赖该约定（见 6.3）。

### 3.2 状态管理（`src/stores/elder.js`，181 行）

- 模块级单例（`:43-52`）：`elders`、`activeElderId`、`eldersLoaded/Loading/Error`、`activeElder`。
- 关键动作：`setActiveElder`（`:77-82`）、`applyElders`（`:85-94`）、`refreshElders`（`:97-101`）、`resetElders`（`:104-117`）、`ensureEldersLoaded`（`:129-165`，带 token 变化失效与并发去重）。
- 跨页共享入口：`App.vue:116` 解构给顶栏/上下文栏；`GuardianModeSettings.vue:14`、`useCareContext.js` 等复用。
- 退出清理：`App.vue:787-801` 的 `logout` 调用 `clearAuth + resetElders + resetCareContext`，避免串号。

**问题**：

- （P2）非 Pinia，状态无 DevTools 追踪、无命名空间模块；`App.vue`、`GuardianModeSettings.vue`、`useCareContext.js` 都直接 import 同一单例，耦合面较大（见第 4、8 节）。
- （P2）`activeElderId` 持久化在 `ylysh-active-elder`（`:12`、`:54-64`），与老人绑定缓存 `ylysh_elders` 同源 localStorage；多账号切换依赖 `resetElders` 清理，若漏调会读到上一个账号对象（`ensureEldersLoaded` 用 `ensureToken` 做了请求期防串，`:136`、`:147`，处理较稳）。

### 3.3 跨页上下文（`src/composables/useCareContext.js`）

- 组合式单例，聚合 SOS / 严重漏服 / 待确认 / 今日计划（`:29` `unknown`、`:31` `hasAttention`、`:44` `normalizePlans`、`:67` `countUnique`、`:88` `applyContext`、`:96` `loadLegacy`、`:139` `refreshContext`）。
- 设计亮点：单项失败标记 `unknown` 并显示「—」，**不把未知当 0**（`:19` 注释、`:135`、`:162`、`:193`）。
- 问题（P1）：该「unknown 不显示 0」的口径与 `GuardianSpace.vue` 的 `loadToday` 不一致（见 6.3），两处对同一「今日计划」给出不同失败表现。

---

## 4 权限与主体模型

### 4.1 四域 token 与登录页

| 域 | 存储键 | 登录页 | 守卫 meta |
|----|--------|--------|-----------|
| 家属 | `ylysh_token` / `ylysh_user` / `ylysh_elders` | `/login` | 兜底 + `requiresFamily` |
| 老人 | `ylysh_elder_token` / `ylysh_elder_user` | `/elder-login` | `requiresElder` |
| 社区 | `ylysh_community_token` / `ylysh_community_user` | `/community/login` | `requiresCommunity` |
| 管理 | `ylysh_admin_token` / `ylysh_admin_user` | `/admin/login` | `requiresAdmin` |

- 证据：`utils/auth.js:1-15`、`:50-70`、`:84-92`、`:106-114`；登录写入：`ElderLoginView.vue:45`、`CommunityLoginView.vue:35`、`AdminLoginView.vue:35`。
- 同一浏览器可多身份并存（`auth.js:5` 注释），互不踢下线。

### 4.2 前端权限模型评估

- **无**角色字段消费：`getMe`（`App.vue:816`）返回的 `user` 只用于昵称与隐私同意，未参与任何 UI 显隐。
- **无**权限指令 / 动态路由：全仓无 `v-perm`、无 `addRoute`、无基于角色的菜单过滤。家属端菜单 `App.vue:130-204` 为静态数组，所有家属看到同一套入口。
- **无**前端模拟权限以外的「假授权」：管理/社区/老人的真实鉴权在后端，前端 token 选择链（`request.js:78-84`）保证请求带对 token。

**判定：存在前端模拟权限（UI 门禁层）**，具体表现：

| 位置 | 现状 | 问题 | 建议 | 优先级 |
|------|------|------|------|--------|
| `router/index.js:307-330` | 仅检查 token 非空 | 绕过前端即可进入页面外壳，安全依赖后端 | 明确「前端门禁仅体验优化、后端为唯一门禁」，并在文档标注；对敏感页（`/guardian`、`/elderly`）可加 token 有效性预检（`getMe`/`/api/auth/me`） | P1 |
| `router/index.js:267-270` `/guardian-modes` | 无 `requiresElder` | 任何家属可改任意已绑定老人的守护模式并影响老人端界面 | 增加「仅主联系人可配置」的前端提示 + 后端校验；配置变更落审计 | P1 |
| `GuardianSpace.vue:31-33` `elderUser = getElderUser()` | 老人 id/姓名取自本地缓存 | 本地 `ylysh_elder_user` 被篡改时，`triggerSos(elderName, elderId)`（`:221`）可能把呼救挂到错误对象 | 后端以 token 解析主体，忽略/校验 body 中的 elderId；前端仅用于展示 | P1 |
| `GuardianModeSettings.vue:31-40` `chooseMode` | 只校验「已选老人」 | 无操作人/权限校验、无审计 | 记录配置人、时间，后端留痕 | P2 |

### 4.3 隐私门禁（正向）

`App.vue:807-828` `checkPrivacyConsent` 在路由切换时检查 `privacyConsented`，未同意则阻断（`:827`），旧缓存用户会向 `getMe` 补一次（`:814-825`）。属已实现且合理。

---

## 5 组件复用与页面

### 5.1 可复用资产（正向）

| 组件/组合式 | 位置 | 复用点 | 评价 |
|-------------|------|--------|------|
| `Avatar3D.vue` | `src/components/Avatar3D.vue` | `GuardianSpace`、陪练页 | WebGL 失败自动 `emit('unsupported')` 降级 2D（`:188-191`）；`prefers-reduced-motion` 只留口型（`:56-64`）；离屏停 rAF（`:174-187`）；销毁释放上下文（`:199-223`）。工程化扎实 |
| `useSpeech.js` | `src/composables/useSpeech.js` | `GuardianSpace`、助手页 | 语音识别 + TTS + 口型联动；不支持时 `ElMessage.warning` 并降级（`:263-266`）；`onBeforeUnmount` 清理（`:290-293`） |
| `useCareContext.js` | `src/composables/useCareContext.js` | 顶栏/上下文栏/首页 | 待关注聚合 + unknown 语义，逻辑集中 |
| `CareContextPanel.vue` | `src/components/CareContextPanel.vue` | `App.vue:1329-1331` | 右侧上下文栏，换页不变 |
| `SosAlertWatcher.vue` | `src/components/SosAlertWatcher.vue` | `App.vue:1121` | 全局 SOS 强提醒 |

### 5.2 重复与耦合（问题）

- （P2）`GuardianSpace.vue` 与 `ElderlyConfirm.vue` 都实现「待确认记录轮询 + 今日计划 + 语音确认」三套逻辑，且失败口径不同（见 6.3）。建议抽出 `useGuardianTask`（轮询 + 确认 + 计划）供两页复用，统一「unknown」语义。
- （P2）`GuardianSpace.vue` 与 `ElderlyConfirm.vue` 各自维护适老化偏好（`elder-font-step`/`elder-contrast`/`elder-voice`），键名相同但读写逻辑重复；`GuardianSpace.vue:59-61` 与 `ElderlyConfirm` 内各自实现，存在口径漂移风险。
- （P2）`GuardianModeSettings.vue:81` 的「预览」跳转 `/guardian?mode=xxx` 与 `GuardianSpace.vue:43-46` 的 `isModePreview` 形成「配置→预览」闭环，但预览不落库、不区分主体（任何老人 id 下都可预览任意模式），与「多人群」目标存在落差。

---

## 6 交互 / 无障碍 / 空错状态

### 6.1 适老化设计（正向，长者模式）

`GuardianSpace.vue`：

- 三档字号（`:54-58`、`:65-68`、`:813-833`）；高对比开关（`:60`、`:70-73`、`:504-507`、`:637-641`）；语音开关（`:61`、`:75-79`）。
- 三键单任务（`:366-400`），大按钮 `min-height: 148px`（`:699`），标题 30px 起（`:715-718`）。
- 呼救二次确认 + 6 秒窗口（`:200-215`），并保留「直接拨打 120」兜底文案（`:226`、`:232`）。
- 数据来源与更新时间常驻（`:82-94`、`:341-345`）；数字孪生三层视图标注「未接入设备 · 不推断未采集数据」（`:407-410`），不制造虚假数据。
- `prefers-reduced-motion` 关闭呼救脉冲动画（`:764-768`）。
- 弱网：30s 轮询（`:288-293`），页面隐藏或确认层打开时跳过，省流且不打断。
- 3D 形象 WebGL 不可用时降级为文字伙伴（`:318-322`、`:360`）。

结论：**长者模式的适老化是真实实现**，覆盖视觉、交互、语音、动效、弱网、降级，非皮肤切换。

### 6.2 无障碍缺口

| 位置 | 现状 | 问题 | 建议 | 优先级 |
|------|------|------|------|--------|
| `GuardianSpace.vue:430-444` 确认层 | `role="dialog" aria-modal="true"` | 打开后无初始焦点、无 Esc 关闭、无焦点陷阱、关闭后不归还焦点 | 实现焦点管理与 Esc；用 `el-dialog` 或 `@focus-trap` | P1 |
| `GuardianSpace.vue:419-426` 工具条 | 高对比/语音为 toggle，但无 `aria-pressed` | 读屏用户只能靠文字推断状态 | 补 `aria-pressed`，字号按钮补 `aria-label` 说明当前档位 | P2 |
| `ElderlyConfirm.vue` | 无 `aria-live` / `role="status"` / `aria-busy`（Grep 无命中） | 全屏强提醒、语音识别状态、确认结果对读屏不可感知 | 关键状态容器加 `aria-live="polite"`，强提醒加 `role="alert"` | P1 |
| `GuardianSpace.vue:364` 气泡 | `role="status" aria-live="polite"` | 已覆盖主要播报 | 保持；与 `ElderlyConfirm` 对齐 | — |
| `GuardianSpace.vue:65-68` `cycleFont` | 循环切换，无状态播报 | 读屏无法确认当前档位 | 同上 | P2 |

### 6.3 加载 / 空 / 错误状态

| 位置 | 现状 | 问题 | 建议 | 优先级 |
|------|------|------|------|--------|
| `GuardianSpace.vue:86`、`:274-281`、`:367-373` | `loading` 初始 `true`，仅驱动「用药键」副文案 | 首屏无骨架屏/占位；`loading=true` 时三键仍可点（仅文案变化），且顶部 `g-summary` 立即显示「今天共 0 次药」 | 首屏加骨架或「读取中」占位；`loading` 期间禁用三键或显示统一加载态 | P1 |
| `GuardianSpace.vue:182-193` `loadToday` | `catch` 后 `todaySummary = { total: 0, taken: 0, remaining: 0 }` | 把「请求失败」呈现为「0 次药」，与 `useCareContext` 的 unknown「—」口径冲突，可能误导老人/家属 | 引入 `todayUnknown`，失败显示「—」并提示重试 | P1 |
| `GuardianSpace.vue:125-143` `loadPending` | `catch` 中 `if (error?.response) return true`（`:140`） | 只要后端有 HTTP 响应（含 403/500）就算「服务已连接」，`online` 显示在线 | 仅在网络可达且非 5xx/401 时置 `online=true`；401 交给拦截器跳登录 | P1 |
| `GuardianSpace.vue:195-237` SOS | 区分 `error?.response` 给出「发送失败请拨 120」/「网络断了」 | 文案合理，是正向样例 | 保持 | — |
| `GuardianSpace.vue:306-316` `loadNurseContext` | `catch` 静默 | 数字护士情境失败无任何反馈（仅首屏问候语不显示） | 可接受（不影响主流程），但建议记一条 debug | P2 |
| B 端空态 | 18 个文件使用 `el-empty`（`RecordList`、`Dashboard`、`FamilyCare`、`EmergencyBoard` 等） | 老人端未使用 Element 空态组件，自定义 `today-empty`/`family-empty`（`ElderlyConfirm.vue:1764`、`:1948`） | 统一空态视觉与文案口径 | P2 |
| 表单校验 | 24 个文件使用 `el-form` + rules（`LoginView`、`ElderLoginView`、`PlanManage`、`RecordList`、`AdminConsole` 等）；`ElderlyConfirm.vue` 无 | 老人端以语音/大按钮为主，可接受；但 `GuardianSpace` 无输入表单，故无校验需求 | 保持；管理端新页需沿用 rules 而非手写 if | P2 |
| 错误提示 | `request.js:45-57` 统一文案 + `ElMessage`；`silentError` 抑制 | 已较完善；个别页面 catch 后不提示 | 统一「静默需显式声明」规范 | P2 |

### 6.4 响应式布局（正向）

- 全仓 55 个文件含 `@media (max-width: Npx)`，断点集中在 720 / 768 / 900 / 1024 / 1200 / 1440px。
- `GuardianSpace.vue:921-937`：720px 下三键与孪生视图转单列、气泡字号下调、确认层按钮单列。
- `GuardianModeSettings.vue:130-134`、`:215-218`：`auto-fit minmax(220px,1fr)` 自适应卡片栅格。
- 老人端 `GuardianSpace` 固定 `min-height:100vh` + `clamp()` 内边距（`:451-463`），对手机竖屏友好。

---

## 7 风险清单（按优先级）

### P0

- 未发现 P0（无「数据写入错误对象且前端可完全绕过」的直接证据；后端 401/403 与 token 域隔离可兜底）。但以下 P1 若叠加「后端信任 body 中 elderId」，可能升级为 P0，需在 Phase 1 联调时验证。

### P1

| # | 风险 | 证据 | 影响 | 建议 |
|---|------|------|------|------|
| P1-1 | 多人群守护仅视觉主题，无主体/权限/后端策略 | `config/careModes.js:16-185`（四模式同构 actions）、`:9-10`（本地演示）、`GuardianSpace.vue:36-46`（预览不落库）、`GuardianModeSettings.vue:84`（本地演示提示） | 业务目标「AI 多人群」未达成，演示与生产语义混淆 | 明确标注「演示」；Phase 1 立多人群策略表与主体模型，或收缩范围为「长者模式」 |
| P1-2 | 前端模拟权限（仅 token 存在性） | `router/index.js:307-330`、`utils/auth.js:50-52` | UI 门禁可绕过，安全完全依赖后端 | 文档标注 + 敏感页 token 预检；后端保持强校验 |
| P1-3 | `/guardian-modes` 无 `requiresElder`，跨主体配置 | `router/index.js:267-270` | 任何家属可改任意老人模式 | 加主体校验与审计 |
| P1-4 | 本地缓存主体 id 直接用于呼救 | `GuardianSpace.vue:31-33`、`:221` | 若后端信任 body，可误发呼救 | 后端以 token 解析主体 |
| P1-5 | `isElderApi` 遗漏 `/api/evidence/` | `api/request.js:7-14` | 老人端证据上传鉴权错误 | 补白名单（与 PR-1 合并） |
| P1-6 | `online` 判定把 HTTP 响应视为在线 | `GuardianSpace.vue:140` | 服务故障时显示「已连接」，延误处理 | 细分网络可达与业务可用 |
| P1-7 | `loadToday` 失败置 0，与 unknown 口径冲突 | `GuardianSpace.vue:190-192` vs `useCareContext.js:19/135/162` | 「未知」被当「0 次药」，误导 | 统一 unknown 语义 |
| P1-8 | 确认层无焦点管理；`ElderlyConfirm` 无 `aria-live` | `GuardianSpace.vue:430-444`、`ElderlyConfirm.vue`（Grep 无命中） | 读屏/键盘用户不可用 | 补焦点陷阱 + Esc + `aria-live`/`role=alert` |
| P1-9 | 首屏无骨架/加载态，`loading` 仅文案 | `GuardianSpace.vue:86`、`:274-281` | 弱网下误以为「无药」 | 骨架 + 禁用 + unknown 展示 |

### P2

| # | 风险 | 证据 | 建议 |
|---|------|------|------|
| P2-1 | 无 Pinia，状态单例无 DevTools | `package.json`、`stores/elder.js:5-11` | 规模扩大后引入 Pinia；或保持并在文档说明 |
| P2-2 | elder 语义耦合 26 文件 | Grep 命中 26（既有清单 29），核心：`utils/auth.js`、`api/request.js`、`router/index.js`、`stores/elder.js`、`composables/useCareContext.js`、`views/GuardianSpace.vue`、`views/ElderlyConfirm.vue`、`views/GuardianModeSettings.vue` | 抽象 `guardian`/`subject` 概念，elder 作为其子类型 |
| P2-3 | `GuardianSpace` 与 `ElderlyConfirm` 逻辑/偏好重复 | `:182-193`、`:59-61` 等 | 抽 `useGuardianTask` 与统一适老化 composable |
| P2-4 | 守护模式配置无审计、无后端 | `GuardianModeSettings.vue:31-40` | 记录操作人/时间，后端留痕 |
| P2-5 | `cycleFont`/高对比/语音缺 `aria-pressed` | `GuardianSpace.vue:419-426` | 补状态属性 |
| P2-6 | 空态未统一（B 端 `el-empty` vs 老人端自定义） | 18 文件 `el-empty`；`ElderlyConfirm.vue:1764/1948` | 统一空态组件 |
| P2-7 | 表单校验覆盖不均 | 24 文件有 rules；`ElderlyConfirm` 无 | 新页统一 rules 校验 |

---

## 8 对 Phase 1 的输入

### 8.1 与既有审计的衔接

- `guardian-ui-inventory.md`：确认 GuardianSpace 结构、三键、模式与适老化入口；本次补充「多人群仅前端展示」的结论与行号。
- `elder-coupling-inventory.md`：复核命中 26 个文件（关键词集合），与清单 29 个量级一致；核心 8 文件不变。
- `api-inventory.md`：确认 `isElderApi` 遗漏 `/api/evidence/` 是 PR-1 的前置项，需先于证据链后端工作修复。
- `phase-1-pr-plan.md`：本次不推翻 PR 拆分，仅新增前端侧前置项。

### 8.2 建议纳入 Phase 1 的前端任务（按优先级）

1. **（P1）修复 `isElderApi` 白名单**：将 `/api/evidence/` 纳入老人端 token 域（`api/request.js:7-14`）。这是证据链后端（PR-3）联调的前置。
2. **（P1）统一「今日计划/待确认」的失败语义**：抽 `useGuardianTask`，让 `GuardianSpace` 与 `ElderlyConfirm` 共用 unknown 口径，消除「0 次药」误导（`GuardianSpace.vue:182-193`）。
3. **（P1）修正 `online` 判定**：区分「网络可达」与「服务可用」，避免 5xx 显示已连接（`GuardianSpace.vue:140`）。
4. **（P1）老人端无障碍补齐**：确认层焦点管理 + Esc + 焦点归还；`ElderlyConfirm` 关键状态加 `aria-live`/`role=alert`（`GuardianSpace.vue:430-444`）。
5. **（P1）权限模型显式化**：明确「前端门禁仅体验、后端为唯一门禁」；`/guardian-modes` 加主体校验与审计（`router/index.js:267-270`、`GuardianModeSettings.vue:31-40`）。
6. **（P1）多人群定位收口**：或落地人群策略表 + 主体模型，或将 Phase 1 范围明确为「长者守护」，避免演示配置进入生产预期（`careModes.js:9-10`）。
7. **（P2）抽离 elder 语义**：在 `utils/auth.js` 引入 `subject`/`guardian` 抽象层，`elder` 作为子类型，收敛 26 文件耦合。
8. **（P2）引入 Pinia 或固化单例规范**：与状态规模匹配，补 DevTools 与模块边界。

### 8.3 可直接复用、无需重做的部分

- `Avatar3D.vue` 的降级/动效/资源释放、`useSpeech.js` 的识别+TTS+口型、`useCareContext.js` 的 unknown 语义、`request.js` 的四域 token 与 401 分流、`GuardianSpace` 的适老化三件套与呼救二次确认——这些是 Phase 1 可继承的正向资产。

---

## 附录 A：状态口径汇总

| 主题 | 状态口径 |
|------|----------|
| 长者模式适老化（字号/对比/语音/二次确认/弱网轮询） | 已实现 |
| 多人群守护（child/youth/support） | 仅有前端展示 / 仅模拟数据 |
| 路由四域 token 分域与独立布局 | 已实现 |
| 路由守卫角色/权限校验 | 仅有前端展示（模拟门禁） |
| API 四域 token 选择 + 统一错误文案 | 已实现 |
| `/api/evidence/` 老人端 token | 尚未实现（白名单遗漏） |
| Pinia 状态管理 | 尚未实现（手写单例） |
| 组件复用（Avatar3D/useSpeech/useCareContext） | 已实现 |
| 响应式布局 | 已实现 |
| 表单校验 | 部分实现 |
| 错误提示 | 已实现 |
| 空/加载状态（老人端 GuardianSpace） | 部分实现 |
| 老年人无障碍 | 部分实现 |

## 附录 B：关键证据索引

| 文件 | 关键行 | 内容 |
|------|--------|------|
| `src/router/index.js` | 267-270 | `/guardian-modes` 无 `requiresElder` |
| `src/router/index.js` | 274-284 | `/guardian`、`/elderly` `standalone + requiresElder` |
| `src/router/index.js` | 307-330 | `beforeEach` 仅 token 存在性 |
| `src/utils/auth.js` | 6-15 | 四域 token 存储键 |
| `src/utils/auth.js` | 50-52 | `getElderToken()` 非空即真 |
| `src/api/request.js` | 7-14 | `isElderApi` 白名单（漏 `/api/evidence/`） |
| `src/api/request.js` | 65-89 | 四域 token 选择链 |
| `src/api/request.js` | 97-123 | 统一错误提示 + 401 分流 |
| `src/stores/elder.js` | 5-11 | 注释：不引入 Pinia |
| `src/stores/elder.js` | 129-165 | `ensureEldersLoaded`（token 失效/并发去重） |
| `src/config/careModes.js` | 9-10 | 「只做前端演示配置，不写数据库」 |
| `src/config/careModes.js` | 26-184 | 四模式同构 actions，仅文案/主题不同 |
| `src/views/GuardianSpace.vue` | 36-46 | 模式来源与预览（不落库） |
| `src/views/GuardianSpace.vue` | 54-79 | 字号/高对比/语音偏好 |
| `src/views/GuardianSpace.vue` | 125-143 | `loadPending`；`:140` `if (error?.response) return true` |
| `src/views/GuardianSpace.vue` | 182-193 | `loadToday` 失败置 0 |
| `src/views/GuardianSpace.vue` | 200-237 | 呼救二次确认 + 离线文案 |
| `src/views/GuardianSpace.vue` | 285-294 | 30s 轮询 |
| `src/views/GuardianSpace.vue` | 430-444 | 确认层 `role=dialog`（无焦点管理） |
| `src/views/GuardianSpace.vue` | 921-937 | 720px 响应式断点 |
| `src/views/GuardianModeSettings.vue` | 31-40 | `chooseMode` 仅校验已选老人 |
| `src/composables/useCareContext.js` | 19、29、135、162 | unknown 语义（显示「—」） |
| `src/App.vue` | 130-204 | 静态菜单（无角色过滤） |
| `src/App.vue` | 787-801 | `logout` 清理四域状态 |
| `src/App.vue` | 807-828 | 隐私门禁 |
| `src/components/Avatar3D.vue` | 188-191、199-223 | WebGL 降级与资源释放 |
