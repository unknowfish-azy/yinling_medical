# 赛题二：AgentArts 智能体开放平台接入说明

> 对应赛题：**基于华为 AgentArts 智能体开放平台的 Agent 设计和应用**
> 本文记录：赛题要求 → 项目差距 → 已补齐的实现 → 现场验证步骤 → 尚未落地的平台侧动作。
> 口径原则：代码里真实跑通的才写「已实现」，只在文档里规划的写「待执行」。

---

## 一、赛题要求拆解

| 赛题要求 | 判定标准 | 本项目对应物 |
| --- | --- | --- |
| 使用华为 AgentArts 平台 | 作品要在 AgentArts 上可运行、可演示 | 运行时契约 + Agent 卡片 + MCP 直连；平台侧发布动作见第五节 |
| Agent 设计与应用 | 有明确的角色、提示词、工具边界、知识与会话 | 照护决策智能体：11+ 工具、104 条护理知识、多轮会话与写操作确认 |
| 代码可演示 | 提交材料能现场跑通 | `GET /ping`、`POST /invocations`、`POST /api/agent/mcp` 三条链路均可本机复现 |
| 原创且未直接复用其他赛事作品 | 有本赛题新增的接入层 | `AgentArtsProtocol` / 运行时端点 / MCP 平台鉴权 / 平台客户端 均为本次新增 |

---

## 二、资料检索结论（2026-12-15）

| 来源 | 结论 | 对本项目的用处 |
| --- | --- | --- |
| 华为云《智果（AgentArts）智能体平台 产品介绍》 | 企业级一站式智能体构建与运营平台；支持单智能体、工作流、多智能体；支持 MCP、插件、知识库（RAG） | 确定「平台能力接入」的四类物料 |
| 华为云《AgentArts 用户指南》 | 开通服务 → 创建单智能体应用（名称/描述/模型/提示词）→ 添加技能（MCP）→ 调试与发布 | 控制台建档步骤 |
| 华为云 API 参考 runAgent | `POST /v1/{project_id}/agents/{agent_id}/conversations/{conversation_id}`，头 `X-Auth-Token`，体 `{"query":...}`，SSE 返回 `data:{"event":"message","content":"..."}` | 平台客户端实现依据 |
| 华为云 Managed Agents（Beta） | `POST /runtimes/{runtime_name}/invocations/v1/chat/completions`，头 `X-Hw-Agentarts-Session-Id` | 托管运行时按 OpenAI 兼容形状调用 |
| 华为云《自定义接入 MCP》 | 支持 Stdio / HTTP（Streamable HTTP、SSE）；JSON 编辑模式；API Key 可放 Header 或 Query | MCP 配置生成与鉴权方式 |
| PyPI `agentarts-sdk` | 高代码路径：`AgentArtsRuntimeApp` 暴露 `POST /invocations`、`GET /ping`、`WS /ws` | 运行时端点的路径与响应形状 |
| gitcode.com/agent-best-practices | 华为官方 Agent 实践示例仓（如 ai-interview-swarm） | 部署与工程组织参考；未发现可直接复用的照护领域实现 |
| GitHub | 未检索到华为官方 AgentArts 仓库或非官方复刻实现（检索词：agentarts huawei agent platform MCP） | 说明本项目接入层需自行实现，不能靠「抄一个仓库」 |

> 结论：公开资料足以对齐**协议契约**，但没有可直接复用的业务 Agent。本项目的做法是保留自研业务编排，把「平台契约」按官方文档补在边缘层。

---

## 三、补齐前后的差距

| 能力 | 补齐前 | 补齐后 |
| --- | --- | --- |
| 平台探活 | 无 | `GET /ping` 返回 `{"status":"Healthy","time_of_last_update":...}` |
| 平台调用 Agent | 无（只有家属登录态的 `/api/agent/chat`） | `POST /invocations`，API Key 鉴权 + 固定运行身份，兼容自建与 OpenAI 两种请求形状 |
| Agent 资产清单 | 无（工具清单只在 MCP 里） | `GET /api/agent/agentarts/manifest` 输出 agent card（工具/写操作/提示词版本/接入地址） |
| 平台直连 MCP | 只有 JWT，平台无法持登录态 | `X-Mcp-Api-Key` 鉴权通道，绑定固定家属账号，数据范围仍由业务层校验 |
| 调用平台上的 Agent | 无 | `AgentArtsClientService` + `POST /api/agent/agentarts/invoke`（runAgent + SSE 增量拼接） |
| 接入可视化配置 | 无 | `GET /api/agent/agentarts/mcp-config` 生成可粘贴的 `mcpServers` JSON |

---

## 四、代码落点

| 文件 | 职责 |
| --- | --- |
| `src/main/java/com/example/ylysh/agent/AgentArtsProtocol.java` | 协议层：健康检查、请求形状兼容、agent card、MCP 配置；纯函数，可单测 |
| `src/main/java/com/example/ylysh/controller/AgentArtsRuntimeController.java` | 运行时端点：`GET /ping`、`POST /invocations` |
| `src/main/java/com/example/ylysh/controller/AgentArtsController.java` | 管理端点：manifest / status / mcp-config / invoke |
| `src/main/java/com/example/ylysh/service/AgentArtsClientService.java` | 平台客户端：runAgent 调用与 SSE 解析 |
| `src/main/java/com/example/ylysh/config/AuthInterceptor.java` | MCP 平台直连鉴权（`X-Mcp-Api-Key`） |
| `src/main/resources/application.yml` | `agentarts.*` 配置块（运行时 / MCP / 客户端） |

测试：`AgentArtsProtocolTest`、`AgentArtsRuntimeControllerTest`、`AgentArtsClientServiceTest`、`AuthInterceptorMcpApiKeyTest`，共 26 例。

---

## 五、配置与现场验证

### 5.1 本地启动配置

```bash
# 运行时（平台调用本服务）
AGENTARTS_RUNTIME_ENABLED=true
AGENTARTS_RUNTIME_API_KEY=<运行时密钥>
AGENTARTS_RUNTIME_USER_ID=<绑定家属账号ID>

# 平台直连 MCP（可选，与运行时密钥分开）
AGENTARTS_MCP_API_KEY=<MCP密钥>

# 本服务调用平台上的 Agent（可选）
AGENTARTS_CLIENT_ENABLED=true
AGENTARTS_ENDPOINT=https://agentarts.cn-north-4.myhuaweicloud.com
AGENTARTS_PROJECT_ID=<项目ID>
AGENTARTS_AGENT_ID=<智能体ID>
AGENTARTS_AUTH_TOKEN=<IAM Token>
AGENTARTS_PUBLIC_BASE_URL=https://<你的公网域名>
```

### 5.2 三条链路自证

```bash
# 1) 探活（平台按这个判断实例就绪）
curl -s http://localhost:8080/ping

# 2) 调用智能体（自建契约）
curl -s -X POST http://localhost:8080/invocations \
  -H "Content-Type: application/json" \
  -H "X-AgentArts-Api-Key: $AGENTARTS_RUNTIME_API_KEY" \
  -d '{"message":"李建国今天有什么风险？","sessionId":"demo-1"}'

# 2b) 托管运行时的 OpenAI 兼容形状
curl -s -X POST http://localhost:8080/invocations \
  -H "Content-Type: application/json" \
  -H "X-AgentArts-Api-Key: $AGENTARTS_RUNTIME_API_KEY" \
  -H "X-Hw-Agentarts-Session-Id: demo-2" \
  -d '{"model":"deepseek-v3","messages":[{"role":"user","content":"今天先关注谁"}]}'

# 3) 平台直连 MCP（tools/list）
curl -s -X POST http://localhost:8080/api/agent/mcp \
  -H "Content-Type: application/json" \
  -H "X-Mcp-Api-Key: $AGENTARTS_MCP_API_KEY" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

鉴权负向用例（评审可当场验证）：

```bash
# 不带密钥 → 401
curl -s -o /dev/null -w "%{http_code}\n" -X POST http://localhost:8080/invocations \
  -H "Content-Type: application/json" -d '{"message":"hi"}'
```

### 5.3 控制台操作

> 账号尚未开通时，先按 `AGENTARTS_ACCOUNT_ONBOARDING.md` 完成公测申请、体验版开通与权限授权（含审核周期与验证方式）。

1. **接入 MCP**：AgentArts 控制台 → 我的资产 → MCP → 创建 MCP → 空白创建 → JSON 编辑，粘贴 `GET /api/agent/agentarts/mcp-config` 的返回；鉴权选「API Key / Header / `X-Mcp-Api-Key`」。
2. **创建单智能体**：模型选 ModelArts Studio 已开通模型；提示词用 `docs/prompts/01-production-system-prompt.md`；技能选上一步的 MCP；描述照抄 manifest 的 `description`。
3. **发布与调试**：先 `debug` 模式验证工具调用详情，再发布为 `published`。
4. **高代码托管（可选）**：以 `agentarts-sdk` 的镜像方式部署本服务，平台按 `POST /invocations` 调用；若需流式，平台侧走 `/api/agent/stream`，运行时端点保持一次性响应。

### 5.4 浏览器 MCP 握手取证（最快留下证据）

不依赖公网、不需要控制台，用浏览器即可完成一次真实 MCP 握手并导出证据文件。

1. 启动后端后打开：`http://localhost:8080/agentarts/mcp-handshake.html`
2. 页面自动填入 `http://localhost:8080/api/agent/mcp`；填入 `AGENTARTS_MCP_API_KEY` 的值（也可用 `?apiKey=...&elderId=1` 预填）。前提是 `AGENTARTS_RUNTIME_USER_ID` 已设为演示家属账号 ID，否则平台直连通道未启用，会返回 401
3. 单击「开始 MCP 握手」：页面依次发送 `initialize` → `notifications/initialized` → `tools/list`，逐帧显示请求与响应、耗时与协议版本
4. 单击「调用工具」可再发一次 `tools/call`（默认 `risk.score`，建议填 `elderId`）
5. 单击「下载证据 JSON」：得到 `<evidenceId>-mcp-handshake.json`，含 `evidenceId`、起止时间、协商协议、`serverInfo`、工具数量、全部帧与 `fingerprint`（SHA-256）

**服务端同时留痕**：每次 `initialize` 都会写一条审计 `mcp.initialize`，内容含客户端名称、请求协议版本、协商结果与服务名，可在管理端「安全审计日志」按 action 查询。这样即使没有截图，也能证明「谁在什么时候连过」。

**接 AgentArts 控制台**：页面右侧「AgentArts 控制台可粘贴的 MCP 配置」是 `mcpServers` JSON，直接粘到「我的资产 → MCP → 空白创建 → JSON 编辑」，鉴权选 API Key / Header / `X-Mcp-Api-Key`。平台是公有云服务，填写的地址必须是公网可达域名。

### 5.5 应用包与轨迹查询

```bash
# 导出应用包（含 SHA-256 校验和），用于归档或提交
curl -s http://localhost:8080/api/agent/agentarts/export -H "Authorization: Bearer <家属令牌>"

# 校验导入包：只校验不落库，分别报告结构、校验和、未知工具与提示词版本
curl -s -X POST http://localhost:8080/api/agent/agentarts/import \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer <家属令牌>" \
  -d @bundle.json

# 按会话查工具轨迹（管理员可查全部）
curl -s http://localhost:8080/api/agent/agentarts/trace/<sessionId> \
  -H "Authorization: Bearer <管理员令牌>"
```

平台侧 MCP 配置样例见 `agentarts-mcp-config.json`。

---

## 六、与平台能力的对应关系

| 平台能力 | 本项目实现 |
| --- | --- |
| 单智能体 | 照护决策智能体（`CareAgentService`） |
| 工具 / MCP | `POST /api/agent/mcp`（JSON-RPC 2.0，`initialize / tools/list / tools/call`） |
| 知识库（RAG） | `knowledge/care-knowledge.md` 104 条，关键词 + 标签加权，可选向量检索 |
| 记忆与会话 | `AgentMemoryStore` + `sessionId` 多轮承接 |
| 运行观测 | 审计日志 + `X-Trace-Id` + `/api/agent/evaluation` |
| 人工确认 | `mutating` 工具二次确认 + `agent_pending_action` 幂等落库 |

---

## 七、限制与后续

| 限制 | 说明 | 下一步 |
| --- | --- | --- |
| `WS /ws` 未实现 | 未引入 WebSocket 依赖，运行时按一次性响应返回；流式由 `/api/agent/stream`（SSE）提供 | 若平台要求 WS，可加 `spring-boot-starter-websocket` 并复用同一编排入口 |
| 平台侧发布未完成 | 本仓库只提供契约与物料，控制台建档/发布需在华为云账号下执行 | 参赛账号开通 AgentArts 后按 5.3 执行，并保存截图与 `agent_id` |
| 公网可达性 | AgentArts 为公有云服务，无法访问内网/本地服务 | 演示时用公网网关或临时隧道，并在 `AGENTARTS_PUBLIC_BASE_URL` 显式声明 |
| 多智能体协作 | 当前是单智能体 + 工具编排 | 可把「用药安全」「社区协同」拆为两个子 Agent，由平台侧工作流编排 |

---

## 八、资料出处

- 智果（AgentArts）产品介绍：<https://support.huaweicloud.com/productdesc-agentarts/agentarts_03_0002.html>
- AgentArts 用户指南：<https://support.huaweicloud.com/usermanual-agentarts/AgentArts-%E7%94%A8%E6%88%B7%E6%8C%87%E5%8D%97-pdf.pdf>
- 调用智能体应用 runAgent：<https://support.huaweicloud.com/api-agentarts0/runAgent.html>
- 创建会话（Managed Agents）：<https://support.huaweicloud.com/managedagents-agentarts/agentarts_13_0035.html>
- 自定义接入 MCP：<https://support.huaweicloud.com/lowcode-agentarts/agentarts_05_0136.html>
- 运行时 SDK（PyPI）：<https://pypi.org/project/agentarts-sdk/0.1.3/>
- 运行时 SDK 部署：<https://support.huaweicloud.com/highcode-agentarts/agentarts_10_030.html>
- 华为官方 Agent 实践示例（GitCode）：<https://gitcode.com/agent-best-practices>
