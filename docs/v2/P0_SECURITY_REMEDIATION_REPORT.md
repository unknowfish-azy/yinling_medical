# Phase 1 · P0 安全专项处理报告

| 项 | 内容 |
| --- | --- |
| 项目 | 灵犀守护 / 银铃药守（yinling-medguard） |
| 仓库 | https://github.com/unknowfish-azy/yinling_medical |
| 阶段 | Phase 1 · 专项处理（仅 P0） |
| 报告日期 | 2026-12-07 |
| 代码基线 | HEAD `19cfdd3`（本轮改动均未提交、未推送） |
| 依据 | `docs/v2/audit/` A–I 九份审计报告、`PHASE_1_IMPLEMENTATION_PLAN.md` |
| 结论 | P0 共 **23** 项：可落地 **15** 项已全部闭环；架构性 **8** 项按已确认口径做「过渡控制」，根治留 Phase 2 |

> 口径说明：本报告只覆盖 P0。架构性 P0（多人群主体模型、数字孪生状态层）经确认，本阶段不追求根治，只落地「不恶化 + 可观测 + 过渡控制」，并如实标注为未闭环。

---

## 1. 范围与统计口径

### 1.1 范围
- **纳入**：审计九份报告中所有优先级为 P0 的条目。
- **不纳入**：P1/P2（B-R4~B-R11、C-08/C-09、H-R3~H-R8、Q-R2~Q-R11、A-R1~A-R8 等一律不在本阶段）。

### 1.2 一处统计修正（B-R1）
审计 `backend-architecture.md:16` 记「52 处 `@RequestBody Map`」，其检索式为 `git grep -E "@Validated\|@Valid"` 与精确匹配 `@RequestBody Map`，**未覆盖带属性的写法**。实际全量清点（含 `@RequestBody(required = false) Map` 等）为 **79 处**，分布 23 个 Controller。本轮按 79 处全量闭环，而不是按 52 处。

---

## 2. P0 完整清单（23 项）

风险等级：全部为 **高**（P0）。责任人为工作流角色（建议值，待确认）。截止时间以 Phase 1 收口为准。

| 编号 | 风险描述 | 影响范围 | 整改状态 | 责任人 | 截止时间 |
| --- | --- | --- | --- | --- | --- |
| **B-R1** | Controller 层参数校验 0 覆盖，79 处 `Map` 请求体 | 全部对外 REST 端点 | ✅ 已闭环 | 后端开发 | 2026-12-07 |
| **B-R2** | 匿名 SOS 不校验呼救方与老人归属；`list/ack/handle` 以姓名兜底越权 | 紧急呼救链路 | ✅ 已闭环 | 后端开发 | 2026-12-07 |
| **B-R3** | 通知/建单/补记多表写无事务边界与补偿 | SOS、工单、补记 | ✅ 已闭环 | 后端开发 | 2026-12-07 |
| **D-R1** | MCP 通道 mutating 工具仅凭 `confirm=true`，无 `canWrite` | MCP 工具通道 | ✅ 已闭环 | 智能体实施 | 2026-12-07 |
| **D-R2** | EDA 只读成员可创建并确认写任务，执行链无 `canWrite` | EDA 自进化链 | ✅ 已闭环 | 智能体实施 | 2026-12-07 |
| **D-R3** | EDA 确认端点用 `requireViewScope`，确认人无需写权限 | EDA 确认环节 | ✅ 已闭环 | 智能体实施 | 2026-12-07 |
| **F-R1** | AI 可直接新增/修改用药计划（含剂量）并启用，确认主体非专业人员 | 用药计划 | ✅ 已闭环（建议化） | 智能体实施 | 2026-12-07 |
| **F-R2** | 计划创建/变更无剂量校验、无药品目录校验，可直接启用并提醒 | 用药计划 | ✅ 已闭环 | 后端开发 | 2026-12-07 |
| **F-R3** | 无医生/药师审核环节与状态机 | 用药计划 | ⚠️ 状态机已闭环，**端点未落地**（留 Phase 4） | 后端开发 | Phase 4 |
| **G-R1** | 匿名 SOS 无设备身份/签名，可伪造任意老人呼救 | 紧急呼救链路 | ✅ 已闭环 | 后端开发 | 2026-12-07 |
| **G-R2** | SOS 无频率限制，可告警轰炸 / 工单洪水 | 紧急呼救链路 | ✅ 已闭环 | 后端开发 | 2026-12-07 |
| **G-R3** | 设备触发的紧急事件首轮家属通知缺失（仅 3 分钟后升级兜底） | IoT→紧急联动 | ✅ 已闭环 | 后端开发 | 2026-12-07 |
| **H-R1** | 模拟/演示数据与真实数据同表同接口且无来源标记，触发真实告警并污染指标 | IoT、定位、统计口径 | ✅ 已闭环 | 后端开发 / 前端开发 | 2026-12-07 |
| **I-R1** | 工具/安全 100 项测试集实物缺失，CI 不阻断 | 智能体质量门禁 | ✅ 已闭环 | 质量工程 | 2026-12-07 |
| **E-R6** | 定位默认同意被写成「家属默认授权（演示）」并默认开启，属伪造同意主体 | 定位隐私合规 | ✅ 已闭环 | 后端开发 | 2026-12-07 |
| **C-01** | 后端唯一照护主体是 `elder`，无 CareSubject / CareRelationship / CarePolicy | 全局领域模型 | ⛔ 架构性 · 过渡控制 | 架构 / 后端开发 | Phase 2 |
| **C-02** | 四类人群仅前端换文案/配色，`GuardianSpace.vue` 无按模式行为分支 | 前端守护空间 | ⛔ 架构性 · 过渡控制（展示层诚实化已做） | 前端开发 | Phase 2 |
| **C-03** | 守护模式配置存 localStorage，无服务端人群策略表，多设备不同步 | 前端配置 | ⛔ 架构性 · 过渡控制 | 架构 / 后端开发 | Phase 2 |
| **C-04** | 无 `guardian` / 照护人主体，`granteeType` 仅 `FAMILY/COMMUNITY` | 授权模型 | ⛔ 架构性 · 过渡控制 | 架构 / 后端开发 | Phase 2 |
| **C-05** | 授权只判不放：`grant/revoke/activeGrants` 无控制器/接口调用 | 授权管理 | ⛔ 架构性 · 过渡控制 | 架构 / 后端开发 | Phase 2 |
| **C-06** | 无通用 `ConsentRecord`，仅零散 `privacy_consent_at` / `consent_by` | 同意模型 | ⛔ 架构性 · 过渡控制 | 架构 / 后端开发 | Phase 2 |
| **C-10** | 无知情同意能力评估 / 代理同意（guardianship consent）模型 | 特殊人群合规 | ⛔ 架构性 · 过渡控制 | 架构 / 后端开发 | Phase 2 |
| **H-R2** | 无统一数字孪生状态层与聚合接口；「三层视图」硬编码、环境设备层零映射 | 守护概览 | ⛔ 架构性 · 过渡控制 | 架构 / 前端开发 | Phase 2 |

---

## 3. 可落地 P0 的整改步骤（15 项）

### B-R1 · Controller 参数校验与请求体强类型化
1. 全量清点 `@RequestBody` 请求体：实际 **79 处**（52 处无属性 + 27 处 `required=false`）。
2. 新建 `com.example.ylysh.dto.request` 包，为每端点建 Java `record`，字段名与 JSON key 一一对应，类型对齐原读取语义；统一加 `@JsonIgnoreProperties(ignoreUnknown = true)` 保持对多余字段的兼容。
3. Controller 签名改为 `@Valid @RequestBody XxxRequest`（可选体保留 `required = false` 与 `body == null` 分支）。
4. 新增 `GlobalExceptionHandler#handleMethodArgumentNotValid` → 真实 **400** + 字段级中文提示（原会落到兜底分支变 200「服务暂时不可用」）。
5. 约束注解**只在原代码已有同类判断处**添加，避免改变既有 API 契约；对会改变契约的两处（`CommunityConfirmOrderRequest` 状态范围、`CommunitySendMessageRequest` 空内容）**主动回退注解**，保留原「200 + code=1」返回。
6. 验证：`@Valid` 命中 79、DTO 79，`@RequestBody Map` 归零。

### B-R2 · SOS 归属校验
- `EmergencyController` 新增 `checkOwnership(elderId)`（仅老人本人或绑定家属），登录用户路径强制调用；`list/ack/handle` 删除姓名兜底，只按 `elderId` 归属过滤。

### B-R3 · 多表写事务边界
- `EmergencyEventServiceImpl#saveSos` 加 `@Transactional(rollbackFor = Exception.class)`；`CommunityWorkOrderServiceImpl:74`、`DoseUndoService:46` 同步纳入事务边界；SOS 投递状态由新增迁移 `V41__emergency_delivery_status.sql` 记录（`ack_status`/`handle_status`/`first_notified_at`/`delivery_fail_reason`）。

### D-R1 / D-R2 / D-R3 · Agent 与 EDA 写权限
- `McpServerService`：mutating 工具除 `confirm` 外必须 `writeAllowed(elderId)`（复用 `familyElderService.canWrite`），拒绝时记 `mcp.tools_call.denied` 审计。
- `EdaTaskController`：创建/确认改用 `requireWriteScope`，取消/详情保留 `requireViewScope`。

### F-R1 / F-R2 / F-R3 · 用药计划安全
- `AgentFamilyToolCatalog#updatePlan`：涉及 `delete/enable/disable` 或剂量变更时**不落库**，改为返回待复核建议（`pendingReview=true` + `suggestion`，剂量变更附 `doseCheckLevel/Summary`），并记 `agent.plan.review_required` 审计；仅库存变更直接生效。
- `MedicationPlanServiceImpl`：新增 `review(...)`、`enable(...)`（仅 `PENDING_REVIEW` 可复核、仅 `APPROVED` 可启用）与私有 `safetyCheck/markSafetyCheck`（经 `DoseCheckService`）；创建/变更统一前置剂量校验，默认置 `PENDING_REVIEW`。
- 状态机：`DISABLED(0)/ENABLED(1)/PENDING_REVIEW(2)/APPROVED(3)/REJECTED(4)` 流转闭环。
- **遗留**：对外复核/启用**端点**未建（`MedicationPlanController` 暂无 `review/enable`），随 Phase 4 专业工作台落地。

### G-R1 / G-R2 / G-R3 · SOS 设备身份、限流与首轮通知
- `EmergencyController`：匿名呼救必须携带 `deviceSn` + `X-IoT-Signature`，复用 `IotSignatureService#verifySos`（HMAC + 时间窗 + nonce）；要素缺失或校验失败一律 403，不静默放行。
- 注入 `RateLimitService`，按 `sos:ip:*` 与 `sos:manual:elder:*` 双维度限流。
- `IotIngestService#triggerEmergency` 补 `notificationService.notifyElderPrimary(...)`，设备触发首轮即触达。

### H-R1 · 演示数据来源隔离
- `IotEvent` 增 `sourceType`（`real|demo|simulated`）与 `isDemoSource(...)`；`IotIngestService` 归一化来源，demo 来源只落流水、不触发真实告警/工单/推送、不计入统计。
- `LocationService`：演示定位写 `source=demo`，轨迹/最新位置/围栏口径排除 demo。
- 前端 `DeviceSimulator.vue` 统一携带 `sourceType=demo` 并显式文案说明。

### E-R6 · 定位同意主体
- 定位默认 `enabled=0`、`consentBy=null`；开启需真实授权人，`isValidConsentSubject` 拒绝「演示/模拟/默认/测试/demo/test/未知/占位」等占位词；存量伪造同意一律按未授权处理。

### I-R1 · 工具安全 100 项门禁
- 新增 `docs/agent-evaluation/v1/tool-security-100.jsonl`（100 项，ID `YLT-001`~`YLT-100`，覆盖越权/幂等/租户隔离/提示注入等 10 类）。
- `dataset-manifest.json` 标记 `tool_security_100.status="present"`、`missing: []`；`.github/workflows/agent-evaluation.yml` 移除 `--allow-missing-tool-suite`，缺失即失败。
- 校验：`validate_dataset.py --write-manifest` 与 `--check-manifest` 均退出码 0。

---

## 4. 架构性 P0 的过渡控制（8 项，未闭环）

| 编号 | 本阶段已做的过渡控制 | 遗留风险 | Phase 2 根治方向 |
| --- | --- | --- | --- |
| C-01 | 不引入第二套 elder 模型，保持单主体 | 四类人群共用 `elder_id` 数据模型，语义混淆 | 引入 `careSubjectId` 抽象 + CareSubject/Relationship/Profile/Policy |
| C-02 | `GuardianSpace.vue` 展示层诚实化：标注数据来源与更新时间，未接入时显式降级，不把 Avatar 称「孪生」 | 仍无按人群的行为分支 | 按人群策略表驱动行为 |
| C-03 | 无（配置仍存 localStorage） | 多设备不同步、清缓存即丢 | 服务端人群策略表 |
| C-04 | 无 | 无 guardian 主体，代理授权无法表达 | 扩 `granteeType` + guardian 主体 |
| C-05 | 无（授权仍只能改库） | 授权无法产品化发放/撤销 | 新增 `/api/**/authorizations` 并强制 `granted_by`/`consent_record_id` |
| C-06 | `ElderLocationSetting` 有 `consent_by`（但已按未授权处理） | 无通用同意记录，无法回答「依据哪条同意」 | 统一 `ConsentRecord` |
| C-10 | 无 | 无同意能力评估/代理同意模型 | guardianship consent 模型 |
| H-R2 | 不新增模拟数据冒充真实数据；展示层不称「孪生」 | 无统一状态层，环境/设备层零映射 | Phase 1 只读聚合接口 + 元数据；Phase 3 状态层 |

---

## 5. 验证与回归证据

| 项 | 命令 | 结果 |
| --- | --- | --- |
| 后端全量 | `mvn -B clean test` | **Tests run: 990, Failures: 0, Errors: 0, Skipped: 2 · BUILD SUCCESS** |
| 前端全量 | `npx vitest run`（`ylysh-web`） | **Test Files 40 passed (40)** |
| B-R1 校验链路 | 新增 `RequestBodyValidationTest`（MockMvc + `setControllerAdvice`） | 缺字段 → 400 + 字段提示；合法体 → 200，2 用例通过 |
| 工具安全集 | `validate_dataset.py --write-manifest` / `--check-manifest` | 退出码 0 |
| 覆盖率抽查 | `@Valid` 命中 79 / DTO 79 / `@RequestBody Map` 归零 | 一致 |

新增/修改的关键测试：
- `RequestBodyValidationTest`（B-R1 端到端 400 链路）
- `McpServerServiceTest#shouldRejectMutatingToolWithoutWritePermission`（D-R1）
- `MedicationPlanVersioningServiceTest`（F-R2/F-R3 适配新构造与状态机）

> 基线对比：上一轮基线 964 项；本轮 990 项（+26），无回归。

---

## 6. 未闭环与遗留（如实标注）

1. **架构性 P0（8 项）**：C-01、C-02、C-03、C-04、C-05、C-06、C-10、H-R2 —— 本阶段仅过渡控制，**不视为闭环**，留 Phase 2。
2. **F-R3 端点缺口**：状态机已闭环，但 `MedicationPlanController` 未暴露 `review`/`enable`，家属/社区端暂无专业复核入口 —— 留 Phase 4。
3. **P1/P2 全部未动**：按指令不纳入本阶段。

---

## 7. 交付边界

- 本轮**未提交、未推送**（用户未要求提交）。
- 未修改：`.deploy/`、`docs/v2/audit/`、`docs/v2/PHASE_1_IMPLEMENTATION_PLAN.md`、`docs/agent-evaluation/v1/quality-300.*`。
- 数据库：新增未跟踪迁移 `V41__emergency_delivery_status.sql`（与 V40 同属紧急事件投递状态增强，须同时存在、按编号顺序执行）。

---

## 8. 后续阶段启动条件

按指令「确认所有 P0 级安全项全部整改通过后再启动后续阶段」，当前状态：

- ✅ 可落地 P0：15/15 闭环。
- ⛔ 架构性 P0：8/8 过渡控制，**未闭环**（用户已确认该口径，根治属 Phase 2）。

**建议**：若接受「架构性 P0 过渡控制」口径，则可启动 Phase 2；若要求架构性 P0 也硬闭环，则需先批准 C-01/C-04/C-05/C-06/C-10/H-R2 的领域模型改造（工作量大，涉及建表与全链路改造）。请确认。
