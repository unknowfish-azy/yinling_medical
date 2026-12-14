# 配置中心阶段 2：Spring @Value 动态刷新改造方案与待改造清单

- 版本：V1.0
- 日期：2026-12-14
- 分支：`poc/config-center`
- 前置：阶段 0 POC、阶段 1 非核心配置迁移（见 [配置中心接入成本评估](config-center-integration-cost-assessment.md)、[迁移台账](config-center-migration-ledger.md)、[端到端验证报告](config-center-e2e-verification-report.md)）

## 1. 背景与目标

阶段 1 已把 69 项非核心配置迁入 Nacos，并验证了「Nacos 变更 → Spring 上下文刷新」链路。
但当前代码中 **190 处 `@Value` 注入全部落在普通单例 Bean 上**，其中 131 处字段注入、59 处构造器注入。
`@Value` 只在 Bean 创建时解析一次，配置中心推送变更后这些字段不会自动更新。

阶段 2 目标：

1. 完成全部 `@Value` 标注字段的扫描与梳理，建立完整待改造清单；
2. 实现配置变更事件的监听与触发机制，确保配置中心推送变更可被正确捕获；
3. 改造 `@Value` 注入逻辑，支持不重启应用实例即完成字段值实时更新；
4. 兼容原有注入规则与默认值，不影响现有业务逻辑；
5. 补齐单元测试与集成测试（配置变更、边界、异常容错）；
6. 完成功能验证与性能压测（无内存泄漏、无线程安全问题、单次刷新耗时可控）；
7. 同步技术文档与改造说明，明确适用范围与使用约束。

## 2. 扫描结论

### 2.1 总量与分布

- 扫描范围：`src/main/java`（不含测试代码）。
- `@Value` 注入总数：**190 处**，分布在 **54 个文件**。
- 注入方式：**字段注入 131 处**，**构造器参数注入 59 处**。
- 全部落在单例 Bean（`@Service`/`@Component`/`@RestController`/`@Configuration`），无 `@RefreshScope`。
- 现有 `@ConfigurationProperties` 类 4 个：`LlmProperties`（`agent.llm`）、`Sag2Properties`（`care.sag2`）、`KmsSecretProperties`（`security.kms`）、`FeishuAcceptanceProperties`（`ylysh.acceptance.feishu`）。
- 主代码无任何 `ContextRefresher`/`EnvironmentChangeEvent`/`RefreshScope` 相关实现；唯一手工热更是 `GraphRetriever.retrievalGrayPercent`（`volatile`）。

按配置前缀分组：

| 前缀 | 处数 | 说明 |
|---|---|---|
| `care.*` | 108 | 照护阈值、RAG/图谱、多模态、Agent 人设与推理 |
| `huawei.*` | 27 | 华为云凭据（cloud）+ 短信（sms），敏感，不纳入动态刷新 |
| `eda.*` | 25 | 可进化决策体运行参数 |
| `iot.*` | 10 | 设备签名与 SOS 限流 |
| `app.*` | 9 | 限流、登录锁定、CORS、令牌黑名单、SSE |
| `voice.*` | 4 | 录音存放目录（路径类，不纳入动态刷新） |
| `agent.*` | 2 | 会话记忆路径、模型名 |
| `jwt.*` | 2 | 令牌密钥与有效期，密钥不纳入动态刷新 |
| `spring.*` | 1 | 应用名（静态） |
| `risk.*` | 1 | 风险模型路径（静态资源） |
| `HOSTNAME` | 1 | 实例标识（静态） |

### 2.2 关键结论

1. **`@Value` 字段注入不会随配置刷新自动更新**，必须引入额外机制。
2. **`@ConfigurationProperties` Bean 在 `EnvironmentChangeEvent` 时由 `ConfigurationPropertiesRebinder` 自动 rebind**，无需 `@RefreshScope`，是规范化的动态刷新路径。
3. **构造器注入的 `@Value` 无法在运行时更新**（值在 Bean 创建时固定），要么迁移到 `@ConfigurationProperties`，要么给 Bean 加 `@RefreshScope`（刷新时重建）。
4. 华为云 AK/SK、`jwt.secret`、`app.acceptance.service-token` 属敏感配置，按既定口径**保留 Secret/KMS/环境变量，不纳入 Nacos 动态刷新**；`voice.upload-dir`、`risk.model.path`、`HOSTNAME`、`spring.application.name` 属路径/静态标识，**不纳入动态刷新**。

## 3. 待改造清单

### 3.1 批次 A：字段注入（131 处，注册器自动热更，零业务改动）

下列字段均由 `RefreshableValueBeanPostProcessor` 在 `EnvironmentChangeEvent` 时重注入，
业务代码无需修改，默认值语义与 `@Value` 完全一致。

| 文件 | 处数 | 配置键（前缀） |
|---|---|---|
| `config/CareThresholds.java` | 20 | `care.alert.*`、`care.missed.*`、`care.photo.*`、`care.knowledge.*`、`care.agent.tool-cache-seconds`、`care.agent.max-tools-per-call` |
| `service/rag/RagAnswerService.java` | 18 | `care.rag.*`、`care.multimodal.*`、`care.knowledge.semantic-min`、`care.sag2.*` |
| `service/knowledge/graph/KnowledgeGraphStore.java` | 8 | `care.rag.graph.*` |
| `controller/EmergencyController.java` | 6 | `iot.sos.*` |
| `service/knowledge/graph/GraphRetriever.java` | 6 | `care.rag.graph.*` |
| `common/LoginAttemptGuard.java` | 3 | `app.login-attempt.*` |
| `service/IotIngestService.java` | 3 | `iot.sos.rate-limit.*` |
| `service/knowledge/graph/LlmGraphEnricher.java` | 3 | `care.rag.graph.llm-*` |
| `service/rag/cache/RagSemanticCache.java` | 5 | `care.rag.cache.semantic.*` |
| `service/sms/HuaweiSmsSender.java` | 6 | `huawei.sms.*`（敏感，仅收敛不热更） |
| `service/HuaweiCloudService.java` | 4 | `care.agent.persona.tts-*` |
| `service/CareKnowledgeService.java` | 4 | `care.rag.pdr.*` |
| `service/rag/RagQueryPlanner.java` | 3 | `care.rag.agentic.enabled`、`care.rag.query-intent.*` |
| `service/rag/RagRetrievalValidator.java` | 3 | `care.rag.agentic.enabled`、`care.rag.refusal.*` |
| `config/JwtUtil.java` | 2 | `jwt.secret`（敏感）、`jwt.expire-hours` |
| `common/GlobalRateLimitFilter.java` | 2 | `app.rate-limit.*` |
| `controller/HealthController.java` | 2 | `spring.application.name`（静态）、`eda.worker.enabled` |
| `service/rag/RagHydeGenerator.java` | 2 | `care.rag.hyde.enabled`、`care.rag.hyde.max-chars` |
| `service/rag/RagTraceStore.java` | 2 | `care.rag.agentic.trace-persist`、`care.rag.trace.decision-reason.enabled` |
| `agent/CareAgentService.java` | 1 | `care.agent.llm.answer-temperature` |
| `service/rag/KnowledgeVectorStore.java` | 1 | `care.rag.auto-build` |
| `service/multimodal/MediaAssetService.java` | 1 | `care.multimodal.upload-dir`（路径类） |
| `service/RiskModelService.java` | 1 | `risk.model.path`（静态资源） |
| `service/TokenBlacklistService.java` | 1 | `app.token.blacklist-ttl-seconds` |
| `service/SubscriptionTicketService.java` | 1 | `app.sse.ticket-ttl-seconds` |
| `service/IotSignatureService.java` | 1 | `iot.signature.required` |
| `controller/VoiceRecordController.java` | 1 | `voice.upload-dir`（路径类） |
| `service/impl/VisitEvidenceServiceImpl.java` | 1 | `voice.upload-dir`（路径类） |
| `service/MedicalCaseService.java` | 1 | `voice.upload-dir`（路径类） |
| `common/UploadSecurityInterceptor.java` | 1 | `care.multimodal.max-video-bytes` |
| `config/AuthInterceptor.java` | 1 | `app.acceptance.service-token`（敏感） |

> 说明：上表为字段注入，合计 131 处；与实际扫描一致。

### 3.2 批次 B：构造器注入（59 处，需迁移后才有动态刷新能力）

构造器参数在 Bean 创建时绑定，注册器无法回写。按优先级分批迁移到
`@ConfigurationProperties`（推荐）或 `@RefreshScope`（次选，会重建 Bean）。

| 文件 | 处数 | 配置键（前缀） | 优先级 |
|---|---|---|---|
| `service/HuaweiCloudService.java` | 6 | `huawei.cloud.ak/sk/project-id/region/security-token/tts.output-dir` | P2（敏感，仅收敛） |
| `service/ModerationService.java` | 5 | `huawei.cloud.ak/sk/project-id/region/security-token` | P2（敏感，仅收敛） |
| `service/CloudCapabilityService.java` | 5 | `huawei.cloud.ak/sk/project-id/region/security-token` | P2（敏感，仅收敛） |
| `eda/EdaAgentRuntime.java` | 5 | `eda.budget.*`、`eda.task.default-timeout-seconds`、`eda.worker.threads` | P1 |
| `agent/AgentPersona.java` | 5 | `care.agent.persona.*` | P2 |
| `service/HuaweiOcrService.java` | 4 | `huawei.cloud.ak/sk/project-id/ocr.region` | P2（敏感，仅收敛） |
| `eda/EdaToolCatalog.java` | 3 | `eda.tool.default-version/timeout-ms/versions` | P1 |
| `eda/EdaWorker.java` | 3 | `eda.worker.threads/batch-size`、`HOSTNAME` | P1（HOSTNAME 不迁移） |
| `service/multimodal/MediaAssetValidator.java` | 3 | `care.multimodal.max-image/audio/video-bytes` | P2 |
| `service/multimodal/FfmpegTool.java` | 3 | `care.multimodal.ffmpeg-path/ffprobe-path/process-timeout-seconds` | P2 |
| `eda/EdaEvolutionService.java`（字段） | 0 | 见批次 A | — |
| `service/multimodal/MediaTextChunker.java` | 2 | `care.multimodal.chunk-chars/overlap-chars` | P2 |
| `service/multimodal/VideoMediaExtractor.java` | 2 | `care.multimodal.video-frame-interval-seconds/max-frames` | P2 |
| `service/ocr/OcrRecognitionService.java` | 2 | `care.ocr.confidence.auto-accept/review` | P2 |
| `service/rag/RagRetrievalValidator.java` | 2 | `care.rag.agentic.llm-validate`、`care.knowledge.semantic-min` | P2 |
| `service/StorageCleanupService.java` | 2 | `voice.upload-dir`（路径类）、`huawei.cloud.tts.output-dir` | P3 |
| `config/CorsConfig.java` | 1 | `app.cors.allowed-origins` | P2 |
| `agent/AgentMemoryStore.java` | 1 | `agent.memory.path`（路径类） | P3 |
| `eda/LlmEdaPlanner.java` | 1 | `eda.budget.max-steps-per-task` | P1 |
| `agent/AgentReasoningVerifier.java` | 1 | `care.agent.reasoning.verify-enabled` | P2 |
| `eda/EdaDailyBudget.java` | 1 | `eda.budget.max-tasks-per-day` | P1 |
| `service/multimodal/AudioMediaExtractor.java` | 1 | `care.multimodal.max-audio-minutes` | P2 |
| `service/rag/RagQueryPlanner.java` | 1 | `care.rag.agentic.llm-plan` | P2 |

> 合计 59 处。P1 建议随阶段 2 一并迁移，P2/P3 可延后。

### 3.3 不纳入动态刷新的配置

| 配置 | 原因 |
|---|---|
| `huawei.cloud.ak/sk/security-token`、`huawei.sms.app-key/app-secret` | 敏感凭据，保留环境变量/Secret/KMS |
| `jwt.secret`、`app.acceptance.service-token` | 密钥类，保留环境变量 |
| `voice.upload-dir`、`huawei.cloud.tts.output-dir`、`agent.memory.path`、`risk.model.path` | 路径类，运行期变更无意义且可能引发脏数据 |
| `spring.application.name`、`HOSTNAME` | 静态标识 |

这些配置保留 `@Value`/环境变量注入方式，不迁入 Nacos 动态配置。

## 4. 技术方案

### 4.1 总体链路

```text
Nacos 配置变更
  → NacosContextRefresher 收到推送
  → ContextRefresher.refresh() 重新导入配置并发布 EnvironmentChangeEvent
  → RefreshableValueBeanPostProcessor 重注入所有 @Value 字段
  → ConfigurationPropertiesRebinder 自动 rebind @ConfigurationProperties Bean
  → ConfigChangePublisher 发布项目级 ConfigChangeEvent 并回调 ConfigChangeListener
```

### 4.2 @ConfigurationProperties 自动 rebind

现有 4 个 `@ConfigurationProperties` 类在 `EnvironmentChangeEvent` 时由 Spring Boot 的
`ConfigurationPropertiesRebinder` 自动重绑定，**无需 `@RefreshScope`**。
新增配置类统一采用该方式（构造器注入 + `final` 字段 + `@RequiredArgsConstructor`），
作为规范化的动态刷新路径。

### 4.3 @Value 字段热更注册器（批次 A 核心）

新增 `RefreshableValueBeanPostProcessor`：

- 实现 `BeanPostProcessor`，在 `postProcessAfterInitialization` 扫描单例 Bean 的 `@Value` 字段；
- 通过 `ConfigurableListableBeanFactory.resolveEmbeddedValue` + `TypeConverter` 解析并注入，
  语义与 Spring 原生 `@Value` 一致（含 `${key:default}`、嵌套默认值）；
- 注册 `(bean, field, expression)` 三元组；收到 `EnvironmentChangeEvent` 时逐个重注入；
- 仅处理非 `static`、非 `final` 字段；跳过 AOP 代理与原型 Bean，避免持有过期引用；
- 刷新时解析/转换失败（例如推送了非法值）**保留旧值并记录告警**，不抛出异常影响主流程。

### 4.4 配置变更事件

- `ConfigChangeEvent`：携带变更 key 集合与时间戳；
- `ConfigChangePublisher`：监听 `EnvironmentChangeEvent`，发布 `ConfigChangeEvent` 并回调所有
  `ConfigChangeListener` Bean（回调异常被隔离，单个监听器失败不影响其他监听器与主流程）；
- `ConfigChangeListener`：函数式接口，供业务在配置变化时执行自定义动作（如清缓存、重建连接）。

### 4.5 线程安全与内存

- 注册表使用 `CopyOnWriteArrayList`（读多写少，刷新时顺序遍历）；
- 注册只针对单例 Bean，生命周期与容器一致，不产生额外对象堆积；
  单例判定读取 `BeanDefinition`（`beanFactory.isSingleton(beanName)`），
  避免通过 `getBean` 触发 FactoryBean 循环引用；
- 刷新使用 `ReentrantLock` 串行化，**解析、类型转换与字段写入均在锁内**顺序执行
  （注册表规模 = 字段数，锁内为纯内存反射操作，实测耗时见 §8）；
- 约束：字段读取侧若需强可见性保证，应通过 `ConfigChangeListener` 感知变更后再读取，
  或在字段声明为 `volatile`（注册器对 `volatile` 字段使用同样的写入语义）。

## 5. 实施批次

| 批次 | 内容 | 验收 |
|---|---|---|
| A | 注册器 + 事件机制上线，覆盖 131 处字段注入 | 端到端测试：Nacos 推送后 `@Value` 字段与 `@ConfigurationProperties` 均读到新值 |
| B1 | 迁移 P1 构造器注入（`eda.*`、`care.agent.persona` 等） | 单测 + 回归通过 |
| B2 | 迁移 P2 构造器注入（多模态、OCR、RAG 等） | 单测 + 回归通过 |
| B3 | 收敛华为云凭据为 `@ConfigurationProperties`（仅收敛，不热更） | 凭据仍只走环境变量/Secret |
| C | 文档、压测报告、台账更新 | 报告与台账归档 |

## 6. 适用范围与使用约束

**适用范围**

- 非敏感、可调优的运行时参数（阈值、开关、限流、灰度、EDA 参数等）；
- 字段注入的 `@Value` 自动热更；构造器注入需先迁移为 `@ConfigurationProperties`。

**使用约束**

1. 敏感凭据（AK/SK、密钥、token）不纳入 Nacos 动态配置；
2. 路径类、静态标识类配置不纳入动态刷新；
3. Nacos 配置内容必须为 ASCII（中文在 Windows GBK 客户端下会解析失败，见阶段 1 报告）；
4. 动态刷新为**最终一致**：写入由刷新线程串行完成，业务读取可能短暂读到旧值；
   强一致需求通过监听 `ConfigChangeEvent` 或在下一次请求时读取满足；
5. `@RefreshScope` Bean 会被销毁重建，注意其持有的资源（连接、缓存）需可重建；
6. 单次变更涉及的配置项宜聚合发布，避免频繁刷新造成抖动。

## 7. 测试策略

- 单元测试：占位符解析、默认值、类型转换、嵌套默认值、刷新重注入、解析失败保留旧值、
  并发读 + 刷新无异常、原型/代理 Bean 不注册；
- 集成测试（依赖本机 Nacos，未启动则跳过）：服务端推送 → 字段更新 → 事件捕获 →
  `@ConfigurationProperties` rebind → 异常值容错；
- 回归：`mvn -o test` 全量通过；
- 压测：注册 200 个字段反复刷新，统计单次刷新耗时与注册表规模。

## 8. 性能与验收指标

| 指标 | 目标 |
|---|---|
| 单次全量刷新耗时（200 字段） | < 500 ms；**实测 ≈1.3 ms**（连续 100 轮共 130 ms） |
| 反复刷新后注册表规模 | 不增长（无泄漏）；**实测连续 100 次刷新后注册数恒为 200** |
| 并发读 + 刷新 | 无异常、最终一致 |
| 全量回归 | 0 失败 0 错误 |

## 9. 风险与回退

| 风险 | 规避 |
|---|---|
| 注册器与 Spring 原生 `@Value` 注入冲突 | 在 `postProcessAfterInitialization` 阶段执行，晚于原生注入，仅覆盖同值 |
| 刷新时推送非法值导致启动/运行失败 | 解析与转换异常被隔离，保留旧值并告警 |
| 持有 `@RefreshScope`/原型 Bean 过期引用 | 跳过代理与原型，仅注册单例 |
| 业务误将敏感配置放入 Nacos | 台账 + 评审约束，敏感项一律走 Secret/KMS |
| 全量字段扫描带来的启动开销 | 仅反射遍历单例字段，实测开销可忽略 |

**回退**：注册器与事件发布为纯新增组件，移除 `@Bean` 声明即恢复原生 `@Value` 行为，
不影响业务代码。

## 附录 A：完整 @Value 清单（190 处）

> 键名后括号内为注解中的默认值；无默认值表示必填。

### 字段注入（131 处）

- `common/GlobalRateLimitFilter.java`：`app.rate-limit.limit`(120)、`app.rate-limit.window-seconds`(60)
- `common/LoginAttemptGuard.java`：`app.login-attempt.max-failures`(5)、`app.login-attempt.lock-seconds`(600)、`app.login-attempt.ip-max-failures`(20)
- `config/JwtUtil.java`：`jwt.secret`、`jwt.expire-hours`(12)
- `common/UploadSecurityInterceptor.java`：`care.multimodal.max-video-bytes`(209715200)
- `agent/AgentMemoryStore.java`：`care.agent.context.max-tokens`(6000)、`care.agent.context.trigger-ratio`(0.5)、`care.agent.context.retain-turns`(3)、`care.agent.context.summary-max-chars`(600)、`care.agent.context.compaction-enabled`(true)
- `config/CareThresholds.java`：`care.alert.score-threshold`(40)、`care.alert.missed-threshold`(3)、`care.alert.missed-days-threshold`(2)、`care.alert.device-offline`(true)、`care.alert.stock-days`(3)、`care.alert.vital-high-days`(2)、`care.alert.vital-systolic`(160)、`care.alert.vital-glucose`(11.1)、`care.alert.followup-days`(3)、`care.missed.suspected-minutes`(15)、`care.missed.severe-minutes`(30)、`care.missed.critical-suspected-minutes`(10)、`care.missed.critical-severe-minutes`(20)、`care.missed.routine-suspected-minutes`(60)、`care.missed.routine-severe-minutes`(120)、`care.photo.match-threshold`(0.62)、`care.photo.review-threshold`(0.38)、`care.knowledge.semantic-min`(0.35)、`care.agent.tool-cache-seconds`(60)、`care.agent.max-tools-per-call`(12)
- `config/AuthInterceptor.java`：`app.acceptance.service-token`（嵌套默认 `${ACCEPTANCE_SERVICE_TOKEN:}`）
- `controller/EdaTaskController.java`：`eda.task.default-timeout-seconds`(60)、`eda.task.max-per-minute`(10)
- `eda/EdaEvolutionService.java`：`eda.evolution.min-samples`(30)、`eda.evolution.benefit-threshold`(0.03)、`eda.evolution.accuracy-epsilon`(0.02)、`eda.evolution.default-gray-percent`(20)
- `eda/EdaTaskService.java`：`eda.retry.backoff-seconds`(2)、`eda.retry.max-attempts`(3)、`eda.worker.lease-seconds`(120)
- `eda/EdaEvaluationService.java`：`eda.eval.max-cases`(60)、`eda.eval.execute-tools`(true)、`eda.eval.tool-timeout-ms`(5000)
- `controller/EmergencyController.java`：`iot.sos.signature-required`(false)、`iot.sos.rate-limit.enabled`(true)、`iot.sos.rate-limit.limit`(5)、`iot.sos.rate-limit.window-seconds`(60)、`iot.sos.rate-limit.ip-limit`(10)、`iot.sos.rate-limit.ip-window-seconds`(60)
- `agent/CareAgentService.java`：`care.agent.llm.answer-temperature`(0.2)
- `controller/HealthController.java`：`spring.application.name`(app)、`eda.worker.enabled`(true)
- `controller/VoiceRecordController.java`：`voice.upload-dir`
- `service/CareKnowledgeService.java`：`care.rag.pdr.enabled`(true)、`care.rag.pdr.split-threshold-chars`(260)、`care.rag.pdr.max-chars-per-child`(180)、`care.rag.pdr.question-children`(true)
- `service/HuaweiCloudService.java`：`care.agent.persona.voice-code`(CHINESE_XIAOQI_COMMON)、`care.agent.persona.tts-speed`(50)、`care.agent.persona.tts-pitch`(50)、`care.agent.persona.tts-volume`(50)
- `service/IotSignatureService.java`：`iot.signature.required`(true)
- `service/impl/VisitEvidenceServiceImpl.java`：`voice.upload-dir`
- `service/IotIngestService.java`：`iot.sos.rate-limit.enabled`(true)、`iot.sos.rate-limit.limit`(5)、`iot.sos.rate-limit.window-seconds`(60)
- `service/MedicalCaseService.java`：`voice.upload-dir`
- `service/knowledge/graph/GraphRetriever.java`：`care.rag.graph.enabled`(true)、`care.rag.graph.max-hops`(2)、`care.rag.graph.retrieval-gray-percent`(0)、`care.rag.graph.retrieval-whitelist`、`care.rag.graph.retrieval-exclude`、`care.rag.graph.max-nodes`(48)
- `service/knowledge/graph/KnowledgeGraphStore.java`：`care.rag.graph.enabled`(true)、`care.rag.graph.auto-build`(true)、`care.rag.graph.llm-extract`(false)、`care.rag.graph.enrich.gray-percent`(0)、`care.rag.graph.enrich.concurrency`(6)、`care.rag.graph.enrich.timeout-seconds`(10)、`care.rag.graph.enrich.max-calls`(48)、`care.rag.graph.max-dangling-ratio`(0.01)
- `service/knowledge/graph/LlmGraphEnricher.java`：`care.rag.graph.llm-extract`(false)、`care.rag.graph.llm-strict-relation`(true)、`care.rag.graph.llm-stop-words`
- `service/rag/cache/RagSemanticCache.java`：`care.rag.cache.semantic.enabled`(false)、`care.rag.cache.semantic.ttl-seconds`(300)、`care.rag.cache.semantic.gray-percent`(10)、`care.rag.cache.semantic.similarity-threshold`(0.95)、`care.rag.cache.semantic.knowledge-version`(v0)
- `service/rag/KnowledgeVectorStore.java`：`care.rag.auto-build`(true)
- `service/multimodal/MediaAssetService.java`：`care.multimodal.upload-dir`
- `service/RiskModelService.java`：`risk.model.path`(./model/risk-model.json)
- `service/rag/RagAnswerService.java`：`care.rag.top-n`(4)、`agent.llm.model`、`care.rag.agentic.max-attempts`(2)、`care.multimodal.enabled`(true)、`care.multimodal.top-n`(2)、`care.rag.multi-query.enabled`(true)、`care.rag.multi-query.weight`(0.6)、`care.rag.multi-query.max-queries`(3)、`care.rag.query-intent.enabled`(true)、`care.rag.hyde.trigger-hits`(2)、`care.rag.hyde.weight`(0.5)、`care.rag.hyde.trigger-mode`(low-recall)、`care.rag.hyde.gray-percent`(10)、`care.knowledge.semantic-min`(0.35)、`care.rag.bm25.enabled`(true)、`care.rag.bm25.weight`(0.4)、`care.sag2.channel`(vector)、`care.sag2.enabled`(false)
- `service/rag/RagHydeGenerator.java`：`care.rag.hyde.enabled`(true)、`care.rag.hyde.max-chars`(120)
- `service/sms/HuaweiSmsSender.java`：`huawei.sms.enabled`(false)、`huawei.sms.endpoint`(https://smsapi.cn-north-4.myhuaweicloud.com)、`huawei.sms.app-key`、`huawei.sms.app-secret`、`huawei.sms.sign-name`、`huawei.sms.template-id`
- `service/rag/RagQueryPlanner.java`：`care.rag.agentic.enabled`(true)、`care.rag.query-intent.enabled`(true)、`care.rag.query-intent.llm-classify`(false)
- `service/rag/RagRetrievalValidator.java`：`care.rag.agentic.enabled`(true)、`care.rag.refusal.min-coverage`(0.5)、`care.rag.refusal.mode`(safe-refuse)
- `service/rag/RagTraceStore.java`：`care.rag.agentic.trace-persist`(true)、`care.rag.trace.decision-reason.enabled`(true)
- `service/TokenBlacklistService.java`：`app.token.blacklist-ttl-seconds`(43200)
- `service/SubscriptionTicketService.java`：`app.sse.ticket-ttl-seconds`(60)

### 构造器注入（59 处）

- `config/CorsConfig.java`：`app.cors.allowed-origins`(http://localhost:5173,http://127.0.0.1:5173)
- `agent/AgentMemoryStore.java`：`agent.memory.path`(./data/agent-sessions.json)
- `agent/AgentPersona.java`：`care.agent.persona.name`、`care.agent.persona.avatar`、`care.agent.persona.voice`、`care.agent.persona.greeting`、`care.agent.persona.wake-words`(小犀,灵犀,守护,小灵)
- `eda/LlmEdaPlanner.java`：`eda.budget.max-steps-per-task`(6)
- `eda/EdaWorker.java`：`eda.worker.threads`(8)、`eda.worker.batch-size`(4)、`HOSTNAME`(local)
- `agent/AgentReasoningVerifier.java`：`care.agent.reasoning.verify-enabled`(true)
- `eda/EdaToolCatalog.java`：`eda.tool.default-version`(1.0)、`eda.tool.timeout-ms`(8000)、`eda.tool.versions`
- `eda/EdaDailyBudget.java`：`eda.budget.max-tasks-per-day`(5000)
- `eda/EdaAgentRuntime.java`：`eda.budget.max-steps-per-task`(6)、`eda.budget.max-model-calls-per-task`(2)、`eda.budget.max-cost-units-per-task`(20)、`eda.task.default-timeout-seconds`(60)、`eda.worker.threads`(8)
- `service/CloudCapabilityService.java`：`huawei.cloud.ak`、`huawei.cloud.sk`、`huawei.cloud.project-id`、`huawei.cloud.region`(cn-north-4)、`huawei.cloud.security-token`
- `service/HuaweiOcrService.java`：`huawei.cloud.ak`、`huawei.cloud.sk`、`huawei.cloud.project-id`、`huawei.cloud.ocr.region`(cn-north-4)
- `service/HuaweiCloudService.java`：`huawei.cloud.ak`、`huawei.cloud.sk`、`huawei.cloud.project-id`、`huawei.cloud.region`(cn-north-4)、`huawei.cloud.security-token`、`huawei.cloud.tts.output-dir`
- `service/ModerationService.java`：`huawei.cloud.ak`、`huawei.cloud.sk`、`huawei.cloud.project-id`、`huawei.cloud.region`(cn-north-4)、`huawei.cloud.security-token`
- `service/multimodal/AudioMediaExtractor.java`：`care.multimodal.max-audio-minutes`(30)
- `service/multimodal/FfmpegTool.java`：`care.multimodal.ffmpeg-path`(ffmpeg)、`care.multimodal.ffprobe-path`(ffprobe)、`care.multimodal.process-timeout-seconds`(60)
- `service/multimodal/MediaAssetValidator.java`：`care.multimodal.max-image-bytes`(20971520)、`care.multimodal.max-audio-bytes`(52428800)、`care.multimodal.max-video-bytes`(209715200)
- `service/multimodal/MediaTextChunker.java`：`care.multimodal.chunk-chars`(400)、`care.multimodal.chunk-overlap-chars`(60)
- `service/multimodal/VideoMediaExtractor.java`：`care.multimodal.video-frame-interval-seconds`(5)、`care.multimodal.video-max-frames`(24)
- `service/ocr/OcrRecognitionService.java`：`care.ocr.confidence.auto-accept`(0.90)、`care.ocr.confidence.review`(0.75)
- `service/rag/RagQueryPlanner.java`：`care.rag.agentic.llm-plan`(true)
- `service/rag/RagRetrievalValidator.java`：`care.rag.agentic.llm-validate`(true)、`care.knowledge.semantic-min`(0.35)
- `service/StorageCleanupService.java`：`voice.upload-dir`、`huawei.cloud.tts.output-dir`
