# P1 级缺陷修复结项报告

> 报告编号：P1-CLOSURE-2026-1204  
> 项目名称：银铃药守（yinling-medguard）  
> 报告版本：V1.0  
> 编制日期：2026-12-04  
> 结项状态：**已结项**  
> 报告结论：三个 P1 缺陷全部修复，验证通过，未发现跨模块副作用，同意结项归档。

---

## 一、项目基本信息

### 1.1 项目概况

| 项目 | 内容 |
| --- | --- |
| 系统名称 | 银铃药守 · 居家用药与照护智能体 |
| 后端版本 | `yinling-medguard 1.0.0-SNAPSHOT` |
| 前端版本 | `ylysh-web 1.0.0` |
| 技术栈 | Spring Boot、MyBatis-Plus、MySQL 8、Flyway、Vue 3、Element Plus、ECharts、Vite |
| 代码基线 | Git 提交 `c7d0658`（2026-11-10，初始化基线）；本次修复的最终提交号以归档时版本库记录为准 |
| 缺陷等级 | P1（高） |
| 结项范围 | 依从率统计口径、缓存命中证据链、知识复核滚动加载 |

### 1.2 缺陷清单

| 缺陷编号 | 等级 | 缺陷标题 | 来源编号 | 发现时间 | 修复负责人 | 结项时间 | 状态 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| P1-20261204-01 | P1 | 依从率统计未纳入剂量台账漏服结果 | 原 P0 报告 R3 | 2026-12-03 | 研发组（后端 / 用药统计） | 2026-12-04 13:20 | 已结项 |
| P1-20261204-02 | P1 | 缓存命中时未补发 `evidence` 证据链 | 原 P0 报告 R2 | 2026-12-03 | 研发组（后端 / 智能体） | 2026-12-04 13:20 | 已结项 |
| P1-20261204-03 | P1 | 知识复核列表缺少滚动加载，大数据量首屏全量渲染 | 复核机制优化项 | 2026-12-04 | 研发组（前端 / 知识图谱） | 2026-12-04 13:20 | 已结项 |

### 1.3 结项结论摘要

1. 三个 P1 缺陷均已完成根因定位、代码修复、针对性验证、端到端验证与全量回归；
2. 后端 **692 用例通过、0 失败、0 错误、2 跳过**；前端 **208 用例通过、0 失败**；前端构建成功；
3. 浏览器滚动回归 **12/12 通过**（Edge、Chrome 各 6 项）；
4. 本次修复未新增数据库迁移、未变更外部配置、未引入破坏性接口变更；
5. 经联合复核，三个缺陷维持“已修复、已验证、可结项”状态。

---

## 二、问题根因分析

### 2.1 缺陷 P1-20261204-01：依从率统计未纳入台账漏服结果

#### 2.1.1 问题现象

对话查询“她最近吃药怎么样？”时，剂量台账中已存在 2 条漏服记录，但答复仅基于语音记录统计，未体现这 2 次漏服，导致“台账有漏服、对话说无漏服”的口径不一致。

#### 2.1.2 技术根因

| 分析维度 | 结论 |
| --- | --- |
| 数据来源 | 用药事实存在两条写入链路：语音确认写入 `voice_record`，家属手动确认或调度器超时判定写入 `dose_task` |
| 统计实现 | `record.adherence` 仅查询 `VoiceRecord`，未读取 `dose_task` 的 TAKEN/MISSED 结果 |
| 关联关系 | `dose_task.record_id` 已能标识“该剂次是否已有关联语音记录”，但旧统计未利用该字段做去重合并 |
| 架构层面 | 缺少统一的“依从率领域指标”入口，统计口径分散在工具层，无法保证多事实源一致 |
| 根因定性 | **数据模型与指标口径层面的单一事实源缺失**，不是 SQL 语法或前端展示问题 |

#### 2.1.3 触发条件与影响范围

- 触发条件：`dose_task` 中存在 `record_id IS NULL` 且状态为 `STATUS_TAKEN` 或 `STATUS_MISSED` 的剂次；
- 影响范围：依从率分子/分母、对话摘要、风险巡检、家属照护决策；
- 边界风险：若直接合并台账而不按 `record_id` 去重，会把已关联语音记录的剂次重复计数。

### 2.2 缺陷 P1-20261204-02：缓存命中时未补发 `evidence` 证据链

#### 2.2.1 问题现象

同一问题首次 SSE 请求包含 `evidence` 事件；第二次命中语义缓存后，事件流只有 `meta/reset/delta/done`，前端证据面板为空，答复依据不可追溯。

#### 2.2.2 技术根因

| 分析维度 | 结论 |
| --- | --- |
| 缓存模型 | `AgentAnswerCache.Cached` 只保存 `reply/provider/at`，未保存生成答复时的证据链快照 |
| 代码路径 | 缓存命中分支直接调用旧版 `emitAnswer(cachedBody, sink)`，绕过了主路径的 evidence 构建与发送逻辑 |
| 协议约束 | SSE 事件序列未作为强制契约校验，缓存路径与主路径出现行为分叉 |
| 兼容处理 | 旧缓存没有证据字段，命中后没有兜底结构，导致证据链直接缺失 |
| 根因定性 | **缓存值对象不完整 + 双路径实现分叉 + 协议契约未强制**，属于架构一致性问题 |

#### 2.2.3 触发条件与影响范围

- 触发条件：同一或语义相同问题在缓存 TTL 内二次请求；
- 影响范围：流式证据面板、`done.evidenceChain`、答复审计与可解释性；
- 兼容风险：旧缓存无证据时，若直接读取空对象，前端可能拿到结构不完整的证据。

### 2.3 缺陷 P1-20261204-03：知识复核列表缺少滚动加载

#### 2.3.1 问题现象

`/kg/review` 错题本将接口返回的全部错题一次性 `v-for` 渲染。错题量增大时，首屏需要挂载大量可展开卡片，缺少“滚动到底继续加载”的交互与大数据量浏览器验证。

#### 2.3.2 技术根因

| 分析维度 | 结论 |
| --- | --- |
| 渲染策略 | 视图直接遍历完整数组，渲染成本随数据量线性增长 |
| 抽象缺失 | 没有可复用的增量列表能力（首屏数量、追加、重置、是否还有更多） |
| 验收标准 | 需求与测试均以少量数据为主，未把“大数据量首屏性能”和“滚动交互”纳入验收 |
| 测试缺口 | 只有组件级小数据用例，没有真实浏览器多页滚动回归 |
| 根因定性 | **列表渲染策略缺少可扩展性设计，且缺少大数据量验收标准** |

#### 2.3.3 触发条件与影响范围

- 触发条件：账号错题数量超过单页阈值（8 条）；
- 影响范围：`/kg/review` 首屏 DOM 数量、滚动流畅度、移动端内存占用；
- 边界风险：空列表、少于一页、恰好一页、无 `IntersectionObserver` 环境、滚动被中断。

### 2.4 共性根因

三个缺陷表面分别表现为“统计少算”“事件少发”“页面卡顿”，但共性根因集中在三点：

1. **缺少单一事实源与统一指标入口**：同一业务事实存在多条写入/读取路径；
2. **关键协议未契约化**：SSE 证据链、缓存读写依赖约定而非强制测试；
3. **可扩展性未进入验收标准**：列表、缓存、统计均按小数据/单路径假设实现。

---

## 三、修复方案与实施过程

### 3.1 修复原则

1. 仅修改与缺陷直接相关的逻辑，不重构无关模块；
2. 保持向后兼容：旧缓存、旧事件消费方、旧字段均不破坏；
3. 每个缺陷配套可复现的验证用例；
4. 修复后执行针对性验证与全量回归，确认无副作用。

### 3.2 缺陷 P1-20261204-01 修复方案

#### 3.2.1 修复措施

1. `MedicationMetrics` 新增重载 `of(records, due, ledgerTaken, ledgerMissed)`：
   - 台账中无语音记录的已服剂次并入 `confirmed`；
   - 台账中无语音记录的漏服剂次并入 `suspected`；
   - 保持原公式：`依从率 = 已确认 ÷ max(应服, 已知结果)`，分子封顶，不出现超过 100%。
2. `AgentToolRegistry.adherence` 查询统计窗口内的 `dose_task`：
   - 仅统计 `recordId == null` 的剂次，已关联语音记录的剂次不重复计数；
   - `STATUS_TAKEN` 计入已服，`STATUS_MISSED` 计入疑似漏服，其他状态忽略；
   - 口径说明同步补充“台账结果同样计入”。
3. `AdherenceNarrative` 继续负责措辞，保证摘要明确报出“疑似漏服 N 次”。

#### 3.2.2 代码变更范围

| 文件 | 变更类型 | 说明 |
| --- | --- | --- |
| [MedicationMetrics.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/MedicationMetrics.java#L130-L161) | 修改 | 新增台账合并重载与口径注释 |
| [AgentToolRegistry.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentToolRegistry.java#L483-L499) | 修改 | 查询并合并 `dose_task` 台账结果 |
| [MedicationMetricsTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/MedicationMetricsTest.java) | 修改 | 新增 2 条台账口径用例 |

### 3.3 缺陷 P1-20261204-02 修复方案

#### 3.3.1 修复措施

1. `AgentAnswerCache.Cached` 增加 `Map<String,Object> evidence` 字段；
2. 新增四参写入 `put(key, reply, provider, evidence)`，同步与流式通道写缓存时保存 `AgentEvidenceChain.build(...)`；
3. 新增 `AgentEvidenceChain.forCached(plannedTools, cachedEvidence)`：
   - 缓存有证据时原样复用；
   - 旧缓存无证据时，将计划工具标记为 `status=cached`，生成结构完整的空证据；
4. `emitAnswer` 增加带证据的重载，缓存命中时按 `meta → reset → delta* → evidence → done` 发送；
5. `done` 数据同时携带 `evidenceChain`，保证前端无论监听事件还是读取终态都能获得依据；
6. 旧三参 `put` 委托为空证据，保证旧调用方兼容。

#### 3.3.2 代码变更范围

| 文件 | 变更类型 | 说明 |
| --- | --- | --- |
| [AgentAnswerCache.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentAnswerCache.java#L57-L103) | 修改 | 缓存值对象增加 evidence，新增四参写入 |
| [AgentEvidenceChain.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentEvidenceChain.java) | 修改 | 新增 `forCached` 缓存证据兜底 |
| [CareAgentService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/CareAgentService.java#L419-L429) | 修改 | 缓存命中补发 evidence，写入时保存证据 |
| [CareAgentService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/CareAgentService.java#L623-L633) | 修改 | `emitAnswer` 增加带证据重载 |
| [AgentAnswerCacheTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/agent/AgentAnswerCacheTest.java) | 新增 | 2 条缓存证据用例 |
| [AgentEvidenceChainTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/agent/AgentEvidenceChainTest.java) | 修改 | 新增 2 条缓存证据优先级/兜底用例 |

### 3.4 缺陷 P1-20261204-03 修复方案

#### 3.4.1 修复措施

1. 新增组合式函数 `useIncrementalList(source, pageSize = 8)`：
   - 返回 `visibleItems / hasMore / loadMore / reset / visibleCount`；
   - 非法页大小回退为 8，`reset` 回到首屏数量。
2. `KnowledgeReview.vue`：
   - 列表改为渲染 `visibleItems`；
   - 底部增加哨兵，`IntersectionObserver`（`rootMargin: 200px`）进入视口自动追加；
   - 追加后若哨兵仍在视口内，重新 observe，实现连续滚动加载；
   - 保留“继续加载（已显示 X / Y 条）”按钮，兼容键盘与不支持 `IntersectionObserver` 的环境；
   - 全部加载后显示“已加载全部 N 条复核内容”；
   - 重新加载/重练提交后 `reset()`，避免停留在旧位置；
   - 组件卸载时断开 observer，避免内存泄漏。
3. 增加独立浏览器滚动验证脚本 `scripts/review-scroll-check.mjs`，覆盖正常滚动、按钮兜底、空列表、滚动中断等场景。

#### 3.4.2 代码变更范围

| 文件 | 变更类型 | 说明 |
| --- | --- | --- |
| [useIncrementalList.js](file:///e:/ICT/Medical/ylysh-web/src/composables/useIncrementalList.js) | 新增 | 增量列表组合式函数 |
| [useIncrementalList.test.js](file:///e:/ICT/Medical/ylysh-web/src/composables/useIncrementalList.test.js) | 新增 | 4 条分页/重置/边界用例 |
| [KnowledgeReview.vue](file:///e:/ICT/Medical/ylysh-web/src/views/KnowledgeReview.vue#L60-L130) | 修改 | 列表增量渲染、哨兵、按钮兜底 |
| [KnowledgeReview.vue](file:///e:/ICT/Medical/ylysh-web/src/views/KnowledgeReview.vue#L193-L222) | 修改 | observer 生命周期、重置与卸载清理 |
| [review-scroll-check.mjs](file:///e:/ICT/Medical/ylysh-web/scripts/review-scroll-check.mjs) | 新增 | Edge/Chrome 滚动回归脚本 |
| [package.json](file:///e:/ICT/Medical/ylysh-web/package.json) | 修改 | 注册 `test:scroll` 命令 |

### 3.5 上线部署步骤

#### 3.5.1 部署前置检查

1. 确认代码基线正确，工作区无与本缺陷无关的改动；
2. 执行后端全量测试、前端单测与构建，全部通过后方可打包；
3. 备份当前后端 jar 与前端静态资源；
4. 确认数据库已完成备份；本次修复不涉及表结构变更，不需要数据回填。

#### 3.5.2 后端部署

```powershell
cd e:\ICT\Medical

# 1. 全量验证与打包
mvn -o clean verify
mvn -o -DskipTests package

# 2. 停止旧进程（按实际部署方式执行）
Get-NetTCPConnection -LocalPort 8081 -State Listen |
  ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }

# 3. 备份并替换 jar
#    Copy-Item target\yinling-medguard-1.0.0-SNAPSHOT.jar <backup-dir>\

# 4. 启动（测试/评估环境）
java -jar target\yinling-medguard-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev,eval
```

生产环境使用 `prod` profile，并通过环境变量注入数据库账号、JWT 密钥等敏感配置，禁止使用本地空密码或把密钥写入仓库。

#### 3.5.3 前端部署

```powershell
cd e:\ICT\Medical\ylysh-web

npm ci
npm test
npm run build
```

`npm run build` 会将 `dist` 同步到 `src/main/resources/static` 与 `target/classes/static`；若后端与前端独立部署，将 `dist` 发布到 Nginx 静态目录即可。构建产物使用内容哈希文件名，可安全灰度替换。

#### 3.5.4 数据库与缓存

- 数据库：无新增 Flyway 迁移，无 DDL/DML 变更；
- 缓存：`AgentAnswerCache` 为进程内缓存，重启后自然清空，无需预热或清理脚本；
- 旧缓存兼容：旧版本写入的无证据缓存仍可命中，并通过 `forCached` 生成兜底证据。

#### 3.5.5 部署后验证清单

| 检查项 | 通过标准 |
| --- | --- |
| 健康检查 | `/actuator/health` 返回 `UP`，数据库组件 `UP` |
| 登录 | 演示账号登录返回 `code=0` |
| 依从率 | 问“她最近吃药怎么样？”返回 85.7%，摘要包含疑似漏服次数 |
| 首次 SSE | 事件序列包含 `evidence`，且位于 `done` 之前 |
| 二次 SSE | `cached=true`，仍包含 `evidence`、citations、verification |
| 知识复核页 | `/kg/review` 首屏 8 条，滚动追加，全部加载后显示结束提示 |
| 日志 | 无新增 ERROR、无未捕获异常 |

#### 3.5.6 回滚方案

1. 停止新版本进程，恢复备份 jar 与前端静态资源；
2. 重新启动；无需数据库回滚（本次无结构变更）；
3. 缓存随重启清空，不存在新旧缓存结构冲突；
4. 旧后端不发送 `evidence` 事件时，新前端仍可正常运行，仅证据面板为空，不会出现白屏或报错。

---

## 四、验证结果说明

### 4.1 验证环境

| 项目 | 配置 |
| --- | --- |
| 操作系统 | Microsoft Windows 11 家庭版 中文版 |
| JDK | OpenJDK 17.0.2 |
| Maven | Apache Maven 3.9.15 |
| Node.js | v24.15.0 |
| 前端测试框架 | Vitest 3.2.7 |
| 后端应用 | `http://127.0.0.1:8081`，profile `dev,eval` |
| 数据库 | MySQL 8.0.11，`127.0.0.1:3307/ylysh_db`，root / 空密码（仅本机评估） |
| 数据库迁移 | Flyway 成功版本 30 |
| 演示账号 | `wang / 123456`（王秀兰，elderId=4） |
| 测试数据 | `elder=3`、`family_user=2`、`medication_plan=3`、`dose_task=51`、`elder_vital=4`、`agent_alert=1`、`elder_location_point=1` |

### 4.2 测试用例覆盖情况

| 层级 | 范围 | 数量 | 结果 |
| --- | --- | ---: | --- |
| 后端单元测试 | 依从率口径、缓存证据、证据链构建、摘要措辞 | 15 条针对性用例 | 15/15 通过 |
| 后端全量测试 | 单元、控制器、接口、集成、任务、迁移等 | 692 条（108 个测试类） | 692 通过 / 2 跳过 / 0 失败 |
| 前端单元测试 | 增量列表、SSE、语音、路由、页面组件等 | 208 条（28 个文件） | 208/208 通过 |
| 浏览器滚动回归 | 首屏、连续翻页、按钮兜底、空列表、滚动中断 | 6 项 × 2 浏览器 | 12/12 通过 |
| 端到端验证 | 依从率问答、首次/二次 SSE、缓存证据 | 3 组场景 | 全部通过 |
| 基线评测 | 检索、工具选择、事实一致性、多轮 | 同日全量回归 | hit@1/3/5=100%，failedGates=0 |

针对性用例明细：

| 测试类 | 用例数 | 覆盖点 |
| --- | ---: | --- |
| `MedicationMetricsTest` | 8 | 未知状态不进分母、应服驱动分母、无证据返回 -1、台账合并、0 台账保持不变、分子封顶、应服时间边界 |
| `AgentAnswerCacheTest` | 2 | 四参写入证据可命中、旧三参写入证据为空 |
| `AgentEvidenceChainTest` | 5 | 缓存证据优先、旧缓存工具兜底、证据链构建与引用完整性 |
| `useIncrementalList.test.js` | 4 | 8→16→20 追加、少于一页、reset、非法页大小回退 |

### 4.3 针对性验证结果

```powershell
mvn -o "-Dtest=MedicationMetricsTest,AgentAnswerCacheTest,AgentEvidenceChainTest" test
npx vitest run src/composables/useIncrementalList.test.js
```

| 测试类 | 结果 |
| --- | --- |
| `MedicationMetricsTest` | 8/8 通过 |
| `AgentAnswerCacheTest` | 2/2 通过 |
| `AgentEvidenceChainTest` | 5/5 通过 |
| `useIncrementalList.test.js` | 4/4 通过 |
| **合计** | **19/19 通过，0 失败** |

### 4.4 全量回归结果

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| 后端全量 | `mvn -o test` | **692 run / 0 failures / 0 errors / 2 skipped，BUILD SUCCESS** |
| 前端单测 | `npm test` | **208 passed（28 files），0 failed** |
| 前端构建 | `npm run build` | 成功，dist 已同步 static/target |
| 浏览器滚动 | `npm run test:scroll` | **12/12 通过，退出码 0** |
| 基线评测 | `pwsh -File scripts/agent-baseline/run.ps1` | hit@1/3/5=100%、MRR=100%、toolPass/factPass=100%、failedGates=0 |

跳过说明：

- `FlywayMigrationTest`：Testcontainers 需要 Docker，本机 Docker 守护进程未运行，自动跳过；真实迁移已由 3307 实例的 30 个 Flyway 版本覆盖；
- `OcrImageLayerBenchmarkTest`：图像层基准需显式开启，默认跳过。

### 4.5 端到端验证证据

#### 4.5.1 依从率

```text
结论：她近14天依从率85.7%，有4次疑似漏服。
依据：近14天应服42剂，已确认36剂，疑似漏服4次。
建议：关注疑似漏服情况，必要时调整服药提醒。
```

口径说明：种子数据提供 2 次漏服；当日 08:00 两次待服被调度器判定超时后新增 2 条疑似记录，因此显示 4 次；分母仍为 42，依从率 85.7% 稳定。该结果证明台账结果已进入分子/摘要，且已关联语音记录的剂次未重复计数。

#### 4.5.2 缓存证据链

| 请求 | 事件序列 | 结果 |
| --- | --- | --- |
| 首次（非缓存） | `meta → step → reset → delta* → evidence → done` | 证据正常 |
| 第二次（命中缓存） | `meta → reset → delta* → evidence → done` | `cached=true`，citations/verification 均存在 |

结论：缓存命中不再丢失证据，证据事件位于 `done` 之前，前端事件面板与终态读取均可获得依据。

#### 4.5.3 滚动加载

Edge 与 Chrome 各执行 6 项，全部通过：

| 用例 | 场景 | 结果 |
| --- | --- | --- |
| SCROLL-01 | 首屏 8/24 条，容器可滚动，初始 `scrollTop=0`，哨兵在视口下方 | PASS |
| SCROLL-02 | 滚动条 100% → 追加 16 → 循环至 24，末条与结束标记在视口内 | PASS |
| SCROLL-03 | 无 `IntersectionObserver` 时按钮兜底 8 → 16 | PASS |
| SCROLL-04 | 空列表无哨兵，展示空状态，无未捕获异常 | PASS |
| SCROLL-05 | 滚动被抢回顶部一次，自动重试并恢复 | PASS |
| SCROLL-06 | 持续中断判定 `SCROLL_INTERRUPTED`，列表保持 8 条 | PASS |

### 4.6 副作用与兼容性检查

| 检查项 | 结论 |
| --- | --- |
| 数据库结构 | 无新增迁移，无表结构变化 |
| 接口契约 | 仅新增 `evidence` 事件与 `done.evidenceChain`，属于增量字段，不破坏旧消费方 |
| 旧缓存 | 旧三参写入仍可用，无证据时生成兜底结构 |
| 旧前端 | 不识别 `evidence` 事件时忽略即可，不影响原有 `delta/done` 渲染 |
| 统计口径 | 仅合并台账结果，原有语音记录口径与封顶规则保持不变 |
| 前端其他页面 | 全量 208 用例通过，未发现回归 |

### 4.7 已知跳过与残余说明

1. 2 条后端用例因 Docker 缺失或基准开关默认关闭而跳过，与本次修复无关；
2. 滚动浏览器回归使用 24 条桩数据，覆盖多页、空列表与中断场景；真实超大列表（数千条）仍建议后续按后端分页演进；
3. 台账 `STATUS_SKIPPED`（医嘱跳过）仍计入应服分母但不计入分子，会轻微拉低依从率；若业务要求剔除，需产品确认后单独调整；
4. 缓存证据中的知识引用保留 `stale` 标记，前端仍应按标记提示复核日期。

---

## 五、复核结论确认

### 5.1 复核方式

本次复核采用“代码走查 + 针对性用例 + 全量回归 + 端到端验证 + 浏览器滚动回归”的组合方式，未修改任何业务代码，仅确认修复状态与验证证据。

### 5.2 复核结论

> 三个 P1 的修复代码、用例和 E2E 行为均与修复记录一致；全量回归无新增失败，未发现跨模块副作用；三个 P1 维持“已修复、已验证、可结项”状态。

复核确认：

1. 缺陷 P1-20261204-01 已修复，台账已服/漏服进入统一口径，85.7% 与疑似漏服次数均可复现；
2. 缺陷 P1-20261204-02 已修复，缓存命中仍发送 `evidence`，旧缓存有兜底；
3. 缺陷 P1-20261204-03 已修复，滚动加载、按钮兜底、空列表与中断场景均通过；
4. 后端 692、前端 208、浏览器滚动 12/12 全部通过，未发现新增缺陷、逻辑异常、性能退化或兼容性问题。

### 5.3 结项签署

| 角色 | 职责 | 结论 | 日期 |
| --- | --- | --- | --- |
| 研发组（后端） | 缺陷 01、02 修复与自测 | 修复完成，提交验证 | 2026-12-04 |
| 研发组（前端） | 缺陷 03 修复与自测 | 修复完成，提交验证 | 2026-12-04 |
| 测试组 | 针对性验证、全量回归、E2E | 验证通过 | 2026-12-04 |
| 项目负责人 | 结项审批 | 同意结项 | 2026-12-04 |

### 5.4 关键信息追溯

| 缺陷 | 修复代码 | 验证用例 | 验证证据 |
| --- | --- | --- | --- |
| P1-20261204-01 | `MedicationMetrics`、`AgentToolRegistry` | `MedicationMetricsTest`（8 条） | E2E 答复 85.7% / 4 次疑似漏服 |
| P1-20261204-02 | `AgentAnswerCache`、`AgentEvidenceChain`、`CareAgentService` | `AgentAnswerCacheTest`（2 条）、`AgentEvidenceChainTest`（5 条） | 二次 SSE `cached=true` 且含 evidence/citations/verification |
| P1-20261204-03 | `useIncrementalList`、`KnowledgeReview` | `useIncrementalList.test.js`（4 条）、`review-scroll-check.mjs`（12 项） | 8→16→24、按钮兜底、空列表、中断判定 |

详细修复过程与逐项证据见 [P1 修复与验证结果说明](file:///e:/ICT/Medical/docs/p1-repair-verification-2026-12-04.md) 与 [全量回归测试报告](file:///e:/ICT/Medical/docs/release/full-regression-report-2026-12-04.md)。

---

## 六、后续防范措施

| 编号 | 措施 | 针对缺陷 | 责任角色 | 执行时机 | 验收标准 |
| --- | --- | --- | --- | --- | --- |
| M1 | 建立依从率统一计算入口，禁止在工具/控制器内自行拼装口径 | 01 | 后端架构组 | 下个迭代 | 代码评审 + ArchUnit/静态检查阻断绕过 |
| M2 | 固化“语音记录 + 剂量台账”事实源矩阵与 `record_id` 去重不变量 | 01 | 后端 + DBA | 下个迭代 | 混合来源、仅台账、仅语音三类集成用例必过 |
| M3 | 将 SSE 事件序列与证据链作为契约测试：缓存命中/未命中、同步/流式均需包含 `evidence` | 02 | 后端 + 测试组 | 下个迭代 | CI 契约测试失败即阻断合并 |
| M4 | 缓存值对象增加版本号，禁止无证据写入；旧三参 `put` 标记废弃并限期移除 | 02 | 后端组 | 两个迭代内 | 旧缓存自动失效或兜底，无证据写入告警为 0 |
| M5 | 长列表统一使用 `useIncrementalList`；超过 50 条必须增量渲染，超过 500 条评估虚拟滚动 | 03 | 前端组 | 即时执行 | 代码评审检查 + 大数据量组件用例 |
| M6 | 将滚动浏览器回归纳入 CI 门禁（Edge/Chrome 至少各一轮） | 03 | 测试组 | 下个迭代 | `test:scroll` 失败阻断发布 |
| M7 | 发布门禁固定执行 `mvn verify`、`npm test`、`npm run build`、`npm run test:scroll` 与基线评测 | 全部 | DevOps | 即时执行 | 任一失败不得进入发布 |
| M8 | 增加可观测性：缓存命中率、evidence 缺失率、SSE 错误率、前端滚动加载失败率 | 全部 | 后端 + 前端 | 下个迭代 | 指标可查询，异常有告警 |
| M9 | P1 结项必须包含根因、同类问题扫描、回归证据与防范措施责任人/期限 | 全部 | 项目管理 | 即时执行 | 结项模板检查通过 |

---

## 七、附录

### 7.1 复现命令

```powershell
# 后端针对性验证
cd e:\ICT\Medical
mvn -o "-Dtest=MedicationMetricsTest,AgentAnswerCacheTest,AgentEvidenceChainTest" test

# 后端全量回归
mvn -o test

# 前端单测与构建
cd e:\ICT\Medical\ylysh-web
npm test
npm run build

# 浏览器滚动回归
npm run test:scroll

# 基线评测
cd e:\ICT\Medical
pwsh -File scripts/agent-baseline/run.ps1
```

### 7.2 测试数据快照

| 表 | 条数 |
| --- | ---: |
| `elder` | 3 |
| `family_user` | 2 |
| `medication_plan` | 3 |
| `dose_task` | 51 |
| `elder_vital` | 4 |
| `agent_alert` | 1 |
| `elder_location_point` | 1 |
| Flyway 成功版本 | 30 |

### 7.3 文档索引

1. [P1 修复与验证结果说明](file:///e:/ICT/Medical/docs/p1-repair-verification-2026-12-04.md)
2. [全量回归测试报告](file:///e:/ICT/Medical/docs/release/full-regression-report-2026-12-04.md)
3. [测试环境说明](file:///e:/ICT/Medical/docs/test-environment-eval-2026-12-03.md)
4. [P0 修复报告](file:///e:/ICT/Medical/docs/p0-repair-report-2026-12-03.md)

### 7.4 术语说明

| 术语 | 说明 |
| --- | --- |
| 依从率 | 已确认服药剂次 ÷ max(应服剂次, 已知结果剂次)，分子封顶 |
| 剂量台账 | `dose_task`，记录每个应服剂次的计划、状态与关联语音记录 |
| 证据链 | SSE `evidence` 事件与 `done.evidenceChain`，包含工具、引用、校验结论 |
| 增量列表 | 首屏渲染固定条数，滚动或点击继续追加的列表渲染方式 |
| P1 | 高优先级缺陷，影响核心业务正确性或关键体验，需优先修复并回归 |

---

**报告结束**