# B. 后端业务架构审计

> 审计对象：`e:\ICT\Medical`，分支 `main`，HEAD `04e8c3e`（`docs(v2): 新增 Phase 0 审计与 Flyway 版本核验报告`）。
> 代码范围：`src/main/java/com/example/ylysh`；只读审计，未修改任何业务代码。
> 规模实测（本轮 `Get-ChildItem` / `git grep`）：controller **59**、service **144**（含 `impl`/`ocr`/`nurse`/`sms`/`knowledge` 子包）、mapper **66**、entity **66**、`@RestController` 59。
> 状态口径：已实现 / 部分实现 / 仅有前端展示 / 仅模拟数据 / 尚未实现 / 无法确认。
> 说明：HEAD `26949f7..04e8c3e` 的 `src/main/java` 差异为空，后端代码与上一轮一致；本报告对上一版结论中两处与实测不符的地方做了更正（见 §1、§3 的「更正」）。

## 0. 结论摘要表

| 子域 | 状态 | 最高优先级问题 |
| --- | --- | --- |
| 包结构与分层 | 部分实现 | 无 dto/vo 层；1 处 Controller 直连 Mapper（P1） |
| 模块边界 | 部分实现 | 业务域与技术域（agent/eda/ml/kg/depth）同层混布，Controller 跨域编排（P1） |
| 统一返回结构 | 已实现 | 3 个 Controller 完全未用 `Result`；下载/MCP/探针例外（P2） |
| 参数校验 | 尚未实现 | controller 层 `@Valid/@Validated` 命中 **0**，52 处 `@RequestBody Map`（P0） |
| 事务边界 | 部分实现 | `@Transactional` 仅 6 文件；SOS/工单/补记多表写无边界（P0/P1） |
| 异常处理 | 已实现 | 全局异常完善，但审计/通知/事件落库普遍吞异常（P1） |
| 数据一致性 | 部分实现 | 幂等仅覆盖 3 处写接口；ShedLock 已覆盖全部定时任务（P1） |
| 权限与归属 | 部分实现 | `AuthorizationService` 仅 4/59 Controller 引用；SOS 匿名不校验归属（P0） |
| 重复逻辑 | 部分实现 | 提醒发布、SSE 推送、工单列表重复（P2） |

## 1. 包结构与分层（部分实现）

### 1.1 分层实测

- 主链路 `controller → service → mapper` 成立：`service`/`mapper`/`entity` 之间未发现反向依赖（`git grep` 未见 service 引 controller、entity 引 service/mapper、mapper 引 service/controller）。
- **无 `dto`/`vo` 包**：全库无 `class *DTO` / `*VO`（仅 `agent/VoiceCommandCatalog` 等含内部 DTO 命名）。请求体几乎全部是 `Map<String,Object>` 或**直接绑定实体**。
- 鉴权不是 Spring Security：`pom.xml` 仅 `spring-security-crypto`；鉴权在 `config/AuthInterceptor.java` + `config/WebMvcConfig.java`。

### 1.2 跨层直接调用（证据）

| 位置 | 现状 | 问题 | 优先级 |
| --- | --- | --- | --- |
| `controller/AdminExtensionController.java:10`（import）、`:74`（字段）、`:639`（`modelVersionMapper.selectOne(...)`） | Controller 直接注入并调用 `ModelVersionMapper` | **Controller 直连 Mapper**，绕过 service 事务/审计/权限；同方法内还直接 `objectMapper.readValue` 反序列化模型 | P1 |
| `controller/EmergencyController.java:46-52` | 单控制器注入 5 个服务（emergency/familyElder/familyUser/elder/eventStream/communityWorkOrder/notification） | 跨 emergency + community + notification 三域编排，无应用层 | P1 |
| `service/impl/CommunityWorkOrderServiceImpl.java:74,104`、`:844` | 工单服务内 import `ElderService`，并在 `@Transactional` 内自拼 SSE + 通知 + 文案 | 业务规则与推送/外部副作用下沉到单个 service，难单测 | P1 |
| `service/impl/AuditLogServiceImpl.java:36-39` | 审计服务依赖 family/elder/community/admin **四个账号服务**，`resolveUsername` 每次按角色查 1 张表 | 审计与业务账号耦合，且为 N+1 查询 | P2 |
| `controller/ElderReminderController.java:89`、`FamilyReminderController.java:105`、`FamilyController.java:380`、`VoiceRecordController.java:423` | Controller 直接注入 `EventStreamService` 发 SSE | 实时推送逻辑散落 8 个 Controller（`git grep -l EventStreamService` 命中 8） | P2 |

- **更正**：上一版报告称「未发现 controller 直接 import mapper」。实测 `AdminExtensionController` 确有 `import com.example.ylysh.mapper.ModelVersionMapper`（`:10`），属真实越层，特此更正。

### 1.3 模块边界

- 包按「技术域」而非「业务域」切分：`agent`（59 个类）、`eda`（27）、`ml`（8）、`kg`（5）、`depth`（4）、`home`（2）、`catalog`（1）与业务 `service`/`controller` 同级。
- 后果：`controller` 可直接依赖 `agent`、`eda`、`ml`、`kg`、`depth`（`git grep` 的 controller import 清单可见 `agent.CareAgentService`、`eda.EdaTaskService`、`ml.RiskModel`、`kg.CareKnowledgeGraphService` 等），业务域之间无编译期隔离，易形成循环依赖与「上帝 Controller」。
- 典型「上帝 Controller」：`AdminController.java` 1468 行、`CommunityController.java` 1336 行、`AdminExtensionController.java` 961 行、`StatisticsController.java` 772 行（实测行数）。

## 2. 重复与耦合（部分实现）

| 重复场景 | 位置 A | 位置 B | 问题 | 优先级 |
| --- | --- | --- | --- | --- |
| 提醒发布 | `ElderReminderController.java:89` | `FamilyReminderController.java:105` | 同一段 `publishToUsers(userIdsOfElder, "reminder", ...)` 两处复制 | P2 |
| 通用 SSE 推送 | `EmergencyController.publish`（`:285-300`） | `CommunityController.java:1400`、`VoiceRecordController.java:423` | 无统一 `EventPublishService`，payload 结构各写一遍 | P2 |
| 工单列表查询 | `CommunityWorkOrderServiceImpl.listVo`（`:110-140`） | `FamilyCommunityOrderController`（既有清单） | 同一查询口径两处维护，易漂移 | P2 |
| 存证/图片读取 | 既有报告记录 `CommunityController.java:462`、`FamilyCareMessageController.java:114` | — | 文件定位与降级逻辑重复 | P2 |
| 指标聚合 | `StatisticsController` | `ReportController` | 指标口径两处计算 | P2 |

- 建议：抽 `ReminderPublisher`（统一 SSE + 通知）、`EvidenceFileService`、`WorkOrderQueryService`；统计口径下沉到单一 service。

## 3. 事务与一致性（部分实现）

### 3.1 事务覆盖实测

- `@Transactional` 全库仅 **10 处 / 6 个文件**：
  - `eda/EdaEvolutionService.java:159,214`；`eda/EdaTaskService.java:65,174`
  - `service/DoseUndoService.java:46`
  - `service/impl/CommunityWorkOrderServiceImpl.java:74`
  - `service/impl/MedicationPlanServiceImpl.java:39,80`
  - `service/ocr/OcrRecognitionService.java:77,146`
- 其余写多表/写后外发的路径**均无事务边界**。

### 3.2 典型缺失（证据）

| 位置 | 现状 | 风险 | 优先级 |
| --- | --- | --- | --- |
| `controller/EmergencyController.java:58-114`（`sos`） | 无 `@Transactional`：`saveSos`（写 emergency_event）→ `publish`（SSE）→ `notifyElderPrimary`（写 notify_log + 短信）→ `createOrder`（写工单），四步独立提交 | 通知成功而工单失败（或反之）即状态不一致；SOS 属最高危链路 | P0 |
| `service/impl/CommunityWorkOrderServiceImpl.java:74-105` | `createOrder` 标注 `@Transactional`，但 `:104` 在事务内调用 `notifyCommunity(order,"created")`（`:844-881`，内部查社区用户 + SSE + 通知） | 若通知抛异常则整个建单回滚；若提交后推送失败则工单已存在而无通知。副作用未移出事务 | P1 |
| `service/DoseTaskService.java:347-379`（`markManual`） | 先条件 `update`（dose_task），再 `safeRecord(event)`（写 medication_event），无 `@Transactional`；`safeRecord` 捕获异常仅 `log.warn`（`:714-721`） | 剂次状态已改、事实事件丢失 → 依从率与事件流不一致 | P1 |
| `service/impl/MedicationPlanServiceImpl.java:39-75`（`createIfAbsent`） | `@Transactional` + `synchronized (lock)`（`:54`，按 elderId 的本地锁） | 本地锁仅在单实例有效；多实例部署（`deploy/huawei-cloud` 02-api replicas=2）下重复计划仍可能并发写入 | P1 |

### 3.3 幂等与并发

- **已实现**：`service/IdempotencyService.java`（`claim/complete/release` 两段式 + 唯一键），仅用于 `VoiceRecordController.java:348-376`、`ElderNurseController.java:77-145`。SOS 用 `clientEventId` + `DuplicateKeyException`（`EmergencyController.java:118-129`）。
- **缺口**：
  - `controller/DoseTaskController.java:71-91`（`mark`）无幂等键，双击/重试可重复写 medication_event；
  - `EmergencyController` 建单 `createOrder` 无唯一约束兜底（`:960` 注释仅依赖 `createOrder` 事务 + 行锁）；
  - 社区工单去重、存证上传等未见幂等表接入。
- **更正**：上一版报告称「未发现 Redisson/`@SchedulerLock` 分布式锁」。实测 ShedLock **已启用**：`config/SchedulerLockConfig.java:18`（`@EnableSchedulerLock(defaultLockAtMostFor="PT10M")`）+ `task/` 下 **15 处 `@SchedulerLock`**（AgentAutomation、CommunitySla、DoseTaskMaterialize、EmergencyEscalate、MedicationRemind、NotifyRetry 等），`V20__platform_enhancements.sql` 建 `shedlock` 表。多实例定时任务重复执行风险**已缓解**；但**业务写路径**（非定时任务）仍无分布式锁。
- 建议：把通知/SSE 移出事务（outbox + 重试）；`mark` 接入 `IdempotencyService`；建单加唯一约束；用 DB 唯一键/分布式锁替代 `synchronized`。

## 4. 异常处理（已实现，存在吞异常）

### 4.1 全局异常（已实现）

- `common/GlobalExceptionHandler.java:34-116`（`@RestControllerAdvice`）覆盖 `BindException`、`ConstraintViolationException`、参数/请求体错误、`NoResourceFoundException/NoHandlerFoundException`（404）、`ResponseStatusException`（保留 401/403/429）、`Exception` 兜底；4xx 记 warn、5xx 记 error。
- 缺口：`handleUnexpected`（`:112-116`）未标 `@ResponseStatus`，未知异常对外仍是 **HTTP 200 + `code:1`**（注释解释了为何对 404/401 特殊处理，但 500 仍被压成 200），监控难以按状态码告警（P2）。

### 4.2 吞异常（证据）

| 位置 | 现状 | 影响 | 优先级 |
| --- | --- | --- | --- |
| `service/impl/AuditLogServiceImpl.java:58-60,78-80` | 审计写失败仅 `log.warn`，不抛、不补偿、不落 outbox | 审计可追溯性丢失，属合规风险 | P1 |
| `service/DoseTaskService.java:714-721`（`safeRecord`） | medication_event 写失败仅 `log.warn` | 事实事件静默丢失 | P1 |
| `service/NotificationService.java:94-105` | `notifyUsers` 对单个家属失败仅 `log.warn`（`MAX_RETRY=3` 在 `notifyUser` 内部）；`recordSkipped` 只记跳过 | 通知失败无统一补偿/告警链路 | P1 |
| `service/AgentEmergencyService.java:65-90` | SOS 的家属通知 / 工单创建 / 实时推送**三段各自** `catch + log.warn` | 任一环失败即静默，SOS 链路无失败上报 | P1 |
| `service/AgentTrajectoryService.java:63-64`、`AgentFeedbackService.java:58-59` | 轨迹/反馈落库失败仅 warn | 观测数据缺失 | P2 |
| `controller/ElderNurseController.java`（既有记录 `:174,188`） | `toLong/toInt` 捕获 `NumberFormatException` 返回 null | 非法入参被静默当空值，掩盖调用错误 | P2 |

- 全库 `catch (Exception` 命中 **378** 处、`log.warn` **153** 处，吞异常是普遍模式而非个案；未见 `printStackTrace`/`System.out`（0 命中），日志规范本身尚可。
- 建议：审计/通知/事件统一接入 outbox 或重试队列，并对 ERROR 级失败接告警；SOS 链路失败必须可观测。

## 5. 接口与参数校验（参数校验：尚未实现）

### 5.1 参数校验（P0）

- 实测：`controller` 包 `@Validated|@Valid` 命中 **0**；全库无自定义 `@interface` / `ConstraintViolation` 触发源（`common/GlobalExceptionHandler.java:41-58` 的校验分支无调用来源）。
- **52 处** `@RequestBody Map<String, ...>`（无类型、无约束），典型：
  - `AuthController.login/register/changePassword`（`Map<String,String>`）
  - `AdminController.createStaff/updateStaff/...`（`Map<String,Object>`）
  - `EmergencyController.handle`（`Map<String,String>`）
  - `NotifyController.savePreference/saveRoute`（绑定 entity）
- **直接绑定实体作为请求体**（无 DTO、无校验，实体字段全量暴露）：`AdminDrugController.java:43,56`（`DrugMaster`）、`AdminNotifyController.java:53,84`（`NotifyBlockRule/AlertRule`）、`ClinicalController.java:70`（`ElderClinical`）、`IotController.java:135`（`IotEvent`）、`MedicationPlanController.java:42`（`MedicationPlan`）、`NotifyController.java:48,134`、`EmergencyController.java:58`（`EmergencyEvent`）。
- 缺失校验的高危写接口：`EmergencyController.sos`（匿名）、`MedicationPlanController.create`（建计划即生效）、`DoseTaskController.materialize`、`AdminDrugController.create/update`。
- 建议：引入 `dto`/`vo` 包 + `jakarta.validation` + 类级 `@Validated`，优先覆盖匿名接口与写库接口；实体与请求体解耦。

### 5.2 统一返回结构（已实现，少数例外）

- `common/Result.java`（`code/message/data`，`ok/fail`）为统一包装；**56/59** Controller 使用 `Result`。
- 未使用 `Result` 的 Controller（`git grep -L "Result<"`）：`EventController`、`HealthController`、`McpController`。
- 其他例外：文件下载（`CommunityController`、`FamilyCareMessageController`、`MedicalCaseController`、`RecordController`、`OcrController`、`OcrRecognitionController`）、`AgentController.java:509`（`shutdownExecutor` 返回 void）。
- 拦截器 `AuthInterceptor.reject`（`:165-171`）**手拼 JSON 字符串**（`{"code":401,...}`），未复用 `Result`，且 `code` 用 HTTP 状态码而非业务码，与 `Result` 约定不一致（P2）。
- 建议：探针/下载/MCP 可豁免并注释；`shutdownExecutor` 返回 `Result`；拦截器改用 `Result` 序列化。

## 6. 风险清单（按优先级）

| 编号 | 问题 | 证据（文件:行） | 优先级 |
| --- | --- | --- | --- |
| B-R1 | Controller 层参数校验 0 覆盖，52 处 `Map` 请求体 | `git grep -E "@Validated\|@Valid" -- controller` = 0 | P0 |
| B-R2 | 匿名 SOS 不校验呼救方与老人归属；`list/ack/handle` 以姓名兜底越权 | `EmergencyController.java:58-96,177,250` | P0 |
| B-R3 | 通知/建单/补记多表写无事务边界与补偿 | `EmergencyController.java:58-114`、`CommunityWorkOrderServiceImpl.java:74,104`、`DoseTaskService.java:347-379` | P0/P1 |
| B-R4 | 审计/事件/通知失败即吞，无 outbox/告警 | `AuditLogServiceImpl.java:58-60,78-80`、`DoseTaskService.java:714-721`、`AgentEmergencyService.java:65-90` | P1 |
| B-R5 | 对象级授权仅 4/59 Controller 引用，无统一切面 | `git grep -l AuthorizationService -- controller` = 4 | P1 |
| B-R6 | `mark` 无幂等；建单无唯一约束；`synchronized` 多实例失效 | `DoseTaskController.java:71-91`、`MedicationPlanServiceImpl.java:54` | P1 |
| B-R7 | Controller 直连 Mapper；Controller 跨域编排；无 DTO 层 | `AdminExtensionController.java:10,74,639`、`EmergencyController.java:46-52` | P1 |
| B-R8 | 无分布式锁（业务写路径） | 未发现 Redisson；ShedLock 仅用于定时任务 | P1 |
| B-R9 | 提醒/SSE/工单列表重复实现 | `ElderReminderController.java:89`、`FamilyReminderController.java:105` | P2 |
| B-R10 | 3 个 Controller 未用 `Result`；拦截器手拼 JSON | `EventController`、`HealthController`、`McpController`、`AuthInterceptor.java:165-171` | P2 |
| B-R11 | `handleUnexpected` 返回 200，5xx 不可按状态码告警 | `GlobalExceptionHandler.java:112-116` | P2 |

## 7. 对 Phase 1 的输入

- Phase 1（双空间前端体验）不应改变后端权限与事务语义；前端需**显式不模拟权限**，提示文案与后端真实 401/403 对齐。
- B-R1/B-R5/B-R7 属后端加固，建议纳入 Phase 2「统一主体与授权底座」前置任务；B-R1（DTO + 校验）是 B-R5/B-R7 落地时的顺带收益。
- B-R2 属 SOS 专项（见 `sos-security-review.md` / `sos-emergency-response-plan.md`），独立于 Phase 1，**不得**在 Phase 1 把 SOS 纳入新角色默认权限。
- B-R3/B-R4 建议在 Phase 1 之后、灰度之前处理，否则双空间改造会放大通知/工单不一致的暴露面。
- 低风险可立即修：`AdminExtensionController` 直连 Mapper 收回 service（B-R7）、拦截器 `reject` 复用 `Result`（B-R10）。

---
> 证据方法：只读 `Get-ChildItem`/`git grep`/`Get-Content` 抽验；行号基于 HEAD `04e8c3e`。标注「无法确认」的项（如线上对象存储、前端 token 分支）不在本报告下结论。
