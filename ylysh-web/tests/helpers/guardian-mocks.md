# guardian-mocks 使用文档

> 模块路径：`tests/helpers/guardian-mocks.js`
> 适用对象：`ylysh-web` 的 vitest 单元测试 / 组件测试（当前主要服务 `GuardianSpace.vue`）

---

## 1. 模块概述

### 1.1 功能定位

`guardian-mocks.js` 是一个**纯数据工厂模块**，专门为「数字守护空间」相关的测试生成 Mock 数据。它只做一件事：把后端接口真实返回的数据结构，用可复用、可覆盖、可组合的工厂函数表达出来。

### 1.2 解决什么问题

1. **重复**：同一条待确认记录、同一份今日计划在十几个用例里被复制成字面量；
2. **漂移**：后端改了字段名，测试里的 Mock 还是旧结构，断言却仍然“绿”；
3. **难造**：边界值（缺药名、缺计划）和异常场景（有响应失败、断网、超时、裸拒绝）每次手写，容易漏字段。

### 1.3 不是什么

- 不是运行时 Mock 服务（本地联调用的是 `src/mock/index.js`）；
- 不是 `vi.mock` 替身本身，不引入 vitest，也不产生任何副作用；
- 不直接操作数据库，只构造前端会收到的响应体；
- 不能打进生产包，只存在于 `tests/` 下。

---

## 2. 核心功能与设计理念

### 2.1 函数分组

| 分组 | 函数 |
| --- | --- |
| 响应包装 | `createSuccessResult`、`createFailResult`、`createFailResultWithoutMessage` |
| 登录身份 | `createElderUser` |
| 待确认记录 | `createPendingRecord`、`createPendingRecordWithoutPlan` |
| 今日计划 | `createTodayPlanItem`、`createTodayPlans`、`createTodayPlansWithAllStates`、`PLAN_STATE_TEXT` |
| 数字健康助手 | `createNurseSuggestion`、`createNurseContext`、`createNurseAction`、`createNurseChatResult` |
| 确认 / 呼救 | `createConfirmResult`、`createSosResult` |
| 异常场景 | `createApiError`、`createNetworkError`、`createTimeoutError`、`createBareRejection`、`createRawError` |
| 通用工具 | `createMany`、`defineFactory`、`createPaged`、`createTreeNode`、`createTree`、`createElderBundle` |
| 一键装配 | `installGuardianApiDefaults` |

### 2.2 设计理念

| 理念 | 说明 |
| --- | --- |
| **纯函数、零依赖** | 模块不 `import vitest`，不读写全局状态，同一个输入永远得到同一个结构。任何测试文件都能直接 `import`，不受 `vi.mock` 提升影响。 |
| **结构忠实** | 每个工厂的默认值按后端真实返回构造，文件头与函数注释标注来源（Controller / Service / `common/Result`）。字段名、类型、枚举取值与后端一致。 |
| **可覆盖** | 所有工厂都接受 `overrides`，浅合并到默认值上。改一个字段即可造边界值，不必重写整条数据。 |
| **可组合** | 提供批量、自定义规则、关联数据、分页、树形等通用工具，把简单工厂拼成复杂场景。 |
| **失败显式** | 异常工厂按请求层语义区分：有响应失败、无响应断网、超时、裸对象拒绝、无兜底文案异常，避免“所有异常都长一个样”。 |
| **一键装配** | `installGuardianApiDefaults` 把 6 个接口 mock 的默认成功值一次铺好，`beforeEach` 只需声明差异。 |

---

## 3. 适用场景

### 3.1 推荐使用

- 老人端/家属端组件测试（如 `GuardianSpace.vue`）需要真实接口结构的响应体；
- 需要批量、分页、树形数据的列表/大屏类页面测试；
- 需要覆盖异常分支（业务失败码、HTTP 失败、断网、超时、裸拒绝）的用例；
- 需要多个用例共享同一套数据口径、且要与后端保持同步的回归测试；
- 需要统计测试覆盖率时提供稳定、可复现的输入。

### 3.2 不适用

- **本地开发联调**：请用 `src/mock/index.js`（运行时 Mock 服务，见第 9 节）；
- **端到端测试 / 浏览器实测**：应访问真实或 staging 后端；
- **生产代码**：模块位于 `tests/` 下，不应被业务代码 import；
- **需要副作用或持久化的场景**（写入 localStorage、发起真实请求）：工厂是纯函数，不具备这些能力。

---

## 4. 依赖与版本兼容性

### 4.1 运行时依赖

**无第三方运行时依赖。** 模块只使用语言内置能力（`Object.assign`、解构、可选链、`Array.from`），因此：

- 可在任意 ESM 环境中直接 `import`；
- 不依赖 Vue / axios / vitest，也不会被执行环境“污染”；
- 语法为 ES2020，无需 Babel/TypeScript 编译即可运行。

### 4.2 环境与版本

| 项 | 版本 / 要求 | 说明 |
| --- | --- | --- |
| Node.js | ≥ 18（推荐 20+） | 项目 `package.json` 为 `"type": "module"`，Vite 6 要求 Node 18+ |
| 包类型 | ESM | 只能以 `import` 方式加载，不要用 `require()` |
| vitest | `^3.2.4`（当前安装 3.2.7） | 仅测试侧使用，模块本身不依赖 |
| @vue/test-utils | `^2.6.0` | 组件挂载 |
| happy-dom | `^21.0.4` | 测试文件头需 `// @vitest-environment happy-dom` |
| @vitest/coverage-v8 | `^3.2.7` | 覆盖率报告 |
| Vite | `^6.0.7` | 构建/测试底层 |

### 4.3 兼容性边界

- **不要在 `vi.mock` 工厂内部 import 本模块**：`vi.mock` 会提升到文件顶部执行，此时普通 `import` 可能尚未初始化（见 Q1）。
- **不要在工厂内使用 `vi`**：会破坏“纯函数”契约，并让模块无法在 `vi.mock` 之外复用。
- **不要传入 `Date` 对象作为时间字段**：后端返回的是格式化字符串（见注意事项 8）。
- **`createTree` 只支持真正的树**：定义中不能出现循环引用。
- **`createMany` 的 `count` 应为非负整数**：负数会得到空数组，小数会被截断。

---

## 5. 快速上手

```js
// tests/guardian-space.test.js
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import {
  createPendingRecord,
  createTodayPlans,
  installGuardianApiDefaults
} from './helpers/guardian-mocks'

const api = vi.hoisted(() => ({
  getPendingRecord: vi.fn(),
  getTodayPlans: vi.fn()
}))

vi.mock('../src/api/record', () => ({ getPendingRecord: api.getPendingRecord }))
vi.mock('../src/api/elder', () => ({ getTodayPlans: api.getTodayPlans }))

describe('示例', () => {
  beforeEach(() => {
    installGuardianApiDefaults(api, { getElderUser: vi.fn() }, {
      pending: createPendingRecord(),
      todayPlans: createTodayPlans({ total: 3, taken: 1, remaining: 2 })
    })
  })

  it('造一条待确认记录', async () => {
    await expect(api.getPendingRecord()).resolves.toMatchObject({ id: 101 })
  })
})
```

运行：

```bash
npx vitest run tests/guardian-space.test.js
npx vitest run --coverage tests/guardian-space.test.js   # 同时输出覆盖率
```

---

## 6. API 参考

### 6.0 公共约定与参数类型

项目为 JavaScript（无 TypeScript），下表用「习惯类型」描述参数：

| 类型写法 | 含义 |
| --- | --- |
| `object` | 普通对象，作为 `overrides` 浅合并到默认值 |
| `object \| null` | 允许显式传 `null` |
| `function` | 回调/工厂函数 |
| `number` | 数值 |
| `array` | 数组 |
| `string` | 字符串 |

通用约定：

- 所有工厂签名为 `createXxx(overrides = {})`，返回**新对象**（不缓存、不共享引用）。
- `overrides` 是**浅合并**：`{ ...默认值, ...overrides }`。数组、嵌套对象（如 `actions`、`today`）默认会被**整体替换**，只有 `today` 做了合并处理（见 6.5）。
- 必填字段都有默认值，缺省即可用；需要异常/边界时才覆盖。
- 所有工厂都是**同步**的，返回普通对象/数组，不返回 `Promise`。

### 6.1 响应包装（common/Result）

后端统一响应：`{ code, message, data }`，`code = 0` 成功，`code = 1` 失败。

| 函数 | 签名 | 返回 |
| --- | --- | --- |
| `createSuccessResult` | `(data = null)` | `{ code: 0, message: 'success', data }` |
| `createFailResult` | `(message = '操作失败', data = null)` | `{ code: 1, message, data }` |
| `createFailResultWithoutMessage` | `()` | `{ code: 1, data: null }`（用于验证前端兜底文案） |

```js
createFailResult('记录不存在')      // { code: 1, message: '记录不存在', data: null }
createFailResultWithoutMessage()     // { code: 1, data: null }
```

> 注意：后端失败是 `code = 1`，不是 HTTP 状态码。不要写 `{ code: 500 }`。

### 6.2 登录身份

| 函数 | 签名 | 返回 |
| --- | --- | --- |
| `createElderUser` | `(overrides = {})` | `{ id: 1, name: '王秀兰', nickname: '王秀兰', phone: '13800008000' }` |

对齐 `utils/auth.getElderUser()` 的返回。

### 6.3 待确认记录（GET /api/record/pending）

来源：`RecordController.pending()`。无记录时后端返回 `null`，因此「没有待确认」请直接用 `null`，不要造空对象。

| 函数 | 签名 | 默认字段 |
| --- | --- | --- |
| `createPendingRecord` | `(overrides = {})` | `id:101, elderId:1, planId:201, time:'08:00', status:0, medicineName:'二甲双胍缓释片', dosage:'0.5g × 1 片', remindTime:'08:00'` |
| `createPendingRecordWithoutPlan` | `(overrides = {})` | 在上一行基础上置 `planId:null, medicineName:'', dosage:null, remindTime:null` |

```js
createPendingRecord({ id: 202 })
createPendingRecordWithoutPlan({ id: 202 })   // 边界：关联计划缺失
```

### 6.4 今日计划（GET /api/elder/today-plans）

来源：`ElderFamilyController.todayPlans()`。

| 函数 | 签名 | 说明 |
| --- | --- | --- |
| `createTodayPlanItem` | `(overrides = {})` | 单条计划，`state` 缺省或传 `null`/`undefined` 时归一化为 `'pending'`；`stateText` 随 `state` 自动推导 |
| `createTodayPlans` | `(overrides = {})` | 聚合体 `{ date, items, total, taken, remaining }`，`total/taken/remaining` 由 `items` 推导 |
| `createTodayPlansWithAllStates` | `()` | 直接给出五种状态各一条，用于状态文案/计数验证 |
| `PLAN_STATE_TEXT` | 常量 | `{ taken:'已吃', missed:'已漏服', attention:'需关注', pending:'待确认', upcoming:'待吃' }` |

单条默认字段：`{ planId:201, medicineName:'二甲双胍缓释片', dosage:'0.5g × 1 片', remark:'随餐服用', remindTime:'08:00', state:'pending', stateText:'待确认', recordId:null }`。

`createTodayPlans` 的 `overrides` 中 `items` 会被解构出来用于计数；其余字段（如 `total`）可显式覆盖。

```js
createTodayPlanItem({ state: 'taken' })                 // stateText 自动为 '已吃'
createTodayPlanItem({ state: null })                    // state 归一化为 'pending'，stateText '待确认'
createTodayPlans()                                      // { total: 0, taken: 0, remaining: 0 }
createTodayPlans({ items: [item], total: 99 })          // 计数被 total 覆盖为 99
createTodayPlansWithAllStates()                         // 5 条，覆盖 5 种状态
```

`state` 与后端 `resolveState()` 的对应：`taken / missed / attention / pending / upcoming`。

### 6.5 数字健康助手（GET /api/elder/nurse/context、POST /api/elder/nurse/chat）

来源：`ElderNurseService.context()` / `reply()`。

| 函数 | 签名 | 默认要点 |
| --- | --- | --- |
| `createNurseSuggestion` | `(overrides = {})` | `{ label, text }` |
| `createNurseContext` | `(overrides = {})` | `greeting`、`today`、`nextDose`、`overdue`、`streakDays`、`streakText`、`unreadMessages`、`suggestions`、`mood` |
| `createNurseAction` | `(overrides = {})` | `{ type:'emergency', text:'已呼叫家属与社区' }` |
| `createNurseChatResult` | `(overrides = {})` | `intent:'MEDICINE'`、`reply:'下一顿是中午 12 点'`、`escalateLevel:'none'`、`source:'rule'`、`actions:[]`、`suggestions:[...]`、`interactionId:null` |

`createNurseContext` 的 `today` 是**合并**语义：`createNurseContext({ today: { taken: 2 } })` 会保留 `total/pending/remaining` 默认值。顶层其它字段仍是浅合并。

`createNurseChatResult` 的 `actions` / `suggestions` 传数组时**整体替换**默认值：

```js
createNurseContext({ greeting: '早上好' })
createNurseContext({ today: { taken: 2 } })
createNurseChatResult()
createNurseChatResult({ reply: '' })                                  // 边界：空回复
createNurseChatResult({ actions: [createNurseAction()] })
```

### 6.6 确认 / 呼救结果

| 函数 | 签名 | 说明 |
| --- | --- | --- |
| `createConfirmResult` | `(overrides = {})` | `Result.ok(applyConfirm())`；`data` 默认 `{ voiceRecordId:101, asrText:'我吃药了', status:3, moderationResult:0, evidenceType:'voice', idempotent:false }` |
| `createSosResult` | `(overrides = {})` | `Result.ok(eventId)`；`data` 默认 `9001`（Long 事件 id，不是对象） |

```js
createConfirmResult()                        // 成功
createConfirmResult({ data: { idempotent: true } })   // 幂等重放
createSosResult()                            // { code: 0, message: 'success', data: 9001 }
createSosResult({ data: 7 })
```

`VoiceRecord.status` 取值：`0` 待确认、`1` 转录中、`2` 复核中、`3` 已确认、`4` 失败、`5` 需关注、`6` 疑似漏服、`7` 严重漏服、`8` 已跳过。

### 6.7 异常场景

| 函数 | 签名 | 语义 |
| --- | --- | --- |
| `createApiError` | `({ status = 500, message = '服务暂时不可用，请稍后重试', friendlyMessage } = {})` | 有 `response`，请求层/后端业务失败；`friendlyMessage` 默认取 `message` |
| `createNetworkError` | `(message = '无法连接服务器，请确认后端服务已启动')` | 无 `response`，断网 |
| `createTimeoutError` | `()` | `code='ECONNABORTED'`，超时 |
| `createBareRejection` | `()` | `{}`，裸对象拒绝 |
| `createRawError` | `(message = 'boom')` | 原生 `Error`，无 `friendlyMessage`，用于验证组件自带兜底文案 |

```js
createApiError({ status: 500 })              // error.response.status === 500
createNetworkError()                         // 'response' in error === false
createRawError('boom')                       // error.friendlyMessage === undefined
```

### 6.8 通用构造工具

#### `createMany(factory, count, overrides = {})`

批量生成。`overrides` 传对象则每条共用；传函数 `(index, total) => overrides` 可动态生成。

```js
createMany(createTodayPlanItem, 3, (index) => ({ planId: 300 + index }))
// → planId 依次为 300, 301, 302
```

#### `defineFactory(baseFactory, rules = {})`

在基础工厂上叠加自定义字段规则，返回新工厂。`rules` 的值为固定值或函数 `(index, baseData, overrides)`。

```js
const seqPlan = defineFactory(createTodayPlanItem, {
  planId: (index) => 400 + index,
  remark: '按规则生成'
})
seqPlan({}, 2).planId   // 402
seqPlan({}, 2).remark   // '按规则生成'
```

#### `createPaged(items = [], { page = 1, size = 10, total } = {})`

分页响应，字段与 `RecordController.alerts()` / `records()` 一致：**只有** `page / size / records / total`。

- `page` 最小为 `1`；`size` 被夹在 `1..50`（与后端 `Math.min(50, ...)` 一致）；
- 不传 `total` 时默认取 `items.length`。

```js
createPaged([item1, item2], { page: 2, size: 10, total: 25 })
// { page: 2, size: 10, records: [item1, item2], total: 25 }
```

#### `createTreeNode(overrides = {})` / `createTree(definitions = [])`

树形结构，节点为 `{ id, label, children }`（`el-tree` 常用结构）。`createTree` 按嵌套定义递归生成，`children` 缺省视为叶子。

```js
createTree([
  { id: 1, label: '根', children: [{ id: 2, label: '子' }] }
])
// → [{ id: 1, label: '根', children: [{ id: 2, label: '子', children: [] }] }]
```

#### `createElderBundle(overrides = {})`

关联数据：同一老人的身份、待确认记录、今日计划、护士情境，**id 互相咬合**。返回：

```js
{
  user,        // createElderUser()
  pending,     // createPendingRecord({ elderId: user.id })
  todayPlans,  // items[0].planId === pending.planId, items[0].recordId === pending.id
  nurseContext // elderId/nickname 与 user 一致，today 与 todayPlans 计数一致
}
```

`overrides` 支持 `user / pending / items / todayPlans / nurseContext`。返回对象的键与 `installGuardianApiDefaults` 的 `overrides` 一致，可直接展开使用。

```js
const bundle = createElderBundle()
installGuardianApiDefaults(api, authMock, bundle)
```

### 6.9 一键装配 `installGuardianApiDefaults(api, authMock, overrides = {})`

把首屏需要的 6 个接口 mock 一次铺好默认成功值，并设置 `authMock.getElderUser`。详见第 7 节。

---

## 7. 初始化配置项说明

### 7.1 三步装配

```js
// 1) 用 vi.hoisted 定义替身（保证在 vi.mock 提升后仍可用）
const api = vi.hoisted(() => ({
  getPendingRecord: vi.fn(),
  confirmVoiceText: vi.fn(),
  getTodayPlans: vi.fn(),
  getNurseContext: vi.fn(),
  nurseChat: vi.fn(),
  triggerSos: vi.fn()
}))
const authMock = vi.hoisted(() => ({ getElderUser: vi.fn(), clearElderAuth: vi.fn() }))

// 2) 用 vi.mock 把真实模块替换成替身
vi.mock('../src/api/record', () => ({
  getPendingRecord: api.getPendingRecord,
  confirmVoiceText: api.confirmVoiceText
}))
vi.mock('../src/utils/auth', () => ({
  clearElderAuth: authMock.clearElderAuth,
  getElderUser: () => authMock.getElderUser()
}))

// 3) 在 beforeEach 里铺默认值（只写差异）
beforeEach(() => {
  installGuardianApiDefaults(api, authMock, {
    pending: createPendingRecord()
  })
})
```

### 7.2 `installGuardianApiDefaults` 配置项

| 键 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `pending` | `object \| null` | `null` | 待确认记录；默认对齐后端「无记录返回 null」 |
| `todayPlans` | `object` | `createTodayPlans()` | 今日计划聚合体 |
| `nurseContext` | `object` | `createNurseContext()` | 数字健康助手首屏情境 |
| `nurseChat` | `object` | `createNurseChatResult()` | 一次对话结果 |
| `confirm` | `object` | `createConfirmResult()` | 语音确认结果 |
| `sos` | `object` | `createSosResult()` | 呼救结果 |
| `user` | `object` | `createElderUser()` | 写入 `authMock.getElderUser` 的返回值 |

### 7.3 清理约定

- 每个用例前调用 `installGuardianApiDefaults(...)` 重新设置实现，避免上一个用例的 `mockResolvedValueOnce` 残留；
- `vi.clearAllMocks()` 只清调用记录，**不会**移除实现；要彻底重置请用 `vi.resetAllMocks()`，或在 `beforeEach` 重新装配；
- `vi.restoreAllMocks()` 用于还原 `vi.spyOn`（如 `ElMessage`）建立的间谍。

---

## 8. 典型场景示例

以下示例均已通过实际运行校验，可复制到测试文件中使用。

**场景索引（适用场景 / 注意事项）**

| 场景 | 适用场景 | 注意事项 |
| --- | --- | --- |
| 1 基础初始化配置 | 新测试文件首次装配接口 mock | `api` 必须是 `vi.fn()`，否则报 `mockResolvedValue is not a function` |
| 2 单条 Mock 数据生成 | 只需一两条数据、快速验证字段 | 「无待确认」用 `null`，不要造空对象 |
| 3 批量数据生成 | 列表、分页、压测式造数 | `overrides` 传函数才能按序号动态生成；`count` 建议非负整数 |
| 4 自定义字段规则 | 同一工厂需要差异化字段（递增 id 等） | 返回**新工厂**，原工厂不受影响；固定值与函数规则可混用 |
| 5 关联数据生成 | 首屏聚合多个接口且 id 需咬合 | 修改 `pending.planId` 后记得同步 `items[0].planId` |
| 6 分页结构 Mock | 列表页、大屏分页 | `size` 被夹在 `1..50`；后端没有的字段不要加 |
| 7 树形结构 Mock | `el-tree`、级联选择 | 定义必须是真正的树，不支持循环引用 |
| 8 异常与边界场景 | 失败码 / 断网 / 超时 / 空回复分支 | 业务失败用 `createFailResult`，HTTP 错误用 `createApiError`，别混用 |
| 9 异步 Mock 场景 | 加载态、超时、请求序列 | 工厂是同步纯函数，异步语义由 `vi.fn()` 控制；`Once` 序列需每用例重置 |
| 10 业务模块集成 | 组件挂载 + 真实接口结构 | 3D/语音需降级替身，完整实现见 `tests/guardian-space.test.js` |
| 11 完整 vitest 用例 | 直接作为示例测试运行 | 保存为 `*.test.js` 后 `npx vitest run <文件>` 验证 |

### 场景 1：基础初始化配置

见第 7.1 节完整三步。最小版本：

```js
import { vi } from 'vitest'
import { createPendingRecord, createTodayPlans, installGuardianApiDefaults } from './helpers/guardian-mocks'

installGuardianApiDefaults(api, authMock, {
  pending: createPendingRecord(),
  todayPlans: createTodayPlans({ total: 3, taken: 1, remaining: 2 })
})
```

### 场景 2：单条 Mock 数据生成

```js
import { createPendingRecord, createPendingRecordWithoutPlan } from './helpers/guardian-mocks'

const normal = createPendingRecord()
// { id: 101, elderId: 1, planId: 201, time: '08:00', status: 0,
//   medicineName: '二甲双胍缓释片', dosage: '0.5g × 1 片', remindTime: '08:00' }

const edge = createPendingRecordWithoutPlan({ id: 202 })
// { id: 202, planId: null, medicineName: '', dosage: null, remindTime: null, ... }
```

### 场景 3：批量数据生成

```js
import { createMany, createTodayPlanItem } from './helpers/guardian-mocks'

// 固定覆盖：每条都一样
const same = createMany(createTodayPlanItem, 3)

// 动态覆盖：用函数按序号生成递增 id
const seq = createMany(createTodayPlanItem, 3, (index) => ({ planId: 300 + index }))
seq.map((item) => item.planId)   // [300, 301, 302]
```

### 场景 4：自定义字段规则配置

```js
import { defineFactory, createPendingRecord } from './helpers/guardian-mocks'

// 规则值可以是固定值，也可以是函数 (index, baseData, overrides)
const withSeqId = defineFactory(createPendingRecord, {
  id: (index) => 500 + index,
  dosage: '自定义剂量'
})

withSeqId({}, 0).id      // 500
withSeqId({}, 1).id      // 501
withSeqId({}, 1).dosage  // '自定义剂量'
```

### 场景 5：关联数据生成

```js
import { createElderBundle } from './helpers/guardian-mocks'

const bundle = createElderBundle()
bundle.user.id                        // 1
bundle.pending.elderId                // 1（与 user 一致）
bundle.todayPlans.items[0].planId     // 201（与 pending.planId 一致）
bundle.todayPlans.items[0].recordId   // 101（与 pending.id 一致）
bundle.nurseContext.today.total       // 1（与 todayPlans.total 一致）
```

### 场景 6：分页结构 Mock

```js
import { createMany, createTodayPlanItem, createPaged } from './helpers/guardian-mocks'

const all = createMany(createTodayPlanItem, 25, (index) => ({ planId: 1000 + index }))
const page2 = createPaged(all.slice(10, 20), { page: 2, size: 10, total: 25 })
page2.page     // 2
page2.size     // 10
page2.records.length  // 10
page2.total    // 25

// 边界：非法入参会被夹紧
createPaged([], { page: 0, size: 999 }).size   // 50
```

### 场景 7：树形结构 Mock

```js
import { createTree, createTreeNode } from './helpers/guardian-mocks'

const tree = createTree([
  {
    id: 1,
    label: '长者守护',
    children: [
      { id: 11, label: '用药确认' },
      { id: 12, label: '紧急呼救', children: [{ id: 121, label: '联系家属' }] }
    ]
  },
  { id: 2, label: '儿童守护' }
])

tree[0].children[1].children[0].id   // 121
createTreeNode().children             // []
```

### 场景 8：异常与边界场景

```js
import {
  createApiError,
  createNetworkError,
  createFailResult,
  createFailResultWithoutMessage,
  createNurseChatResult,
  createConfirmResult
} from './helpers/guardian-mocks'

// 后端业务失败（code=1），组件走 message 分支
api.confirmVoiceText.mockResolvedValue(createFailResult('记录不存在'))
// 后端只给 code，组件走兜底文案
api.confirmVoiceText.mockResolvedValue(createFailResultWithoutMessage())
// 有响应的失败（组件判为“有响应”，不显示断网文案）
api.getPendingRecord.mockRejectedValue(createApiError({ status: 500 }))
// 断网（无 response）
api.getPendingRecord.mockRejectedValue(createNetworkError())
// 空回复边界
api.nurseChat.mockResolvedValue(createNurseChatResult({ reply: '' }))
// 幂等确认
api.confirmVoiceText.mockResolvedValue(createConfirmResult({ data: { idempotent: true } }))
```

### 场景 9：异步 Mock 场景

工厂本身是同步纯函数，**异步语义属于测试装配层**，用 `vi.fn()` 控制时序与拒绝。

```js
import { vi } from 'vitest'
import {
  createApiError,
  createConfirmResult,
  createNurseChatResult,
  createNurseContext,
  createTimeoutError
} from './helpers/guardian-mocks'

// 9.1 延迟返回：先呈现加载态，再拿到数据
api.getNurseContext.mockImplementation(async () => {
  await new Promise((resolve) => setTimeout(resolve, 0))
  return createNurseContext({ greeting: '中午好' })
})
await expect(api.getNurseContext()).resolves.toMatchObject({ greeting: '中午好' })

// 9.2 超时：请求层对 ECONNABORTED 有单独文案
api.nurseChat.mockRejectedValueOnce(createTimeoutError())
await expect(api.nurseChat()).rejects.toMatchObject({ code: 'ECONNABORTED' })

// 9.3 一次性序列：第一次成功、第二次 500
api.confirmVoiceText
  .mockResolvedValueOnce(createConfirmResult())
  .mockRejectedValueOnce(createApiError({ status: 500 }))
await expect(api.confirmVoiceText()).resolves.toMatchObject({ code: 0 })
await expect(api.confirmVoiceText()).rejects.toMatchObject({ response: { status: 500 } })

// 9.4 需要精确控制时间时再用假计时器
// vi.useFakeTimers(); vi.advanceTimersByTimeAsync(300); vi.useRealTimers()
```

> 提示：`mockResolvedValueOnce` 的序列会被逐个消费，请在 `beforeEach` 重新装配，避免用例间串味。

### 场景 10：与现有业务模块集成（GuardianSpace.vue）

下面是集成骨架（精简自 `tests/guardian-space.test.js`）。3D 与语音替身可按文末说明补上后即可直接运行：

```js
// @vitest-environment happy-dom
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createMemoryHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import {
  createNurseContext,
  createPendingRecord,
  createTodayPlans,
  installGuardianApiDefaults
} from './helpers/guardian-mocks'

const api = vi.hoisted(() => ({
  getPendingRecord: vi.fn(),
  confirmVoiceText: vi.fn(),
  getTodayPlans: vi.fn(),
  getNurseContext: vi.fn(),
  nurseChat: vi.fn(),
  triggerSos: vi.fn()
}))
const authMock = vi.hoisted(() => ({ getElderUser: vi.fn(), clearElderAuth: vi.fn() }))

vi.mock('../src/api/record', () => ({
  getPendingRecord: api.getPendingRecord,
  confirmVoiceText: api.confirmVoiceText
}))
vi.mock('../src/api/elder', () => ({ getTodayPlans: api.getTodayPlans }))
vi.mock('../src/api/elderNurse', () => ({
  getNurseContext: api.getNurseContext,
  nurseChat: api.nurseChat
}))
vi.mock('../src/api/emergency', () => ({ triggerSos: api.triggerSos }))
vi.mock('../src/utils/auth', () => ({
  clearElderAuth: authMock.clearElderAuth,
  getElderUser: () => authMock.getElderUser()
}))

const GuardianSpace = (await import('../src/views/GuardianSpace.vue')).default
const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/guardian', component: { template: '<div />' } }]
})

describe('GuardianSpace 集成示例', () => {
  beforeEach(() => {
    installGuardianApiDefaults(api, authMock, {
      pending: createPendingRecord(),
      todayPlans: createTodayPlans({ total: 3, taken: 1, remaining: 2 }),
      nurseContext: createNurseContext({ suggestions: [] })
    })
  })

  it('首屏渲染今日进度与三个主操作', async () => {
    await router.push('/guardian')
    await router.isReady()
    const wrapper = mount(GuardianSpace, { global: { plugins: [router, ElementPlus] } })
    await flushPromises()

    expect(wrapper.find('.g-summary').text()).toContain('今天共 3 次药')
    expect(wrapper.findAll('.g-key')).toHaveLength(3)
    wrapper.unmount()
  })
})
```

> 3D 形象与语音识别在 happy-dom 下不可用，真实套件用 `vi.mock` 做了降级替身，完整实现见 `tests/guardian-space.test.js`。

### 场景 11：完整 vitest 用例（可直接保存为 `tests/guardian-mocks.example.test.js`）

```js
// @vitest-environment happy-dom
import { describe, it, expect, vi } from 'vitest'
import {
  createMany,
  createElderBundle,
  createNurseChatResult,
  createPaged,
  createPendingRecord,
  createTodayPlanItem,
  createTodayPlans,
  installGuardianApiDefaults
} from './helpers/guardian-mocks'

const api = vi.hoisted(() => ({
  getPendingRecord: vi.fn(),
  getTodayPlans: vi.fn(),
  getNurseContext: vi.fn(),
  nurseChat: vi.fn(),
  confirmVoiceText: vi.fn(),
  triggerSos: vi.fn()
}))
const authMock = vi.hoisted(() => ({ getElderUser: vi.fn(), clearElderAuth: vi.fn() }))

describe('guardian-mocks 示例', () => {
  it('一键装配默认值', async () => {
    installGuardianApiDefaults(api, authMock, { pending: createPendingRecord() })
    await expect(api.getPendingRecord()).resolves.toMatchObject({ id: 101 })
  })

  it('批量与分页', () => {
    const items = createMany(createTodayPlanItem, 25, (index) => ({ planId: 1000 + index }))
    const page = createPaged(items.slice(10, 20), { page: 2, size: 10, total: 25 })
    expect(page.records).toHaveLength(10)
    expect(page.total).toBe(25)
  })

  it('关联数据 id 一致', () => {
    const bundle = createElderBundle()
    expect(bundle.pending.elderId).toBe(bundle.user.id)
    expect(bundle.todayPlans.items[0].recordId).toBe(bundle.pending.id)
  })

  it('复杂场景：空回复走兜底', () => {
    const chat = createNurseChatResult({ reply: '' })
    expect(chat.reply || '我在听，您慢慢说。').toBe('我在听，您慢慢说。')
  })

  it('今日计划聚合计数', () => {
    const plans = createTodayPlans({ items: [createTodayPlanItem({ state: 'taken' })] })
    expect(plans.taken).toBe(1)
    expect(plans.remaining).toBe(0)
  })
})
```

---

## 9. 与项目现有 Mock 工具的差异对比

项目里目前存在三类「造数据」方式：

| 维度 | `src/mock/index.js` | 测试内联 `vi.mock` 字面量 | `tests/helpers/guardian-mocks.js` |
| --- | --- | --- | --- |
| 定位 | 本地**联调**用的运行时 Mock 服务 | 单个测试文件内的临时数据 | **测试数据工厂**，可跨文件复用 |
| 生效方式 | `config.js` 里 `USE_MOCK = true`，接口层直接返回 | `vi.mock` 替换模块 | `import` 进测试，喂给 `vi.fn()` |
| 状态 | **有状态**：`savePlan` 会改写内部 `plans` 数组，还有 300ms `delay` | 无状态，每次手写 | 无状态，纯函数 |
| 数据规模 | 固定 3 条计划、3 条预警，手写 | 每个用例一份字面量 | 批量/树形/分页按需生成 |
| 结构忠实度 | 按实体手写，可能落后于接口 | 容易漏字段、写错 `code` | 按 Controller/Service 逐字段对齐，注释标来源 |
| 异常场景 | 只有成功路径 `delay(...)` | 常常只有成功值 | 有响应失败 / 断网 / 超时 / 裸拒绝 / 无 message 失败 |
| 复用性 | 全局共享，但仅覆盖计划/预警 | 不可复用 | `overrides` 可覆盖，工厂可组合 |
| 适用阶段 | 开发联调 | 临时验证 | 单元测试 / 回归测试 / 覆盖率 |

结论：**三者不冲突**。联调继续用 `src/mock/index.js`；测试里需要真实结构的数据时用 `guardian-mocks.js`；不要再新写内联字面量。

---

## 10. 最佳实践指南

1. **结构忠实优先**：测试失败时先怀疑用例断言或组件实现，不要为了让测试变绿去改工厂默认值。
2. **只覆盖差异字段**：`createPendingRecord({ status: 5 })` 而不是重写整条数据，减少维护面。
3. **每个用例重新装配**：在 `beforeEach` 调用 `installGuardianApiDefaults`，不要依赖上一个用例留下的实现。
4. **按语义选异常工厂**：业务失败用 `createFailResult`，HTTP/后端错误用 `createApiError`，断网用 `createNetworkError`，超时用 `createTimeoutError`。
5. **数据与异步分离**：工厂负责「长什么样」，`vi.fn()` 负责「什么时候回来、是否拒绝」。
6. **复杂结构用组合工具**：批量用 `createMany`，带规则用 `defineFactory`，关联数据用 `createElderBundle`，避免手写多层嵌套。
7. **断言用结构匹配**：`expect(x).toMatchObject({...})` 比全量 `toEqual` 更耐字段增减。
8. **覆盖率统计要显式包含 helper**：vitest 默认排除 `tests/**`（见 Q7），统计本模块需覆盖 `include/exclude`。
9. **文档与代码同改**：新增/修改工厂必须同步更新本文档（见第 13 节）。

---

## 11. 注意事项与边界限制

1. **`overrides` 是浅合并**：`createNurseChatResult({ suggestions: [x] })` 会**整体替换**默认 suggestions，不是追加。需要追加时先展开：`{ suggestions: [...createNurseChatResult().suggestions, x] }`。
2. **`today` 是唯一做合并的嵌套字段**：`createNurseContext({ today: { taken: 2 } })` 保留其余 today 字段；其它嵌套对象没有这个待遇。
3. **失败码是 `1` 不是 `500`**：`createFailResult()` / `createFailResultWithoutMessage()`；HTTP 状态在 `createApiError({ status })` 的 `response.status` 上。
4. **`createPaged` 只表达后端已有字段**：`page / size / records / total`，不要加后端没有的 `pages` 等字段，除非你明确知道消费方接受。
5. **工厂只造数据，不替代 `vi.mock`**：仍需先用 `vi.mock(...)` 把模块替换掉，再让 `vi.fn()` 返回工厂数据。
6. **不要在工厂里写 `vi`**：模块保持零 vitest 依赖，才能在任意位置 import，也避免 `vi.mock` 提升（hoisting）带来的 `undefined`。
7. **`installGuardianApiDefaults` 的入参必须是 `vi.fn()`**：否则报 `mockResolvedValue is not a function`。
8. **时间字段是字符串**：`remindTime: '08:00'`、`date: 'YYYY-MM-DD'`，与后端格式化后一致，不要传 `Date` 对象。
9. **数组默认值每次都是新引用**：工厂返回新对象，可安全地在一个用例里修改而不污染其它用例（但不要反向依赖这一点去共享状态）。
10. **`state` 归一化**：`createTodayPlanItem({ state: null })` 会把 `state` 归一化为 `'pending'`，`stateText` 为「待确认」；未知 `state` 值会原样保留，`stateText` 回退为「待吃」。
11. **`createMany` 的 `count` 边界**：负数得到空数组，小数会被截断为整数；`factory` 返回 `null` 不会被拦截，调用方需自行校验。
12. **`createTree` 不支持循环引用**：定义必须是真正的树，否则递归不会终止。

---

## 12. 常见问题排查

**Q1：在 `vi.mock` 工厂里 import 本模块，运行时拿到 `undefined`？**
`vi.mock` 的工厂会被提升到文件顶部执行，此时普通 `import` 可能还未初始化。本模块是纯数据模块，请**在 `vi.mock` 之外**正常 `import`，只在测试体里调用。

**Q2：`installGuardianApiDefaults` 报 `...mockResolvedValue is not a function`？**
传入的 `api.getPendingRecord` 等不是 `vi.fn()`。检查 `vi.mock` 工厂返回的对象是否用了 `api.xxx`（`vi.hoisted` 出来的 `vi.fn()`）。

**Q3：覆盖了 `actions` / `suggestions` 却没生效？**
这两个是数组，浅合并是整体替换。确认是否真的传了；若想在默认基础上追加，用展开写法（见注意事项 1）。

**Q4：组件读到 `undefined`，断言失败？**
对照后端返回结构检查字段名。本模块按 Controller/Service 构造，若组件与后端字段不一致，那是组件的问题，不要改工厂去迁就。

**Q5：`createSosResult().data` 为什么是数字？**
后端 `POST /api/emergency/sos` 返回 `Result.ok(eventId)`，`data` 是 Long 型事件 id，不是对象。

**Q6：分页 `size` 传 100 没生效？**
后端限制 `size = min(50, max(1, size))`，工厂同样夹紧到 `1..50`。

**Q7：覆盖率报告里没有本模块？**
vitest 默认 `coverage.exclude` 含 `test?(s)/**`，会连带排除 `tests/helpers`。需要显式覆盖 include 与 exclude：

```bash
npx vitest run --coverage tests/guardian-mocks.test.js \
  --coverage.include="tests/helpers/guardian-mocks.js" \
  --coverage.exclude="coverage/**" \
  --coverage.exclude="**/node_modules/**"
```

**Q8：能否在测试里改工厂返回值？**
可以，返回值是普通对象。但建议只在单个用例内改，改完在 `beforeEach` 重新装配，避免用例间互相影响。

**Q9：为什么不在工厂里直接返回 Promise，省掉异步样板？**
工厂要保持纯数据、可组合（如 `createMany` 需要同步遍历）。异步时序由 `vi.fn()` 承载，职责更清晰，也便于测试加载态与竞态。

---

## 13. 规范约定

- 新增工厂统一命名 `createXxx(overrides = {})`，注释标明对应后端接口/方法。
- 枚举值（`state`、`status`）必须与后端常量一致，并在注释中写出取值含义。
- 保持模块**零 vitest 依赖**、**零副作用**。
- 新增通用工具放「通用构造工具」小节，业务数据工厂放对应业务小节。
- 文档与代码同改：改了工厂默认值，必须同步更新本文档。
