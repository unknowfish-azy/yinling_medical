# P2 灰度前置项 G1 / G2 开发完成说明与测试报告

| 项目 | 内容 |
|---|---|
| 文档名称 | rag-p2.0-g1-g2-completion-report |
| 关联方案 | [rag-p2.0-gray-release-plan.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-gray-release-plan.md)（V1.0） |
| 开发项 | G1 `care.rag.graph.enrich.gray-percent`、G2 `scripts/rag/graph_quality_test.py` |
| 完成日期 | 2026-12-13 |
| 仓库/分支 | `e:\ICT\Medical`（`fix/face-lip-sync`） |
| 结论 | **G1、G2 已完成并通过验证，可进入 P0/P1 灰度流程** |

---

## 一、范围与交付物

| 编号 | 交付物 | 位置 |
|---|---|---|
| G1 | 构建期灰度分桶（配置 + 元数据 + 重建判据） | [KnowledgeGraphStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStore.java)、[application.yml](file:///e:/ICT/Medical/src/main/resources/application.yml) |
| G1 测试 | 单元测试 8 例新增（共 22 例） | [KnowledgeGraphStoreTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStoreTest.java) |
| G2 | 图检索专属评测脚本 | [graph_quality_test.py](file:///e:/ICT/Medical/scripts/rag/graph_quality_test.py) |
| G2 测试 | Python 单元测试 42 例 | [test_graph_quality_test.py](file:///e:/ICT/Medical/scripts/rag/tests/test_graph_quality_test.py) |

G3（needsReview 导出）、G4（成本观测）不在本次范围。

---

## 二、G1 实现说明

### 2.1 配置项

```yaml
care:
  rag:
    graph:
      enrich:
        gray-percent: ${CARE_RAG_GRAPH_ENRICH_GRAY_PERCENT:0}
```

- 取值 0–100，默认 **0**（不增强，生产行为与接入前完全一致）。
- 支持环境变量 `CARE_RAG_GRAPH_ENRICH_GRAY_PERCENT` 覆盖，便于分档灰度。

### 2.2 分桶规则

- 分桶口径：`Math.floorMod(chunk_key.hashCode(), 100) < grayPercent`。
- `String.hashCode` 在 JVM 规范内稳定，同一 `chunk_key` 跨构建、跨 JVM 归属不变，保证灰度可复现、同一切片不会反复进出。
- 边界：`<=0` 一律不增强；`>=100` 一律增强；`null` 键按空串处理（避免 NPE）。

### 2.3 重建判据与强制重抽

- 新增元数据键 `graph_enrich_gray_percent`，建图时随 `documentHash`/抽取器版本/词表版本/开关一并落库。
- 「未变化跳过重建」条件新增 `grayMatched = !llmExtract || enrichGrayPercent == enrichGrayPercentAtBuild`：
  - 增强关闭时灰度档位不参与判定，避免「关开关时因档位变化空跑一次重建」；
  - 增强开启时档位变化会触发**全量重抽**，从而同时支持升档（新切片纳入）与降档（出档切片遗留的模型边被清掉）。
- 开关由关转开（`switchOn`）继续强制全量重抽，与灰度档位无关。
- 元数据缺失或非法（旧版本未记录）时 `parseGrayPercent` 返回 `-1`，**不做 clamp**，保证「写入值 == 读取值」，避免误判匹配而跳过重建。

### 2.4 可观测性

- `stats` 顶层新增 `enrichGrayPercent`、`enrichGrayPercentAtBuild`；`stats.enrich` 新增 `grayPercent`。
- `clearAll()` 重置 `enrichGrayPercentAtBuild = -1`，保证清空后状态一致。

### 2.5 边界与兼容性

- 默认 0：既有 6 个增强相关测试全部补充 `enableEnrich(store)`（置 100）后通过，生产默认路径不变。
- 悬空回退、规则边优先去重、预算截断等既有逻辑未改动，仅在其之前增加灰度过滤。

---

## 三、G2 实现说明

### 3.1 功能

- 固定 **202 条真实语料**（`src/main/resources/knowledge/care-knowledge.md`，离线校验切出 202 个 `##` 切片）。
- 内置 **13 条场景用例**（10 金标 + 3 负例），金标标题全部真实存在于语料（`validate_cases` 前置校验，缺失即退出码 1）。
- 调用线上 `GET /api/admin/knowledge/graph/query` 走真实图检索，输出：
  - 命中@3（`hitAt3`）、链路完整性（`pathCompleteness`）、无效检索率（`invalidRetrievalRate`）、可溯源率（`traceableRate`）、检索 P95（`latencyMs.p95`）；
  - 辅助字段：路径总数/完整数/末步落在切片数、负例无效数、逐用例明细。
- **对照模式**：`--compare <rule.json>` 生成「纯规则图 vs 增强图」逐指标差值与优劣判定。

### 3.2 阈值与退出码

| 指标 | 门槛 |
|---|---|
| 命中@3 | ≥ 0.8 |
| 链路完整性 | = 1.0 |
| 无效检索率 | ≤ 0.2 |
| 可溯源率 | = 1.0 |
| 检索 P95 | ≤ 50 ms |

退出码：`0` 达标；`1` 阈值越界或用例金标缺失；`2` 语料/用例/对照文件错误。仅依赖标准库。

### 3.3 用法

```bash
# 纯规则图
python scripts/rag/graph_quality_test.py --base-url http://127.0.0.1:8080 --token "$TOKEN" --mode rule \
  --out scripts/rag/reports/graph_quality_rule.json
# 增强图并与纯规则图对照
python scripts/rag/graph_quality_test.py --base-url http://127.0.0.1:8080 --token "$TOKEN" --mode enrich \
  --compare scripts/rag/reports/graph_quality_rule.json \
  --out scripts/rag/reports/graph_quality_enrich.json
```

---

## 四、测试结果

### 4.1 G1（Java / JUnit5 + Mockito + JaCoCo）

命令：

```bash
mvn -o -s .tmp\maven-https-settings.xml -B \
  org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent test \
  org.jacoco:jacoco-maven-plugin:0.8.12:report \
  -Dtest=KnowledgeGraphStoreTest
```

结果：`Tests run: 31, Failures: 0, Errors: 0, Skipped: 0`，BUILD SUCCESS。

`KnowledgeGraphStore` 类覆盖率（JaCoCo `target/site/jacoco/jacoco.xml`）：

| 维度 | 覆盖/总数 | 覆盖率 |
|---|---|---|
| 行 LINE | 362 / 424 | **85.4%** |
| 分支 BRANCH | 167 / 206 | **81.1%** |
| 方法 METHOD | 41 / 51 | **80.4%** |

G1 灰度相关新增 8 例：0 档跳过、100 档全量、中档确定性分桶、边界值与 null 键、升/降档强制全量重抽、开关关闭时忽略档位变化、增强失败计数、元数据非法按缺失处理。
另补充 9 例覆盖既有实现的低价值分支：`init` 开/关、`ready` 关闭态、`autoBuild` 前置、`seed(null)`、`rebuild(null)`、任务查询 null/不存在 id、增强器为 null、增强返回 null 结果等，使三项指标均 ≥80%。

### 4.2 G2（Python unittest + coverage）

```bash
python -m coverage run --source=graph_quality_test -m unittest discover -s scripts/rag/tests
python -m coverage report -m
```

结果：`Ran 42 tests ... OK`，覆盖率 **99%**（253 语句，仅缺 `__main__` 入口行）。

覆盖维度：用例加载（JSON/JSONL/缺文件/BOM/空文件）、金标校验、分位数、可溯源各分支（含空路径、无步骤、缺 chunkKey/snippet、末步非切片）、单用例命中/未命中/负例/异常、指标计算与空集、阈值通过/失败、对照报告缺失/成功、HTTP 客户端成功/错误码/坏 JSON、`main` 全部分支。

### 4.3 全量回归

```bash
mvn -o -s .tmp\maven-https-settings.xml -B test
```

结果：**Tests run: 1500, Failures: 1, Errors: 0, Skipped: 2**（历史基线 1478/0/2）。

- G1/G2 相关全部通过：`KnowledgeGraphStoreTest` 31、`LlmGraphEnricherTest` 18、`GraphRagQualityTest` 6、`KnowledgeGraphAdminControllerTest` 8、`RagSemanticCacheWiringTest` 2、`RagAnswerServiceTest` 4。
- 跳过 2 例为环境相关既有项：`FlywayMigrationTest`、`OcrImageLayerBenchmarkTest`。
- 唯一失败：`RagPerformanceTest.largeLibrarySearchIsFast`（5000 条检索 94.8ms > 50ms 预算），属耗时敏感用例；**单独复跑 4/4 通过**，判定为全量并发下的负载抖动，与 G1/G2 无调用关系。
- 并行会话此前遗留的 `AgentIntentPlannerTest.writeIntentNeedsParameters` 已修复，本次回归 58/0 通过。

---

## 五、兼容性验证

| 验证项 | 结果 |
|---|---|
| 默认配置（`gray-percent=0`）行为 | 与接入前一致；既有增强测试经显式开启后全绿 |
| 既有图谱管理接口 `/stats`、`/rebuild`、`/query` | `KnowledgeGraphAdminControllerTest` 8 例通过 |
| 图增强既有逻辑（悬空回退/去重/预算） | `LlmGraphEnricherTest` 18 例通过 |
| 检索链路（`RagAnswerService` 图通道） | `RagAnswerServiceTest`、`GraphRagQualityTest` 通过 |
| 数据库 | 仅新增元数据键写入/读取，无表结构变更 |
| 编译 | `test-compile` BUILD SUCCESS（218 个测试源文件） |

---

## 六、代码自审与既存问题披露

### 6.1 自审结论

- 语法/编译：无错误。
- 性能：分桶为 O(1) 哈希取模，仅作用于候选切片循环首行，无额外 IO/锁开销；未引入新的并发或阻塞路径。
- 安全：G1 无外部输入；G2 令牌经命令行传入（未硬编码），请求参数 `urlencode`，报告仅写入用户指定路径，无注入风险。
- 规范：中文注释、命名与既有风格一致；无冗余抽象。

### 6.2 必须披露的既存改动

1. **`LlmClientService.costOf(int,int)` 缺失导致编译断裂（已修复）**
   - 现象：`RagAnswerService` 调用 `llmClient.costOf(...)`，但所有 `LlmClientService` 构造分支均无该方法，`testCompile` 报 `cannot find symbol`。
   - 处理：在 [LlmClientService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/LlmClientService.java) 补齐 `costOf`，按 `agent.llm.cost-per-million-input/output`（每百万 token 单价）口径计算。
   - 后续：按「成本估算口径」评审建议（D11）已将该估算方法改名为 `estimatedCostOf`（调用方 `RagAnswerService`、`LlmGraphEnricher` 同步更新）。
   - 说明：该修复是让工作区恢复可编译/可回归的必要动作，非 G1/G2 功能范围。

2. **并行会话遗留的 `AgentIntentPlannerTest` 失败（已由对应任务修复）**
   - 该失败源自意图路由模块（`AgentIntentPlanner`/`PromptText`）的未完成改动，与 G1/G2 无依赖关系；本次未修改该模块，最终回归已恢复 58/0 通过。

3. **其余工作区改动**
   - `.deploy/server/docker-compose.yml`、`docs/agent/*`、`docs/evaluation/*`、`RiskModelService`、`AgentPrompt` 等为其他任务遗留，未纳入本次范围。

---

## 七、后续建议

1. 按方案进入 P0：冻结基线并备份 `knowledge_graph_node`/`knowledge_graph_edge`/`knowledge_index_meta`。
2. P1 影子验证：评估库 `llm-extract=true`、`enrich.gray-percent=100`，用 G2 脚本产出「纯规则图 vs 增强图」对照报告，作为质量门禁依据。
3. 修复 `AgentIntentPlannerTest` 所在模块后，再执行一次全量回归以恢复「零失败」基线。
4. G3/G4 完成后补齐 needsReview 抽查与 Token 成本观测，再启动构建期分档。

---

## 八、附录：执行命令清单

```bash
# G1
mvn -o -s .tmp\maven-https-settings.xml -B \
  org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent test \
  org.jacoco:jacoco-maven-plugin:0.8.12:report -Dtest=KnowledgeGraphStoreTest

# G2
python -m coverage run --source=graph_quality_test -m unittest discover -s scripts/rag/tests
python -m coverage report -m

# 全量回归
mvn -o -s .tmp\maven-https-settings.xml -B test
```
