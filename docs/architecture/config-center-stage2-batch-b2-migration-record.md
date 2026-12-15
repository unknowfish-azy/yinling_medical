# 阶段 2 批次 B2 构造器迁移记录

- 执行日期：2026-12-15
- 分支：`poc/config-center`
- 依据：`docs/architecture/config-center-dynamic-refresh-plan.md` §3.2 批次 B（P2 构造器注入）
- 目标：把 P2 构造器注入的 `@Value` 参数迁移到 `@ConfigurationProperties`，使配置中心推送后无需重启即可生效

## 1. 迁移范围（11 个文件，22 处构造器参数）

| 文件 | 处数 | 配置前缀 |
|---|---|---|
| `agent/AgentPersona.java` | 5 | `care.agent.persona.*` |
| `service/multimodal/MediaAssetValidator.java` | 3 | `care.multimodal.max-*-bytes` |
| `service/multimodal/FfmpegTool.java` | 3 | `care.multimodal.ffmpeg/ffprobe/process-timeout` |
| `service/multimodal/MediaTextChunker.java` | 2 | `care.multimodal.chunk-*` |
| `service/multimodal/VideoMediaExtractor.java` | 2 | `care.multimodal.video-*` |
| `service/multimodal/AudioMediaExtractor.java` | 1 | `care.multimodal.max-audio-minutes` |
| `service/ocr/OcrRecognitionService.java` | 2 | `care.ocr.confidence.*` |
| `service/rag/RagRetrievalValidator.java` | 2 | `care.rag.agentic.llm-validate`、`care.knowledge.semantic-min` |
| `service/rag/RagQueryPlanner.java` | 1 | `care.rag.agentic.llm-plan` |
| `agent/AgentReasoningVerifier.java` | 1 | `care.agent.reasoning.verify-enabled` |
| `config/CorsConfig.java` | 1 | `app.cors.allowed-origins` |

未纳入（P3，方案 §3.2 标注路径类不迁移）：`StorageCleanupService`、`AgentMemoryStore`。

## 2. 新增配置属性类

统一采用项目既有模式：`@Data` + `@ConfigurationProperties`，通过 `@EnableConfigurationProperties` 显式注册。

| 配置类 | 前缀 | 归属包 |
|---|---|---|
| `MultimodalProperties` | `care.multimodal` | `service.multimodal` |
| `OcrProperties` | `care.ocr` | `service.ocr` |
| `AgentPersonaProperties` | `care.agent.persona` | `agent` |
| `AgentReasoningProperties` | `care.agent.reasoning` | `agent` |
| `RagAgenticProperties` | `care.rag.agentic` | `service.rag` |
| `KnowledgeProperties` | `care.knowledge` | `service.knowledge` |
| `CorsProperties` | `app.cors` | `config` |

统一启用：`config/ConfigCenterPropertiesConfiguration.java`。

## 3. 迁移方式

- 主构造器改为注入对应 `*Properties`，运行期读取（不再把值固化为 `final` 字段），保证配置刷新可见。
- 保留原参数签名作为**包私有测试构造器**（去掉 `@Value`，内部委托主构造器并构建等价配置），沿用项目既有惯例（`RagQueryPlanner`、`RagRetrievalValidator`、`AgentReasoningVerifier` 原本就有包私有测试构造器）。因此全部既有单元测试调用点**零改动**。
- 保留既有回退与边界语义：如 `MediaTextChunker` 窗口≤0 回退 400、`FfmpegTool` 超时≥5 秒、`OcrRecognitionService` 阈值 `clamp` 与 `auto ≥ review`、`AudioMediaExtractor` 分钟≤0 回退 30、`VideoMediaExtractor` 参数≤0 回退默认值。
- 配置默认值与原 `@Value` 默认值逐一对齐（见各 `*Properties` 字段初始值）。
- 不属于本批次的字段注入（如 `RagQueryPlanner`/`RagRetrievalValidator` 的 `care.rag.agentic.enabled`、`care.rag.query-intent.*`、`care.rag.refusal.*`）保持不变，仍走批次 A 的字段热更路径。

## 4. 验证结果

| 项目 | 命令 | 结果 |
|---|---|---|
| 主代码编译 | `mvn -o -q compile` | EXIT=0 |
| 测试编译 | `mvn -o -q test-compile` | EXIT=0 |
| 全量回归 | `mvn -o test` | Tests run: 1737, Failures: 0, Errors: 0, Skipped: 2, BUILD SUCCESS |

## 5. 业务逻辑完整性说明

- 未新增功能、未改变任何对外行为与接口契约。
- 配置默认值、解析规则、回退与夹取逻辑与原实现逐条一致，仅把「构造器一次读取」改为「运行期读取」。
- 保留的测试构造器仅用于单元测试注入具体参数，不参与生产装配。

## 6. 后续

- 批次 B3（华为云凭据收敛，仅收敛不热更）待执行。
- 迁移后台账与方案文档状态由阶段 2 汇总文档统一更新。
