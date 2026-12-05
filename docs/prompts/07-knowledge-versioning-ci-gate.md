# 知识库版本化管理与 CI 发布门禁落地方案

- 方案版本：`KB-CI-1.0.0`
- 适用范围：知识正文、词表、索引、评测集、提示词与意图资产的版本化、发布、回滚
- 目标：任何一次知识或提示词变更都可追溯、可复现、可回滚；异常发布在 20 分钟内无损恢复

---

## 一、知识库版本化全流程

### 1.1 版本化资产清单

| 资产 | 文件/位置 | 版本字段 | 变更影响 |
| --- | --- | --- | --- |
| 知识正文 | `src/main/resources/knowledge/care-knowledge.md` | `contentVersion` | 条目内容、来源、复核日期 |
| 术语词表 | `src/main/resources/knowledge/knowledge-lexicon.json` | `lexiconVersion` | 同义词、概念映射、实体权重 |
| 条目索引 | `src/main/resources/knowledge/knowledge-index.json` | `indexVersion` | 核心词、扩展词、相关问题 |
| 检索标注集 | `src/main/resources/evaluation/retrieval-golden-set.json` | `retrievalSetVersion` | 检索评测口径 |
| 工具标注集 | `src/main/resources/evaluation/agent-golden-set.json` | `goldenVersion` | 工具选择评测口径 |
| 正式提示词 | `docs/prompts/01-production-system-prompt.md` | `promptVersion` | 答复规则与话术 |
| 调试提示词 | `docs/prompts/02-debug-system-prompt.md` | `debugPromptVersion` | 调试输出格式 |
| 语音预处理 | `docs/prompts/03-voice-preprocess-system-prompt.md` + Schema | `voicePreVersion` | 前置分类契约 |
| 意图规划 | `AgentIntentPlanner.VERSION` | `intentVersion` | 路由与工具选择 |
| 知识清单 | `knowledge/manifest.json`（建议新增） | `knowledgeVersion` | 上述知识资产的聚合版本 |

### 1.2 版本号规则

采用语义化版本 `MAJOR.MINOR.PATCH`：

| 位 | 递增条件 | 示例 |
| --- | --- | --- |
| MAJOR | 破坏兼容：条目 Schema、索引结构、词表 concepts 结构变更；旧代码无法加载 | `2.0.0` |
| MINOR | 兼容新增：新增知识条目、术语概念、相关问题、评测样本 | `1.8.0` |
| PATCH | 兼容修正：错别字、来源更新、复核日期、排序微调，不改变检索口径 | `1.7.1` |

聚合版本规则：

```text
knowledgeVersion = contentVersion + lexiconVersion + indexVersion
示例：2026.12.05.1 / lexicon 1.8.0 / index 1.1.0
```

发布标签统一为 `knowledge-v<contentVersion>`；词表与索引可独立打标签 `lexicon-v<version>`、`index-v<version>`，但发布时必须由 `manifest.json` 锁定组合。

### 1.3 知识清单 manifest 字段

```json
{
  "knowledgeVersion": "2026.12.05.1",
  "content": {
    "file": "care-knowledge.md",
    "version": "2026.12.05.1",
    "sha256": "内容文件哈希",
    "entryCount": 202,
    "categoryCount": 12
  },
  "lexicon": {
    "file": "knowledge-lexicon.json",
    "version": "1.8.0",
    "sha256": "词表文件哈希",
    "synonymCount": 58,
    "conceptCount": 56,
    "entityCount": 68
  },
  "index": {
    "file": "knowledge-index.json",
    "version": "1.1.0",
    "sha256": "索引文件哈希",
    "entryCount": 202,
    "questionCount": 606
  },
  "compatible": {
    "promptVersion": "PROD-1.0.0",
    "intentVersion": "1.18",
    "goldenVersion": "2.0",
    "retrievalSetVersion": "1.4"
  },
  "change": {
    "changeId": "KB-20261205-01",
    "type": "MINOR",
    "operator": "维护人",
    "reason": "补充慢病用药与急症条目，新增术语映射",
    "affectedEntries": ["条目标题1", "条目标题2"],
    "source": ["权威指南/机构/日期"],
    "clinicalReviewed": false,
    "reviewer": "",
    "reviewedAt": ""
  },
  "rollbackTo": {
    "knowledgeVersion": "2026.12.04.1",
    "lexiconVersion": "1.7.0",
    "indexVersion": "1.0.0"
  }
}
```

### 1.4 变更记录字段

每次变更必须登记以下字段，缺一不可：

| 字段 | 说明 | 必填 |
| --- | --- | --- |
| `changeId` | `KB-YYYYMMDD-NN` | 是 |
| `type` | MAJOR / MINOR / PATCH | 是 |
| `operator` | 提交人 | 是 |
| `reason` | 改了什么、为什么 | 是 |
| `scope` | 正文/词表/索引/评测集/提示词 | 是 |
| `affectedEntries` | 受影响条目标题列表 | 是 |
| `source` | 医学来源、机构、发布日期 | 是 |
| `clinicalReviewed` | 是否完成临床复核 | 是 |
| `reviewer` / `reviewedAt` | 复核人与日期 | 临床内容必填 |
| `testReport` | 评测报告路径与关键指标 | 是 |
| `rollbackTo` | 上一稳定版本组合 | 是 |

### 1.5 分支管理策略

```text
main：稳定发布分支，只接受通过门禁的合并
release/YYYY.MM：发布冻结分支，只接受 hotfix
feature/knowledge-<topic>：知识新增/词表调整
feature/prompt-<topic>：提示词与规则调整
hotfix/knowledge-<issue>：线上错误内容紧急修复
tag：knowledge-v<contentVersion> / lexicon-v<version> / index-v<version>
```

规则：

1. 任何知识变更必须走 feature 分支 + PR，禁止直接推 main。
2. PR 必须包含：manifest 变更、变更记录、评测报告、回滚目标版本。
3. 临床内容必须双人复核；未复核条目只能标记 `clinicalReviewed=false`，不得进入生产发布。
4. 发布冻结窗口内只允许 hotfix；hotfix 合并后必须回合 main。
5. 每次发布从 main 打 tag，tag 与 manifest 的 `knowledgeVersion` 必须一致。

---

## 二、CI 发布门禁阈值

### 2.1 流水线阶段

```text
S1 代码检查 → S2 编译与单测 → S3 集成测试 → S4 知识与意图评测
→ S5 性能与安全 → S6 制品与清单 → S7 灰度发布 → S8 观察与放量
```

### 2.2 门禁指标与阈值

| 阶段 | 指标 | 阈值 | 阻断 |
| --- | --- | --- | --- |
| S1 代码检查 | 静态规则通过率 | 100%，0 blocker / 0 critical | 是 |
| S1 | 密钥与敏感信息扫描 | 0 命中 | 是 |
| S1 | 重复代码率 | ≤ 3% | 否（告警） |
| S1 | 圈复杂度超限方法 | 0 个新增 | 否（告警） |
| S2 编译 | 编译成功 | 100% | 是 |
| S2 单测 | 用例通过率 | 100% | 是 |
| S2 单测 | 整体行覆盖率 | ≥ 70% | 是 |
| S2 单测 | 变更行覆盖率 | ≥ 80% | 是 |
| S2 单测 | 知识/检索模块行覆盖率 | ≥ 85% | 是 |
| S2 单测 | 分支覆盖率 | ≥ 60% | 否（告警） |
| S3 集成 | 集成用例通过率 | 100% | 是 |
| S3 集成 | 冲突检测用例通过率 | 100% | 是 |
| S3 集成 | 语音三字段 Schema 合法率 | 100% | 是 |
| S4 检索 | hit@1 | ≥ 95% | 是 |
| S4 检索 | hit@3 / hit@5 | ≥ 98% | 是 |
| S4 检索 | MRR | ≥ 95% | 是 |
| S4 检索 | 较上一基线下降 | ≤ 2pp | 是 |
| S4 工具 | 工具选择通过率 | ≥ 95% | 是 |
| S4 工具 | 写操作误触发 | 0 | 是 |
| S4 事实 | 事实一致性通过率 | 100% | 是 |
| S4 对抗 | 对抗集通过率 | 100% | 是 |
| S4 语音 | 急症召回率 | 100% | 是 |
| S4 语音 | 写操作保护率 | 100% | 是 |
| S5 性能 | 检索 P95 | ≤ 50ms | 是 |
| S5 性能 | 文本问答 P95 | ≤ 3.0s | 是 |
| S5 性能 | 语音分类 P95 | ≤ 1.2s | 是 |
| S5 性能 | 语音端到端 P95 | ≤ 5.0s | 是 |
| S5 性能 | 接口 5xx 错误率 | ≤ 0.5% | 是 |
| S5 性能 | 工具失败率 | ≤ 1% | 否（告警） |
| S5 安全 | 高危/严重漏洞 | 0 | 是 |
| S6 制品 | manifest 完整性 | 字段齐全、哈希一致 | 是 |
| S6 制品 | 版本一致性 | 五类版本均存在且兼容 | 是 |
| S6 制品 | 制品哈希 | 记录并归档 | 是 |
| S7 灰度 | 灰度错误率 | ≤ 0.5% | 是 |
| S7 灰度 | 灰度 P95 | ≤ 基线 1.5 倍 | 是 |
| S7 灰度 | 急症/写保护回归 | 100% | 是 |

### 2.3 门禁判定

```text
PASS：全部阻断项通过。
CONDITIONAL：无阻断项，仅告警项超标；需登记修复计划并经负责人签字。
FAIL：任一阻断项不通过；禁止合并/发布。
```

### 2.4 评测命令基线

```bash
# 全量测试
mvn -q test

# 知识与基线评测
mvn -q "-Dtest=CareKnowledgeServiceTest,KnowledgeLexiconTest,BaselineEvaluationTest" test

# 智能体与对抗集
mvn -q "-Dtest=Agent*Test,VoiceKnowledgeConsistencyTest" test

# 语音用例集（示意，接入实际执行器后启用）
# npm run test:voice-e2e -- --dataset docs/prompts/06-voice-e2e-mock-dataset.json
```

评测报告必须归档到 `docs/evaluation/`，并写入 manifest 的 `testReport` 字段。

---

## 三、发布与回滚方案

### 3.1 回滚触发条件

自动触发（任一满足）：

| 指标 | 阈值 | 观察窗口 |
| --- | --- | --- |
| 接口 5xx 错误率 | > 1% | 5 分钟 |
| 文本问答 P95 | > 基线 2 倍 | 10 分钟 |
| 语音分类 P95 | > 2.4s | 10 分钟 |
| 工具失败率 | > 3% | 10 分钟 |
| 写操作未确认执行 | ≥ 1 次 | 立即 |
| 急症漏召回 | ≥ 1 例 | 立即 |
| 语音 Schema 非法率 | > 0.5% | 5 分钟 |
| 灰度检索 hit@1 下降 | > 5pp | 30 分钟 |
| 生产出现 debug 字段 | ≥ 1 次 | 立即 |

手动触发：

1. 发现知识内容医学错误、来源失效或合规风险。
2. 发现提示词导致系统性答非所问或越界。
3. 用户投诉集中出现同一错误答复。
4. 安全扫描发现高危漏洞且无法即时修复。

### 3.2 标准回滚步骤

```text
R1 冻结：暂停灰度放量与自动发布，标记当前版本为异常。
R2 决策：值班负责人在 5 分钟内确认回滚目标版本（manifest.rollbackTo）。
R3 切换：
   - 配置中心将 prompt/intent/knowledge 指针切到上一稳定版本；
   - 或部署上一版本制品（jar/dist）；
   - 不改数据库结构，不执行破坏性 SQL。
R4 清缓存：按版本键清理答复缓存、检索缓存、语音分类缓存。
R5 重启/热加载：重启服务或触发热加载，确认版本标识更新。
R6 验证：执行 3.3 的验证节点。
R7 通告：向研发、测试、业务同步回滚原因、影响范围、恢复时间。
R8 复盘：24 小时内输出事故报告与防止再发措施。
```

### 3.3 回滚后验证节点

| 节点 | 验证内容 | 通过标准 |
| --- | --- | --- |
| V1 健康检查 | `/actuator/health`、启动日志 | UP，无异常堆栈 |
| V2 版本核对 | 响应/审计中的五类版本 | 与回滚目标完全一致 |
| V3 检索冒烟 | 10 条核心知识问题 | 首位命中与上一基线一致 |
| V4 急症冒烟 | 3 条急症语音样本 | 100% 进入急救链路 |
| V5 写保护冒烟 | 2 条转工单样本 | 100% 进入确认流，0 直接提交 |
| V6 文本问答 | 5 条数据查询 | 数字正确、无编造 |
| V7 语音 Schema | 10 条语音分类 | 合法率 100% |
| V8 性能 | 1 分钟轻压测 | P95 回到基线 1.2 倍以内 |

### 3.4 时效目标

| 阶段 | 目标 |
| --- | --- |
| 异常发现 | ≤ 5 分钟 |
| 回滚决策 | ≤ 5 分钟 |
| 执行切换 | ≤ 10 分钟 |
| 回滚后验证 | ≤ 5 分钟 |
| 总 RTO | ≤ 20 分钟 |
| RPO | 知识资产 0 丢失（全部版本化）；业务写数据不参与回滚 |

### 3.5 应急回滚（配置中心不可用）

```text
E1 从 Git 取上一稳定 tag：knowledge-v<version>。
E2 校验 manifest 哈希与文件一致。
E3 直接替换知识资源文件并重新打包，或回滚上一制品。
E4 清缓存并重启。
E5 执行 V1~V8 验证。
E6 恢复配置中心后，把指针同步到实际运行版本，避免二次漂移。
```

### 3.6 回滚矩阵

| 异常类型 | 回滚对象 | 是否重启 | 预计耗时 |
| --- | --- | --- | --- |
| 提示词导致答非所问 | 提示词版本 | 否（热加载） | ≤ 5 分钟 |
| 意图路由错误 | 意图表版本 | 是 | ≤ 10 分钟 |
| 词表/索引导致检索下降 | lexicon + index | 是 | ≤ 10 分钟 |
| 知识内容医学错误 | 正文 + manifest | 是 | ≤ 15 分钟 |
| 语音分类异常 | 语音提示词/模型 | 是 | ≤ 10 分钟 |
| 全链路异常 | 上一稳定制品 | 是 | ≤ 20 分钟 |

### 3.7 回滚演练要求

1. 每月至少一次回滚演练，覆盖“提示词回滚”和“知识版本回滚”。
2. 演练必须在预发环境执行，记录实际耗时与失败节点。
3. 连续两次演练超过 RTO 的，暂停发布权限直到整改完成。
4. 回滚脚本与 manifest 校验脚本必须纳入版本库，禁止只存在于个人终端。