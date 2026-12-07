# Phase 0 · Elder 强耦合清单

> 目标：列出所有把「老人」当作唯一主体的代码点，作为 CareSubject 统一主体适配层的改造输入。
> 标注：`事实` = 代码可复核；`待补证` = 需运行期确认。

## 1. 后端身份模型耦合（根因）

- `事实`：老人端 token 的 subject 直接是 `elder.id`（`AuthController.java:155`），拦截器把它写入 `UserContext.userId`（`AuthInterceptor.java:74`）。因此**全后端只有 `elder` 一个照护主体**，没有 guardian/caregiver 主体表。
- `事实`：`UserContext` 角色常量为 `family/elder/community/admin`（`UserContext.java:11-17`），无 `guardian`。
- `事实`：`AuthorizationService.canAccess` 的 `elder` 分支只允许 `actorId == elderId`（`AuthorizationService.java:82-84`），即「老人只能看自己」，无法表达「照护人代理老人」。
- `事实`：`familyAllowed` 通过 `family_elder` 绑定 + `caregiver_authorization` 授权表达家属/照护人权限（`:362-379`），但主体类型仍是 `family`，不是独立 guardian。
- `事实`：平台无 `guardian`、`care-mode`、`subject-profile` 相关的后端实体或接口（迁移清单 V1–V40 无对应脚本，控制器前缀表无对应端）。

## 2. 前端引用 elder 概念的文件（29 个）

来源：`Grep useElderStore|activeElderId|elder-token|ylysh_elder|readCareMode|getElderUser|clearElderAuth|requiresElder|/elder-login|/elderly|/guardian`。

### 2.1 核心（必须改造）

| 文件 | 耦合点 | 证据 |
| --- | --- | --- |
| `views/GuardianSpace.vue` | 直接读老人身份与老人端接口 | `:23-26` import；`:31` `getElderUser()`；`:39` `readCareMode(elderId)`；`:127/184/221/259/308` 老人端 API；`:221` `triggerSos(elderName, elderId)`；`:325` `clearElderAuth()` |
| `views/GuardianModeSettings.vue` | 用 elder store 的 `elder.id` 作 key | `:11,14` `useElderStore`；`:16,23` `readCareMode`；`:37` `saveCareMode(elder.id, key)` |
| `config/careModes.js` | 纯前端演示配置，主体是 elderId/guest | `:233-236` localStorage key `guardian-care-mode:${id\|guest}`；无服务端同步 |
| `stores/elder.js` | 全局「当前老人」单例 | `:12` `ACTIVE_KEY='ylysh-active-elder'`；`:43-44` elders/activeElderId；`:167-181` 导出 |
| `composables/useCareContext.js` | 上下文刷新取 `activeElderId` | `:144` `useElderStore().activeElderId` |
| `router/index.js` | `/guardian`、`/elderly` 要求老人登录 | `:274-277` `requiresElder`；`:281-284`；守卫 `:319-320` `getElderToken()` |
| `utils/auth.js` | 老人登录态与家属态分库存储 | `:6-7` `ylysh_elder_token/user`；`:50-70` 读写清 |
| `api/request.js` | 按 URL 选择老人/家属/社区/管理员 token | `:7-14` `isElderApi`；`:78-86` token 选择 |

### 2.2 次要（数据展示层，随适配层调整）

`App.vue`、`HomeIndex.vue`、`Dashboard.vue`、`RecordList.vue`、`AgentAssistant.vue`、`ElderBind.vue`、`FamilyReminder.vue`、`CaregiverSupport.vue`、`TravelPack.vue`、`HealthTrack.vue`、`components/CareContextPanel.vue`、`components/FollowUpPanel.vue`、`components/VitalsPanel.vue`、`components/AiRobot.vue`、`components/DemoGuide.vue`、`views/ElderlyConfirm.vue`、`views/ElderLoginView.vue`、`views/LoginView.vue`、`views/CommunityLoginView.vue`、`views/AdminLoginView.vue`、`utils/pageTheme.js`。

- `事实`：`HomeIndex.vue` 3464 行、`Dashboard.vue` 2845 行，是最大的两个页面；`Dashboard.vue` 不依赖 elder store，`activeElderId` 来自风险接口（`Dashboard.vue:31,223,245`）。
- `待补证`：这些页面中哪些真正读取 `activeElderId`、哪些只是字符串引用，需要逐文件扫描后再定改造范围。

## 3. GuardianSpace 逐行耦合（改造主目标）

| 行 | 代码 | 问题 |
| --- | --- | --- |
| `:23-26` | `import { getTodayPlans } from '../api/elder'` 等 | 直接依赖老人端接口 |
| `:31-33` | `getElderUser()` / `elderId` | 身份来自老人端本地缓存 |
| `:39` | `readCareMode(elderId)` | 模式配置按老人 id 存 localStorage |
| `:127` | `getPendingRecord(silent)` | 老人端待确认接口 |
| `:157` | `confirmVoiceText(pending.value.id, command)` | 老人端确认接口 |
| `:184` | `getTodayPlans()` | 老人端今日计划 |
| `:221` | `triggerSos(elderName, elderId)` | 呼救参数来自老人身份 |
| `:241` | `sessionId = guardian-${elderId}-${Date.now()}` | 会话 id 绑老人 |
| `:259` | `nurseChat(content, sessionId)` | 数字护士会话 |
| `:308` | `getNurseContext()` | 老人端情境 |
| `:325` | `clearElderAuth()` | 退出清老人登录态 |

- `结论`：`GuardianSpace.vue` 名义上是「数字守护空间」，实现上仍是「老人端主页」。V2.0 必须引入统一主体适配层，把「当前照护对象」从 `elderId` 抽象为 `careSubjectId`，否则无法支持「照护人代老人查看/操作」。

## 4. GuardianModeSettings 逐行耦合

| 行 | 代码 | 问题 |
| --- | --- | --- |
| `:11,14` | `useElderStore` / `activeElder` | 配置主体是老人 |
| `:16,23` | `readCareMode` | 读 localStorage 演示配置 |
| `:37` | `saveCareMode(elder.id, key)` | 以 `elder.id` 为 key 保存 |

- `结论`：守护模式目前是「前端演示开关」，不是服务端策略。多人群（老人/家属/社区）无法各自有独立模式，也无法服务端下发。

## 5. 平台能力缺口（V2.0 需新增）

1. 无 `care_subject` 统一主体表（老人/家属/社区/照护人）。
2. 无 `guardian`/`care_mode`/`subject_profile` 接口。
3. 无「照护人代理老人」的对象级授权表达（现有 `family_elder` + `caregiver_authorization` 只覆盖家属）。
4. 无设备/会话与主体的绑定关系（`sessionId` 只是前端字符串）。
5. `待补证`：`caregiver_authorization` 的 `grantee_type` 是否已预留非家属类型。

## 6. 改造边界建议

- 第一阶段**只抽象前端主体层**：新增 `useCareSubjectStore`，把 `activeElderId` 替换为 `activeSubjectId`，`elderId` 作为 `subjectType='elder'` 的特例；`GuardianSpace.vue`/`GuardianModeSettings.vue` 改为从主体层取参。
- 第二阶段**后端引入 CareSubject 只读视图**，先兼容现有 `elder` 接口，再逐步迁移。
- 未确认主体模型前，不得改 `UserContext` 角色常量与拦截器端隔离，否则会影响既有家属/老人登录。
