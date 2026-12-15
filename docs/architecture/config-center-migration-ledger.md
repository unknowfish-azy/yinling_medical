# 配置中心迁移台账与进度记录

- 版本：V1.0
- 日期：2026-12-14
- 分支：`poc/config-center`
- 关联文档：[成本评估](config-center-integration-cost-assessment.md)、[阶段 0 POC 报告](config-center-poc-report.md)、[端到端与优先级验证报告](config-center-e2e-verification-report.md)、[阶段 2 动态刷新验证报告](config-center-dynamic-refresh-verification-report.md)、[阶段 2 总结报告](config-center-stage2-summary-report.md)、[阶段 3 治理方案](config-center-stage3-governance-plan.md)、[阶段 3 总结报告](config-center-stage3-summary-report.md)、[阶段 3 正式总结报告](config-center-stage3-official-report.md)

## 1. 迁移原则

1. **非敏感 + 可动态**：密钥、AK/SK、Webhook 等保留 Secret/KMS，不进 Nacos。
2. **零行为变化优先**：迁移配置取值与 `application.yml` 默认值逐项一致，先保证行为不变，再逐步承接动态调整。
3. **本地兜底**：`application.yml` 保留默认值，Nacos 不可达时自动回落（优先级实测见验证报告 §4）。
4. **环境差异显式化**：与默认值不同的环境取值（如生产 `EDA_EVAL_EXECUTE=false`）不随模板迁移，需按 namespace 单独维护。

## 2. Nacos 配置清单（dataId）

| dataId | group | 用途 | 状态 |
| --- | --- | --- | --- |
| `yinling-medguard-noncored.yml` | `DEFAULT_GROUP` | 阶段 1 非核心配置（69 项） | 已发布并验证 |
| `yinling-medguard.yml` | `DEFAULT_GROUP` | POC 演示配置（`application-poc.yml` 引用） | 已发布 |
| `yinling-medguard-e2e*.yml` | `DEFAULT_GROUP` | 端到端测试专用（e2e / e2e-import） | 测试用，生产不建 |
| `yinling-medguard-priority*.yml` | `DEFAULT_GROUP` | 优先级测试专用 | 测试用，生产不建 |
| `yinling-medguard-noncored-probe.yml` | `DEFAULT_GROUP` | 迁移覆盖测试专用 | 测试用，生产不建 |

生产部署时按 namespace 隔离（如 `public` / `prod`），dataId 与 group 保持一致，便于配置复用。

## 3. 阶段 1 迁移项台账

状态说明：已迁移 = 已写入 `yinling-medguard-noncored.yml` 并验证；保持本地 = 不迁移，留在 `application.yml` / 环境变量。

### 3.1 P1：EDA 调参（25 项，已迁移）

| 配置项 | 默认值 | 备注 |
| --- | --- | --- |
| `eda.worker.enabled` | `true` | |
| `eda.worker.threads` | `8` | 原 ConfigMap 同值 |
| `eda.worker.batch-size` | `4` | |
| `eda.worker.poll-interval-ms` | `1000` | 原 ConfigMap 同值 |
| `eda.worker.lease-seconds` | `120` | 原 ConfigMap 同值 |
| `eda.watchdog.enabled` | `true` | |
| `eda.watchdog.interval-ms` | `15000` | |
| `eda.retry.max-attempts` | `3` | 原 ConfigMap 同值 |
| `eda.retry.backoff-seconds` | `2` | |
| `eda.task.default-timeout-seconds` | `60` | 原 ConfigMap 同值 |
| `eda.task.max-per-minute` | `10` | |
| `eda.budget.max-steps-per-task` | `6` | 原 ConfigMap 同值 |
| `eda.budget.max-model-calls-per-task` | `2` | 原 ConfigMap 同值 |
| `eda.budget.max-cost-units-per-task` | `20` | 原 ConfigMap 同值 |
| `eda.budget.max-tasks-per-day` | `5000` | |
| `eda.tool.default-version` | `1.0` | |
| `eda.tool.timeout-ms` | `8000` | |
| `eda.tool.versions` | 空 | 格式 `name=ver,name=ver` |
| `eda.eval.max-cases` | `60` | |
| `eda.eval.execute-tools` | `true` | **环境差异**：生产 ConfigMap 为 `false`，见 §5 |
| `eda.eval.tool-timeout-ms` | `5000` | |
| `eda.evolution.min-samples` | `30` | 原 ConfigMap 同值 |
| `eda.evolution.benefit-threshold` | `0.03` | |
| `eda.evolution.accuracy-epsilon` | `0.02` | |
| `eda.evolution.default-gray-percent` | `20` | |

### 3.2 P1：图谱构建/增强参数（9 项，已迁移）

| 配置项 | 默认值 |
| --- | --- |
| `care.rag.graph.enabled` | `true` |
| `care.rag.graph.auto-build` | `true` |
| `care.rag.graph.max-hops` | `2` |
| `care.rag.graph.max-nodes` | `48` |
| `care.rag.graph.llm-extract` | `false` |
| `care.rag.graph.enrich.concurrency` | `6` |
| `care.rag.graph.enrich.timeout-seconds` | `10` |
| `care.rag.graph.enrich.max-calls` | `48` |
| `care.rag.graph.enrich.gray-percent` | `0` |

### 3.3 P1：向量检索参数（13 项，已迁移）

| 配置项 | 默认值 |
| --- | --- |
| `care.rag.top-n` | `4` |
| `care.knowledge.semantic-min` | `0.35` |
| `care.rag.multi-query.enabled` | `true` |
| `care.rag.multi-query.max-queries` | `3` |
| `care.rag.multi-query.weight` | `0.6` |
| `care.rag.bm25.enabled` | `true` |
| `care.rag.bm25.weight` | `0.4` |
| `care.rag.hyde.enabled` | `true` |
| `care.rag.hyde.trigger-mode` | `low-recall` |
| `care.rag.hyde.trigger-hits` | `2` |
| `care.rag.hyde.gray-percent` | `10` |
| `care.rag.hyde.weight` / `care.rag.hyde.max-chars` | `0.5` / `120` |

### 3.4 P2：选定批次（22 项，已迁移）

| 配置项 | 默认值 | 备注 |
| --- | --- | --- |
| `care.sag2.enabled` | `false` | |
| `care.sag2.channel` | `vector` | |
| `care.sag2.top-n` / `max-rounds` / `coverage-threshold` / `top-k` | `20` / `3` / `0.6` / `4` | |
| `care.sag2.rank.bm25-weight` / `jev-weight` / `lexicon-weight` / `round-decay` | `1.0` / `0.6` / `0.3` / `0.8` | |
| `care.sag2.adaptive.*`（8 项） | 见模板 | 小/中/大库自适应参数 |
| `huawei.cloud.sms.enabled` | `false` | |
| `ylysh.acceptance.feishu.enabled` | `false` | |
| `ylysh.acceptance.feishu.entry-base-url` | `http://localhost:8080/acceptance/` | 生产需按实际入口覆盖 |
| `care.multimodal.enabled` | `true` | 多模态总开关 |

### 3.5 不迁移项（保持本地 / 敏感）

| 类别 | 项 | 原因 |
| --- | --- | --- |
| 核心检索灰度 | `care.rag.pdr.enabled` | P0 核心，检索行为开关 |
| 核心照护阈值 | `care.alert.*`、`care.missed.*`、`care.photo.*` | P0 核心业务阈值 |
| 本地路径/静态 | `care.knowledge.min-chunks`、`care.sag2.index-path`、`care.multimodal.upload-dir` 等 | 与运行环境绑定，静态 |
| 多模态细节 | `care.multimodal.ffmpeg-path`、体积/抽帧/chunk 等 | P2 剩余，默认值稳定，暂留本地 |
| 大模型 | `agent.llm.*` | P0 核心 |
| 华为云接入 | `huawei.cloud.ak/sk`、`sis/moderation/ocr` 端点、`tts.output-dir` | 敏感或核心 |
| 敏感通知 | `ylysh.acceptance.feishu.webhook/secret` | 密钥，保留 Secret/KMS |
| 认证签名 | `jwt.*`、`iot.signature.*`、`iot.sos.*` | 安全相关 |
| 评估示例项 | `cache.type` | 代码中不存在该配置项，标注「不适用」 |

## 4. 迁移进度

| 阶段 | 范围 | 状态 |
| --- | --- | --- |
| 阶段 0 | 版本锁定、降级策略、刷新机制 POC | 已完成（`poc/config-center`） |
| 阶段 1 | P1 全量（EDA 调参、图谱构建/增强、向量检索参数） | **已完成**（47 项） |
| 阶段 1 | P2 选定批次（SAG2、飞书验收、短信、多模态总开关） | **已完成**（22 项） |
| 阶段 1 | 配置台账、迁移脚本、单测 | **已完成**（本文档 + `deploy/nacos/` + 3 个测试类） |
| 阶段 1 | ConfigMap 瘦身 | 部分完成，见 §5 |
| 阶段 1 收尾 | P2 剩余静态项评估 | 建议保持本地，不迁 |
| 阶段 2 | 动态刷新改造（`@Value` 字段热更注册器 + `ConfigChangeEvent` 事件机制） | **已完成**（实现 + 单测/集成/压测，见 §4.1） |
| 阶段 3 | Nacos 生产实例、namespace 隔离、监控告警、回滚预案 | **进行中**（治理方案 + 治理脚本 + 告警规则已交付，见 §4.3） |

合计已迁移 **69 项**（P1 47 + P2 22）。

### 4.1 阶段 2 交付明细（动态刷新）

| 交付物 | 说明 |
|---|---|
| `config/RefreshableValueBeanPostProcessor` | `@Value` 字段热更注册器：扫描单例 Bean 的非 static/final `@Value` 字段，`EnvironmentChangeEvent` 时按原表达式经 `resolveEmbeddedValue` + `TypeConverter` 重注入；解析/转换失败保留旧值并告警 |
| `config/ConfigChangeEvent` / `ConfigChangePublisher` / `ConfigChangeListener` | 项目级变更事件与回调扩展点（回调异常隔离） |
| 单测 | `RefreshableValueBeanPostProcessorTest`：占位符/默认值/类型转换/嵌套默认值/失败保留旧值/原型与代理不注册/并发读+刷新 |
| 集成测试 | `ConfigDynamicRefreshIntegrationTest`（Nacos 推送 → 字段 + `@ConfigurationProperties` 同步 + 事件捕获 + 非法值容错）、`NacosEndToEndConfigRefreshTest`、`NacosRealConfigImportTest`、`NacosNonCoreConfigMigrationTest`、`NacosConfigPriorityTest` |
| 压测 | `DynamicRefreshPerformanceTest`：200 字段 × 100 轮，单次刷新耗时与注册表规模验证 |

**关键约束（实测结论）**：命令行 `spring.config.import=nacos:...` 的动态导入在 ConfigData 的
profile 阶段解析，该阶段先于 `application-dev.yml` 加载，因此不能依赖 profile 里的连接参数与
开关；测试统一显式传 `--spring.cloud.nacos.config.enabled=true` 与 `--spring.cloud.nacos.config.server-addr=...`
（命令行优先级最高），避免被基线或 `prod` 的 `enabled: false` 干扰。

### 4.2 整体进度与下一阶段计划

**已完成任务项**

| 阶段 | 交付内容 | 状态 |
| --- | --- | --- |
| 阶段 0 | 版本锁定、降级策略、Nacos 环境搭建、刷新机制 POC、优先级实测 | 已完成 |
| 阶段 1 | 69 项非核心配置迁移（P1 47 + P2 22）、迁移脚本、迁移/导入测试、ConfigMap 部分瘦身 | 已完成 |
| 阶段 2 | `@Value` 字段热更注册器 + `ConfigChangeEvent` 事件机制，单测 9 / 集成 16 / POC 2 / 压测 1（共 28 例），全量回归通过 | 已完成 |

**待推进的剩余任务**

| 任务 | 说明 |
| --- | --- |
| 阶段 2 收尾-批次 B/C | 59 处构造器注入迁移到 `@ConfigurationProperties` / `@RefreshScope`，获得同等热更能力 |
| 阶段 3 | 生产 Nacos 实例、namespace 隔离、监控告警、变更审计、回滚预案 |
| 阶段 1 收尾 | P2 剩余静态项评估结论已出（建议保持本地）；`EDA_EVAL_EXECUTE` 需按 namespace 显式维护 |

**整体进度：75%**（阶段 0/1/2 完成，共 4 个阶段；按迁移项维度为 69/73 ≈ 95%）。

**下一阶段计划时间节点**

| 时间 | 节点 |
| --- | --- |
| 2026-12-16 | 阶段 3 启动：生产 Nacos 实例交付、namespace 与账号权限申请 |
| 2026-12-19 | 监控告警与配置变更审计接入 |
| 2026-12-23 | 灰度切流演练（dev → prod namespace 只读验证） |
| 2026-12-30 | 回滚预案演练与阶段 3 验收 |

### 4.3 阶段 3 交付明细（生产治理）

| 交付物 | 路径 | 说明 |
| --- | --- | --- |
| 治理方案 | `docs/architecture/config-center-stage3-governance-plan.md` | 生产实例交付要求、namespace 规划（dev/poc/eval/prod）、RBAC 账号权限、监控告警、变更审计、灰度切流、回滚预案 |
| 治理脚本 | `deploy/nacos/nacos-governance.ps1` | `init`（namespace/账号/权限，幂等）、`publish`（发布前自动快照 + 读回校验）、`snapshot`、`audit`（变更历史）、`rollback`（按快照文件回滚）、`ns-list` |
| 告警规则 | `deploy/nacos/nacos-alert-rules.yaml` | 服务端可用性、客户端刷新失败/耗时、导入失败、生产变更审计通知 |
| prod 接入开关 | `application-prod.yml` | `NACOS_ENABLED`（默认 `false`）+ 连接参数；启用时由部署清单命令行注入 `spring.config.import` 与 `enabled=true` |

**阶段 3 待人工推进**：生产 Nacos 集群与 MySQL 申请、AOM 告警通道配置、应用侧指标埋点（`config_refresh_total` 等）、灰度与回滚演练。

## 5. ConfigMap 变更记录

文件：`deploy/huawei-cloud/00-namespace-configmap.yaml`

已移除（原值与 `application.yml` 默认一致，移除后行为不变）：

- `EDA_WORKER_THREADS` / `EDA_WORKER_POLL_MS` / `EDA_WORKER_LEASE_SECONDS`
- `EDA_RETRY_MAX_ATTEMPTS` / `EDA_TASK_TIMEOUT`
- `EDA_MAX_STEPS` / `EDA_MAX_MODEL_CALLS` / `EDA_MAX_COST_UNITS`
- `EDA_EVOLUTION_MIN_SAMPLES`

保留（存在环境差异，迁移会导致行为变化）：

- `EDA_EVAL_EXECUTE=false`：生产关闭工具级评测，而默认值为 `true`。若迁入 Nacos，生产 namespace 必须显式配置 `false`。

回滚方式：需要临时恢复环境变量通道时，重新加回对应键即可（环境变量优先级高于 Nacos）。

## 6. 风险与后续

1. ~~**动态刷新能力**~~（阶段 2 已消除）：`RefreshableValueBeanPostProcessor` 在 `EnvironmentChangeEvent` 时按原表达式重注入全部单例 `@Value` 字段，EDA 参数（`eda.*`）在内的 131 处字段注入均已具备不重启热更能力；构造器注入（59 处）无法回写，按批次 B 迁移到 `@ConfigurationProperties` 或 `@RefreshScope` 后方可热更。
2. **配置编码**：Nacos 内容保持 ASCII；若必须含中文，需统一 JVM 字符集（验证报告 §8.1）。
3. **多环境一致性**：`eda.eval.execute-tools` 类环境差异值需按 namespace 维护，禁止直接复用开发模板。
4. **变更审计**：阶段 3 需接入 Nacos 配置变更历史与告警，保证可追溯。
