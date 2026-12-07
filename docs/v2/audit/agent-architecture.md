# 灵犀守护 V2.0 · Agent 智能体系统审计报告（Phase 0 · 只读）

- 审计对象：`e:\ICT\Medical`，分支 `main`，HEAD `04e8c3e`（基线 `26949f7` 之后新增 `eda/**` 自进化智能体运行时）
- 审计范围：`src/main/java/com/example/ylysh/agent/**`（47 个类）、`src/main/java/com/example/ylysh/eda/**`（29 个类）、`controller/{AgentController,McpController,EdaTaskController}.java`
- 审计方式：静态代码只读；未修改任何业务代码；未执行写接口
- 关联文档：`docs/v2/api-inventory.md`、`docs/v2/authorization-matrix.md`、`docs/v2/sos-security-review.md`、`docs/v2/audit/infrastructure-audit.md`
- 说明：本报告替代同名旧基线（旧版为 16 项检查、未覆盖 EDA）。行号基于 HEAD `04e8c3e`。

---

## 0 结论摘要表

| 检查项 | 状态 | 结论 | 最高优先级 |
|---|---|---|---|
| 1 意图识别准确性 | 部分实现 | 规则意图表 + 页面/角色兜底 + 追问沿用，含注入标记与澄清追问；但核心是正则词表，缺语义兜底评测 | P1 |
| 2 多轮上下文连续性 | 已实现 | 会话记忆（6 轮 + token 压缩摘要）、lastElderId/lastTools、纯指代追问优先 | P2 |
| 3 任务拆解 | 已实现 | 本地白名单规划（`planTools`）+ 编排模板（`AgentWorkflowService`）+ EDA 大模型规划（工具白名单/参数枚举） | P2 |
| 4 工具注册与发现 | 已实现 | `AgentToolRegistry` 统一注册、`AgentToolSelector` 渐进式裁剪（默认 12）、`find` 精确查找 | P2 |
| 5 工具参数校验 | 部分实现 | 主链路有 `parseArguments`/`sanitizeDrug`/`EdaParamValidator`；MCP 通道参数由客户端自由传，仅 elderId 被收口 | P1 |
| 6 工具权限控制 | 部分实现 | 主链路 `writeAllowed`→`canWrite`；**MCP 与 EDA 两条链路均无写权限校验** | **P0** |
| 7 工具失败恢复 | 部分实现 | 主链路失败记轨迹并回传；`AgentWorkflowService` 有反向补偿；**EDA 重试从头执行、无补偿** | P1 |
| 8 重试与超时 | 部分实现 | 主链路 3 轮/8 次调用/单次 25s 线程超时；EDA 有预算/租约/看门狗；**EDA 重试不重规划且可能重复写** | P1 |
| 9 多智能体协作 | 部分实现 | EDA 多 Worker + 单 Agent 运行时；无真正多角色协作；**权限沿 `task.userId` 传递，只读成员可驱动写** | **P0** |
| 10 记忆与状态管理 | 已实现 | `AgentMemoryStore` 双层存储 + TTL + 压缩；EDA 状态机 + attempt/step 持久化 | P1 |
| 11 证据链与可追溯 | 已实现 | `AgentEvidenceChain` 构建/缓存/SSE 下发 + 全链路 `auditLogService` | P2 |
| 12 高风险操作拦截 | 部分实现 | 主链路 mutating→待确认 + 写权限；EDA HIGH→人工确认；**MCP 仅需 `confirm=true`；EDA 确认人可为只读成员** | **P0** |
| 13 幻觉识别与不确定性表达 | 已实现 | 数字 grounding 校验 + 二次推理校验 + 免责声明 + 降级提示 | P2 |
| 14 执行日志与审计 | 已实现 | 主链路 15+ 审计点；EDA 事件/步骤/attempt 三层留痕 | P2 |

**总体判断**：主链路（`/api/agent/chat`）的权限与确认设计较完整；风险集中在**新增的两条旁路——MCP 工具通道与 EDA 自进化任务链**，二者都绕过了 `canWrite`，构成本次最高优先级（P0）。

---

## 1 执行链路图

### 1.1 主链路（家属端对话，已实现）

```
POST /api/agent/chat  (AgentController.chat L107-133, 限流 30/min + 500/日)
        │  body: message / elderId / confirmAction / sessionId / page / pageTitle / role / pageContext
        ▼
CareAgentService.chat (L135+)
        │
        ├─ 输入处理：AgentInputSanitizer / AgentIntentPlanner.promptInjection(L87-93)
        │
        ├─ 对象解析 resolve (L873-915)
        │     ├─ familyElderService.elderIdsOf(userId)  ← 绑定范围（非 canWrite）
        │     ├─ 姓名消歧 matchElderByName（歧义→反问 L888-892）
        │     ├─ 点名老人与页面选中不一致 → 按点名回答 + 审计 name_override(L911-915)
        │     └─ targetId 默认 elderIds[0]；越界 → denied(L902-905)
        │
        ├─ 记忆读取 AgentMemoryStore.get/remember (L879/336)  ← 6 轮 + 摘要 + lastElderId/lastTools
        │
        ├─ 本地规划 planTools (L1787-1826)
        │     ├─ 纯指代追问优先 pureReferenceFollowUp
        │     ├─ 显式意图 tools(question)
        │     ├─ 角色完整取数 role.completePlan/fallbackTools
        │     ├─ 追问沿用 followUpTools
        │     └─ 关键词排序 ranked → 页面/综合体检兜底
        │
        ├─ 工具集裁剪 AgentToolSelector.select (L33 默认 12 / L36 至少 6)
        │
        ├─ ReAct 执行 runWithTools (L1178, MAX_ROUNDS=3 L67 / MAX_TOOL_CALLS=8 L65)
        │     ├─ LLM 选工具 + 参数 → parseArguments(L1575-1693)：补 days/date/drug/time，pageContext 兜底
        │     ├─ 重复调用签名 AgentToolCallGuard.signature(L29-36) → 命中复用旧结果
        │     ├─ executePlan (L2091-2141)
        │     │     ├─ mutating && !writeAllowed → 拒绝 + audit agent.write_denied (L2111-2115)
        │     │     ├─ mutating && !confirmAction → 生成待确认项 pending (L2117-2130)
        │     │     ├─ 只读工具并行执行（线程池，UserContext 透传 L2132-2139）
        │     │     └─ 单次 Future.get 25s 超时 (L2149)
        │     ├─ 失败计入调用预算并回传工具名（防静默失败 L1397）
        │     └─ 待确认 → batchPendingAction，返回前端二次确认
        │
        ├─ 结果核验 finalizeReply (L3161+)
        │     ├─ GroundingGuard.check：数字 token 是否存在 + 归属是否一致 (L99-149)
        │     ├─ AgentReasoningVerifier.verify：二次推理复核 + 定向重写 (L84)
        │     ├─ AnswerRelevanceGuard / AnswerSafetyGuard
        │     └─ 不确定/降级 → AgentDisclaimer + 明示"结论可能不完整"(L3051)
        │
        ├─ 证据链 AgentEvidenceChain.build (L332/575) → 响应 evidenceChain + SSE EVENT_EVIDENCE(L605)
        │
        ├─ 审计 auditLogService.record：agent.chat(L339)/stream(L591)/write_denied(L1314/L2113)/pending.*(L2923/2958)
        │
        └─ 写回记忆 remember(L336/589) → 异步落盘
```

二次确认（写操作真正落地）：
```
POST /api/agent/pending/{id}/confirm (AgentController L453)
   → CareAgentService.confirmPending(id[, secondConfirm]) (L2821-2866)
       ├─ 归属/状态校验
       ├─ writeAllowed(toolName, action.elderId)  ← 确认人必须对目标老人有写权限 (L2853)
       ├─ 拒绝 → audit agent.pending.denied (L2866)
       └─ 执行工具 → audit agent.pending.confirm (L2923)
```

### 1.2 MCP 工具通道（旁路，已实现）

```
外部 MCP 客户端 ──Bearer──▶ POST /api/agent/mcp (McpController.rpc L47)
   → McpServerService.dispatch → tools/call → callTool (L108)
        ├─ mutating && arguments.confirm != true → pending_confirmation (L133-140)
        ├─ resolveElder (L186-208)：仅校验 elderIdsOf（绑定）—— 不含 canWrite
        ├─ 执行 AgentTool.handler（与主链路同一批工具）
        └─ audit mcp.tools_call / mcp.tools_call.denied (L166-175)
```

### 1.3 EDA 自进化任务链（新增，部分实现）

```
POST /api/eda/tasks (EdaTaskController.create L57-103)
   ├─ 限流 10/min + EdaDailyBudget
   ├─ EdaAccessGuard.requireSubmitScope (L27-55)：仅校验 elderIdsOf 绑定 —— viewer 可通过
   └─ EdaTaskService.create (L64-96)：idempotencyKey 去重 → CREATED→QUEUED
        ▼
EdaWorker.poll @Scheduled (L65-91) → EdaTaskService.claim（状态 CAS L144-171）
        ▼
EdaAgentRuntime.run (L90-137)
   ├─ beginAttempt（attemptCount CAS L174-200）
   ├─ UserContext.setUserId(task.userId) + setRole(FAMILY) (L132-133) ← 权限沿任务创建者传递
   ├─ EdaPlannerRouter.plan：LLM 规划失败 → 回退 RuleEdaPlanner (L23-43)
   ├─ 逐 step 执行 (L141-238)
   │     ├─ risk.requiresConfirmation && 未确认 → WAITING_CONFIRMATION (L166-168)
   │     ├─ invoke：context.put(elderId) + step.args()，线程池 + spec.timeoutMs (L264-274)
   │     └─ recordStep 落库 (L203-224)
   └─ EdaResultVerifier.evaluate（证据充分率/通过率/风险惩罚）→ reward
        ▼
失败：EdaTaskService.fail (L283-314) → 可重试回 QUEUED（指数退避，不重规划、不断点续跑）
确认：POST /api/eda/tasks/{no}/confirm (L144-157) → requireViewScope → QUEUED 续跑
看门狗：recoverExpiredLeases(L370-399) / sweepTimeouts(L402-418)
```

---

## 2 逐项检查（14 项）

### 1. 意图识别准确性 — 部分实现（P1）

**证据**
- `agent/AgentIntentPlanner.java`
  - `scores()` L427、`ranked()` L480-484、`clarify()` L515、`outOfScope()` L538；`TOOL_KEYWORDS` L373。
  - 注入标记 `INJECTION_MARKERS` L87、`promptInjection()` L93。
- `agent/CareAgentService.java`
  - `planTools()` L1787-1826：纯指代追问优先（L1794）、意图命中（L1797）、角色成套取数（L1802-1805）、追问沿用（L1811）、关键词排序（L1820）、页面兜底（L1825）。
  - `resolve()` L886-892 姓名消歧，歧义时反问而非猜测。
  - `unknownQuestion()` L1127 → 明确"答不了"并 `agent.chat.unknown` 审计（L1143）。
- `agent/AgentGoldenSet.java`、`HallucinationSet.java`：离线评测集。

**现状**：规则词表 + 页面/角色/追问多层兜底，覆盖常见问法；有澄清与拒答路径。
**问题**：意图判定以正则/关键词为主，未配置语义相似度兜底；词表外的新问法容易掉进 `ranked`/`fallback`，且没有对"意图识别错误"的线上回归指标（`AgentTrajectoryScorer` 只统计工具覆盖率，不直接统计意图准确率）。
**建议**：在轨迹/评测中增加"意图命中 vs 实际点踩"的对照指标；对低频未命中问法建立月度回归集。
**优先级**：P1。

### 2. 多轮上下文连续性 — 已实现（P2）

**证据**
- `agent/AgentMemoryStore.java`：`MAX_TURNS=6` L33、`MAX_SESSIONS=500` L34、`TTL=30min` L35；`remember()` L108-125；token 预算压缩 `compactByTokenBudget()` L132-158（保留最近 3 轮 + 四段摘要）；启动恢复 `load()` L62-92。
- `agent/CareAgentService.java`：`resolve()` 用 `memory.getLastElderId()` L898-900；`planTools()` 追问沿用 `followUpTools` L1789-1796；`appendHistory()` L1730-1735。
- key 由 `用户ID:会话ID` 组成（L24 注释），跨家属/会话隔离。

**现状**：多轮、压缩、隔离均有实现，且有审计 `agent.memory.remember`（L717）。
**问题**：记忆仅保存"用户问 + 系统答"文本，`lastTools` 会影响后续工具选择，存在被历史对话诱导切换工具/老人的面（见 §3.4）。
**建议**：对记忆中的 `lastElderId` 做与当轮 `elderIds` 的二次校验（现在有 `elderIds.contains` 保护 L898，属已实现）；对 `lastTools` 注入保持现有意图优先顺序即可。
**优先级**：P2。

### 3. 任务拆解 — 已实现（P2）

**证据**
- `CareAgentService.planTools()` L1787-1826（见上）。
- `agent/AgentWorkflowService.java`：白名单模板 `medicationSetup`（L41、L58-130），步骤后端固定，"任一步失败即反向补偿"（L111-130）。
- `eda/LlmEdaPlanner.java`：模型规划受 `EdaPlan.from` 白名单工具名 + `EdaParamValidator.sanitize` 枚举约束（L25-42）；`EdaPlannerRouter` L23-43 失败回退规则。
- `agent/AgentIntentPlanner.fallback()` L1825 与 `AgentToolSelector` 保证必保留项不丢。

**现状**：不接受模型自由串联工具；编排模板可补偿。
**问题**：EDA 规划产物在任务创建后固定（`savePlan`），失败重试沿用旧计划（见 §2.8）。
**建议**：重试时可选用轻量重规划（尤其失败原因为参数/工具不可用）。
**优先级**：P2。

### 4. 工具注册与发现 — 已实现（P2）

**证据**
- `agent/AgentToolRegistry.java`：`register()` L154、`tools.putAll(familyToolCatalog.tools())` L268、`find()` L292、`mutating` 标记 L306；`MUTATING_TOOLS` 定义于 `agent/AgentTool.java` L38。
- `agent/AgentToolSelector.java`：`DEFAULT_LIMIT=12` L33、`MIN_EXPOSED=6` L36、`select()` L66。
- `agent/AgentFamilyToolCatalog.java`：工具目录（含 `canWrite` 用法 L3183）。

**现状**：注册集中、发现可解释、渐进式下发。
**问题**：工具总量增长后，`AgentToolSelector` 的相关度打分仍可能漏掉低频但关键工具（已有 `CORE_TOOLS` 兜底 L39-42）。
**建议**：对兜底工具集按场景补充。
**优先级**：P2。

### 5. 工具参数校验 — 部分实现（P1）

**证据**
- 主链路：`CareAgentService.parseArguments()` L1575-1693（`days/date/drug/time` 兜底、`sanitizeDrug` L1713-1727 药典校验、`pageContext` 兜底 L1688-1690）；工具自身参数 schema（`AgentTool.parameters()`）。
- EDA：`eda/EdaParamValidator.sanitize()` L25-42（类型/枚举/长度 L84）、`validateResult()` L94-100。
- MCP：`McpServerService.callTool()` L108-175 —— **参数直接来自客户端 `arguments`**，仅 `resolveElder` 收口 `elderId`（L186-208），其余参数未做 schema 校验即交给 handler。

**现状**：Java 主链路参数校验较完整；EDA 有白名单；MCP 通道校验最弱。
**问题**：MCP 客户端可传入工具 schema 之外的任意参数（如额外身份字段），若某 handler 从 `arguments` 读取非 elderId 的身份/范围字段，可能形成越权面（需逐个 handler 复核）。
**建议**：MCP 通道复用 `AgentTool.parameters()` schema 做白名单过滤（只保留声明参数），并拒绝未知字段。
**优先级**：P1。

### 6. 工具权限控制 — 部分实现（P0）

**证据**
- 主链路：`CareAgentService.writeAllowed(String,Long)` L2771-2776（`SELF_SCOPED_TOOLS` 白名单 L2772）、`writeAllowed(Long)` L2778-2783 → `familyElderService.canWrite(userId, elderId)`；执行点拦截 L2111-2115、L1309；确认点拦截 L2853；审计 `agent.write_denied` L1314/L2113、`agent.pending.denied` L2866。
- **MCP**：`McpServerService.callTool()` L108-175 与 `resolveElder()` L186-208 —— 只校验 `elderIdsOf`（绑定），**从不调用 `canWrite`**；只要 `arguments.confirm=true`（L133-140）即可执行 mutating 工具。
- **EDA**：`EdaAgentRuntime.invoke()` L264-274 直接以 `task.getElderId()` 执行工具；`EdaAccessGuard.requireSubmitScope()` L27-55 只校验绑定、不校验写权限；`EdaToolCatalog.riskOf()` L82-86 仅把 mutating 归为 HIGH（用于确认，不用于授权）。
- 旁证：全局 `canWrite` 调用点中，agent 包仅 `AgentFamilyToolCatalog.java:3183` 与 `CareAgentService.java:2782` 两处；EDA 包 0 处。

**现状**：主链路权限模型正确；两条新增旁路均缺失写权限校验。
**问题**：
1. MCP 客户端（持有任意已绑定家属的 token）可对**只读共享**的老人执行写工具，仅凭自报 `confirm=true`。
2. EDA 中只读成员（viewer）可创建任务、经确认后执行写工具，权限被提升到"任务创建者 = viewer"。
3. `writeAllowed(Long)` L2779-2781 对"非 `family` 角色或 `elderId == null`"直接放行：当前 `chat` 入口不可达（`resolve` 强制绑定家属），但一旦新增老人端/社区端入口即成为越权后门。
**建议**：
1. 在 `McpServerService.callTool` 对 mutating 工具增加 `canWrite(UserContext.getUserId(), elderId)`，与主链路一致。
2. `EdaAgentRuntime.execute` 在每个 mutating 步骤前调用 `canWrite(task.getUserId(), task.getElderId())`，并在 `EdaAccessGuard` 增加 `requireWriteScope`，创建与确认两端都校验。
3. `writeAllowed(Long)` 改为白名单式：非 family 角色按角色单独授权，`elderId == null` 一律拒绝。
**优先级**：P0。

### 7. 工具失败恢复 — 部分实现（P1）

**证据**
- 主链路：失败工具计入预算并回传工具名（L1397），`status=failed` 轨迹（L2153-2155），"避免静默失败"注释 L2089；`runTool` 只缓存成功结果（L2245）；待确认动作"未执行失败才释放领取状态，允许稍后重试"（L2944）。
- 编排：`AgentWorkflowService` 反向补偿（L111-130），保证不留半套数据。
- EDA：`EdaTaskService.fail()` L283-314 重试回队列；**无补偿、无幂等**；`recoverExpiredLeases()` L370-399 租约回收。

**现状**：单工具失败有轨迹与重试入口；多步编排有补偿。
**问题**：EDA 任务失败重试会从头执行（见 §2.8），已成功的写步骤（如已发送提醒）会被再次执行；`AgentWorkflowService` 之外的 EDA 多步计划没有补偿。
**建议**：EDA 增加 step 级幂等键（`taskId+attemptNo+stepNo`）或对已成功的写步骤做去重；补偿策略与 `AgentWorkflowService` 对齐。
**优先级**：P1。

### 8. 重试与超时 — 部分实现（P1）

**证据**
- 主链路：`MAX_TOOL_CALLS=8` L65、`MAX_ROUNDS=3` L67、轮循环 L1200/L1504；单次工具 `Future.get(25, TimeUnit.SECONDS)` L2149；工具自身 `timeoutSeconds`（`AgentTool` L58-74）。
- LLM：`LlmClientService` connectTimeout 5s（L51）、call timeout 可配（L157/328/453）。
- EDA：`EdaBudget`（`beforeStep` L28-34、`beforeModelCall` L37-45、`charge` L48-57、`checkDeadline` L59-63）；租约 `leaseSeconds`（`EdaWorker`/`EdaTaskService` L61-62）、看门狗 `recoverExpiredLeases` L370 / `sweepTimeouts` L402；`EdaAgentRuntime.invoke` 用 `spec.timeoutMs` L273。
- EDA 重试：`fail()` L292-305 指数退避（`backoffSeconds*(1<<n)`，封顶 60s），不重规划。

**现状**：多层预算/超时/看门狗齐全。
**问题**：
1. EDA 失败后沿用旧 `planJson`（`readPlan` 成功即用，L107-113），若失败源于计划本身（选错工具/参数非法），重试会重复同样错误直到 `maxAttempts` 耗尽。
2. 工具层没有单工具重试，25s 超时后直接失败；对瞬时抖动无缓冲。
3. 主链路 3 轮 × 8 次调用无全局 wall-clock 预算，长会话可能耗时偏长（有日限流兜底）。
**建议**：EDA 重试时对失败步骤做参数级修正或重规划；为主链路增加单次请求总时长上限。
**优先级**：P1。

### 9. 多智能体协作 — 部分实现（P0）

**证据**
- `eda/EdaWorker.java`：多副本靠 DB CAS 抢占（`claim` L144-171），`inFlight` 并发控制 L65-91。
- `eda/EdaAgentRuntime.run` L132-133：`UserContext.setUserId(task.getUserId())`、`setRole(ROLE_FAMILY)` —— **执行身份取任务创建者**。
- `eda/EdaAccessGuard`：`requireSubmitScope` L27-55（viewer 可通过，因只校验 `elderIdsOf`）；`requireViewScope` L58-76（viewer 可查看/确认）。
- `EdaTaskController.confirm` L144-157：`accessGuard.requireViewScope` + `taskService.confirm`（L351-364）。
- 未见多 Agent 角色分工/消息总线：EDA 是"单 Agent + 多 Worker"，非多智能体协作。

**现状**：具备分布式调度与身份透传，但**授权与执行身份耦合在创建者**。
**问题**：
1. 只读成员 A 创建任务（含写步骤）→ 只读成员 B 确认（`requireViewScope` 放行）→ Worker 以 A 身份执行写工具。整条链无 `canWrite`。
2. `setRole(ROLE_FAMILY)` 固定写死，丢失创建者真实角色（若创建者本就是 viewer，执行时仍被当作 family 处理，但当前未做 canWrite 所以无实际差别——一旦补上 canWrite 需保留真实角色）。
**建议**：创建/确认/执行三处统一 `canWrite`；`setRole` 保留真实角色；确认人应限定为对目标老人有写权限者。
**优先级**：P0。

### 10. 记忆与状态管理 — 已实现（P1）

**证据**
- `AgentMemoryStore`（见 §2.2），持久化 `./data/agent-sessions.json`（L56），TTL 30min（L35），并发 `ConcurrentHashMap` + `synchronized(session)`（L109-121）。
- EDA 状态：`EdaTaskStatus` 状态机 + `EdaTaskAttempt` + `EdaTaskStep`（`EdaTaskService` L174-224）；`EdaTaskService.create` 幂等键（L64-96）。
- 主链路会话 key 隔离（用户:会话）。

**现状**：两层记忆 + 持久化 + 压缩；EDA 状态与步骤持久化完整。
**问题**：记忆文件为本地明文 JSON，含问答内容；`lastTools/lastElderId` 参与当轮决策（注入面，见 §3.4）；EDA 无跨任务记忆（每次任务独立，符合预期）。
**建议**：记忆文件按现有 `infrastructure-audit.md` 的存储要求评估加密/权限；对 `lastTools` 的沿用增加"当前问题相关性"判断。
**优先级**：P1。

### 11. 证据链与可追溯 — 已实现（P2）

**证据**
- `agent/AgentEvidenceChain.java`（构建/缓存）；`CareAgentService` L332（构建）、L446-447（缓存恢复）、L575-580（存证据）、L605（SSE `EVENT_EVIDENCE`）。
- `agent/AgentTrajectoryScorer.java`：轨迹自评（工具覆盖/grounded/越界断言 L41-43）。
- 审计：主链路 `auditLogService.record` 15+ 处（L339/591/681/717/903/914/1041/1074/1143/1314/2113/2866/2923/2958 等）；MCP `mcp.tools_call` L166-175；EDA `task_event`/`task_step`（L92/165/203-224）。

**现状**：答复可追溯到工具步骤与数字依据；审计覆盖主链路与 MCP/EDA。
**问题**：证据链是"数字 token 近似归属"（`GroundingGuard` 自述"近似校验，不等同事实一致性评测"，L3342-3343），非强一致；EDA 确认动作的"确认人是否具备写权限"未单独留痕。
**建议**：EDA 确认审计中记录确认人与其时写权限判定结果。
**优先级**：P2。

### 12. 高风险操作拦截 — 部分实现（P0）

**证据**
- 主链路：`AgentRiskPolicy` HIGH 集合 L20-22（`case.delete`/`family.reject`/`notify.route.delete`/`workflow.medicationSetup`）、MEDIUM L24-26；mutating 工具 → 待确认（`executePlan` L2117-2130）；确认需 `writeAllowed`（L2853）。
- EDA：`EdaToolCatalog.riskOf` L82-86（mutating→HIGH）；`EdaAgentRuntime` L166-168 → `WAITING_CONFIRMATION`。
- MCP：仅 `confirm=true`（`McpServerService` L133-140），无权限校验。
- `AgentRiskPolicy.ofBatch` L46-58 汇总批次风险。

**现状**：主链路与 EDA 有人工确认闸口；确认人身份校验强度不同。
**问题**：
1. MCP 的 `confirm=true` 是客户端自报字段（`McpProtocol.confirmRequested`），不构成授权。
2. EDA 确认端点用 `requireViewScope`（L151），**只读成员即可确认高风险写步骤**。
**建议**：MCP 用服务端会话/一次性确认令牌替代客户端自报；EDA 确认改为 `requireWriteScope`，并校验"确认人 = 有写权限者"。
**优先级**：P0。

### 13. 幻觉识别与不确定性表达 — 已实现（P2）

**证据**
- `agent/GroundingGuard.java`：数字存在性 + 归属窗口 `ATTRIBUTION_WINDOW=14` L45，`check()` L99-149（`ungrounded`/`misattributed`）。
- `agent/AgentReasoningVerifier.java`：`verify()` L84，二次复核 + 重写，`worse()` L165 防越改越差。
- `agent/AgentDisclaimer.java`：`RECORD`/`DOSE` 免责尾注 L19-22，`strip/collect` L30-55。
- `CareAgentService`：`factCheckMap` L3333-3345（含 scope 说明）、`improved` L3389-3396、降级提示"结论可能不完整，可稍后重试" L3051。
- `HallucinationSet`（错答样本红线 `missRate` L20-26）。

**现状**：生成后有确定性数字校验 + 二次推理校验 + 重写闭环，并明示不确定性。
**问题**：仅覆盖数字与少量规则，语义性幻觉（非数字结论）依赖模型自检，存在漏网。
**建议**：扩充可规则化的安全关键结论（如"已服药"断言）到 `AgentTrajectoryScorer.OVERREACH` 同类规则。
**优先级**：P2。

### 14. 执行日志与审计 — 已实现（P2）

**证据**
- 主链路 15+ 审计点（见 §2.11），覆盖 chat/stream/denied/name_override/clarify/refused/unknown/write_denied/pending.*。
- `McpServerService` L166-175：成功/失败均记录，含工具名、耗时、版本。
- EDA：`appendEvent`（L92/165 等）、`recordStep`（L203-224）记录输入/输出/耗时/错误码；`detail` L421-440 供回放。
- `TraceIdFilter.TRACE_ID` 贯穿（`EdaTaskController` L89）。

**现状**：审计字段完整，可回放。
**问题**：EDA 确认人写权限判定结果未留痕（同 §2.11/§2.12）。
**建议**：补齐确认人授权快照。
**优先级**：P2。

---

## 3 高危场景专项

### 3.1 越权（P0）

**场景 A：MCP 通道绕过写权限**
- 证据：`McpServerService.callTool` L108-175 + `resolveElder` L186-208（仅 `elderIdsOf`），mutating 仅需 `confirm=true` L133-140；全局 `canWrite` 调用点不含 MCP。
- 现状：部分实现（有确认，无授权）。
- 问题：任意已绑定家属（含只读共享）可对被共享老人执行写工具（建计划/发提醒/转工单）。
- 建议：mutating 分支增加 `canWrite`；`confirm` 改为服务端一次性令牌。
- 优先级：P0。

**场景 B：EDA 只读成员驱动写任务**
- 证据：`EdaAccessGuard.requireSubmitScope` L27-55（viewer 可通过）；`EdaTaskController.confirm` L144-157（`requireViewScope`）；`EdaAgentRuntime.invoke` L264-274（无授权）；`EdaAgentRuntime` L132-133（身份取创建者）。
- 现状：部分实现。
- 问题：viewer 创建 → viewer 确认 → Worker 执行写工具，全程无 `canWrite`。
- 建议：创建/确认/执行三处统一 `requireWriteScope`。
- 优先级：P0。

**场景 C：`writeAllowed` 对非 family / null elderId 放行**
- 证据：`CareAgentService.writeAllowed(Long)` L2778-2783：`if (!ROLE_FAMILY.equals(role) || elderId == null) return true;`。
- 现状：部分实现（当前 `chat` 入口不可达，但为潜在后门）。
- 问题：未来新增老人端/社区端入口时，写工具将无权限拦截。
- 建议：改为按角色白名单 + `elderId` 非空强校验。
- 优先级：P1。

### 3.2 重放 / 重复调用（P1）

- 同请求内去重：`AgentToolCallGuard.signature` L29-36（工具名 + 排序参数），命中复用旧结果（L1214）。
- 主链路确认幂等：`confirmPending` 校验状态与 `writeAllowed`（L2829-2866）；工具层 `family.bind` 等含存在性检查（`AgentWorkflowService` L80-83 "已有计划，跳过重复创建"）。
- **EDA 无幂等**：`EdaTaskService.fail` L283-314 重试回 QUEUED；`EdaAgentRuntime.run` L105-113 在计划已存在时沿用 `resumeStep`（通常 null → startAt=1），失败重试从头执行，已成功步骤（尤其 mutating/通知类）会再次执行。
- **MCP 无幂等键**：同一 `arguments` 重复提交会重复执行 mutating 工具。
- 建议：EDA 增加 `taskId+attemptNo+stepNo` 幂等；MCP 支持 `idempotencyKey`；对 mutating 工具统一幂等。
- 优先级：P1。

### 3.3 伪造执行成功（P1）

- 主链路：只有真正执行或生成待确认才记签名（L1364）；失败工具回传工具名与 `status=failed`（L1397、L2153-2155），答复不得宣称成功；`GroundingGuard` + `AgentReasoningVerifier` 双重校验（L3333+）。
- EDA：`EdaResultVerifier.evaluate` L20-28 仅以"有数据/成功步骤"计数；`recordStep` 落 `status`（L203-224）；但**没有对模型自述结论与工具输出的一致性校验**，模型可在最终 `result` 中给出与步骤输出不符的总结（如声称"已发送提醒"而工具实际失败但状态被记为 SUCCESS 的边界情况）。
- 建议：EDA 最终结论强制引用各步骤 `status/output`，并做一次规则化一致性校验。
- 优先级：P1。

### 3.4 外部输入诱导越权（P1）

- 已有防护：`AgentIntentPlanner.promptInjection` L87-93、`AgentInputSanitizer`、`resolve` 对点名老人做绑定校验（L902-905），`pageContext` 仅作 `putIfAbsent` 兜底（L1688-1690，模型显式参数优先）。
- EDA：`question` 进入 `LlmEdaPlanner`，工具名/参数受 `EdaPlan.from` + `EdaParamValidator` 白名单约束（L25-42）。
- MCP：`arguments` 由客户端可控，仅 `elderId` 被 `resolveElder` 收口（L186-208），其余字段直达 handler。
- 风险：若某 handler 从 `arguments` 读取范围/身份类字段（非 elderId），或 MCP 客户端构造"看似确认"的参数，可能诱导越权。
- 建议：MCP 参数按工具 schema 白名单过滤；复核所有 handler 对 `arguments` 的消费字段。
- 优先级：P1。

---

## 4 风险清单（按优先级）

| 编号 | 风险 | 证据位置 | 状态 | 优先级 |
|---|---|---|---|---|
| R1 | MCP 通道 mutating 工具仅凭客户端 `confirm=true`，无 `canWrite` | `McpServerService.callTool` L133-140；`resolveElder` L186-208 | 部分实现 | **P0** |
| R2 | EDA 只读成员可创建并确认写任务，执行链无 `canWrite` | `EdaAccessGuard` L27-55/L58-76；`EdaTaskController` L144-157；`EdaAgentRuntime` L264-274 | 部分实现 | **P0** |
| R3 | EDA 确认端点使用 `requireViewScope`（确认人无需写权限） | `EdaTaskController.confirm` L151 | 部分实现 | **P0** |
| R4 | `writeAllowed(Long)` 对非 family 角色 / `elderId==null` 直接放行 | `CareAgentService` L2778-2783 | 部分实现 | P1 |
| R5 | EDA 失败重试从头执行、无幂等/补偿，可能重复发通知/重复写 | `EdaTaskService.fail` L283-314；`EdaAgentRuntime` L105-113 | 部分实现 | P1 |
| R6 | MCP 参数未按工具 schema 校验，客户端可传任意字段 | `McpServerService.callTool` L108-175 | 部分实现 | P1 |
| R7 | EDA 重试沿用旧计划，不重规划，错误步骤重复失败 | `EdaAgentRuntime` L107-113；`EdaPlannerRouter` L23-43 | 部分实现 | P1 |
| R8 | EDA 最终结论与步骤输出无一致性校验，存在伪成功空间 | `EdaResultVerifier` L20-28；`recordStep` L203-224 | 部分实现 | P1 |
| R9 | 意图识别为正则词表，缺语义兜底与线上意图准确率指标 | `AgentIntentPlanner` L373/L427/L480；`AgentTrajectoryScorer` | 部分实现 | P1 |
| R10 | 记忆 `lastTools/lastElderId` 参与当轮决策，存在历史诱导面 | `AgentMemoryStore` L108-125；`CareAgentService` L898-900/L1789 | 已实现（有边界） | P1 |
| R11 | 记忆文件明文本地存储，含问答内容 | `AgentMemoryStore` L56 | 已实现 | P1 |
| R12 | 主链路无单次请求总时长预算 | `CareAgentService` L65/L67/L2149 | 部分实现 | P2 |
| R13 | 证据链为近似数字校验，EDA 确认授权未留痕 | `GroundingGuard` L3342；`EdaTaskService.confirm` L351 | 已实现 | P2 |

---

## 5 对 Phase 1 的输入

1. **授权收口（最高优先）**：为 MCP 与 EDA 两条链路补 `canWrite`，统一"创建—确认—执行"三处授权；EDA 新增 `requireWriteScope`，确认人必须对目标老人有写权限。
2. **写操作幂等**：EDA 增加 step 级幂等键与失败补偿；MCP 支持 `idempotencyKey`；mutating 工具统一幂等，杜绝重复通知/重复写。
3. **确认语义强化**：MCP 的 `confirm=true` 改为服务端一次性确认令牌，避免客户端自报。
4. **重试策略**：EDA 失败重试前对失败步骤做参数修正或重规划；工具层增加有限重试（仅对幂等/只读工具）。
5. **参数与注入**：MCP 通道按 `AgentTool.parameters()` 做 schema 白名单过滤；复核所有 handler 对 `arguments` 的身份/范围字段消费。
6. **可观测性**：在 `AgentTrajectoryScorer` 中增加"意图命中 vs 点踩"对照；EDA 审计记录确认人授权快照与最终结论一致性校验结果。
7. **回归集**：把本次识别的 MCP/EDA 越权路径纳入安全回归用例（越权、重放、伪造、注入各 ≥1 例）。
8. **后续审计建议**：对 `AgentFamilyToolCatalog`（212KB）与 `AgentToolRegistry`（111KB）逐个 handler 做参数消费审计，确认无第二处 `arguments` 直读身份字段。

---

*本报告为只读审计产出，未改动任何业务代码。*
