# SAG2 模块变更摘要（2026-12-13）

> 适用版本：`fix/face-lip-sync` 分支后续迭代
> 模块路径：`src/main/java/com/example/ylysh/service/rag/sag2/`
> 变更性质：新增检索通道（默认关闭），不改动既有向量通道的默认行为

---

## 0. 变更概览

| 项 | 内容 |
| --- | --- |
| 变更主题 | 新增 SAG2（Embedding-Free 多跳 BM25 检索）通道，并修复配置前缀与索引路径问题 |
| 变更批次 | A：P0 本地 BM25 索引与检索（已提交 `99606b7`）<br>B：P1 多跳闭环、JEV 判定、排序与自适应、通道接线、前缀/路径修复（工作区，未提交） |
| 代码范围 | 新增 7 个主类 + 9 个测试类 + 1 个评测用例；修改 4 个 SAG2 主类、`RagAnswerService`、`KnowledgeRagController`、`RagQueryPlanner`、`application.yml` |
| 删除内容 | 无（未删除任何类、接口或配置项） |
| 默认状态 | `care.sag2.enabled=false`、`care.sag2.channel=vector`，线上行为与变更前一致 |
| 依赖变更 | 新增 `org.xerial:sqlite-jdbc:3.46.1.0`（本地文件库，无外部服务） |
| 验证结论 | 全量 `mvn test`：1409 用例，0 失败，0 错误，2 跳过；SAG2 专项 55 例 + 评测 1 例全通过 |

---

## 1. 功能点、文件范围与影响边界

### 1.1 功能点

| 编号 | 功能 | 说明 |
| --- | --- | --- |
| F1 | 本地 BM25 索引 | 将知识库父块 / 子块写入本地 SQLite（FTS5），无需 Embedding 服务 |
| F2 | 三层混合召回 | trigram BM25 主召回 + bigram 补召回 + 单字兜底，解决中文两字词与换序表述 |
| F3 | 多跳检索 | 首轮召回 → JEV 判定证据是否足够 → 关键词扩展 → 次轮召回，受 `max-rounds` 与覆盖率阈值约束 |
| F4 | 证据可信度判定（JEV） | 批量让轻量模型判定「每条证据是否支持子问题」，不可用时自动降级为 BM25 单一排序 |
| F5 | 混合排序 | BM25 归一化分 + JEV 置信度 + 词法覆盖 + 轮次衰减加权 |
| F6 | 自适应配额 | 按索引段落规模（small / medium / large）自动选择 `top-n` 与 `max-rounds` |
| F7 | 事实一致性校验 | 对 SAG2 通道答案做数字/引用核对，输出 `FactReport` |
| F8 | 通道切换与灰度 | 请求级 `channel` 参数 + 全局开关，可取 `vector` / `sag2` / `auto` |
| F9 | 索引状态可观测 | 知识库 RAG 状态接口暴露 SAG2 开关、通道、索引路径、索引规模 |

### 1.2 文件范围

**新增（主代码）**

| 文件 | 职责 |
| --- | --- |
| `Sag2Retrieval.java` | 多跳检索编排，产出 `Sag2SearchResult` |
| `Sag2JevJudge.java` | 证据充分性批量判定，失败降级 |
| `Sag2Ranker.java` | 混合打分与截断 |
| `Sag2AdaptiveTuner.java` | 按索引规模分档给出配额 |
| `Sag2FactChecker.java` | 答案事实一致性核对 |
| `Sag2LexicalQuery.java` | 文本归一化、n-gram 切分、FTS 匹配表达式生成 |
| `Sag2Paths.java` | 索引库路径解析（跨平台 + 兜底） |

**新增（测试与评测）**

`Sag2AdaptiveTunerTest`、`Sag2ChannelTest`、`Sag2FactCheckerTest`、`Sag2JevJudgeTest`、`Sag2RankerTest`、`Sag2RetrievalTest`、`Sag2PathsTest`、`Sag2PropertiesTest`、`evaluation/Sag2BaselineEvaluationTest`，以及评测产物 `docs/evaluation/sag2-baseline-report.{md,json}`。

**修改**

| 文件 | 变更 |
| --- | --- |
| `Sag2IndexStore.java` | 三层召回、`meta` 键值表、`source_type` 字段、`searchSegments` / `countByDocPath` / `chunkIdsByDocPath` |
| `Sag2IndexBuilder.java` | 索引路径改用解析结果；增量 upsert 与按文档删除保持一致 |
| `Sag2Properties.java` | 前缀常量、`jev` / `rank` / `adaptive` 配置、`resolveIndexPath()` 缓存解析 |
| `Sag2Searcher.java` | 走统一路径解析，异常降级为空结果 |
| `RagAnswerService.java` | 新增 13 参构造器、`answer(..., channel)`、`useSag2`、`searchLoopSag2`、SAG2 证据映射与事实核对分支 |
| `KnowledgeRagController.java` | 请求体支持 `channel` 并做合法性校验；状态接口返回 SAG2 概况 |
| `RagQueryPlanner.java` | `normalize` 提升为 `public static`，供 SAG2 复用同一归一化口径 |
| `application.yml` | SAG2 配置段从 `care.agent` 迁到 `care.sag2`，`index-path` 去掉 `${user.dir}` |

### 1.3 影响边界

- **不影响**：老人端用药提醒、紧急呼救、语音问答等业务接口的出入参与页面行为；向量通道代码路径未改动（默认 `channel=vector`）。
- **影响**：知识库问答在显式传 `channel=sag2` 或配置 `auto` + `enabled=true` 时改走 SAG2；该模式下多跳会增加一次轻量模型调用（可降级）。
- **隔离性**：`Sag2Searcher` / `Sag2Retrieval` 仅在 `RagAnswerService` 内被引用，模块异常不影响启动（索引构建在 `ApplicationReadyEvent` 后异步执行，失败只告警）。

---

## 2. 核心逻辑说明

### 2.1 接口定义

```java
// 检索入口
public Sag2SearchResult retrieve(String question, RagQueryPlanner.Plan plan)

// 证据判定（批量）
public JudgeResult judge(String question, List<Sag2IndexStore.Sag2Hit> hits)

// 混合打分
public Scored score(Sag2IndexStore.Sag2Hit hit, int round, double batchMaxBm25, ...)

// 自适应配额
public Sag2Tuning tune(int chunkCount)

// 事实核对
public FactReport report(String question, List<Sag2Retrieval.Sag2Evidence> evidences, ...)

// 答题入口（新增通道参数，旧 3 参重载保留）
public RagAnswer answer(String question, Long elderId, Long userId, String channel)
```

### 2.2 数据结构

| 结构 | 字段 | 用途 |
| --- | --- | --- |
| `Sag2IndexStore.Sag2Hit` | `chunkId / title / content / sourceId / sourceType / score …` | 单条检索命中 |
| `Sag2Retrieval.Sag2Evidence` | `hit / score / round / confidence` | 带轮次与置信度的证据 |
| `Sag2Retrieval.Sag2SearchResult` | `evidences / expandedKeywords / rounds / jevDegraded / latencyMs / chunkCount / scale / topN / maxRounds` | 一次多跳检索的完整快照，供埋点与调试 |
| `Sag2JevJudge.Verdict` | `evidence / confidence / keywords / reason` | 单条证据判定 |
| `Sag2JevJudge.JudgeResult` | `verdicts / degraded` | 批量判定结果与降级标记 |
| `Sag2Ranker.Scored` | `hit / round / score / bm25Score / …` | 排序明细 |
| `Sag2AdaptiveTuner.Sag2Tuning` | `topN / maxRounds / scale` | 分档配额 |
| `Sag2FactChecker.FactReport` | `grounded / numberGrounded / groundedRate / checked / issues …` | 事实核对结论 |

### 2.3 索引侧逻辑（修改）

1. **建库**：`Sag2IndexBuilder` 遍历 `CareKnowledgeService.library()` 与 `childChunks()`，父块、子块一并入库，文本口径与向量通道一致（标题 + 正文）。
2. **幂等写入**：`chunk_id` 主键 + `ON CONFLICT` 递增 `version`；FTS 表无唯一约束，先按 `chunk_id` 删除再插入，避免重复命中。
3. **三层召回**：`search()` 走 trigram BM25 主召回；`searchSegments()` 供多跳按「原问 + 扩展词」分段召回，补充 bigram 子串命中与单字兜底，三者量纲不同各自归一化后合流。
4. **增量维护**：`removeByDocPath` / `countByDocPath` / `chunkIdsByDocPath` 支持知识文档变更时的定点更新；`meta` 表保存建库版本与时间戳，供 `ensureIndexed` 判定。

### 2.4 检索侧逻辑（新增）

1. `Sag2AdaptiveTuner.tune(count())` 先按索引规模给出 `topN` / `maxRounds`。
2. 首轮 `searchSegments(原问 + 规划词)` 召回，`Sag2JevJudge` 批量判定证据是否足够；模型不可用或超时 → `degraded=true`，直接跳过扩展。
3. 覆盖不足且未达轮次上限时，用判定返回的关键词做次轮召回，新旧证据按 `chunkId` 去重合并。
4. `Sag2Ranker` 对全量候选打分：`bm25 归一化分 × 权重 + JEV 置信度 × 权重 + 词法覆盖 × 权重`，按轮次乘以 `round-decay`，取 `top-k`。
5. 输出 `Sag2SearchResult`，`RagAnswerService` 用 `sourceId` 映射回 `KnowledgeChunk`，命中字段与向量通道同构并附加 `sag2=true`。

### 2.5 答题链路变更（修改）

```
answer(q, elderId, userId)                        // 旧入口，行为不变
└─ answer(q, elderId, userId, null)               // 通道取配置默认
   ├─ useSag2(channel): sag2→true / auto→enabled / 其他→false
   ├─ true  → searchLoopSag2 → Sag2Retrieval → 证据映射 → RagRetrievalValidator
   └─ false → searchLoop（原向量 + 图谱链路，未改动）
   ├─ 生成答案 → （走 SAG2 时）Sag2FactChecker 补充核对 → 既有 verifier
   └─ 追踪记录 SearchOutcome 增加 sag2 快照字段
```

### 2.6 配置与路径修复（修改）

- **前缀错位**：`Sag2Properties` 原为 `care.sag2`，YAML 却写在 `care.agent.sag2`，导致整段配置不生效。现统一由 `Sag2Properties.PREFIX` 常量提供前缀，YAML 迁至 `care.sag2`，并新增用 Spring `Binder` 绑定真实 YAML 的回归用例。
- **默认路径**：原默认值 `${user.dir}/src/main/resources/sag2/sag2.db` 是 Java 字面量，占位符不会被解析。现默认 `data/sag2/sag2.db`，由 `Sag2Paths` 统一解析为绝对路径；相对路径按工作目录展开，绝对路径原样使用，非法路径回落默认，目录不可写回退 `<java.io.tmpdir>/ylysh-sag2/sag2.db`。

### 2.7 删除逻辑

无。

---

## 3. 兼容性说明

| 维度 | 结论 | 说明 |
| --- | --- | --- |
| 对外接口 | 兼容 | 原 `answer(question, elderId, userId)` 保留；新增 4 参重载，`channel` 缺省按配置。非法值返回 `Result.fail("channel 仅支持 auto / sag2 / vector")` |
| 构造器 | 兼容 | 原 11 参构造器保留并委托给 13 参（SAG2 依赖传 `null`），既有测试与手写装配无需改动 |
| 默认行为 | 兼容 | 默认 `channel=vector`、`enabled=false`，不触发 SAG2 任何代码路径 |
| 配置 | **需注意** | 前缀由 `care.agent.sag2` 迁移到 `care.sag2`。若已有环境按旧路径写过配置，需同步迁移；环境变量名 `CARE_SAG2_*` 未变 |
| 索引数据 | 不向后兼容 | 旧索引库 schema 已扩展（`meta` 表、`source_type`）。升级后建议删除旧库自动重建；库为派生产物，重建不影响知识主数据 |
| 运行时依赖 | 新增 | `sqlite-jdbc 3.46.1.0`，纯本地文件，无需额外中间件；需保证工作目录（或 `index-path`）可写 |
| 上游（知识库） | 无影响 | 只读 `CareKnowledgeService`，不改数据结构与接口 |
| 下游（前端） | 无影响 | 响应结构只增不改（如 `sag2` 标记字段），老前端忽略即可 |
| 部署环境 | 需确认 | 多实例部署时各实例各自持有索引文件；如需共享，请把 `index-path` 指向同一持久卷（SQLite WAL 支持多读单写） |

---

## 4. 测试验证范围

### 4.1 模块用例

| 测试类 | 用例数 | 覆盖场景 |
| --- | ---: | --- |
| `Sag2IndexStoreTest` | 5 | 建表、upsert 幂等、按文档删除、计数、BM25 命中 |
| `Sag2IndexBuilderTest` | 5 | 全量建库、子块入索引、增量更新、`ensureIndexed` 幂等 |
| `Sag2PathsTest` | 7 | 空白/null、相对、绝对、非法字符、目录不可写回退、生产入口 |
| `Sag2PropertiesTest` | 6 | 真实 YAML 绑定、前缀守卫、默认路径无占位符、缓存失效 |
| `Sag2JevJudgeTest` | 9 | 正常判定、JSON 解析容错、超时/异常降级、空证据 |
| `Sag2RankerTest` | 5 | 权重叠加、轮次衰减、BM25 归一化边界 |
| `Sag2AdaptiveTunerTest` | 5 | small/medium/large 分档与边界值 |
| `Sag2RetrievalTest` | 4 | 单跳、多跳扩展、覆盖率提前结束、降级路径 |
| `Sag2FactCheckerTest` | 5 | 数字一致、缺失、错配、空证据 |
| `Sag2ChannelTest` | 4 | `vector` / `sag2` / `auto` 选择与非法值 |
| `Sag2BaselineEvaluationTest` | 1 | 基线评测集跑通并产出报告 |

模块合计 **56 例**。受影响的集成用例：`KnowledgeRagControllerTest` 5 例、`RagAnswerServiceTest` 4 例，全部通过。

### 4.2 全量回归

| 项 | 结果 |
| --- | --- |
| 用例总数 | 1409（变更前基线 1360，新增 49） |
| 失败 / 错误 | 0 / 0 |
| 跳过 | 2（其他模块既有 `@Disabled`） |
| 构建 | BUILD SUCCESS |

### 4.3 未覆盖

- 真实大模型下的 JEV 判定质量（评测用例走确定性桩）；
- 多实例共享同一索引文件的并发压测；
- 百万级段落规模的建库耗时与内存占用。

---

## 5. 上线注意事项与回滚方案

### 5.1 上线步骤

1. 备份知识库主数据（本变更不写主数据，仅防御性备份）。
2. 确认 `sqlite-jdbc` 进入制品依赖，目标机工作目录可写（或显式配置 `CARE_SAG2_INDEX_PATH`）。
3. 首次启动后确认日志出现「SAG2 索引首次建库完成」，并核对 `chunkCount` 与知识库段落数一致。
4. 保持 `enabled=false` 完成一次常规回归，确认向量通道无变化。
5. 灰度：`enabled=true` + `channel=auto`，或对单个请求显式传 `channel=sag2`。
6. 观测命中率、答案采纳率、`latencyMs`、`jevDegraded` 比例与失败日志。
7. 稳定后再把默认 `channel` 调整为 `auto`。

### 5.2 注意事项

- **索引重建耗时**：首次建库在启动后异步执行，期间检索可能返回空结果，建议灰度期避开启动窗口。
- **磁盘与权限**：默认写入 `<工作目录>/data/sag2/`，容器需挂持久卷，否则每次发布重建索引。
- **并发写**：SQLite 单写多读，`upsert` 为串行化操作；批量更新大文档时避免与在线高峰重叠。
- **降级开关**：`care.sag2.enabled=false` 或请求级 `channel=vector` 即可即时绕开 SAG2（前者需重启生效，后者立即生效）。
- **评测用例耗时**：`Sag2BaselineEvaluationTest` 单次约 48 秒，CI 需预留时间。

### 5.3 回滚方案

| 级别 | 操作 | 生效方式 | 影响 |
| --- | --- | --- | --- |
| L1 流量回滚 | 请求体传 `channel=vector`；或把 `care.sag2.channel` 改回 `vector` 并重启 | 立即 / 重启 | 仅绕过 SAG2，无代码变更 |
| L2 功能关闭 | `care.sag2.enabled=false` 并重启 | 重启 | SAG2 索引不再构建，已有索引文件保留 |
| L3 代码回滚 | `git revert` 对应提交（P1 与 P0 可分别回滚） | 重新发布 | 回到纯向量通道；`sqlite-jdbc` 依赖可保留，无副作用 |
| L4 数据回滚 | 删除 `data/sag2/sag2.db` | 无需重启 | 索引为派生产物，删除后下次启动自动重建；知识主数据不受影响 |

回滚不需要数据迁移，也不影响老人端任何业务流程。