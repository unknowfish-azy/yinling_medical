# Phase 0 · 接口—角色—数据域权限矩阵

> 目标：把「谁可以通过哪个端、访问哪些接口、能看到哪些老人」讲清楚，作为 V2.0 双空间改造的权限基线。
> 标注：`事实` = 代码可复核；`待补证` = 需进一步扫描或线上确认。

## 1. 认证与端隔离机制（拦截器层）

后端**没有** Spring Security，也没有方法级 `@PreAuthorize`。鉴权由自定义拦截器 + 服务层对象级校验组成。

- 拦截器注册：`WebMvcConfig.java:44-48`，仅拦截 `/api/**`。
- 放行白名单 `PUBLIC_API_PATHS`：`WebMvcConfig.java:31-39`。
- 完全绕过拦截器的路径：
  - `POST /api/emergency/sos`（`AuthInterceptor.java:43-45`）
  - `POST /api/iot/report`（`AuthInterceptor.java:47-49`）
- 令牌解析：`AuthInterceptor.java:51-75`，`role` 缺省按 `family` 兼容（`:66-68`）。
- 端隔离规则：
  - `admin` 只能访问 `/api/admin/**` 与平台只读接口（`:96-105`）。
  - `community` 只能访问 `/api/community/**` 与 `/api/model/**` 只读（`:114-128`）。
  - `elder` 只能访问 `isElderApi` 集合（`:133-139`、`:149-155`）。
  - `family` 不能访问 `isElderApi` 集合（`:137-139`）。
- 老人端主体：老人登录 token 的 subject = `elder.id`（`AuthController.java:155`，`jwtUtil.generateElder(elder.getId(), ...)`），拦截器据此 `setUserId`（`AuthInterceptor.java:74`）。**因此老人端接口的 `UserContext.getUserId()` 就是 elderId。**

前端令牌路由：`request.js:7-29` 定义 `isElderApi`，`:78-86` 选择对应 token。前端判定集合与后端 `isElderApi` 必须保持一致，当前两处定义如下：

| 端 | 后端判定（AuthInterceptor.java:149-155） | 前端判定（request.js:7-14） |
| --- | --- | --- |
| 老人端 | `/api/voice/`、`/api/elder/`、`/api/avatar/`、`/api/evidence/`、`/api/record/pending` | `/api/voice/`、`/api/avatar/`、`/api/elder/`、`/api/record/pending` |

- `事实`：前端缺 `/api/evidence/` 判定，若老人端调用证据接口会误用家属 token（`request.js:7-14`）。属既有不一致，V2.0 需统一。

## 2. 对象级授权（服务层）

核心方法：`AuthorizationService.java`

| 方法 | 行号 | 用途 |
| --- | --- | --- |
| `canAccess(actorId, role, elderId, domain, action)` | `:70-92` | 单老人判定 |
| `filterAllowedElders(...)` | `:105-...` | 批量过滤 |
| `canAccessAndAudit(...)` | `:214-220` | 判定 + 审计 |
| `audit(...)` | `:223-...` | 写访问审计 |
| `grant / revoke / activeGrants` | `:292 / :336 / :349` | 照护授权（V35） |

角色判定优先级（`:79-91`）：

- `admin` → 直接放行。
- `elder` → 仅当 `actorId == elderId`。
- `family` → `familyAllowed`（`:362-379`）：绑定生效；若有显式授权按授权；写操作要求绑定角色非 `viewer` 且域为 `medication`/`record`；其余只读放行。
- `community` → `communityAllowed`（`:381-409`）：需同一 `community`；风险域默认可读；位置/照片必须显式授权；`doctor`/`admin` 可读用药/健康/记录。

数据域常量：`DOMAIN_MEDICATION / RECORD / LOCATION / PHOTO / HEALTH / RISK`（`:47-53`）。

## 3. 控制器前缀总表（63 个 Controller）

| 前缀 | Controller | 端 | 对象级授权 |
| --- | --- | --- | --- |
| `/api/auth` | AuthController | 公开/登录 | 无（登录态写入） |
| `/api/admin` `/api/admin/auth` `/api/admin/drugs` `/api/admin/ext` `/api/admin/notify` `/api/admin/eda` | Admin* / EdaAdmin | admin | 拦截器限定 admin |
| `/api/community/**` `/api/community/auth` | Community* / CommunityAuth | community | `communityAllowed` 或社区账号校验 |
| `/api/agent` `/api/agent/voice` | AgentController / VoiceCommandController | family | `事实`：多数按 `UserContext.getUserId()` 归属过滤；`待补证`逐端点 |
| `/api/emergency` | EmergencyController | family + SOS 免登录 | list/ack/handle 用 `eldersOf(UserContext)` 过滤（`:157-252`）；`sos` 无 |
| `/api/iot` | IotController | 设备（`/report` 免登录） | 设备序列号业务校验 |
| `/api/elder` `/api/elder/location` `/api/elder/nurse` `/api/elder/reminders` | ElderCheckin / ElderFamily / ElderLocation / ElderNurse / ElderReminder | elder | 主体即 elderId |
| `/api/record` `/api/voice` `/api/avatar` `/api/evidence` | Record / VoiceRecord / Avatar / Evidence | elder + family 混合 | `record/pending` 走老人端；`待补证`其余 |
| `/api/family/**` | Family* | family | `canAccess`/`filterAllowedElders` 为主 |
| `/api/medication-plan` `/api/medications` `/api/medication-events` `/api/dose-task` | Medication* / DoseTask | family/community | `待补证`逐端点 |
| `/api` | Clinical / MedicalCase / Ocr | family | `ClinicalController` 路径含 `{elderId}`，`待补证`是否逐调用 `canAccess` |
| `/api/model` `/api/cloud` | Model / CloudCapability | 社区只读 + 平台 | 拦截器 platformReadApi |
| `/api/audit` `/api/depth` `/api/eda` `/api/events` `/api/home` `/api/kg` `/api/location` `/api/notify` `/api/ocr` `/api/rehearsal` `/api/report` `/api/risk` `/api/statistics` | 其余 | family | `待补证`逐端点 |

## 4. 已确认的权限缺口

1. `事实`：`POST /api/emergency/sos` 无令牌、无对象级授权、无限流（见 `sos-security-review.md`）。
2. `事实`：`/api/iot/report` 免登录，仅靠设备序列号业务校验，无签名（`AuthInterceptor.java:46-49`）。
3. `事实`：前端老人端令牌选择缺 `/api/evidence/` 分支（`request.js:7-14`）。
4. `事实`：拦截器对 `family`/`elder` 只做「端隔离」，不做数据域判定；数据域判定依赖各控制器自觉调用 `AuthorizationService`，**没有统一切面**，存在漏判风险。
5. `待补证`：上表标注 `待补证` 的控制器需逐个方法扫描是否调用对象级授权，产出完整逐接口矩阵（建议用脚本 + 人工复核）。

## 5. V2.0 改造约束

- 不得收窄既有 family/elder 可访问范围，直到 CareSubject 适配层灰度完成。
- 新增 guardian 端（或「照护人」角色）时，必须先定义其 `role`、令牌签发入口、可访问前缀与对象级授权策略，再改拦截器。
- 任何跨端接口（家属端访问老人端数据、社区端访问老人端数据）必须显式走 `AuthorizationService`，不得只看端前缀。
