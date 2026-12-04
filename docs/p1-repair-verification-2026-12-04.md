# P1 修复与验证结果说明

> 日期：2026-12-04
> 范围：依从率统计口径、缓存命中证据链、知识复核页滚动加载
> 结论：三个 P1 全部修复；后端 **692 通过 / 2 跳过 / 0 失败**，前端 **208 通过**，前端构建成功，E2E 验证通过。

---

## 一、修复总览

| # | 问题 | 修复方式 | 验证 |
| ---: | --- | --- | --- |
| 1 | 依从率遗漏“2 次漏服”判定 | 把无语音记录的剂量台账已服/漏服并入统一口径 | 单测精确 2 次；E2E 85.7%（种子 2 次 + 当日超时动态追加） |
| 2 | 缓存命中无 `evidence` 事件 | 缓存保存证据链，命中时补发 `evidence` | 单测 + 二次 SSE 抓包 |
| 3 | 知识复核页固定展示 | 滚动到底自动追加一页，保留按钮兜底 | 4 条 Vitest + 构建成功 |

---

## 二、问题 1：依从率统计口径

### 2.1 根因

`record.adherence` 只统计 `VoiceRecord`：

- 家属在用药日历中手动确认、或系统按时间窗判定漏服时，结果落在 `dose_task`（TAKEN/MISSED）；
- 这些剂次可能没有对应的语音记录，旧口径完全不看 `dose_task`；
- 因此台账里明明有 2 条 `status=2`（漏服），对话仍回答“无漏服记录”。

### 2.2 修复

1. `MedicationMetrics` 新增重载：
   ```java
   of(records, due, ledgerTaken, ledgerMissed)
   ```
   把台账中**未关联语音记录**的已服/漏服并入 `confirmed/suspected`，并计入 `known()`、`rate()`。
2. `AgentToolRegistry.adherence` 查询统计窗口内的 `dose_task`：
   - `recordId == null` 才计入，已关联语音记录的剂次不重复计算；
   - `STATUS_TAKEN` → 已服；`STATUS_MISSED` → 疑似漏服；其他状态忽略；
   - 口径说明同步补上“台账结果同样计入”。
3. 统计规则仍保持：`依从率 = 已确认 ÷ max(应服, 已知结果)`，无结果时返回 null 而不是 0%。

### 2.3 代码位置

- [MedicationMetrics.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/MedicationMetrics.java#L130-L168)
- [AgentToolRegistry.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentToolRegistry.java#L482-L499)

### 2.4 验证用例

`MedicationMetricsTest` 新增：

- `ledgerOutcomesAreIncluded`：0 条语音记录、应服 42、台账已服 36、漏服 2 → 总数 38、已确认 36、疑似漏服 2、依从率 85.7%，摘要必须包含“疑似漏服 2 次”和“85.7%”；
- `zeroLedgerKeepsExistingMetrics`：台账计数为 0 时不改变原有口径。

### 2.5 E2E 结果

真实 8081 + 3307 环境，问题“她最近吃药怎么样？”：

首轮（种子数据刚导入）：

```text
结论：她近14天依从率85.7%，有2次疑似漏服。
依据：近14天应服42剂，已确认36剂，疑似漏服2次。
```

随后当日 08:00 的两次待服剂次被调度器判为超时，生成 2 条疑似语音记录；再次查询为：

```text
结论：她近14天依从率85.7%，有4次疑似漏服。
依据：近14天应服42剂，已确认36剂，疑似漏服4次。
```

两种结果都不丢种子台账中的 2 次漏服；85.7% 保持稳定（36/42），说明「台账 + 实时语音记录」已统一到同一口径，且未重复计算已关联语音记录的剂次。

工具：`record.adherence`。

---

## 三、问题 2：缓存命中补发 evidence

### 3.1 根因

流式缓存命中分支直接调用 `emitAnswer(cachedBody, sink)`，只发 `meta/reset/delta/done`，不经过主路径的 `EVENT_EVIDENCE`；缓存本身也只保存答复文本与 provider，没有引用信息。

### 3.2 修复

1. `AgentAnswerCache.Cached` 增加 `evidence` 字段；
2. 新增 `put(key, reply, provider, evidence)`，同步与流式通道写入缓存时保存 `AgentEvidenceChain.build(...)`；
3. 新增 `AgentEvidenceChain.forCached(plannedTools, cachedEvidence)`：
   - 有缓存证据 → 原样复用；
   - 旧缓存无证据 → 把本轮计划工具标为 `cached`，生成结构完整的空证据；
4. `emitAnswer` 增加带证据的重载：`meta → reset → delta* → evidence → done`；
5. 缓存命中分支调用该重载，并把 `evidenceChain` 一并放进 `done` 数据，保证前端无论读事件还是读终态都能拿到依据。

### 3.3 代码位置

- [AgentAnswerCache.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentAnswerCache.java#L57-L104)
- [AgentEvidenceChain.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentEvidenceChain.java#L42-L67)
- [CareAgentService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/CareAgentService.java#L419-L429)
- [CareAgentService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/CareAgentService.java#L621-L633)

### 3.4 验证用例

- `AgentAnswerCacheTest`：
  - 四参写入后命中，`evidence` 原样返回；
  - 旧三参写入仍可用，`evidence` 为空。
- `AgentEvidenceChainTest`：
  - 缓存有证据时优先复用；
  - 旧缓存无证据时生成 `status=cached` 的工具列表与通过的校验结论。

### 3.5 E2E 结果

同一问题连续两次 SSE 请求（第二次命中语义缓存）：

```text
event:meta
event:reset
event:delta ...（若干）
event:evidence
event:done
```

第二次 `meta/done` 中 `"cached":true`，`evidence` 负载仍包含：

```json
{
  "tools": [{"name": "knowledge.search", "title": "用药护理知识库", "status": "success"}],
  "citations": [
    {"title": "皮肤压疮早发现", "reviewedAt": "2026-11-14", "stale": false},
    {"title": "防压疮垫怎么选", "reviewedAt": "2026-12-03", "stale": false},
    {"title": "伤口与压疮感染怎么识别", "reviewedAt": "2026-12-03", "stale": false}
  ],
  "verification": {"passed": true}
}
```

缓存命中不再丢证据。

---

## 四、问题 3：知识复核页滚动加载

### 4.1 根因

`KnowledgeReview.vue`（错题本与成长档案）把接口返回的全部错题一次性 `v-for` 渲染。错题多时首屏要挂大量可展开卡片，且没有“继续加载”的交互。

### 4.2 修复

1. 新增可复用组合式函数 `useIncrementalList(source, pageSize=8)`：
   - `visibleItems`：当前已渲染的前 N 条；
   - `hasMore`：是否还有未渲染数据；
   - `loadMore`：追加一页；
   - `reset`：重新加载时回到首屏数量。
2. `KnowledgeReview.vue`：
   - 列表改为渲染 `visibleItems`；
   - 列表底部增加哨兵，`IntersectionObserver`（`rootMargin: 200px`）进入视口自动追加；
   - 追加后若哨兵仍在视口内，重新 observe，实现连续滚动加载；
   - 保留“继续加载（已显示 X / Y 条）”按钮，兼容键盘操作与不支持 `IntersectionObserver` 的环境；
   - 全部加载后显示“已加载全部 N 条复核内容”；
   - 重新加载/重练提交后 `reset()`，避免停留在旧位置；
   - 组件卸载时断开 observer，避免内存泄漏。

### 4.3 代码位置

- [useIncrementalList.js](file:///e:/ICT/Medical/ylysh-web/src/composables/useIncrementalList.js)
- [KnowledgeReview.vue](file:///e:/ICT/Medical/ylysh-web/src/views/KnowledgeReview.vue#L60-L130)
- [KnowledgeReview.vue](file:///e:/ICT/Medical/ylysh-web/src/views/KnowledgeReview.vue#L193-L222)

### 4.4 验证用例

`useIncrementalList.test.js` 4 条：

- 20 条数据、页大小 8：首屏 8 → 16 → 20，`hasMore` 正确翻转，加载完再调用返回 false；
- 数据少于一页：直接全部展示，不显示加载更多；
- `reset()` 回到首屏 8 条；
- 非法页大小回退为 8。

### 4.5 构建结果

```text
Test Files  28 passed (28)
Tests       208 passed (208)
vite build  ✓ built in 14.59s
```

---

## 五、全流程回归

| 验证 | 命令 | 结果 |
| --- | --- | --- |
| 后端全量 | `mvn -o test` | **692 run / 0 failures / 0 errors / 2 skipped** |
| 前端单测 | `npm test` | **208 passed（28 files）** |
| 前端构建 | `npm run build` | 成功，dist 已同步到 static |
| 基线评测 | `pwsh -File scripts/agent-baseline/run.ps1` | **hit@1/3/5=100%，MRR=100%，toolPass/factPass=100%，failedGates=0** |
| 依从率 E2E | `/api/agent/chat` | 85.7%；种子 2 次，运行中随超时动态增加至 4 次 |
| 缓存证据 E2E | `/api/agent/chat/stream` 连续两次 | 第二次命中缓存仍发 `evidence` |

新增测试 10 条：

- 后端 6 条：`MedicationMetricsTest` 2、`AgentAnswerCacheTest` 2、`AgentEvidenceChainTest` 2；
- 前端 4 条：`useIncrementalList.test.js` 4。

三处修复互不影响：依从率只改统计口径；缓存证据只改缓存结构与流式事件；滚动加载只改前端列表渲染。全量回归未出现新增失败。

---

## 六、残余说明

- 台账中 `STATUS_SKIPPED`（医嘱跳过）仍计入应服分母但不计入分子，因此会轻微拉低依从率；若业务要求“医嘱跳过不算漏服”，可后续把 skipped 从分母剔除，需产品确认。
- 滚动加载采用前端增量渲染，接口仍一次性返回完整列表；若后续错题量达到数千条，建议改为后端 `limit/offset` 分页，复用当前组合式函数即可。
- 缓存证据包含知识引用，可能包含已过期条目的 `stale=true` 标记；前端展示时应继续按该标记提示复核日期。

---

## 七、结项复核记录（2026-12-04 13:13–13:20）

复核口径：不改动业务代码，只确认三个 P1 的修复仍在位、重新执行针对性验证与全量回归，并记录结论。

### 7.1 问题定位与根因复核

| # | 代码位置 | 触发条件 | 影响范围 | 根因 | 状态 |
| ---: | --- | --- | --- | --- | --- |
| 1 | `MedicationMetrics.of(records, due, ledgerTaken, ledgerMissed)`；`AgentToolRegistry.adherence` | `dose_task` 中存在 `record_id IS NULL` 的 TAKEN/MISSED 剂次 | 对话依从率、摘要、风险巡检 | 旧口径只统计 `VoiceRecord`，台账结果被忽略 | 已修复（代码在位） |
| 2 | `AgentAnswerCache.Cached.evidence`；`AgentEvidenceChain.forCached`；`CareAgentService` 缓存分支与 `emitAnswer` 重载 | 同一/语义相同问题在缓存 TTL 内二次请求 | 流式证据面板、`done.evidenceChain` | 缓存只保存答复文本；命中分支不经过 evidence 主路径 | 已修复（代码在位） |
| 3 | `useIncrementalList.js`；`KnowledgeReview.vue` 列表与哨兵 | 账号错题数超过单页（8 条） | `/kg/review` 首屏渲染量、滚动交互、卸载清理 | 旧实现一次性 `v-for` 全量渲染，无增量加载 | 已修复（代码在位） |

### 7.2 针对性验证（重新执行）

```powershell
mvn -o "-Dtest=MedicationMetricsTest,AgentAnswerCacheTest,AgentEvidenceChainTest" test
npx vitest run src/composables/useIncrementalList.test.js
```

| 测试类 | 用例数 | 结果 |
| --- | ---: | --- |
| `MedicationMetricsTest` | 8 | 8/8 通过 |
| `AgentAnswerCacheTest` | 2 | 2/2 通过 |
| `AgentEvidenceChainTest` | 5 | 5/5 通过 |
| `useIncrementalList.test.js` | 4 | 4/4 通过 |

合计 **19/19 通过，0 失败**。

### 7.3 端到端复核

| 验证点 | 实测 |
| --- | --- |
| 依从率问答 | `code=0`：“近14天依从率85.7%，应服42剂，已确认36剂，疑似漏服4次” |
| 依从率口径 | 分母稳定 42；种子漏服 2 次未丢失，另 2 次为当日调度超时动态产生 |
| 首次 SSE | `meta → step → reset → delta* → evidence → done`，证据包含 citations/verification |
| 二次 SSE（命中缓存） | `meta → reset → delta* → evidence → done`，`cached=true`，证据未丢失 |
| 滚动加载浏览器验证 | Edge/Chrome 各 6 项，**12/12 通过**（含目标缺失、滚动中断异常场景） |

### 7.4 全量回归（重新执行）

| 验证 | 命令 | 结果 |
| --- | --- | --- |
| 后端全量 | `mvn -o test` | **692 run / 0 failures / 0 errors / 2 skipped，BUILD SUCCESS** |
| 前端单测 | `npm test` | **208 passed（28 files），0 failed** |
| 前端构建 | `npm run build` | 成功，dist 已同步 static/target |
| 滚动浏览器回归 | `npm run test:scroll` | **12/12 通过，退出码 0** |

### 7.5 复核结论

1. 三个 P1 的修复代码均仍在位，针对性用例与 E2E 均复现预期行为；
2. 全量后端 692、前端 208、构建与浏览器滚动回归全部通过，未发现新增失败；
3. 本轮未修改任何业务代码，不存在因复核引入的副作用；
4. 三个 P1 维持“已修复、已验证、可结项”状态。