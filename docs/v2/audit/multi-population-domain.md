# Phase 0 · 多人群业务模型与隐私合规审计（V2.0）

> 审计对象：长者 / 儿童 / 青少年 / 心智障碍与沟通支持需求人群四类初始交互模式。
> 基线：分支 `main`，HEAD `04e8c3e`（全部行号以该提交为准，只读核对）。
> 输入：`docs/v2/care-subject-domain.md`、`docs/v2/authorization-matrix.md`、`docs/v2/elder-coupling-inventory.md`、`docs/v2/guardian-ui-inventory.md`。
> 口径：`事实` = 代码/迁移可复核；`待补证` = 需运行期或线上确认。**本轮未修改任何业务代码。**
> 上一版本文档（版本 E，基线 `26949f7`）已被本文件替代。

---

## 0. 结论摘要表

| 编号 | 结论 | 状态 | 最高优先级 |
| --- | --- | --- | --- |
| C-01 | 后端**唯一照护主体是 `elder`**，无 CareSubject / CareRelationship / CareProfile / CarePolicy 实体或表；四类人群在后端是同一套 `elder_id` 数据模型 | 部分实现（仅长者） | **P0** |
| C-02 | 四类人群**确已被实现为四套前端主题**：`careModes.js` 只换文案/配色/CSS，`GuardianSpace.vue` 无任何按模式的行为分支 | 仅有前端展示 | **P0** |
| C-03 | 守护模式配置存 localStorage（`guardian-care-mode:*`），无服务端人群策略表，多设备不同步、清缓存即丢 | 仅前端展示 | **P0** |
| C-04 | 无 `guardian` / 照护人主体：`CaregiverAuthorization.granteeType` 仅 `FAMILY/COMMUNITY`，`family_elder` 仅表达家属↔老人 | 尚未实现 | **P0** |
| C-05 | 授权模型**只判不放**：`grant/revoke/activeGrants` 已实现但**无任何控制器/接口调用**，发放只能直接改库 | 部分实现 | **P0** |
| C-06 | 无通用 `ConsentRecord`：仅 `family_user.privacy_consent_at`（V37）与定位域 `consent_by`；老人/社区/管理员无同意记录 | 部分实现 | **P0** |
| C-07 | 定位默认同意被写成「家属默认授权（演示）」并默认开启，属于**伪造同意主体** | 仅模拟数据 | **P0** |
| C-08 | 家属绑定生效即默认可读**全部数据域（含位置、照片）**，儿童/心智障碍人群的位置与影像无最小化保护 | 部分实现 | **P1** |
| C-09 | 无年龄/人群判定与分人群风险策略：剂量规则仅 `age>=75` 老年提示，`weightKg` 字段存在但规则明确「体重不参与当前规则」 | 部分实现 | **P1** |
| C-10 | 无知情同意能力评估 / 代理同意（guardianship consent），未成年人、认知障碍人群的「谁有权同意」无模型 | 尚未实现 | **P0** |
| C-11 | 交互偏好零散：仅 `elder_agent_preference`（称呼/忌讳），无沟通方式、支持需求、辅助技术（AAC）偏好 | 部分实现 | **P1** |
| C-12 | 隐私协议正文仅一句「未成年人由监护人同意」，无分人群告知与同意粒度 | 仅有前端展示 | **P1** |

**一句话判定**：当前实现**确实把四类人群简单处理成四套前端主题**（文案 + 配色 + 安全提示文案），底层授权、隐私、同意、风险策略完全共用长者模型，未做任何人群区分。

---

## 1. 现状主体模型

### 1.1 后端主体：只有 elder

| 证据 | 内容 |
| --- | --- |
| `src/main/java/com/example/ylysh/entity/Elder.java:19` | `@TableName("elder")`，注释「老人信息」 |
| `Elder.java:24-54` | 字段：`name / age(Integer) / phone / community / homeLng / homeLat / homeAddress / username / password / bindCode`；**无 `subjectType`、无 `supportNeed`、无 `communicationPreference`、无 `guardianId`、无 `birthDate`** |
| `src/main/resources/db/migration/V1__baseline.sql:102` | `age int(11) DEFAULT NULL`；`:104` `community ... DEFAULT '朝阳社区'` |
| `controller/AuthController.java:155` | 老人端 token 的 subject = `elder.getId()` |
| `config/AuthInterceptor.java:74` | 拦截器把该 subject 写入 `UserContext.userId`，故老人端 `UserContext.getUserId()` 即 elderId |
| `common/UserContext.java:11-17` | 角色常量仅 `family/elder/community/admin`，**无 guardian/caregiver** |

`现状`：全后端只有 `elder` 一个照护对象；`age` 是唯一与人群有关的字段，且只在剂量规则里作为「≥75 岁」阈值使用（见 §5.3）。

### 1.2 关系、档案、偏好、授权表

| 表 / 实体 | 证据 | 现状 | 问题 |
| --- | --- | --- | --- |
| `family_elder` / `FamilyElder.java:18` | `userId / elderId / relation / role(primary/member/viewer) / status / priority / onDuty` | 仅表达「家属↔老人」 | 无 `guardianship`、`care_team`、`device_owner` 等类型；无「照护人代理」语义 |
| `elder_clinical` / `ElderClinical.java:24` | 主键 `elderId`，字段 `weightKg/heightCm/egfr/alt/childPugh/allergies/diagnoses` | 老人临床档案，数据最小化（好） | 无儿童/青少年专属字段；无认知/沟通相关字段 |
| `elder_agent_preference` / `ElderAgentPreference.java:17`；`V25` | `elder_id / pref_key(nickname|avoid) / pref_value / source` | 仅长期称呼与忌讳 | 不含交互方式、支持需求、辅助技术偏好；仅 elder 主体 |
| `caregiver_authorization` / `CaregiverAuthorization.java:22-23` | `TYPE_FAMILY`/`TYPE_COMMUNITY`；`elderId`（`:46`）；`dataDomain/action/validFrom/validUntil` | 数据域授权模型完整 | **主体类型仅 FAMILY/COMMUNITY**，无法授权给独立照护人；无「同意能力/代理」字段 |
| `family_user` / `FamilyUser.java:36-41` | `privacyConsentAt / privacyVersion`（V37） | 仅家属有同意记录 | 老人/社区/管理员无同意记录 |
| `elder_location_setting`（`LocationService.java:478-486`） | `consent_by / consent_time` | 定位域内同意 | 默认写入「家属默认授权（演示）」，见 §4.3 |
| 迁移分布 | `Grep elder_id` 命中 26 个迁移文件、106 处（V1–V40） | 用药/临床/风险/位置/提醒/复诊/智能体记忆全部 elder 单主体 | 换人群 = 换一套库，成本极高 |

`现状`：主体层缺失，所有照护域（含 V28 家属照护四表、V26 智能体长期记忆、V32 用药版本）都以 `elder_id` 为隔离维度。

---

## 2. 四类人群需求差异矩阵

> 「当前实现」列只区分：已实现 / 部分实现 / 仅有前端展示 / 仅模拟数据 / 尚未实现 / 无法确认。

### 2.1 长者

| 维度 | 应有规则 | 当前实现 | 状态 | 差距 |
| --- | --- | --- | --- | --- |
| 授权与同意 | 本人同意位置/影像；认知能力评估后可选代理 | `elder` 本人 token；位置域有 consent 字段 | 部分实现 | 同意主体可被「演示」默认值污染（§4.3） |
| 隐私边界 | 家属可见完整记录；本人可关闭定位 | `familyAllowed` 绑定即可读全部域（`AuthorizationService.java:378`） | 部分实现 | 无「本人撤回某域」的细粒度同意 |
| 交互方式 | 大字、少选项、单任务、语音优先、二次确认 | `careModes.js:17-58` + `GuardianSpace.vue:332/368-413` | 仅有前端展示 | 模式不驱动任何服务端行为/权限 |
| 风险策略 | 漏服/越界/心率异常分级预警 | `RiskScoringService`、围栏、SOS 已实现 | 已实现 | 规则不分人群（长者可复用） |
| 人群判定 | 按 `age` 判定 | 仅 `age>=75` 剂量提示（`DoseRules.java:209`） | 部分实现 | 无人群字段，无判定服务 |

### 2.2 儿童

| 维度 | 应有规则 | 当前实现 | 状态 | 差距 |
| --- | --- | --- | --- | --- |
| 授权与同意 | **监护人代理**；儿童无独立同意能力；位置/影像须监护人显式授权 | `careModes.js:59-100` 仅文案；无代理同意模型 | 仅有前端展示 | **P0**：无 guardianship 主体与代理授权 |
| 隐私边界 | 最小必要；数据不得用于营销；监护人可见但需告知 | 家属绑定默认可读全部域 | 部分实现 | **P1**：位置/照片对绑定家属默认开放 |
| 交互方式 | 形象化、少文字、一步确认、防误触 | 复用长者三键 + 换文案；`GuardianSpace.vue:368-397` | 仅有前端展示 | 无独立交互偏好档案 |
| 风险策略 | 用药须家长创建并确认；呼救直达家长+紧急联系人 | `careModes.js:93-99` 文案声明；实际仍走 `elder` 用药/呼救接口 | 仅前端展示 | 无「家长创建」强制校验；剂量无儿童规则 |
| 人群判定 | 年龄 < 14（或按业务定义） | 无 | 尚未实现 | **P0** |

### 2.3 青少年

| 维度 | 应有规则 | 当前实现 | 状态 | 差距 |
| --- | --- | --- | --- | --- |
| 授权与同意 | 本人有限同意；敏感域（心理/沟通）须本人同意 | 无分域同意 | 尚未实现 | **P0** |
| 隐私边界 | 用药/呼救家人可见；个人沟通内容默认本人可见 | 家属默认可读全部域 | 部分实现 | **P1**：无「本人私密域」 |
| 交互方式 | 文字+语音、保留自主管理入口 | `careModes.js:101-142` 文案；实际无自主管理入口 | 仅有前端展示 | 无自主确认权限模型 |
| 风险策略 | 可自主确认用药；避免过度监控 | `careModes.js:135-141` 声明「可自主确认」；后端无年龄判断 | 仅前端展示 | **P1**：声明与后端能力不符 |
| 人群判定 | 14–18 岁 | 无 | 尚未实现 | **P0** |

### 2.4 心智障碍 / 认知与沟通支持需求人群

| 维度 | 应有规则 | 当前实现 | 状态 | 差距 |
| --- | --- | --- | --- | --- |
| 授权与同意 | 同意能力评估 + 代理同意；不得默认全量交给家属 | 无任何能力/代理字段 | 尚未实现 | **P0** |
| 隐私边界 | 行为/情绪/沟通数据属敏感；最小化共享 | 统一按 elder 敏感域处理 | 部分实现 | 无「敏感行为数据」域 |
| 交互方式 | 默认语音、极简、可配合辅助操作（AAC/图片/手语视频） | `careModes.js:143-184` 文案；`GuardianSpace.vue:491-499` 仅 CSS | 仅有前端展示 | 无 AAC/沟通偏好字段 |
| 风险策略 | 误触防护、照护人直达、走失/自伤专项 | SOS 二次确认已实现（`GuardianSpace.vue:195-215`） | 已实现 | 无认知障碍专项风险规则 |
| 人群判定 | 支持需求标签 | 无 | 尚未实现 | **P0** |

**矩阵结论**：四类人群在「授权规则 / 隐私要求 / 交互方式 / 风险策略」四个维度上应有实质差异，当前只有交互方式的**文案**不同，其余三维完全共用长者逻辑。

---

## 3. 统一主体与关系模型缺口

### 3.1 目标模型 vs 现状

| 目标概念 | 应有职责 | 当前对应物 | 状态 |
| --- | --- | --- | --- |
| `CareSubject` | 统一主体（长者/儿童/青少年/特殊支持/家属/社区/照护人） | 仅 `elder` + `family_user` + `community_user`，彼此无统一抽象 | 尚未实现 |
| `CareRelationship` | 主体间关系（bind/guardianship/care_team） | `family_elder`（仅 bind 语义） | 部分实现 |
| `CareProfile` | 人群标签、年龄、支持需求、沟通方式、同意能力 | 无 | 尚未实现 |
| `ConsentRecord` | 通用知情同意（主体/事项/版本/时间/代理关系） | 仅 `family_user` 隐私字段 + 定位域字段 | 部分实现 |
| `InteractionPreference` | 交互方式、辅助技术、提醒通道 | `elder_agent_preference`（仅称呼/忌讳） | 部分实现 |
| `CarePolicy` | 服务端分人群业务策略 | `careModes.js` localStorage | 仅有前端展示 |

`证据`：对 `src/main` 全量检索 `CareSubject|CareRelationship|CareProfile|InteractionPreference|CarePolicy|subject_type|age_group|support_level|guardian`，仅命中 `src/main/resources/static/assets/index-CFCZRyvX.js`（前端构建产物），**后端源码零命中**。

### 3.2 「四套前端主题」的直接证据

| 证据 | 关键代码 | 说明 |
| --- | --- | --- |
| `ylysh-web/src/config/careModes.js:13` | `export const CARE_MODE_KEYS = ['elder', 'child', 'youth', 'support']` | 四模式枚举 |
| `careModes.js:16-185` | 四个对象仅含 `label/audience/greeting/careChannelLabel/safetyNote/actions.*.文案/policies[]` | 无行为、无权限、无接口 |
| `careModes.js:9-10` | 注释「这里只做前端演示配置，不写数据库、不推进后端策略」 | 自述性质 |
| `careModes.js:233-236` | `guardian-care-mode:${id\|'guest'}` localStorage key | 仅本地存储 |
| `views/GuardianSpace.vue:36-51` | `modeKey` 来自 `?mode=` 或 `readCareMode(elderId)`；`modeNote` 仅取 `safetyNote` | 模式来源与展示 |
| `GuardianSpace.vue:332` | `:class="[fontScaleClass, mode.themeClass, ...]"` | 仅主题类 |
| `GuardianSpace.vue:338/368-413` | 渲染 `mode.label` / `mode.actions.*.title` / `mode.careChannelLabel` | 仅文案 |
| `GuardianSpace.vue:491-499` | `.guardian-page.mode-support { ... }` | 仅 CSS |
| `views/GuardianModeSettings.vue:37` | `saveCareMode(elder.id, key)` | 写 localStorage |
| `GuardianModeSettings.vue:84` | 「本地演示配置，后端人群策略未接入；不会改动服务器数据」 | 自述性质 |

`现状`：`GuardianSpace.vue` 全页无 `if (mode.key === 'child')` 之类的行为分支；四个模式调用**完全相同**的老人端接口（`getPendingRecord` / `getTodayPlans` / `confirmVoiceText` / `triggerSos` / `nurseChat`，见 `elder-coupling-inventory.md:42-52`）。

`问题`：模式不改变权限、不改变同意、不改变风险阈值、不改变可访问数据域——**「儿童/青少年/特殊支持」只是皮**。

`建议`：见 §7（Phase 1 输入）。

---

## 4. 知情同意与隐私

### 4.1 无通用 ConsentRecord

| 证据 | 现状 | 问题 | 建议 | 优先级 |
| --- | --- | --- | --- | --- |
| 全库无 `ConsentRecord` 实体/表（检索仅命中构建产物） | 无统一同意模型 | 无法表达「谁、对哪类数据、依哪份告知、以本人还是代理身份、同意/撤回」 | 新增 `consent_record(subject_id, subject_type, matter, version, granted_by, is_proxy, proxy_relation, valid_from/until, status)` | **P0** |
| `V37__privacy_consent.sql:8-10` 仅给 `family_user` 加 `privacy_consent_at/privacy_version` | 仅家属有同意记录 | 老人/社区/管理员无同意留痕；家属同意书不能覆盖被照护者本人 | 统一到 `consent_record`，各端登录门禁分别校验 | **P0** |
| `AuthController.java:105-116` `consentPrivacy` 只取 `FamilyUser` | 仅家属可提交同意 | 其他端无入口 | 按主体类型分发 | **P1** |
| `App.vue:803-852` 门禁只对 `getToken()/getUser()`（家属态） | 仅家属端阻断 | 老人端登录无告知/同意环节 | 各端独立门禁 | **P1** |

### 4.2 分人群告知与同意缺失

| 证据 | 现状 | 问题 | 建议 | 优先级 |
| --- | --- | --- | --- | --- |
| `ylysh-web/src/constants/privacyPolicy.js:47-51` | 仅一节「未成年人保护」，一句「由监护人同意并代为管理」 | 无儿童/青少年/认知障碍的分人群告知文本；无代理同意书 | 按人群出告知版本 + 代理同意流程 | **P1** |
| `careModes.js:59-100`（儿童）、`:143-184`（特殊支持） | 有「家长可见」「照护人可见」等**文案声明** | 无任何同意/授权机制支撑这些声明 | 声明必须由 `ConsentRecord`/`CarePolicy` 承接 | **P0** |
| 无同意能力字段（`elder`/`elder_clinical` 均无） | 无法区分「本人同意」与「代理同意」 | 认知障碍人群的同意有效性无法审计 | `CareProfile.consent_capacity` + 代理关系 | **P0** |

### 4.3 定位默认同意被污染（P0）

`证据`：`src/main/java/com/example/ylysh/service/LocationService.java:478-486`

```java
setting = new ElderLocationSetting();
setting.setElderId(elderId);
setting.setEnabled(1);
setting.setRetainDays(DEFAULT_RETAIN_DAYS);
setting.setConsentBy("家属默认授权（演示）");   // :482
setting.setConsentTime(LocalDateTime.now());
settingMapper.insert(setting);
```

`现状`：首次读取定位设置时，若不存在则**默认开启定位**并写入「家属默认授权（演示）」作为同意主体与时间。

`问题`：① 定位属敏感个人信息，默认开启违反「最小必要 + 明示同意」；② 同意主体写成「家属」但并无家属授权记录，属**伪造同意**；③ 无行为能力/儿童场景下该默认值直接越权。

`建议`：默认 `enabled=0`、`consentBy=null`；仅在本人或有效代理授权后写入真实主体与时间；移除「（演示）」字样进入生产。

`优先级`：**P0**。

---

## 5. 授权与数据访问规则

### 5.1 角色与对象级授权现状

| 证据 | 内容 |
| --- | --- |
| `AuthorizationService.java:70-92` `canAccess` | `admin` 放行；`elder` 仅 `actorId==elderId`（`:82-84`）；`family`（`:85-87`）；`community`（`:88-90`）；**无 guardian 分支** |
| `AuthorizationService.java:362-379` `familyAllowed` | 绑定生效且无显式授权时，**只读一律放行**（`:378`），位置/照片也在内 |
| `AuthorizationService.java:381-409` `communityAllowed` | 位置/照片必须显式授权（`:401-404`）；风险看板默认可读；医护角色可读用药/健康/记录 |
| `CaregiverAuthorization.java:22-23` | `granteeType` 仅 `FAMILY/COMMUNITY` |
| `V35__caregiver_authorization.sql:4-20` | 授权表 + `data_access_log` 审计表结构完整 |

### 5.2 授权只判不放（P0）

`证据`：
- `AuthorizationService.java:292` `grant(...)`、`:336` `revoke(...)`、`:349` `activeGrants(...)` 已实现且逻辑完整（幂等 upsert、状态置 REVOKED）。
- 对 `src/main/java/com/example/ylysh/controller` 全量检索 `.grant(`/`.revoke(`/`activeGrants`/`authorization`：**零命中**。
- 对 `src/main/java` 检索 `/api/.*(authorization|grant|consent|privacy|care-mode)`：**零命中**。
- 前端检索 `授权 / 数据域 / Authorization` 未发现授权管理页。

`现状`：授权记录只能由 SQL/演示脚本插入；家属端、社区端、管理端均无发放/撤销授权的产品化入口。

`问题`：① 多人群场景下「监护人代理授权」「照护人临时授权」无法落地；② 授权与同意脱节，无法回答「这次访问依据哪条同意」；③ 审计表缺少「同意依据」字段。

`建议`：新增 `/api/{family,community,admin}/authorizations`（发放/撤销/列表），并强制写 `granted_by` 与 `consent_record_id`；`data_access_log` 增加 `consent_id`。

`优先级`：**P0**。

### 5.3 家属默认可读敏感域（P1）

`证据`：`AuthorizationService.java:377-378`

```java
// 只读读取：绑定生效即可；照片、位置同样走审计
return true;
```

`现状`：任何 `active` 绑定的家属成员对 `LOCATION`、`PHOTO`、`HEALTH`、`RISK` 等域默认只读放行，仅写审计。

`问题`：儿童/青少年/心智障碍人群的位置与影像属高敏感数据，不应仅凭「绑定」默认开放；且与 `careModes.js` 中「孩子只读」「家人可见用药与呼救记录」的**最小化声明不一致**。

`建议`：按人群/数据域设默认策略——儿童与特殊支持人群的 `LOCATION/PHOTO` 默认拒绝，须显式授权；青少年可配置「本人私密域」。

`优先级`：**P1**。

### 5.4 剂量与年龄/体重规则仅服务长者（P1）

`证据`：
- `DoseRules.java:41-42` `Clinical(age, weightKg, egfr, alt, childPugh, allergies)`，年龄来自 `elder.age`（`DoseCheckService.java:48`）。
- `DoseRules.java:46-47` 注释「**体重不参与当前规则**，所以只录了体重仍算信息不足」。
- `DoseRules.java:204-213` `checkElderly` 仅在 `age >= 75` 时给出老年提示；**无儿童按体重给药、无青少年/成人分界**。
- `ElderClinical` 主键为 `elderId`（`ElderClinical.java:24`）。

`现状`：剂量校验只对长者有效；儿童剂量无法按体重计算。

`问题`：与「儿童守护」用药确认场景直接冲突——儿童用药剂量通常按体重/体表面积，当前既无字段也无规则。

`建议`：`CareProfile` 增加人群与体重/身高；`DoseRules` 增加 `PEDIATRIC` 分支（按体重上限、年龄禁忌），并明确「不替代医嘱」声明保持不变。

`优先级`：**P1**。

### 5.5 分人群授权规则对照

| 数据域 | 长者（现状） | 儿童（应有） | 青少年（应有） | 特殊支持（应有） |
| --- | --- | --- | --- | --- |
| MEDICATION 读 | 家属绑定即可 | 监护人授权 | 本人+家人 | 照护人/监护人授权 |
| MEDICATION 写 | 非 viewer 家属 | **仅监护人/医护** | 本人可确认 | 仅照护人 |
| LOCATION 读 | 家属绑定即可（默认） | **显式授权** | 可配置 | **显式授权** |
| PHOTO 读 | 家属绑定即可（默认） | **显式授权** | 本人可见 | **显式授权** |
| HEALTH/RECORD 读 | 家属绑定即可 | 监护人授权 | 家人可见 | 照护人+家属 |
| RISK 读 | 社区默认 | 监护人 | 家人 | 照护人 |
| 沟通/行为数据 | 无此域 | 不采集 | **本人私密** | 敏感，最小化 |

`现状`：上表「应有」列在代码中**全部不存在**，仅有长者列近似实现。

---

## 6. 风险清单（按优先级）

| # | 风险 | 证据 | 影响 | 建议 | 优先级 |
| --- | --- | --- | --- | --- | --- |
| R-01 | 四类人群无统一主体，后端只有 `elder`；儿童/青少年/特殊支持无法作为独立对象建模 | `Elder.java:19`；`AuthController.java:155`；`UserContext.java:11-17` | 无法做分人群授权/同意/风险，改造需重写主体层 | 建 `care_subject` + `subject_type`，旧表 1:1 映射（见 care-subject-domain §4） | **P0** |
| R-02 | 四模式仅前端主题，无行为分支，声明与实现不符 | `careModes.js:16-185`；`GuardianSpace.vue:332/368-413` | 用户以为切换了保护策略，实际权限/风险不变 | 模式必须驱动服务端 `CarePolicy`，前端只做渲染 | **P0** |
| R-03 | 无 `guardian`/照护人主体与代理授权 | `CaregiverAuthorization.java:22-23`；`family_elder` | 儿童/认知障碍无人可合法代理 | 新增 guardian 主体与 `guardianship` 关系 | **P0** |
| R-04 | 授权只判不放，无发放/撤销接口 | `AuthorizationService.java:292/336/349`；控制器零调用 | 授权无法产品化，多人群授权落不了地 | 新增授权管理端点，强制留痕 | **P0** |
| R-05 | 无通用 `ConsentRecord`，仅家属有同意字段 | `V37__privacy_consent.sql`；`AuthController.java:105-116` | 同意不可审计，跨端无告知 | 统一同意模型 + 各端门禁 | **P0** |
| R-06 | 定位默认开启 + 伪造同意主体 | `LocationService.java:478-486` | 敏感位置被默认采集，同意无效 | 默认关闭、真实主体写入 | **P0** |
| R-07 | 无同意能力/代理同意模型 | `Elder`/`ElderClinical` 无字段 | 认知障碍人群同意有效性无法成立 | `consent_capacity` + 代理关系 | **P0** |
| R-08 | 家属绑定默认可读位置/照片 | `AuthorizationService.java:378` | 儿童/青少年/特殊支持位置影像过度暴露 | 按人群默认拒绝 + 显式授权 | **P1** |
| R-09 | 剂量规则无儿童/体重分支 | `DoseRules.java:46/204-213` | 儿童用药无安全校验 | 增加儿科规则 | **P1** |
| R-10 | 无年龄/人群判定服务 | `elder.age` 仅用于 ≥75 | 分人群策略无输入 | 人群判定服务（年龄+支持需求） | **P1** |
| R-11 | 交互偏好仅称呼/忌讳，无沟通方式/AAC | `ElderAgentPreference.java:17`；`V25` | 特殊支持人群交互不可配置 | 扩展 `InteractionPreference` | **P1** |
| R-12 | 隐私协议无分人群告知 | `privacyPolicy.js:47-51` | 告知不充分，同意效力存疑 | 分人群告知版本 | **P1** |
| R-13 | 智能体长期记忆/偏好仅绑 elder，跨人群迁移困难 | `V26__agent_long_memory.sql:4`；`V25` | 换主体需重建记忆 | 记忆挂 `subject_id` | **P2** |
| R-14 | 全部照护表以 `elder_id` 隔离（106 处） | V1–V40 迁移 | 分人群数据无法共存 | 过渡期双写 `subject_id` | **P2** |

---

## 7. 对 Phase 1 的输入

> 原则：先补齐「主体—关系—同意—策略」四块地基，再谈分人群前端；不得让前端主题先行伪装成业务能力。

### 7.1 数据模型（P0，Phase 1 必须先立）

1. `care_subject(id, subject_type, display_name, status, created_at, updated_at)`，`subject_type ∈ elder/child/youth/support/family/community/guardian/device`；现有 `elder/family_user/community_user` 1:1 只读映射（对齐 `care-subject-domain.md` §4 兼容策略）。
2. `care_relationship(id, from_subject_id, to_subject_id, relation_type, role, status, source, valid_from/until)`，`relation_type ∈ bind/guardianship/care_team/device_owner`。
3. `care_profile(subject_id, population, birth_date, support_needs JSON, communication_preference, consent_capacity, guardian_subject_id)`。
4. `consent_record(id, subject_id, matter, version, granted_by, is_proxy, proxy_subject_id, valid_from/until, status, source)`。
5. `care_policy(subject_id 或 population, policy_key, policy_value, updated_by_subject_id, updated_at)` —— 承接 `careModes.js` 的四模式，成为服务端策略源。
6. `interaction_preference(subject_id, channel, assistive_tech, reminder_mode, updated_at)`。

### 7.2 授权与访问（P0）

1. `AuthorizationService.canAccess` 增加 `guardian` 分支与「代理同意」判定；保留旧分支直到灰度完成。
2. 新增授权发放/撤销/列表接口（当前零调用），写 `granted_by` 与 `consent_record_id`。
3. 按人群设默认域策略：儿童/特殊支持 `LOCATION/PHOTO` 默认拒绝，须显式授权。
4. 定位默认关闭，移除「（演示）」默认同意。

### 7.3 分人群策略（P0/P1）

1. 人群判定服务：`population(subject)` 由年龄 + 支持需求推导，禁止前端 `?mode=` 直接决定权限。
2. `CarePolicy` 按人群下发：交互方式（前端消费）+ 数据可见性（后端强制）+ 风险阈值（后端强制）。
3. `DoseRules` 增加儿科分支（按体重/年龄），与「不替代医嘱」声明共存。

### 7.4 前端适配（P1）

1. `careModes.js` 降级为「服务端 `CarePolicy` 的本地兜底」，禁止本地值覆盖服务端策略。
2. `GuardianModeSettings.vue` 改为读写服务端策略；未就绪时明确标注「本地预览」。
3. `GuardianSpace.vue` 的文案/主题可继续来自模式，但**任何权限、同意、风险行为必须来自后端**。
4. 隐私协议按人群出版本，代理同意单独成页。

### 7.5 验收门槛

1. 同一被照护者在 `elder/child/youth/support` 四种 `subject_type` 下，授权矩阵可分别配置且互不影响。
2. 每笔敏感数据访问可追溯到 `consent_record` 与 `care_relationship`。
3. 定位默认关闭；无任何「（演示）」同意值进入生产。
4. 家属默认可读域按人群收窄，`data_access_log` 完整留痕。
5. 全部新增能力有单测；既有 35 个老人端用例不回归。

---

## 附：本审计检索范围

- 后端实体：`entity/Elder.java`、`ElderClinical.java`、`CaregiverAuthorization.java`、`FamilyElder.java`、`FamilyUser.java`、`CommunityUser.java`、`ElderAgentPreference.java`
- 后端服务/控制器：`AuthorizationService.java`、`AuthController.java`、`LocationService.java`、`DoseCheckService.java`、`DoseRules.java`、`ElderPreferenceService.java`
- 迁移：V1、V3、V25、V26、V28、V32、V35、V37（另对 V1–V40 做 `elder_id` 全量计数）
- 前端：`config/careModes.js`、`views/GuardianSpace.vue`、`views/GuardianModeSettings.vue`、`constants/privacyPolicy.js`、`App.vue`、`router/index.js`
