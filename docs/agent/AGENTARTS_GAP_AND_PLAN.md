# AgentArts 能力差距分析与补全方案

> 赛题：基于华为 AgentArts 智能体开放平台的 Agent 设计和应用
> 评估日期：2026-12-15
> 评估口径：以华为云 AgentArts 官方能力清单为基准，逐项对照本仓库真实代码；**代码跑通的记「已有」，只有文档的记「缺失」**。
> 关联文档：`AGENTARTS_ACCOUNT_ONBOARDING.md`（开通）、`AGENTARTS_INTEGRATION.md`（接入与验证）。

---

## 一、结论摘要

- 已完成：平台**运行时契约**（`/ping`、`/invocations`）、**Agent 卡片**、**MCP 平台直连鉴权**、**平台智能体调用客户端**，共 26 例测试覆盖。
- 当前最大缺口不是「连不上平台」，而是**平台能力只用到了最小子集**：缺多智能体协作、可配置工作流、应用导入导出、平台侧观测对接、动态插件注册。
- 按赛题评分影响排序：**P0 四项**（不补会影响「基于平台」的说服力）→ **P1 四项**（明显加分）→ **P2 四项**（长期，投入产出比低）。

---

## 二、能力对照总表

| # | AgentArts 平台能力 | 本项目现状 | 状态 |
| --- | --- | --- | --- |
| 1 | 单智能体（模型 + 提示词 + 工具） | `CareAgentService`，108 个注册工具，4 种角色（safety/adherence/communicate/brief） | 已有 |
| 2 | MCP 工具接入 | `McpServerService`，JSON-RPC 2.0，`initialize/tools/list/tools/call`，协议 2025-06-18/2025-03-26/2024-11-05 | 已有 |
| 3 | 知识库（RAG） | `knowledge/care-knowledge.md` 104 条 + SAG2 检索评测 | 已有（本地） |
| 4 | 长短期记忆 | `AgentMemoryStore`（会话）+ `AgentLongMemoryService`（长期） | 已有（自研） |
| 5 | 运行观测 | Micrometer/Prometheus、审计日志、`@Observed`；OTLP tracing 默认关闭（`application.yml:449`） | 部分 |
| 6 | 效果评测 | 142 条标注集 + 对抗/安全用例 + 模型 AUC/Brier/门禁/漂移 | 已有（本地） |
| 7 | 运行时托管契约 | `GET /ping`、`POST /invocations`（`AgentArtsRuntimeController`） | 已有 |
| 8 | 应用资产清单 | `GET /api/agent/agentarts/manifest`（agent card） | 已有 |
| 9 | 平台 API 调用 | `AgentArtsClientService`（runAgent + SSE） | 已有 |
| 10 | 工作流编排 | `AgentWorkflowService` 仅 1 个硬编码模板 `medicationSetup`（`:41`） | 缺失（能力弱） |
| 11 | 多智能体协作 | 无 Agent 间委派/消息传递，仅单 Agent 切换角色 | 缺失 |
| 12 | 流式通道 | SSE `/api/agent/stream`；`WS /ws` 未实现（`McpController:176` 对 GET 明确 405） | 部分 |
| 13 | 应用导入导出 | 无（agent card 只能看，不能打包/导入） | 缺失 |
| 14 | 插件 / OpenAPI 工具导入 | 工具全部 Java 内置，无法上传 OpenAPI 动态注册 | 缺失 |
| 15 | 平台知识库对接 | 仅本地文件；未接平台知识库/三方知识库 API | 缺失 |
| 16 | 观测上报到平台 | 未接 AOM/LTS/APM；tracing 默认关 | 缺失 |
| 17 | 代码解释器沙箱 | 无 | 缺失 |
| 18 | 应用自演进优化 | 有模型训练闭环，但无「按评测结果自动改提示词/工具选择」 | 部分 |
| 19 | AgentIdentity / AgentGateway / AI Defender | 无 | 缺失 |
| 20 | 成员与角色权限 | 业务系统自有三端 JWT，未映射平台成员体系 | 缺失（赛题影响小） |

---

## 三、缺口清单与补全方案

### P0：比赛演示前必须补（直接影响「基于 AgentArts 平台」的判定）

#### P0-1 平台侧发布闭环（非代码，但必须执行）

- **缺口**：代码里只有契约，控制台上还没有真正发布的应用；评审问「你的 Agent 在 AgentArts 上叫什么、agent_id 是多少」时无法回答。
- **补全方案**：
  1. 按 `AGENTARTS_ACCOUNT_ONBOARDING.md` 开通体验版；
  2. 控制台创建单智能体：提示词用 `docs/prompts/01-production-system-prompt.md`，技能添加 `GET /api/agent/agentarts/mcp-config` 生成的 MCP；
  3. `debug` 调试通过后发布 `published`，记录 `agent_id`、区域、项目 ID；
  4. 截图存档：应用详情页、调试页调用详情、发布记录。
- **验收**：`GET /api/agent/agentarts/status` 的 `client.configured=true`，`POST /api/agent/agentarts/invoke` 能返回平台侧答复。

#### P0-2 `WS /ws` 运行时流式通道（已实施 2026-12-15）

- **缺口**：`agentarts-sdk` 的 `AgentArtsRuntimeApp` 暴露 `WS /ws`；当前只有 SSE，托管运行时若按 WS 探活/推流会失败。
- **已落地**：`AgentArtsInvocationService`（HTTP/WS 共用鉴权与身份绑定）、`AgentArtsWebSocketHandler`、`AgentArtsHandshakeInterceptor`（握手期 API Key 校验）、`AgentArtsWebSocketConfig`（注册 `/ws`）；帧格式 `event=message/done/error`。
- **补全方案**：
  1. 引入 `spring-boot-starter-websocket`；
  2. 抽出 `AgentArtsInvocationService`（把 `AgentArtsRuntimeController.invoke` 的鉴权 + 身份绑定 + 调用抽出来，HTTP 与 WS 共用，避免两套逻辑漂移）；
  3. 新增 `AgentArtsWebSocketHandler`：收到 `{message, sessionId}` 后按 token 增量推 `{"event":"message","content":"..."}`，结束发 `{"event":"done"}`；
  4. 复用同一 API Key 校验，禁止匿名连接。
- **验收**：本地 `websocat ws://localhost:8080/ws` 能完成一轮问答；错误 Key 握手被拒；HTTP 与 WS 对同一问题答复一致。

#### P0-3 应用导入导出包（已实施 2026-12-15）

- **缺口**：平台支持应用导入导出；本项目只能在页面上「看清单」，无法交付一个可导入的包。
- **已落地**：`AgentArtsBundleService` 生成包（agent card + 提示词版本 + 接入地址 + 工具 schema + SHA-256 校验和）；`GET /api/agent/agentarts/export` 下载，`POST /api/agent/agentarts/import` 只校验不落库，分报告 `schemaVersion / checksum / unknownTools / 提示词版本警告`。平台侧 MCP 配置样例见 `agentarts-mcp-config.json`。
- **补全方案**：
  1. 新增 `AgentArtsBundleService`：把 agent card + 提示词全文 + 工具 schema + 知识库条目数 + 评测基线打成 `application/json`（可选 zip）；
  2. 端点 `GET /api/agent/agentarts/export`（下载）、`POST /api/agent/agentarts/import`（校验 schemaVersion 与工具名是否都存在，不落库、只做校验回执）；
  3. 包内加 `checksum` 与 `generatedAt`，便于评审核对版本。
- **验收**：导出包能被 JSON Schema 校验；导入校验能分别报出「未知工具」「提示词版本不匹配」两类错误。

#### P0-4 观测数据可交给平台（已实施 2026-12-15）

- **缺口**：有 Prometheus 指标，但 tracing 默认关闭，也没有把工具调用与 AgentArts 会话 ID 关联，演示时讲不出「平台侧能看到调用链」。
- **已落地**：`AgentArtsInvocationService` 加 `@Observed` 并写 Span 属性 `agentarts.session_id / elder_id / role`；`AgentTrajectoryService.bySession` 提供按会话查询；`GET /api/agent/agentarts/trace/{sessionId}` 返回工具执行顺序与耗时（管理员看全部，其他角色只看自己）。
- **补全方案**：
  1. 打开 `TRACING_ENABLED=true` 与 OTLP 端点（`application.yml:449-456` 已具备配置）；
  2. 在 `AgentArtsRuntimeController` 的调用链上补 Span 属性：`agentarts.session_id`、`agentarts.elder_id`、`agent.tool`、`agent.token`；
  3. 新增 `GET /api/agent/agentarts/trace/{sessionId}`：返回该会话的工具调用顺序与耗时（读审计表，不新增存储）；
  4. 文档写明「平台侧 AOM/LTS 接入后即可看到同一条链路」。
- **验收**：一次 `/invocations` 调用产生 ≥1 个 Span；`trace/{sessionId}` 能按顺序列出工具与耗时。

### P1：明显加分（体现「Agent 设计和应用」深度）

#### P1-1 多智能体协作

- **现状**：只有单 Agent + 4 种角色提示，工具目录已按领域分好（家庭 72 / 社区 11 / 基础 25），天然适合拆子 Agent。
- **方案**：
  1. 新增 `MultiAgentOrchestrator`：Supervisor 先判领域（用药/社区/家庭），再委派给对应 `SubAgent`；
  2. `SubAgent` 复用现有 `AgentToolRegistry` 的子集（`AgentFamilyToolCatalog`、`AgentCommunityToolCatalog`），不重写工具；
  3. 增加「委派轨迹」结构（`from → to → task → result`），写进 `steps`，前端可直接展示；
  4. 平台侧对应「多智能体协作」模式，文档给出一张协作图。
- **验收**：一个跨域问题（如「李建国漏服，帮我转社区」）能产生「用药子 Agent → 社区子 Agent」两段委派轨迹；单域问题不产生多余委派。

#### P1-2 可配置工作流（多模板 + 条件分支 + 补偿）

- **现状**：`AgentWorkflowService` 只有 `medicationSetup` 一个硬编码模板。
- **方案**：
  1. 定义 `AgentWorkflowDefinition`（JSON：步骤 id、工具名、入参映射、`onSuccess/onFailure`、补偿动作）；
  2. `AgentWorkflowRegistry` 从 `resources/workflows/*.json` 加载，启动时校验工具是否存在；
  3. 新增模板：`riskEscalation`（风险评估 → 建单 → 通知）、`followupClose`（随访完成 → 回写结局）；
  4. 保留「白名单 + 后端固定步骤」原则，不接受模型自由串联。
- **验收**：三个模板均可执行；中途失败按反向补偿；非法模板（引用不存在工具）启动即失败并报出模板名。

#### P1-3 插件 / OpenAPI 动态工具注册

- **方案**：
  1. 新增 `OpenApiToolImporter`：解析 OpenAPI 3 JSON，按 `operationId` 生成 `AgentTool`（只读默认可注册，写操作必须显式标 `mutating`）；
  2. 安全约束：域名白名单、禁止内网地址（防 SSRF）、超时、响应大小上限；
  3. 端点 `POST /api/agent/agentarts/tools/import`（预览，不落库）+ `POST /api/agent/agentarts/tools/register`（管理员）。
- **验收**：导入 GitHub 风格 OpenAPI 能生成工具预览；内网地址被拒；未标 `mutating` 的写接口被强制要求标注。

#### P1-4 平台知识库对接

- **方案**：新增 `AgentArtsKnowledgeClient`，实现「检索 → 转成现有 `KnowledgeChunk`」适配器；本地知识库保留为降级通道；未配置时行为不变。
- **前置**：需要平台知识库 API 的具体规格（官方文档未在本次检索中给出请求体），实施前先确认接口，避免写死错误形状。
- **验收**：配置平台知识库后，`knowledge.search` 出处显示平台条目；关闭后自动回落本地 104 条。

### P2：长期项（明确取舍）

| 项 | 为什么暂不做 | 触发条件 |
| --- | --- | --- |
| 代码解释器沙箱 | 安全风险高（任意代码执行），与照护业务无直接关系，演示收益低 | 出现明确的数据分析类需求 |
| 应用自演进优化 | 已有模型训练/门禁/漂移闭环，再叠加「自动改提示词」需要评测集与回滚保护 | P0/P1 全部完成且有稳定评测集 |
| AgentIdentity / AgentGateway / AI Defender | 属于平台侧安全接入，需开通依赖服务并产生费用 | 正式上线或有安全评审要求 |
| 平台成员权限映射 | 赛题演示用单账号即可；业务侧已有三端 JWT 隔离 | 多团队协作时 |

---

## 四、补全路线

```text
第一步（本周，非代码）
  P0-1 控制台开通 + 建单智能体 + 接 MCP + 发布 + 截图存档
        ↓ 拿到 agent_id / 区域 / 项目 ID
第二步（代码，按依赖排序）
  P0-4 观测（改动最小：开 tracing + 补 Span 属性 + trace 查询）
        ↓
  P0-2 WS /ws（先抽 AgentArtsInvocationService，再挂 WS）
        ↓
  P0-3 导入导出包（依赖 agent card 与工具 schema，已具备）
第三步（加分）
  P1-2 工作流模板 → P1-1 多智能体 → P1-3 OpenAPI 导入 → P1-4 平台知识库（待接口确认）
```

**依赖关系**

- P0-2 依赖「抽出调用服务」这一步，否则 HTTP 与 WS 会各写一份鉴权，后续必出不一致。
- P1-1 依赖 P1-2 的步骤定义：子 Agent 委派本质上是「两步工作流」，先有定义再有编排。
- P0-3 与 P1-3 都需要「工具 schema 的稳定序列化」，可先做 P0-3 顺带把序列化固化成契约。

---

## 五、评分映射（现场怎么证）

| 赛题关注点 | 对应补全项 | 现场证据 |
| --- | --- | --- |
| 确实基于 AgentArts 平台 | P0-1、P0-2 | 控制台应用页 + 平台侧调试记录 + `/invocations` 与 `/ws` 双通道 |
| Agent 设计能力 | P1-1、P1-2 | 多智能体委派轨迹、工作流模板与补偿回执 |
| 工具与生态 | 已有 MCP + P1-3 | `tools/list` 108 个工具、OpenAPI 导入预览 |
| 可观测与可评测 | P0-4、已有评测 | Span 链路、`/api/agent/evaluation` 评测报告 |
| 可交付性 | P0-3 | 导出包 + 校验回执 |

---

## 六、验收清单

- [ ] P0-1：平台应用已发布，`/api/agent/agentarts/invoke` 返回平台答复
- [ ] P0-2：`/ws` 可完成一轮问答，错误 Key 被拒
- [ ] P0-3：导出包通过 schema 校验，导入校验能区分两类错误
- [ ] P0-4：一次调用产生 Span，`trace/{sessionId}` 可列工具顺序
- [ ] P1-1：跨域问题产生两段委派轨迹
- [ ] P1-2：三个工作流模板可执行且能补偿
- [ ] P1-3：OpenAPI 导入预览 + 内网地址拦截
- [ ] P1-4：平台知识库开关与本地降级都可用（接口确认后）
- [ ] 全量回归 `mvn -o test` 通过，无新增失败
