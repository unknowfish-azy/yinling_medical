# 配置中心动态刷新 · 批次 B1（P1）构造器迁移记录

- 日期：2026-12-15
- 依据：`docs/architecture/config-center-dynamic-refresh-plan.md` §4 批次 B1（P1，eda.*）
- 目标：把构造器注入的 `@Value` 迁移到 `@ConfigurationProperties` 规范路径，由 `ConfigurationPropertiesRebinder` 在 `EnvironmentChangeEvent` 时自动 rebind
- 原则：只迁移、不改变业务行为；线程池规模等结构性参数启动时确定，不随刷新变化

## 一、迁移范围（13 处）

| 配置键 | 原注入位置 | 默认值 |
|---|---|---|
| `eda.budget.max-steps-per-task` | EdaAgentRuntime / LlmEdaPlanner | 6 |
| `eda.budget.max-model-calls-per-task` | EdaAgentRuntime | 2 |
| `eda.budget.max-cost-units-per-task` | EdaAgentRuntime | 20 |
| `eda.budget.max-tasks-per-day` | EdaDailyBudget | 5000 |
| `eda.task.default-timeout-seconds` | EdaAgentRuntime | 60 |
| `eda.worker.threads` | EdaAgentRuntime / EdaWorker | 8 |
| `eda.worker.batch-size` | EdaWorker | 4 |
| `eda.tool.default-version` | EdaToolCatalog | 1.0 |
| `eda.tool.timeout-ms` | EdaToolCatalog | 8000 |
| `eda.tool.versions` | EdaToolCatalog | 空 |

不迁移：`HOSTNAME`（非 eda.* 前缀，非 EDA 配置）。

## 二、改动清单

| 文件 | 改动 |
|---|---|
| `eda/EdaProperties.java` | 新增 `@ConfigurationProperties(prefix="eda")`，嵌套 Budget/Task/Worker/Tool，默认值与原 `@Value` 一致 |
| `eda/EdaConfiguration.java` | 新增 `@Configuration` + `@EnableConfigurationProperties(EdaProperties.class)` |
| `eda/EdaAgentRuntime.java` | 构造器去掉 5 个 `@Value`，注入 `EdaProperties`；运行时读取预算/超时；线程池规模启动时读取一次 |
| `eda/EdaWorker.java` | 构造器去掉 `threads`/`batch-size`，注入 `EdaProperties`；并发数启动时读取；批量运行时读取 |
| `eda/EdaToolCatalog.java` | 构造器去掉 3 个 `@Value`，注入 `EdaProperties`；`spec()` 运行时解析版本覆盖与超时 |
| `eda/LlmEdaPlanner.java` | 构造器去掉 `maxSteps`，注入 `EdaProperties`；新增 `maxSteps()` 运行时计算并保留原 clamp |
| `eda/EdaDailyBudget.java` | 构造器去掉 `maxTasksPerDay`，注入 `EdaProperties`；新增 `maxTasksPerDay()` 运行时计算 |

## 三、行为保持

- 所有默认值与原 `@Value` 默认完全一致；
- 保留原 clamp：`threads>=1`、`batchSize>=1`、`timeoutMs>=500`、`maxSteps∈[1,8]`、`maxTasksPerDay>=1`；
- `EdaToolCatalog` 版本覆盖解析、风险分级、参数校验逻辑不变；
- 未新增任何功能点。

## 四、验证结果

| 项 | 结果 |
|---|---|
| 编译 | `mvn -o -q test-compile` EXIT=0 |
| 全量测试 | `mvn -o test` Tests run: 1733, Failures: 0, Errors: 0, Skipped: 2, BUILD SUCCESS |
| eda 残留注入 | 仅剩清单外 `eda.eval.*`/`eda.evolution.*`/`eda.retry.*`/`eda.worker.lease-seconds`（不在 B1 范围）与 `HOSTNAME`（约定不迁移） |

## 五、遗留

- 批次 B2（P2，多模态/OCR/RAG/推荐/推送等）与 B3（华为云凭据收敛）未执行。
