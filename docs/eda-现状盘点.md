# 现状盘点与差距清单（第 1 步产出）

盘点时间：2026-11-17。范围：`D:\Medical` 后端（Spring Boot），前端不在本轮。

## 1. 启动与依赖

| 项 | 现状 |
|---|---|
| 启动类 | `com.example.ylysh.YlyshApplication`，`@EnableScheduling` / `@EnableCaching` |
| 技术栈 | Java 17 + Spring Boot 3.3.5 + MyBatis-Plus + Flyway + Actuator/Prometheus |
| 端口 | 8080；`/actuator/health` 已开放，缺业务级探针 |
| 数据库 | MySQL 8.0，`DB_URL/DB_USERNAME/DB_PASSWORD` 注入；`dev` 用本机演示库，`prod` 缺变量即启动失败 |
| 迁移 | `src/main/resources/db/migration`，V1~V13 为既有 13 个版本，本轮新增 V14/V15 |
| 鉴权 | `AuthInterceptor` 按 JWT `role` 隔离 family/elder/community/admin；`/api/admin/**` 仅管理员 |
| 外部能力 | 华为云 MaaS（`LlmClientService`）、SIS/OCR/Moderation、SMS；全部可降级 |

启动：`./.deploy/tools/apache-maven-3.9.9/bin/mvn -o spring-boot:run` 或 `java -jar target/*.jar`；
演示账号 `wang/123456`（家属）、`admin/123456`（管理端）。

## 2. 已经能打的部分（本轮不改）

| 能力 | 证据 | 结论 |
|---|---|---|
| 业务后端 | 36 个既有 Controller、60 个 Service、15 个迁移 | 不动业务逻辑，只加运行时 |
| 照护智能体 | `agent/CareAgentService`、`AgentIntentPlanner`（v1.8）、14 个注册工具 | 直接复用，不重写 |
| 工具出口 | `AgentToolRegistry`、`McpProtocol` + `POST /api/agent/mcp` | 作为工具唯一来源 |
| 安全口径 | `AgentDisclaimer`、`GroundingGuard`、病历/剂量两套话术 | 继承，不新造文案 |
| 评测资产 | `AgentGoldenSet`（142 条，v1.5）+ `AgentGoldenSetTest` | 作为进化评测的金标集 |
| 链路追踪 | `TraceIdFilter`（`X-Trace-Id` + MDC） | 任务表存同一 traceId |
| 前端 | 38 个 `.vue` 页面 | 本轮不新增页面，先开放 API |

## 3. 差距清单（方案第 2~8 步要补的）

| 优先级 | 缺口 | 现状 | 本轮补齐 |
|---|---|---|---|
| 阻塞 | 无任务表、无状态机 | 只有同步问答，失败即丢弃 | `eda_task` / `attempt` / `step` / `event` 四表 + `EdaTaskStateMachine` |
| 阻塞 | 无异步执行 | 请求线程内跑完全部工具 | `EdaWorker` + 数据库 CAS 抢占 + 租约 |
| 阻塞 | 无业务级探针 | 只有 Actuator | `/healthz`、`/readyz` |
| 重要 | 工具无版本/风险元数据 | `AgentTool` 只有 `mutating` | `EdaToolCatalog`（版本/风险/超时）+ `EdaParamValidator` |
| 重要 | 无预算控制 | 单次请求无上限 | `EdaBudget`（步数/模型调用/费用/时长） |
| 重要 | 无评测落库 | 只有单元测试断言 | `eda_eval_run` + `EdaEvaluationService` |
| 重要 | 无版本化进化 | 提示词/意图表改完即生效 | `eda_candidate` / `eda_promotion` + 门禁 + 灰度 + 回滚 |
| 可后置 | 队列未上 MQ | — | 保留数据库队列，接口已收敛在 `claim()` |
| 可后置 | 前端任务页 | — | 先给 API，页面下一轮 |

## 4. 附件与补丁基线

- 方案提到的 `backend-patch.zip` 面向另一套 Python `ai-service`（智维 Agent），与本仓库（Java 单体的银铃药守）**代码基线不同**，不能直接覆盖。
- 处理方式：只吸收其**方法论**（状态机、episode 归档、门禁、回滚），在 Java 侧重新落地为 `com.example.ylysh.eda`，不引入 Python 运行时。
- 差异审查结论：补丁中的 `planner/dag`、`kernel/loop`、`evolution/*` 与本轮 `EdaAgentRuntime`、`EdaEvolutionService` 职责一一对应，无需并存两套实现。

## 5. 问题分级

- **阻塞**：表结构与状态机、异步执行、探针——不做就没有可观测的闭环。
- **重要**：工具元数据、预算、评测、门禁——不做就谈不上「可进化」。
- **可后置**：MQ 替换、前端任务页、多模态摄入、向量库替换。
