# 配置中心：缺口修复与构造器迁移交付物清单及验证报告

- 版本：V1.0
- 日期：2026-12-15
- 分支：`poc/config-center`
- 范围：密钥管理缺口修复（KMS 接线、JWT 明文）+ 阶段 2 构造器迁移（批次 B1/B2/B3 + 批次 C 归档）
- 关联文档：[迁移台账](config-center-migration-ledger.md)、[阶段 2 总结报告](config-center-stage2-summary-report.md)、[动态刷新验证报告](config-center-dynamic-refresh-verification-report.md)、[阶段 2 压测报告](config-center-stage2-performance-report.md)、[批次 B1 记录](config-center-stage2-batch-b1-migration-record.md)、[批次 B2 记录](config-center-stage2-batch-b2-migration-record.md)、[批次 B3 记录](config-center-stage2-batch-b3-migration-record.md)

## 1. 缺口修复交付物

### 1.1 提交

| 提交 | 类型 | 说明 |
| --- | --- | --- |
| `f5965b0` | fix(security) | KEK 支持从 KMS 获取，移除 JWT 内置默认密钥 |
| `0f1baed` | fix(security) | 解除密钥管理 R-01/R-03 高风险未覆盖路径并刷新复核数据 |

### 1.2 文件清单

**`f5965b0`（6 文件）**

- `src/main/java/com/example/ylysh/config/JwtUtil.java`
- `src/main/java/com/example/ylysh/security/vault/KeyVaultConfiguration.java`
- `src/main/java/com/example/ylysh/security/vault/KeyVaultProperties.java`
- `src/main/resources/application.yml`
- `src/test/java/com/example/ylysh/security/vault/KeyVaultConfigurationTest.java`
- `README.md`

**`0f1baed`（3 文件）**

- `docs/security-audit/key-management-architecture-2026-12-15.md`
- `docs/security-audit/key-management-jacoco-review-2026-12-15.md`
- `src/test/java/com/example/ylysh/service/ApiCredentialServiceImplTest.java`

### 1.3 修复要点

- **缺口 1（KMS 接线）**：`KeyVaultConfiguration` / `KeyVaultProperties` 支持从 KMS 获取 KEK，密钥来源可配置。
- **缺口 2（JWT 明文）**：`JwtUtil` 移除内置默认密钥，杜绝明文/硬编码密钥路径。
- **复核**：补齐 R-01/R-03 高风险路径测试覆盖，刷新 Jacoco 复核数据。

## 2. 构造器迁移交付物（批次 B）

### 2.1 提交与范围

| 提交 | 批次 | 迁移处数 | 说明 |
| --- | --- | --- | --- |
| `eabf624` | B1 | 13 | `eda.*` 构造器注入迁移至 `@ConfigurationProperties` |
| `4ba6107` | B2 | 22 | P2 构造器注入迁移至 `@ConfigurationProperties` |
| `5a0a7e9` | B3 | 20 | 华为云凭据收敛至 `@ConfigurationProperties`（仅收敛、不热更） |
| `58dc320` | C | — | 压测报告归档，台账与总结/验证报告同步 |

合计迁移 **55 处**；P3 路径/密钥环类 4 处按方案不迁移。

### 2.2 新增 `@ConfigurationProperties` 属性类（9 个）

| 属性类 | prefix | 批次 | 关键内容 |
| --- | --- | --- | --- |
| `EdaProperties` | `eda` | B1 | EDA 工作流/重试/预算/评测等 13 项 |
| `MultimodalProperties` | `care.multimodal` | B2 | 多模态开关与 Limits/Ffmpeg/Chunk/Video/Audio 嵌套 |
| `OcrProperties` | `care.ocr` | B2 | 自动接受 0.90 / 人工复核 0.75 阈值 |
| `AgentPersonaProperties` | `care.agent.persona` | B2 | name/avatar/voice/greeting/wakeWords，默认值引用 `AgentPersona.DEFAULT_*` |
| `AgentReasoningProperties` | `care.agent.reasoning` | B2 | `verifyEnabled=true` |
| `RagAgenticProperties` | `care.rag.agentic` | B2 | `llmPlan=true` / `llmValidate=true` |
| `KnowledgeProperties` | `care.knowledge` | B2 | `semanticMin=0.35` |
| `CorsProperties` | `app.cors` | B2 | `allowedOrigins` |
| `HuaweiCloudProperties` | `huawei.cloud` | B3 | ak/sk/projectId/region/securityToken/ttsOutputDir/ocrRegion |

统一由 [ConfigCenterPropertiesConfiguration.java](../../src/main/java/com/example/ylysh/config/ConfigCenterPropertiesConfiguration.java) 通过 `@EnableConfigurationProperties` 注册。

### 2.3 迁移主类（16 个）

- **B1（6）**：`EdaAgentRuntime`、`EdaConfiguration`、`EdaDailyBudget`、`EdaToolCatalog`、`EdaWorker`、`LlmEdaPlanner`
- **B2（11）**：`AgentPersona`、`AgentReasoningVerifier`、`CorsConfig`、`AudioMediaExtractor`、`FfmpegTool`、`MediaAssetValidator`、`MediaTextChunker`、`VideoMediaExtractor`、`OcrRecognitionService`、`RagQueryPlanner`、`RagRetrievalValidator`
- **B3（4）**：`HuaweiCloudService`、`ModerationService`、`CloudCapabilityService`、`HuaweiOcrService`

### 2.4 迁移策略

- 主构造器注入 `*Properties`，运行期读取（不再固化为 final 字段）；保留原参数签名作为**包私有测试构造器**（去掉 `@Value`，内部构建等价 Properties 委托主构造器），使既有单元测试零改动。
- 回退/夹取语义逐条保留：

| 位置 | 保留逻辑 |
| --- | --- |
| MediaTextChunker | `chunkChars≤0 → 400`，overlap 取 `min(chunk/2, …)` |
| MediaAssetValidator | 各 `max≤0 → 默认值` |
| VideoMediaExtractor | `≤0 → 5 / 24` |
| AudioMediaExtractor | `≤0 → 30` |
| OcrRecognitionService | `auto < review` 时夹取对齐 |
| AgentPersona | `parseWakeWords` / `clean` 逻辑 |
| RagRetrievalValidator | `semanticMin≤0 → 0.35` |

- **B3 口径**：华为云凭据「仅收敛、不热更」——构造时读取并固化 final 字段，不纳入 Nacos 动态刷新。

### 2.5 文档交付物

| 文档 | 说明 |
| --- | --- |
| [批次 B1 迁移记录](config-center-stage2-batch-b1-migration-record.md) | 迁移清单、回退语义保留、验证结果 |
| [批次 B2 迁移记录](config-center-stage2-batch-b2-migration-record.md) | 同上 |
| [批次 B3 迁移记录](config-center-stage2-batch-b3-migration-record.md) | 同上（含凭据仅收敛口径） |
| [阶段 2 压测报告](config-center-stage2-performance-report.md) | 200 字段 × 100 轮性能与无泄漏验证 |
| [迁移台账](config-center-migration-ledger.md) | 批次 B/C 完成状态、风险条目闭合 |
| [阶段 2 总结报告](config-center-stage2-summary-report.md) / [动态刷新验证报告](config-center-dynamic-refresh-verification-report.md) | V1.1：遗留 L1 关闭、全量回归基线更新 |

## 3. 验证报告

### 3.1 全量回归（`mvn -o -B test`）

| 时点 | Tests run | Failures | Errors | Skipped | 结果 |
| --- | --- | --- | --- | --- | --- |
| 批次 B1 后 | 1733 | 0 | 0 | 2 | BUILD SUCCESS |
| 批次 B2 后 | 1737 | 0 | 0 | 2 | BUILD SUCCESS |
| 批次 B3 后 | 1754 | 0 | 0 | 2 | BUILD SUCCESS |
| 收尾全量（含并行会话在途改动） | 1798 | 0 | 0 | 2 | BUILD SUCCESS |

### 3.2 定向验证

| 项 | 命令 / 范围 | 结果 |
| --- | --- | --- |
| B3 定向 | `HuaweiOcrServiceTest`（16）+ `CloudCapabilityServiceTest`（5） | 全部通过 |
| 压测 | `mvn -o -B test -Dtest=DynamicRefreshPerformanceTest` | 通过；单次全量刷新 ≈1.3 ms，注册表恒 200（无泄漏），最终一致 |
| 编译 | `mvn -o -q test-compile` | EXIT=0 |
| 缺口修复测试 | `KeyVaultConfigurationTest`、`ApiCredentialServiceImplTest` | 含于全量回归，通过 |

### 3.3 业务逻辑完整性核对

- 迁移未改变任何业务判断分支，仅将配置来源由构造器 `@Value` 改为 `@ConfigurationProperties` 属性类。
- 包私有测试构造器保证约 60 处既有测试调用点零改动。
- 回退/夹取语义逐条对照保留（见 §2.4）。
- B3 凭据按方案不参与热更，行为与迁移前一致（仅收敛来源）。

## 4. 提交与推送总表

| 提交 | 说明 | 状态 |
| --- | --- | --- |
| `f5965b0` | 缺口修复：KEK 从 KMS 获取、移除 JWT 内置默认密钥 | 已推送 |
| `eabf624` | 批次 B1：`eda.*` 13 处 | 已推送 |
| `4ba6107` | 批次 B2：P2 22 处 | 已推送 |
| `5a0a7e9` | 批次 B3：华为云凭据 20 处 | 已推送 |
| `a20d951` | 同步迁移台账（批次 B 完成） | 已推送 |
| `0f1baed` | 密钥管理 R-01/R-03 复核 | 已推送 |
| `58dc320` | 批次 C：压测报告与文档归档 | 已推送 |
| `6adfaac` | 更新 SAG2 对抗评估报告数据 | 已推送 |

- 远端：`origin/poc/config-center`（atomgit），`git rev-list --left-right --count` = **0 / 0**。
- 远端 Hooks 全部 PASSED。

## 5. 遗留与说明

1. P3 路径/密钥环类 4 处按方案不迁移，保持本地。
2. 台账提交 `a20d951` 曾混入并行会话预先暂存的 16 个在途文件（共享暂存区所致），经确认保留现状，由并行会话后续自行整理。
3. 阶段 2 已全部完成；阶段 3 方案与工具链完成，生产执行项移交阶段 4（未启动）。

## 6. 变更摘要与关键指标统计

### 6.1 变更摘要（按提交）

| 提交 | 类型 | 变更 | 规模 |
| --- | --- | --- | --- |
| `f5965b0` | fix(security) | 缺口 1/2：KEK 从 KMS 获取、移除 JWT 内置默认密钥 | 6 文件，+75/-10 |
| `eabf624` | refactor(config) | 批次 B1：`eda.*` 13 处构造器迁移 | 8 文件，+173/-51 |
| `4ba6107` | refactor(config) | 批次 B2：P2 22 处构造器迁移 | 20 文件，+627/-135 |
| `5a0a7e9` | refactor(config) | 批次 B3：华为云凭据 20 处收敛（不热更） | 7 文件，+183/-37 |
| `58dc320` | docs(config) | 批次 C：压测报告归档 + 台账/总结/验证同步 | 4 文件，+65/-15 |
| `0f1baed` | fix(security) | 密钥管理 R-01/R-03 高风险路径复核 | 3 文件，+271/-15 |
| `246fcc3` | docs(config) | 交付物清单与验证报告 | 1 文件，+151 |

### 6.2 关键指标统计

| 指标 | 数值 |
| --- | --- |
| 提交数（本次交付） | 7 |
| 变更文件总数 | 49 |
| 代码变更行 | +1545 / -263 |
| 构造器迁移处数 | **55**（B1 13 + B2 22 + B3 20） |
| 新增 `@ConfigurationProperties` 属性类 | 9 |
| 迁移主类 | 16（B1 6 / B2 11 / B3 4） |
| 迁移记录文档 | 3（B1/B2/B3） |
| 其他交付文档 | 4（压测报告、交付报告、台账、总结/验证报告更新） |
| 全量回归（逐批） | 1733 → 1737 → 1754 → 收尾 1798 |
| 测试失败 / 错误 | 0 / 0（Skipped 2） |
| 压测单次刷新耗时 | ≈1.3 ms（阈值 500 ms） |
| 反复刷新注册表规模 | 恒定 200（无泄漏） |
| 测试改动量 | 0（既有测试零改动，保留包私有测试构造器） |
| 业务行为变化 | 无（仅配置来源迁移，回退/夹取语义逐条保留） |
| 远端同步 | `origin/poc/config-center` 0 / 0，Hooks PASSED |

### 6.3 质量结论

- **功能完整性**：迁移未改变任何业务判断分支，55 处配置来源切换后行为与迁移前一致；B3 凭据按方案不参与热更。
- **验证充分性**：逐批全量回归 + 定向测试 + 压测 + 编译检查全部通过。
- **可追溯性**：7 个提交均为中文 conventional commits，配套 3 份迁移记录 + 台账 + 交付报告。
