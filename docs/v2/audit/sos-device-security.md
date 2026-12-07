# 灵犀守护 V2.0 · SOS 与设备安全审计报告（Phase 0 只读）

- **审计对象**：银铃药守「灵犀守护」V2.0，仓库 `e:\ICT\Medical`
- **分支 / HEAD**：`main` @ `04e8c3e`
- **审计日期**：2026-12-06
- **审计性质**：Phase 0 只读安全审计（不改业务代码）；结论用于 Phase 1 方案定稿
- **重点范围**：SOS 免登录入口、设备身份认证、请求签名 / 时间戳 / nonce、重放防护、请求频率限制、设备-被守护者绑定、通知送达状态、通知失败升级、事件记录与审计
- **证据口径**：每条给出「文件路径 + 类/方法 + 行号或关键代码 + 现状 + 问题 + 建议 + 优先级」。行号基于 HEAD `04e8c3e`。
- **状态口径**：已实现 / 部分实现 / 仅有前端展示 / 仅模拟数据 / 尚未实现 / 无法确认
- **前置阅读**：本文在 `docs/v2/sos-security-review.md`、`docs/v2/sos-emergency-response-plan.md`、`docs/v2/authorization-matrix.md`、`docs/v2/audit/backend-architecture.md` 基础上扩展，并标注了与既有文档不一致之处。

---

## 0. 结论摘要表

| # | 控制项 | 状态 | 优先级 | 一句话结论 |
|---|--------|------|--------|-----------|
| C1 | SOS 免登录入口仍在线、可被匿名调用 | **已实现** | P0 | `/api/emergency/sos` 被 `AuthInterceptor` 放行，仅凭请求体 `elderId` 即可触发呼救、通知、建单。 |
| C2 | SOS 入口设备身份 / 签名 | **尚未实现** | P0 | SOS 请求不携带也不校验 `deviceSn` / HMAC 签名，与 IoT 上报是两套信任模型。 |
| C3 | SOS 请求频率限制 | **尚未实现** | P0 | `EmergencyController` 未注入 `RateLimitService`，任意 elderId 可无限触发。 |
| C4 | IoT 设备上报签名（HMAC + 时间戳 + nonce） | **已实现** | P1 | `IotSignatureService` 校验 canonical 串、±300s 时间窗、nonce 唯一键防重放。 |
| C5 | IoT 上报频率限制 | **尚未实现** | P1 | `IotController.report` 无 `RateLimitService`；限流服务在 SOS/IoT 上均未接入。 |
| C6 | 签名可一键关闭 | **部分实现** | P1 | `iot.signature.required` 默认 true，但可被环境变量置 false，无启动校验与告警。 |
| C7 | 设备密钥管理 | **部分实现** | P1 | 密钥强随机、下发需 canWrite，但明文返回、无轮转、等价于写权限、`/secret` 未限流。 |
| C8 | 设备-被守护者绑定 | **已实现** | P2 | `iot_device.elder_id` 单绑定、拒绝绑到其他老人、绑定/解绑有审计；但密钥不绑定老人，未绑定设备仍可广播/建单。 |
| C9 | 通知首轮送达（设备触发路径） | **部分实现 / 疑似缺失** | P0 | `IotIngestService.triggerEmergency` 不调用 `NotificationService`，设备 SOS/跌倒/心率首轮家属通知缺失，仅靠 3 分钟后升级任务兜底。 |
| C10 | 通知首轮送达（网页/匿名 SOS 路径） | **已实现** | P1 | `EmergencyController.sos` 调 `notifyElderPrimary`，首轮飞书/短信正常。 |
| C11 | 通知失败重试 | **已实现** | P1 | `NotifyRetryTask` 最多 3 次、间隔 10 分钟；3 次后不再重试，无告警/人工兜底。 |
| C12 | 通知失败升级（第 2 联系人） | **已实现** | P1 | `EmergencyEscalateTask` 3 分钟升级 `notify_level=2`，通知前 2 位联系人；但升级通知失败仅 `log.warn`。 |
| C13 | 更高层升级（社区 / 急救 / 电话） | **尚未实现** | P1 | 升到 level 2 后无更高升级，与既有文档 §3 口径一致。 |
| C14 | 通知送达状态留痕 | **已实现** | P2 | `notify_log` 记录 status/失败原因/重试次数，但仅表示「发送尝试结果」，无真实终端回执。 |
| C15 | SOS 事件来源字段（deviceSn / source / ip） | **尚未实现** | P1 | `emergency_event` 表无设备/来源/IP 字段，无法区分设备/网页/匿名来源。 |
| C16 | SOS 审计日志（audit_log） | **尚未实现** | P1 | `EmergencyController` 未注入 `AuditLogService`，触发/通知/升级/失败均无审计条目。 |
| C17 | 离线补发幂等 | **已实现** | P1 | `clientEventId` 24h 缓存 + `uk_emergency_client_event` 唯一键，重复请求归并到同一事件 id。 |

**总体判断**：SOS 的「入口可用性」已达标（免登录、离线补发、幂等），但「可信来源」几乎为零；设备上报侧的签名/重放控制是本项目最扎实的一块，却未覆盖到最需要身份可信度的 SOS 入口。设备触发的紧急事件存在**首轮通知缺失**，是本次新增的最高优先级风险。

---

## 1. SOS 入口与免登录边界

### 1.1 免登录边界（已实现，设计前提）

- **文件**：`src/main/java/com/example/ylysh/config/AuthInterceptor.java`
- **关键代码**：
  - `:27` `SOS_API = "/api/emergency/sos"`
  - `:43-45` `if ("POST".equalsIgnoreCase(request.getMethod()) && SOS_API.equals(request.getRequestURI())) { return true; }`
  - `:47-49` `/api/iot/report/**` 同样放行
- **现状**：拦截器对 POST `/api/emergency/sos` 直接放行、**不解析 token**。
- **问题**：放行本身合理（不得阻断真实求助），但放行后**没有任何替代身份校验**，见 1.2/1.3。
- **建议**：保留免登录，但在业务层引入「设备身份 + 签名」与「匿名降级」两道闸，而非要求登录。
- **优先级**：P0

### 1.2 SOS 入口身份与归属校验（尚未实现）

- **文件**：`src/main/java/com/example/ylysh/controller/EmergencyController.java`，方法 `sos(...)` `:57-115`
- **关键代码**：
  - `:58` `@RequestBody EmergencyEvent event` —— 请求体直接绑定实体，`elderId` / `elderlyName` / `eventType` / `clientEventId` / `createTime` 全部来自客户端。
  - `:88-90` `if (event.getElderId() == null) { return saveSos(event); }` —— 无 elderId 时仅落库，不广播、不通知、不建单。
  - `:91-95` 有 elderId 时校验档案存在，存在则**用档案姓名覆盖** `event.setElderlyName(elder.getName())`。
  - `:96-100` `publish(...)` 触发 SSE 广播。
  - `:102-105` `notificationService.notifyElderPrimary(event.getElderId(), CRITICAL, "sos:" + id, ...)`。
  - `:107-113` `communityWorkOrderService.createOrder(...)`。
- **现状**：入口只校验「老人档案存在」，不校验请求者身份、设备身份、来源，也不校验 `eventType` 是否合法。
- **问题**：
  1. **P0** 任何知道 `elderId` 的匿名方（含公网扫描）都能伪造该老人的 SOS，触达全部联系人 + 生成社区工单 + 全量广播，构成假呼救与告警轰炸。
  2. **P1** 即使请求头携带合法 token，也**不校验 `elderId` 是否属于该 token 的可见范围**，可越权对他人老人触发呼救。
  3. **P1** `eventType` 由请求体直传（`:67` 只做默认值、不做白名单校验），`createOrder` 会将其拼接进工单标题/描述（`EmergencyController.java:111-112`），存在展示层注入风险（工单文案与前端渲染），应校验白名单。
- **建议**：
  - 新增可选设备签名通道（复用 `IotSignatureService` 的 canonical/HMAC），请求头携带 `deviceSn` + 签名时按设备绑定关系确定 `elderId`，并忽略/覆盖请求体 elderId。
  - 无设备签名时进入「匿名降级」：允许落库 + SSE 提示「待核实」，但**不自动通知全部联系人 / 不自动建单**，改为通知绑定家属中的「第一联系人」或进入人工核实队列。
  - 校验 `eventType ∈ {SOS}` 白名单。
- **优先级**：P0（身份）、P1（归属、eventType）

### 1.3 SOS 幂等与离线补发（已实现）

- **文件**：`EmergencyController.java:131-152`（`findExistingSos` / `normalizeId`）
- **关键代码**：`:60-66` 以 `clientEventId` 查缓存（24h），命中直接返回旧 `id` 并提示重复；`:118-129` `saveSos` 捕获 `DuplicateKeyException` 回查返回旧 id；`:138-140` 无 elderId 时用 `clientEventId` 兜底查库。
- **迁移**：`src/main/resources/db/migration/V31__emergency_client_event.sql:12-14` `uk_emergency_client_event(elder_id, client_event_id)`，`client_event_id` 可空（多行 NULL 不冲突）。
- **现状**：幂等已实现，离线补发友好。
- **问题**：无。
- **建议**：维持。
- **优先级**：—

### 1.4 姓名兜底越权（既有结论，仍成立）

- **文件**：`EmergencyController.java:157-181`（`list`，`:177` 无 elderId 时按姓名过滤）、`:237-252`（`accessibleEvent`，`:250` 按姓名）。
- **现状**：查询不到关联记录时回退到「按姓名匹配可见性」，同名老人可导致越权读取/确认。
- **问题**：**P2** 与既有 `sos-security-review.md` 的 B-R2 一致，未修复。
- **建议**：姓名仅作排序/展示，可见性判断改为只认 `userIdsOfElder`。
- **优先级**：P2

---

## 2. 设备认证与签名 / 重放 / 限流

### 2.1 IoT 上报签名（已实现，质量较好）

- **文件**：`src/main/java/com/example/ylysh/service/IotSignatureService.java`
- **关键代码**：
  - `:33` `MAX_SKEW_SECONDS = 300`
  - `:38-39` `@Value("${iot.signature.required:true}")` —— 可被关闭
  - `:50-75` `verify(IotEvent event, Long timestamp, String nonce, String signature)`：校验时间窗 `:59-61`、按 SN 查设备与密钥 `:62-69`、HMAC-SHA256 比较 `:70-74`（`MessageDigest.isEqual` 常量时间比较）。
  - `:82-97` `registerNonce`：`INSERT ... uk_device_nonce`，捕获 `DuplicateKeyException` 判定重放。
  - `:99-116` `canonical` = `deviceSn\ntimestamp\nnonce\neventType\nvalueInt\nvalueText`，`hmacSha256` 用设备密钥。
- **迁移**：`V1__baseline.sql:255-263` `iot_report_nonce`，`:262` `uk_device_nonce(device_sn, nonce)`。
- **现状**：设备上报具备完整签名、时间窗、nonce 防重放三要素。
- **问题**：见 2.2（SOS 未复用）、2.3（可关闭）、2.5（无限流）。
- **建议**：把该能力下沉为通用「设备身份校验」组件，SOS 入口复用。
- **优先级**：—

### 2.2 SOS 未复用设备签名（尚未实现）

- **文件**：`EmergencyController.java:1-34`（imports 中无 `IotSignatureService`）、`:57-95`
- **现状**：SOS 请求体/请求头均无设备身份字段，`EmergencyController` 未引用任何签名服务。
- **问题**：**P0** 设备上报有强认证，SOS 却完全裸奔，攻击面与防护等级倒挂。
- **建议**：见 1.2。
- **优先级**：P0

### 2.3 签名开关可被一键关闭（部分实现）

- **文件**：`src/main/resources/application.yml:96-99`
  ```yaml
  iot:
    signature:
      required: ${IOT_SIGNATURE_REQUIRED:true}
  ```
- **现状**：默认开启，但部署时置 `IOT_SIGNATURE_REQUIRED=false` 即关闭**全部** IoT 设备鉴权，代码层无二次确认。
- **问题**：**P1** 配置漂移/误操作会静默关闭设备身份校验，且无启动告警或审计。
- **建议**：生产 profile 强制 `required=true`（关闭时启动失败或打印高危告警并写 audit_log）；变更走配置审计。
- **优先级**：P1

### 2.4 时间戳与 nonce（已实现）

- **文件**：`IotSignatureService.java:33,59-61,82-97`
- **现状**：±300s 时间窗 + nonce 唯一键，重放窗口外请求直接拒绝，窗口内重放被唯一键拦截。
- **问题**：
  - **P2** nonce 仅按 `(device_sn, nonce)` 唯一，不含 `elder_id`；因设备与老人单绑定（见第 3 节），实际影响有限。
  - **P2** nonce 表由 `SecurityCleanupTask.java:34-39` 每 24h 清理，重放窗口（5 分钟）外无留存需求，合理。
- **建议**：维持；如未来支持设备跨老人复用，需把 `elder_id` 纳入 nonce 键。
- **优先级**：P2

### 2.5 频率限制（尚未实现）

- **文件**：
  - `src/main/java/com/example/ylysh/common/RateLimitService.java:26-28` `tryAcquire(key, limit, windowMillis)`（内存/Redis 两种后端）
  - `AuthController.java:44-45,54-57` —— **仅登录接口**接入了限流
  - `EmergencyController.java:1-34`、`IotController.java` —— 未注入 `RateLimitService`
  - `application.yml:281-283` `app.shared-state: ${APP_SHARED_STATE:memory}`
- **现状**：限流组件已实现且登录接口已用；**SOS 与 IoT 上报均未接入**。
- **问题**：
  - **P0** SOS 无频率限制：可对任意 elderId 高频触发（受 `clientEventId` 幂等约束仅限同 id，但换 id 即可绕过），造成通知轰炸与工单洪水。
  - **P1** IoT 上报无频率限制：设备密钥泄露后可高频生成新 nonce 刷事件。
  - **P1** `shared-state=memory` 为默认，多副本部署时限流配额不共享（`RateLimitService` 注释已说明），限流可被多实例绕过。
- **建议**：
  - SOS：按 `(elderId)` + `(客户端 IP/设备)` 双维度限流（如 1 次/30s、10 次/10min），超限进入人工核实而非直接建单。
  - IoT 上报：按 `deviceSn` 限流（如 60 次/分钟），超限拒绝并告警。
  - 生产以 `APP_SHARED_STATE=redis` 部署。
- **优先级**：P0（SOS）、P1（IoT、多副本）

### 2.6 设备密钥管理（部分实现）

- **文件**：`IotController.java:264-299`（`provisionSecret`）
- **关键代码**：`:287-288` `SecureRandom` 生成 32 字节强随机密钥；`:289-290` 审计 `iot.device.secret`；`:294` `data.put("secret", secret)` **明文返回**。
- **生成**：`IotController.java:282-287` `SecureRandom` + 32 字节 hex。
- **现状**：密钥强随机、下发需 canWrite、有审计。
- **问题**：
  - **P1** 密钥**无轮转机制**（解绑/换绑后旧密钥仍有效，仅记录 `keyVersion` 但不校验），泄露后无法快速失效。
  - **P1** 密钥等价于「对该设备上报的完全写权限」，但 `/secret` 接口**未限流**、未做二次确认；任何 canWrite 成员可反复拉取。
  - **P2** 密钥随设备管理接口明文下发，前端模拟器将其存入 `sessionStorage`（`ylysh-web/src/api/iot.js:26,37`），即「模拟器即设备身份」，密钥暴露面较大。
  - **P2** 设备密钥不含老人绑定信息，解绑后密钥仍可上报（见 3.3）。
- **建议**：
  - 密钥轮转（解绑/换绑即失效旧密钥，`keyVersion` 参与签名校验）。
  - `/secret` 限流 + 敏感操作二次确认；返回改为一次性掩码 + 仅在必要时明文。
  - 明确模拟器与真实设备的权限边界（模拟器不应具备与设备同等的免确认触发权）。
- **优先级**：P1（轮转、限流）、P2（明文、模拟器）

---

## 3. 设备-被守护者绑定

### 3.1 绑定唯一性与归属校验（已实现）

- **文件**：`src/main/java/com/example/ylysh/service/IotDeviceCommandService.java:36-59`
- **关键代码**：
  - `:41-43` `if (device.getElderId() != null && !device.getElderId().equals(elderId)) throw new IllegalArgumentException("该设备已绑定到其他老人，请先解绑");`
  - `:44-49` 同老人重复绑定直接成功（`changed=false`，幂等）。
  - `IotController.java:168-174` 校验 `familyElderService.elderIdsOf` 归属与 `canWrite`。
- **入口**：`IotController.java:157-180`（`:168-174` 强制 `canWrite`/admin），`:183-195` unbind（同样 `canWrite`）。
- **迁移**：`V1__baseline.sql:217-234` `iot_device`，`:233` `uk_device_sn(device_sn)`（SN 全局唯一）。
- **现状**：一个设备只能绑定一个被守护者；绑定/解绑均需家属写权限；操作有审计（`IotDeviceCommandService.java:50-51` `iot.device.bind`、`:75-76` `iot.device.unbind`）。
- **问题**：
  - **P2** 绑定/解绑无二次确认与老人侧知情，误绑会导致告警归属错误。
  - **P2** 绑定关系变更不触发老人端/家属端通知。
- **建议**：绑定/解绑时通知第一联系人；对同一设备短期内反复换绑增加审计告警。
- **优先级**：P2

### 3.2 上报归属以设备为准（已实现，正确）

- **文件**：`IotIngestService.java:69`（`findBySn`）、`:81`（`elderId = device.getElderId()`）、`:87`（`event.setElderId(elderId)`，以设备绑定覆盖）
- **现状**：上报事件归属取设备绑定关系，忽略/覆盖客户端传入的 elderId。
- **问题**：无（正面）。
- **建议**：维持。

### 3.3 未绑定设备仍可上报并广播/建单（尚未实现拦截）

- **文件**：`IotIngestService.java:338-376`（`triggerEmergency`）
- **关键代码**：`:351-352` `elder = elderId == null ? null : ...`；`:354` `event.setElderId(elderId)`；`:374` `sseEmitterService.broadcast(...)` —— elderId 为空时 `publish` 走 `broadcast`；`:375-376` 仍 `createOrder(elderId, ...)`。
- **现状**：设备未绑定被守护者时，`sos`/`fall`/`heart_rate`/`temp` 危险事件仍会**全量 SSE 广播**并**创建社区工单**（elderId 为 null）。
- **问题**：**P1** 未绑定/已解绑设备可制造「无主」呼救与工单，污染告警池。
- **建议**：`elder == null` 时只落 `iot_event` 与审计，拒绝 `triggerEmergency` 或仅告警运维。
- **优先级**：P1

---

## 4. 通知送达与升级

### 4.1 网页 / 匿名 SOS 首轮通知（已实现）

- **文件**：`EmergencyController.java:102-105`
- **关键代码**：`notificationService.notifyElderPrimary(event.getElderId(), NotificationService.SEVERITY_CRITICAL, "sos:" + event.getId(), "紧急呼救", elder.getName() + " 触发紧急呼救，请立即联系确认安全。")`
- **实现**：`NotificationService.java:82-84`（`notifyElderPrimary`）→ `:94-106`（`notifyUsers`），bizKey = `sos:{id}`；`:170` `boolean inQuiet = !SEVERITY_CRITICAL.equals(severity) && inQuietHours(pref);` —— critical 直接穿透免打扰。
- **现状**：网页/匿名 SOS 会立即向第一联系人发飞书 + 短信（按偏好），并落 `notify_log`。
- **问题**：见 4.2（未配置通道静默）、4.4（失败无兜底）。
- **优先级**：—

### 4.2 设备触发的紧急事件首轮通知缺失（部分实现 / 疑似缺陷，P0）

- **文件**：`src/main/java/com/example/ylysh/service/IotIngestService.java:338-376`（`triggerEmergency`）
- **关键代码**：整个方法只做三件事 —— `:374` `sseEmitterService.broadcast(...)`、`:375-376` `communityWorkOrderService.createOrder(...)`；**未注入也未调用 `NotificationService`**（该文件 imports 中无 `NotificationService`，方法体无 notify 调用）。
- **对比**：`EmergencyController.java:102-105` 明确调用 `notifyElderPrimary`；`CommunityWorkOrderServiceImpl.java:844-881` `notifyCommunity` 只发**社区站内信/SSE**，不通知被守护者家属。
- **后果**：手环 / 跌倒 / 心率 / 体温触发的 `sos`/`fall`/`heart_rate`/`temp` 事件，**首轮飞书/短信家属通知缺失**。社区侧虽有工单通知（`CommunityWorkOrderServiceImpl.java:872-878` 经 `notifyUsers` 落 `bizType=work_order`），但**被守护者家属侧**只能等 `EmergencyEscalateTask`（3 分钟后）发 `notifyElderContacts`。若 3 分钟内无家属在线看 SSE、社区工单无人处理，则首轮触达延迟 ≥3 分钟。
- **与既有文档不一致**：`backend-architecture.md` §3.2/§5 及 `sos-emergency-response-plan.md` §2 均描述 IoT 事件会「通知第一优先级联系人」，实现与文档不符。
- **状态**：**部分实现**（升级通知存在，首轮家属通知缺失）。
- **问题**：**P0** 设备自动检测到的危险（尤其跌倒/心率）本应最及时触达，当前首轮触达反而弱于手动网页 SOS。
- **建议**：在 `triggerEmergency` 中按事件类型调用 `notificationService.notifyElderPrimary(...)`，bizKey 用 `iot:{emergencyId}`；若担心与 `EmergencyController.sos` 重复，可在创建工单前显式建 `notify_level=1` 的首轮通知。
- **优先级**：P0

### 4.3 通知失败重试（已实现）

- **文件**：`src/main/java/com/example/ylysh/task/NotifyRetryTask.java:21-33`（每 5 分钟）、`NotificationService.java:337-394`（`retryFailed`）
- **关键代码**：`NotificationService.java:338-343` 只处理 `status=FAILED` 且 `retry_count < MAX_RETRY` 且 `next_retry_at<=now`；`:383-390` 3 次用尽后置 `STATUS_FAILED`、`nextRetryAt=null`，**不再重试**；`:60` `MAX_RETRY = 3`；`:386` 重试间隔 10 分钟。
- **迁移**：`V1__baseline.sql:288-301` `notify_log`，`:299` `uk_notify_dedupe(biz_key, channel, user_id)`，status 语义见 `:295` 注释。
- **现状**：失败后自动重试最多 3 次、间隔 10 分钟；重试任务与首轮通知解耦。
- **问题**：
  - **P1** critical（SOS）通知 3 次失败后**无任何告警/人工兜底**，事件可能彻底失联。
  - **P1** 单用户失败仅 `log.warn`（`NotificationService.java:102-104`），不产生审计条目。
  - **P2** `notifyUser` 中 `channelsFor` 为空时直接 `return`（`:140-143`），**不写 notify_log**，无法统计「因未配置通道而未送达」的情况。
- **建议**：
  - critical 通知失败 3 次后升级（如转电话/社区/运维值班），并写 audit_log。
  - 「无可用通道」也落 notify_log（status=skipped），便于送达率统计。
- **优先级**：P1

### 4.4 升级机制（已实现至 level 2，更高层缺失）

- **文件**：`src/main/java/com/example/ylysh/task/EmergencyEscalateTask.java`
- **关键代码**：`:32` `ESCALATE_MINUTES = 3`；`:46-47` 每 30 秒；`:49-54` 扫描 `status=0 AND notify_level<=1 AND create_time<=now-3min`；`:62-69` 原子 `UPDATE ... SET notify_level=2`（`affected==0` 表示已被处理）；`:97-111` `notifyElderContacts(elderId, 2, "sos-escalate:" + id, ...)`，**catch 仅 `log.warn`**。
- **现状**：3 分钟未确认则升级到前 2 位联系人；升级通知使用独立 bizKey（`uk_notify_dedupe` 允许再次落库）。
- **问题**：
  - **P1** 升级是「最后一道」，通知失败无重试、无降级通道、无告警（`:108-110`）。
  - **P1** 升到 level 2 后**无更高升级**（社区/120/电话），与 `sos-emergency-response-plan.md` §3 描述一致，但当前实现同样止步于此。
  - **P2** 升级判定只看 `status=0`（未确认）与 `notify_level<=1`，若首轮通知失败但事件被人工处理，仍可能重复升级（条件更新可避免并发，但业务上可能噪音）。
- **建议**：升级通知失败也走重试；增加 level 3（社区/值班）与失败兜底告警；升级前检查最近通知是否已 `sent`。
- **优先级**：P1

### 4.5 送达状态留痕（已实现，但非真实回执）

- **文件**：`NotificationService.java:198-199`（发送并 `finishLog` 落库）、`:835-879`（`send`/`sendFeishu`/`sendSms`）
- **关键代码**：`:845-871` 飞书返回 `code==0` 即视为送达；`sendSms`（`:873-879`）在 **未配置华为云凭据时回退为留痕模拟**（见 `:42` 类注释），真实送达无法确认。
- **迁移**：`V1__baseline.sql:288-301` 建表（status/uk_notify_dedupe），`V3__family_care_upgrade.sql:32-39` 增补 `retry_count`、`next_retry_at`、`ack_*`，`V18__notify_governance.sql:44-49` 增补 `route_id/route_name/block_rule_id`。
- **现状**：有送达状态、失败原因、重试计数；SOS 回执可联动（`ackByBizKey`）。
- **问题**：**P2** 「送达」仅为平台侧返回，无终端/已读回执；短信通道为模拟（`仅模拟数据`），真实送达无法确认。
- **建议**：接入真实短信回执；关键通知增加「家属已读/已确认」回执口径。
- **优先级**：P2

---

## 5. 审计与事件记录

### 5.1 事件记录（已实现，字段不足）

- **文件**：`src/main/resources/db/migration/V1__baseline.sql:168-185` `emergency_event`
- **关键字段**：`elder_id`、`elderly_name`、`event_type`、`status`、`ack_time/ack_by`、`handle_time/handle_by/handle_remark`、`notify_level`、`second_contact`、`escalate_time`、`create_time`。
- **迁移**：`V31__emergency_client_event.sql:8-14` 增加 `client_event_id` + 唯一键（V1 基线无此列）。
- **现状**：事件全生命周期（触发→确认→处理→升级）有记录。
- **问题**：**P1** 无 `device_sn` / `source`（web/device/anonymous）/ `client_ip` / `signature_ok` 字段，无法区分来源、无法用于取证。
- **建议**：扩展 `emergency_event`（或新增来源表）记录 `source`、`device_sn`、`client_ip`、`client_event_id`、`signature_ok`、`request_hash`。
- **优先级**：P1

### 5.2 SOS 审计日志（尚未实现）

- **文件**：`EmergencyController.java:1-34`（未 import/注入 `AuditLogService`）
- **对比**：`AuditLogService.record` 已在设备密钥（`IotController.java:289-290`）、绑定/解绑（`IotDeviceCommandService.java:50-51,75-76`）、照片/定位/确认/处理等处使用。
- **现状**：SOS 触发、通知、升级、失败**均不写 `audit_log`**，只能靠 `emergency_event` + `notify_log` 拼装。
- **问题**：**P1** 匿名 SOS 无法在 `/api/audit`（`AuditController.java:42-60`）中按操作留痕；通知失败/升级失败无审计条目。
- **建议**：SOS 触发写 `emergency.sos`（含 source/deviceSn/ip/clientEventId）；通知失败与升级写 `notify.fail` / `emergency.escalate`。
- **优先级**：P1

### 5.3 审计留存与可见性

- **文件**：`src/main/java/com/example/ylysh/task/SecurityCleanupTask.java:28,34-50`（`AUDIT_RETAIN_DAYS=90`，每日 03:30 清理）；`AuditController.java:42-60`（仅保留可见范围过滤）。
- **现状**：审计日志保留 90 天，SOS 事件本身（`emergency_event`）无独立留存策略。
- **问题**：**P2** 涉及人身安全的 SOS 事件，90 天审计清理是否满足合规/追溯要求无法确认。
- **建议**：明确 SOS 事件与相关审计的最低留存期（建议 ≥1 年），并与法务/合规确认。
- **优先级**：P2

---

## 6. 风险清单（按优先级）

| 编号 | 风险 | 证据 | 优先级 |
|------|------|------|--------|
| R-SOS-01 | 匿名 SOS 无设备身份/签名，可伪造任意老人呼救 | `AuthInterceptor.java:43-45`；`EmergencyController.java:57-95`；`emergency_event` 无来源字段 | **P0** |
| R-SOS-02 | SOS 无频率限制，可告警轰炸/工单洪水 | `EmergencyController` 未注入 `RateLimitService`；`RateLimitService.java:26-28` | **P0** |
| R-SOS-03 | 设备触发的紧急事件首轮家属通知缺失（仅 3 分钟后升级兜底） | `IotIngestService.java:338-376` 无 `NotificationService` 调用 | **P0** |
| R-IOT-01 | `iot.signature.required` 可一键关闭，无启动校验/告警 | `application.yml:96-99`；`IotSignatureService.java:38-39` | P1 |
| R-IOT-02 | IoT 上报无频率限制 | `IotController.java:133-151` 无 `RateLimitService` | P1 |
| R-IOT-03 | 设备密钥无轮转、明文下发、`/secret` 未限流 | `IotController.java:264-299`；`IotController.java:282-287` | P1 |
| R-IOT-04 | 未绑定设备上报 sos/fall 仍全量广播 + 建单 | `IotIngestService.java:338-376` | P1 |
| R-NTF-01 | critical 通知 3 次失败后无告警/人工兜底 | `NotificationService.java:383-390`；`NotificationService.java:338-343` | P1 |
| R-NTF-02 | 升级通知失败仅 log.warn，无重试/无告警 | `EmergencyEscalateTask.java:97-111` | P1 |
| R-NTF-03 | 升到 level 2 后无更高升级（社区/120/电话） | `EmergencyEscalateTask.java:62-69` | P1 |
| R-AUD-01 | SOS 无审计日志；事件表无来源字段 | `EmergencyController.java:1-34`；`V1__baseline.sql:168-185` | P1 |
| R-AUD-02 | 带 token 调用 SOS 不校验 elderId 归属 | `EmergencyController.java:57-95` | P1 |
| R-SOS-04 | `eventType` 直传并拼接进工单文案 | `EmergencyController.java:58,112` | P1 |
| R-SOS-05 | 姓名兜底导致同名越权（既有 B-R2） | `EmergencyController.java:177,250` | P2 |
| R-IOT-05 | nonce 键不含 elder_id | `IotSignatureService.java:82-97`；`V1__baseline.sql:262` | P2 |
| R-IOT-06 | 模拟器密钥存 sessionStorage，与真实设备同权限 | `ylysh-web/src/api/iot.js:7-8,25-37` | P2 |
| R-NTF-04 | 送达无真实回执；短信为模拟数据 | `NotificationService.java:835-879` | P2 |
| R-AUD-03 | 审计 90 天清理 vs SOS 合规留存无法确认 | `SecurityCleanupTask.java:28` | P2 |

---

## 7. 对 Phase 1 的输入

### 7.1 必须保留的前提

- **不得要求 SOS 请求登录**（`AuthInterceptor.java:43-45` 的放行必须保留），否则阻断真实紧急求助；所有加固必须在业务层完成。

### 7.2 可直接复用 / 需补齐的组件

| 复用对象 | 位置 | Phase 1 建议 |
|----------|------|--------------|
| 设备签名能力 | `IotSignatureService.java:50-116` | 下沉为通用「设备身份校验」，SOS 入口复用；SOS 增加 `deviceSn` + HMAC 头 |
| 幂等能力 | `EmergencyController.java:60-66,131-152` + `V31` | 保留；设备来源事件同样使用 `client_event_id` |
| 限流能力 | `RateLimitService.java:26-28` | 接入 SOS（elderId/IP）与 IoT（deviceSn）；生产用 `APP_SHARED_STATE=redis` |
| 通知/升级 | `NotificationService`、`EmergencyEscalateTask`、`NotifyRetryTask` | 补齐设备路径首轮通知；critical 失败兜底；升级通知失败重试 |
| 绑定校验 | `IotDeviceCommandService.java:36-59` | 绑定/解绑通知与二次确认；密钥轮转 |

### 7.3 建议在 Phase 1 方案中明确的设计决策

1. **双通道 SOS**：设备签名通道（高信任：自动通知+建单）与匿名通道（低信任：落库+待核实，仅通知第一联系人或人工核实），避免「要么裸奔、要么要登录」的二选一。
2. **设备密钥生命周期**：解绑/换绑即失效；`/secret` 限流 + 一次性明文；`keyVersion` 参与签名校验。
3. **签名开关防误关**：生产强制 `required=true`，关闭即启动失败或高危告警。
4. **通知可信闭环**：设备触发事件必须首轮通知；critical 通知失败 3 次后升级（社区/值班/电话）；所有失败写 `audit_log`。
5. **来源可追溯**：`emergency_event` 增加 `source/device_sn/client_ip/signature_ok/request_hash`，并在 `/api/audit` 可见。
6. **与 Phase 2 对齐**：上述项对应 `sos-emergency-response-plan.md` §2「安全落地前置项」的 P0/P1，Phase 2 主体层需预留 `notify_level`、`source`、设备签名等字段。

### 7.4 无法确认项（需运行时/配置核实）

- 真实部署是否启用 `APP_SHARED_STATE=redis`、`IOT_SIGNATURE_REQUIRED` 实际取值。
- 飞书/短信渠道是否已配置真实凭证（当前短信为模拟实现）。
- 是否存在网关层（Nginx/Ingress）额外的 SOS 限流或 WAF 规则（代码层无法确认）。

---

*本报告为只读审计，未修改任何业务代码。所有行号基于 HEAD `04e8c3e`，如后续提交变更需复核。*
