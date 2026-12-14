# 全场景测试报告（2026-12-13）

## 一、基本信息

| 项 | 值 |
| --- | --- |
| 测试时间 | 2026-12-13 21:40 – 22:05 |
| 补充验证 | 2026-12-14 00:02（E2E 冒烟，`1823fb0`）、00:56（图增强相关单测，`53d967c`） |
| 代码基线 | `fix/face-lip-sync` @ `287da29` |
| 后端 | Java 17 / Spring Boot / Maven 3.9 / JUnit 5 |
| 前端 | Node / Vite 6 / Vitest 3.2.4 / @vitest/coverage-v8 3.2.7 |
| 覆盖率工具 | JaCoCo 0.8.12（命令行挂载，未改动 `pom.xml`） |
| 环境 | Windows 11，单机，与并行开发任务共享资源 |

## 二、执行结果汇总

| 层级 | 用例 / 文件 | 失败 | 错误 | 跳过 | 耗时 | 结论 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 后端单元 + 集成（含 Spring 上下文） | **1500** | 0 | 0 | 2 | 3 min 21 s | PASS |
| 前端单元（组件 / composable / three） | **775**（61 文件） | 0 | 0 | 0 | 2 min 03 s | PASS |
| 前端生产构建 | — | — | — | — | 54 s | PASS |
| 端到端（E2E 冒烟，2026-12-14 补充） | 1 脚本 / 6 个断言 | 0 | 0 | 0 | — | PASS |

跳过的 2 例为运行条件跳过（全库无 `@Disabled` 注解），不影响结论。

## 三、覆盖率统计

### 3.1 后端（JaCoCo，753 个类）

| 指标 | 覆盖 | 说明 |
| --- | ---: | --- |
| 指令 | **45.5%** | — |
| 分支 | **36.9%** | 分支覆盖偏低，主因是异常分支与多 provider 回退路径未测 |
| 行 | **42.3%** | — |

未覆盖热点（按缺失行数排序）：

| 包 | 缺失行 | 覆盖率 |
| --- | ---: | ---: |
| `service` | 7849 | 38.7% |
| `agent` | 6667 | 41.3% |
| `controller` | 6194 | **20.9%** |
| `service.impl` | 1376 | **9.7%** |
| `eda` | 1361 | 11.5% |

### 3.2 前端（Vitest v8）

| 指标 | 覆盖 |
| --- | ---: |
| 语句 | 42.02% |
| 分支 | 74.75% |
| 函数 | 48.74% |
| 行 | 41.97% |

分支覆盖高于语句覆盖，说明被测模块的分支大多被覆盖，缺口集中在整页视图（`views/*.vue`）与低频页面。

## 四、测试类型覆盖

| 类型 | 用例规模 | 代表用例 | 结论 |
| --- | --- | --- | --- |
| 单元测试 | 主要构成，218 个测试类 | `AgentIntentPlannerTest`、`MedicationMetricsTest`、`FaceControllerTest` | PASS |
| 集成测试 | 含 `@SpringBootTest` 上下文与 Controller 层 | `KnowledgeRagControllerTest`、`AcceptanceNotifyServiceTest` | PASS |
| 边界测试 | 18 个类（`Boundary/Edge/Limit/Max`） | 剂量上下限、上下文预算裁剪、morph 权重限幅 | PASS |
| 异常 / 降级测试 | 2 个类 | 工具失败、模型不可用降级 | PASS |
| 并发测试 | 1 个类 | 验收通知并发撞唯一键、SAG2 WAL 单写多读 | PASS |
| 性能基准 | 7 个类 | `RagPerformanceTest`、`Sag2BaselineEvaluationTest`、OCR 两项基准 | PASS |
| 评测回归 | 数据集路由快照 300 条 | `AgentDatasetRouteRegressionTest` 0 漂移 | PASS |
| 端到端 | 1 脚本 6 个断言（2026-12-14 补充） | `ylysh-web/e2e/smoke.mjs` | PASS（登录 → 守护空间 → 用药确认 → 卡片渲染；语音与 SOS 交互未覆盖） |

## 五、场景维度验证

| 场景 | 覆盖情况 | 证据 |
| --- | --- | --- |
| 正常操作路径 | PASS | 对话、用药确认、SOS、RAG 问答、SAG2 检索全链路用例 |
| 极限输入 | PASS | 超长文本裁剪、morph 权重上限、剂量上限、空/超长 query |
| 错误输入 | PASS | `channel` 非法值、非法 role、路径不可写回退、负值参数 |
| 并发场景 | PASS（局部） | 唯一键冲突转 400、SQLite 单写多读；**未做压测级并发** |
| 性能基准 | PASS | SAG2 P95 47.8 ms（阈值 250 ms）、《RAG 性能》与 OCR 基准 |
| 异常恢复 | PASS | 模型不可用回落本地规则、索引构建失败不阻塞启动、3D 加载重试降级 |
| 兼容性 | PASS（构建级） | 前后端构建通过；未做多浏览器 / 多分辨率矩阵 |
| 端到端用户流程 | PASS（冒烟级） | `e2e/smoke.mjs` 6/6：老人端登录 → `/guardian` 主任务 → 三层卡片 → 用药确认 → 结果反馈；语音对话与 SOS 未纳入 |

## 六、问题清单

| # | 问题 | 严重等级 | 状态 | 备注 / 复现 |
| --- | --- | --- | --- | --- |
| 1 | 「加入…用药」被路由成依从性分析 | 高 | 已修复 | `AgentIntentPlannerTest`；动词表补「加入/加到/加进」，写意图抑制 adherence |
| 2 | 写意图缺参时回落只读兜底 | 高 | 已修复 | `plan()` 写意图返回空工具集；同步/流式双入口均加追问闸门 |
| 3 | 写意图追问被读工具放行 | 中 | 已修复 | `writeIntentClarify` 改为只认 `WRITE_TOOLS` |
| 4 | 「待确认」被定时任务自动判为「疑似漏服」 | 中 | 待确认口径 | 未确认 ≠ 漏服；需业务确认是否新增「超时未确认」状态 |
| 5 | Controller 层覆盖率仅 20.9% | 中 | 未修复 | 多数接口无 MockMvc 用例 |
| 6 | `service.impl` 9.7%、`eda` 11.5% | 中 | 未修复 | 老模块无测试 |
| 7 | 后端分支覆盖 36.9% | 中 | 未修复 | 异常/降级分支缺少用例 |
| 8 | 无 E2E 套件 | 中 | 已修复 | 2026-12-14 补 `ylysh-web/e2e/smoke.mjs`（`npm run test:e2e`），6/6 PASS；仅冒烟级，语音链路仍靠手工验收 |
| 9 | 2 例条件跳过 | 低 | 已知 | 运行条件不满足，非缺陷 |
| 10 | 评测与并行任务同机 | 低 | 已知 | 延迟数据受负载影响，发布前建议空闲机复跑 |

## 七、风险评估

| # | 风险项 | 等级 | 影响 | 证据来源 | 缓解措施 |
| --- | --- | --- | --- | --- | --- |
| R1 | Controller 层覆盖率仅 20.9% | 中 | 接口参数校验、权限与异常分支回归不可见 | 3.1 覆盖率热点表 | 按接口补 MockMvc 用例，优先登录、用药确认、管理端配置类接口 |
| R2 | 后端分支覆盖 36.9% | 中 | 模型不可用、工具失败等降级分支改动易漏测 | 3.1 覆盖率表 | 针对异常/降级路径补用例并接入 CI 覆盖率门禁 |
| R3 | E2E 仅冒烟级 | 中 | 语音优先入口、SOS 二次确认、多角色跳转无自动化回归 | 四、五节 | 冒烟纳入发布前必跑；按季度扩充语音与 SOS 场景（需授权麦克风桩） |
| R4 | 「待确认」与「疑似漏服」口径未定（问题 #4） | 中 | 定时任务可能把未确认误判为漏服，产生误告警 | 六、问题清单 | 业务确认是否新增「超时未确认」状态后再放量 |
| R5 | `service.impl` 9.7%、`eda` 11.5% | 中 | 老模块缺陷发现依赖线上反馈 | 3.1 覆盖率热点表 | 新增改动集中在新模块；老模块按迭代补最小回归集 |
| R6 | 评测与并行任务同机执行 | 低 | 延迟类指标受负载干扰，绝对值可比性下降 | 一、环境说明 | 发布前在空闲机复跑并留档 |
| R7 | 多浏览器 / 多分辨率未做矩阵 | 低 | 老人端大字号、深色与 iOS 皮肤在个别内核上可能走样 | 五、兼容性 | 发布前手工抽查 Chromium / Safari / 微信内置浏览器 |

## 八、结论

1. **功能正确性**：1500 + 775 例全部通过，覆盖对话、用药、SOS、RAG/SAG2、数字人面部与场景、验收通知等主链路；补充的 E2E 冒烟 6/6 通过，主链路在真实浏览器内可跑通，无失败项。
2. **修复有效性**：本轮三处意图路由缺陷均有对应用例锁定，且数据集路由快照 0 漂移，未破坏既有行为。
3. **质量短板**：后端整体行覆盖 42.3%，Controller 与 `service.impl`、`eda` 明显偏低；E2E 目前仅覆盖「登录 → 用药确认 → 卡片」冒烟路径，语音与 SOS 仍靠手工验收，属于「用例充分但覆盖面不均」。
4. **建议优先级**：P1 把 E2E 冒烟纳入发布前必跑并扩充语音/SOS 场景；P2 给 Controller 补 MockMvc；P3 补异常分支用例并接入 CI 覆盖率门禁。

## 九、复现命令

```powershell
cd E:\ICT\Medical

# 后端全量
mvn -B clean test

# 后端全量 + 覆盖率（不改 pom）
mvn -B org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent test `
       org.jacoco:jacoco-maven-plugin:0.8.12:report
# 报告：target/site/jacoco/index.html，明细：target/site/jacoco/jacoco.csv

# 前端
cd ylysh-web
npx vitest run --coverage
npm run build

# E2E 冒烟（先 build 出 dist；脚本会自起或复用 vite preview，全量 mock /api/**）
npm run test:e2e
# 截图：ylysh-web/docs/e2e/guardian-{home,confirm,confirmed}.png

# 图增强相关单测（2026-12-14 补充验证：106 例全通过）
mvn -B -Dtest="KnowledgeGraphAdminControllerTest,KnowledgeGraphStoreTest,LlmGraphEnricherTest,GraphRetrieverTest,KnowledgeGraphReviewExporterTest,LlmClientServiceStabilityTest,RagAnswerGraphTest,RagHydeTriggerTest,RagMultiQueryTest" -DfailIfNoTests=false test
```