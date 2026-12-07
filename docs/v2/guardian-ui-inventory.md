# Phase 0 · Guardian UI 与路由盘点

> 目标：列清「数字守护空间」相关页面、组件、状态流与测试覆盖，作为 Phase 1 前端重构输入。

## 1. 页面与组件

| 类型 | 文件 | 行数 | 作用 | 关键依赖 |
| --- | --- | --- | --- | --- |
| 页面 | `views/GuardianSpace.vue` | 938 | 老人端主入口：用药确认 / SOS / 语音问答 + 3D 形象 | 老人端 API、`careModes`、`useSpeech`、`Avatar3D` |
| 页面 | `views/GuardianModeSettings.vue` | 260 | 守护模式配置（大字/语音/提醒） | `useElderStore`、`careModes` |
| 页面 | `views/ElderlyConfirm.vue` | - | 老人端用药确认独立页 | 老人端 API |
| 页面 | `views/ElderLoginView.vue` | - | 老人端登录 | `setElderAuth` |
| 组件 | `components/Avatar3D.vue` | - | 3D 数字伙伴（three.js） | WebGL，测试中 stub |
| 组件 | `components/SosAlertWatcher.vue` | - | SOS 事件监听 | SSE / emergency API |
| 组件 | `components/CareContextPanel.vue` | - | 右侧照护对象上下文 | `useCareContext` |
| 配置 | `config/careModes.js` | 259 | 守护模式演示配置 | localStorage |
| Store | `stores/elder.js` | 181 | 当前老人单例 | localStorage |
| Composable | `composables/useCareContext.js` | 210 | 照护上下文刷新 | `useElderStore().activeElderId` |
| Composable | `composables/useSpeech.js` | - | 语音识别/播报 | 浏览器 Speech API |

## 2. 路由表（`router/index.js`）

- 路由总数约 45 条（`router/index.js`，353 行）。
- 与 Guardian 相关：

| 路径 | 名称 | 组件 | meta |
| --- | --- | --- | --- |
| `/guardian` | GuardianSpace | `views/GuardianSpace.vue` | `standalone: true, requiresElder: true`（`:274-277`） |
| `/guardian-modes` | GuardianModeSettings | `views/GuardianModeSettings.vue` | 无角色限制（`:267-270`） |
| `/elderly` | ElderlyConfirm | `views/ElderlyConfirm.vue` | `standalone: true, requiresElder: true`（`:281-284`） |
| `/elder-login` | ElderLogin | `views/ElderLoginView.vue` | `standalone: true`（`:21-24`） |

- 守卫逻辑：`:307-346`；`requiresElder` 时若无 `getElderToken()` 跳 `/elder-login`（`:319-320`）。
- `事实`：`/guardian-modes` 未设 `requiresElder`，任何登录态都可能进入；其内部再取 `useElderStore`，未绑定老人时行为待补证。

## 3. 状态流（GuardianSpace）

```
getElderUser() ──► elderId
   │                 ├─► readCareMode(elderId) ─► mode（演示配置）
   │                 └─► sessionId / triggerSos(elderName, elderId)
   ├─► getPendingRecord() ──► confirmVoiceText(pending.id, command)
   ├─► getTodayPlans() ─────► 今日进度
   ├─► getNurseContext() ──► 问候语/建议
   └─► nurseChat(text, sessionId)
```

- 全部状态都是组件内 `ref`，无 Pinia；跨页一致性靠 `stores/elder.js` 模块单例。
- `退出登录` 调用 `clearElderAuth()` 并跳登录页（`:325`）。

## 4. `careModes.js` 性质判定

- `事实`：259 行，导出 `readCareMode`/`saveCareMode` 等，存储 key `guardian-care-mode:${id|guest}`（`:233-236`）。
- `事实`：无任何后端请求，纯 localStorage；多设备不同步，清除浏览器数据即丢失。
- `结论`：**不能作为真正的多人群业务策略**，只是演示开关。V2.0 需要服务端 `care_mode`/subject profile 接口承接。

## 5. 测试覆盖现状

- `ylysh-web/tests/guardian-space.test.js`：35312 字节，覆盖首屏、用药确认、SOS、语音、适老化工具、3D 降级等（上一轮实测通过）。
- `ylysh-web/tests/guardian-mode-settings.test.js`：4881 字节。
- `ylysh-web/tests/care-modes.test.js`：5935 字节。
- `ylysh-web/tests/guardian-mocks.test.js` + `guardian-mocks.example.test.js`：Mock 工厂与示例。
- `ylysh-web/tests/offline-sos.test.js`：离线补发场景。
- `待补证`：上述用例总数与全量通过情况本轮未重跑；`careModes` 的服务端化改造需要新增用例。

## 6. Phase 1 前端重构边界

1. 先抽出「主体层」：`useCareSubjectStore`（或 composable），统一 `subjectType + subjectId`，`GuardianSpace`/`GuardianModeSettings` 改为消费它。
2. `careModes.js` 改为「服务端配置 + 本地缓存兜底」，保留现有 key 作为兼容只读。
3. `GuardianSpace` 的 API 调用加一层适配：`subjectType='elder'` 时走现有老人端接口，其他类型走新接口。
4. 路由 meta 从 `requiresElder` 演进为 `requiresSubject`，但保留旧值兼容。
5. 3D/语音/适老化工具条为纯展示逻辑，重构时不得改变其可访问性行为（a11y 门禁守着）。
