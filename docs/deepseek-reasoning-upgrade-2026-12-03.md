# DeepSeek 开源推理项目拆解与照护智能体推理能力强化方案

> 执行日期：2026-12-03
> 目标：以 DeepSeek 近期开源的推理模型与智能体工程为参照，补齐现有照护智能体在推理通道、自校验、长程上下文与工具联动上的短板。
> 结论口径：技术分析基于本地克隆源码与官方 README；能力提升以现有后端回归和新增单元测试为证据，不外推为医学正确性提升。

---

## 一、检索范围与筛选结果

检索入口：GitHub `deepseek-ai` 组织，按最近更新时间排序（GitHub API，2026-12-03）。

### 1.1 与"推理 / 智能体"直接相关的仓库

| 仓库 | 规模 | 最近更新 | 方向 | 本次用途 |
| --- | ---: | --- | --- | --- |
| `deepseek-harness` | 290k★ | 2026-11-28 | 全插件式 Agent Harness，turn/step 生命周期、prompt 装配、压缩、工具执行、目标与子智能体 | **主参照**，拆解推理循环与工程约束 |
| `dsh-superagent-prototype` | 25k★ | 2026-11-03 | 主动型编码智能体原型：路由/执行器分工、授权、prompt 分层、长任务恢复 | **主参照**，拆解 prompt 范式与长任务执行 |
| `awesome-deepseek-agent` | 6.5k★ | 2026-09-17 | DeepSeek V4-Pro / V4-Flash 在主流 Agent 工具中的接入指南 | 接入方式与推理强度配置参考 |
| `DeepSeek-Math-V2` | 1.6k★ | 2025-12-01 | 自可验证数学推理：生成器 + 验证器、按验证计算扩展 | **核心范式**，落地答复自校验 |
| `DeepSeek-V3.2-Exp` | 1.7k★ | 2025-11-18 | DeepSeek Sparse Attention（DSA），长上下文训练/推理效率 | 长程上下文方向参考，未直接改代码 |
| `DeepSeek-R1` | 92k★ | 2025-06-27 | 推理模型与蒸馏系列，RL 激发长思考链 | 推理模型调用方式参考 |
| `DeepSeek-OCR-2` / `DeepSeek-OCR` | 3.6k★ / 24k★ | 2026-02 / 2026-01 | 视觉因果流、上下文光学压缩 | 多模态取证与上下文压缩方向参考 |
| `Engram` | 4.8k★ | 2026-01-14 | 条件记忆与可扩展查表稀疏化 | 长期记忆方向参考 |
| `DeepSeek-Prover-V2` | 1.3k★ | 2025-07-18 | 子目标分解与定理证明 | 任务分解方向参考 |
| `DeepSeek-V3` | 105k★ | 2025-08-28 | MoE 基座模型 | 模型能力背景 |

### 1.2 筛选标准

1. **聚焦 AGI / 智能体推理**：优先 Harness、Superagent、Math-V2；基础设施类（DeepGEMM、FlashMLA、3FS、DeepEP）不纳入本次拆解。
2. **可复用性**：优先能映射到现有 Java 照护智能体的机制，而不是需要重训模型或更换推理框架的能力。
3. **可验证性**：优先有明确文档、契约测试或可运行代码的仓库，避免只停留在论文结论。

### 1.3 本地克隆

克隆目录：`e:\ICT\research\deepseek-reasoning\repos\`

| 仓库 | 克隆方式 | 实际拆解内容 |
| --- | --- | --- |
| `deepseek-harness` | `--depth 1 --filter=blob:none --sparse`，仅检出 `docs`、`.agents/notes` 与核心包 | `core/agent-loop`、`core/system-prompt`、`compaction`、`guard`、`goal`、`plan`、`todo`、`skill`、`subagent`、`llm` |
| `dsh-superagent-prototype` | 完整浅克隆 | `docs/000-philosophy`、`003-execution`、`004-prompts`、`prompts/*.md` |
| `DeepSeek-V3.2-Exp` | 完整浅克隆 | README 与推理 demo 结构（DSA 说明） |
| `DeepSeek-Math-V2` | 完整浅克隆 | README（自可验证推理）与输出样例结构 |
| `DeepSeek-R1` | 完整浅克隆 | README（推理模型与蒸馏说明） |

---

## 二、核心技术方案拆解

### 2.1 智能体推理逻辑：turn / step 双层状态机

`deepseek-harness` 把一次用户请求拆成 **turn → step** 两层：

- **turn**：从一次用户输入到最终停止，期间可包含多个 step；
- **step**：一次"准备请求 → 模型生成 → 工具执行 → 结果回填"的完整循环；
- **inbox**：用户消息、steering、目标轮次统一进入队列，按"下一步输入 + 一条排队提示"原子领取；
- **pre-step waterfall**：在请求派生之前允许插件拒绝或改写这一步，拒绝的输入退回队列而不是丢失；
- **取消语义**：已经推给用户的流式文本不撤回，未派发的工具调用补 `ABORTED_BEFORE_DISPATCH` 结果，保证历史可重放。

对应源码：`packages/core/agent-loop/src/agent.ts`、`inbox.ts`，文档 `docs/agent-lifecycle.md`。

**可复用点**：现有 `CareAgentService` 已有 ReAct 多轮（`MAX_ROUNDS=3`）与重复调用复用，但缺少"输入退回队列""未派发调用补结果""请求派生前置拦截"这三个可重放契约。照护场景下，超时或降级时最容易出现"工具调用了一半、上下文对不上"的问题，这三条是后续 P1 的直接改造点。

### 2.2 思考链构建：从"让模型想"到"让模型可验证地想"

`DeepSeek-Math-V2` 的核心不是更长的 CoT，而是 **生成器 + 验证器**：

1. 生成器先产出候选推理；
2. 验证器检查推理的完备性与严谨性；
3. 生成器被激励在定稿前自行发现并修复问题；
4. 验证计算可以单独扩展，用来标注"难以验证"的新样本，持续缩小生成-验证差距。

`deepseek-harness` 在工程侧对应三件事：

- `packages/core/agent-loop` 把 `reasoningEffort` 作为每一步的模型选择字段，支持按步调整；
- 适配器负责 `reasoning_content` 与最终答复的分离，避免思考过程混入用户可见文本；
- `packages/experimental/cot-translation` 展示了对思考链做"翻译/呈现"而不是直接外露的边界。

**可复用点**：现有 Agent 只有生成，没有独立的校验角色。数字校验 `GroundingGuard` 只回答"数字有没有出处"，回答不了"有没有答到点上、有没有漏掉预警、有没有越界断言"。因此本次把 Math-V2 的"生成-校验-修订"落到答复定稿链路。

### 2.3 长程推理优化：压缩、预算与循环护栏

`deepseek-harness` 的长程能力由四个独立机制拼成，而不是一个"更大的上下文窗口"：

| 机制 | 做法 | 来源 |
| --- | --- | --- |
| 压力触发压缩 | 触发阈值 `floor(min(W×0.8, W−O−B))`，默认保留最近 16% 的 `W−O` 原文 | `packages/compaction/compaction-basic` |
| 工具结果先行裁剪 | 先裁超大工具输出，能省一次摘要模型调用 | `packages/compaction/compaction-tool-result-pruner` |
| 摘要复用热前缀 | 摘要请求重放系统提示与阴影区消息，尽量命中 provider 前缀缓存 | `compaction-basic/README.md` |
| 循环护栏 | 同一工具 + 同一参数连续重复在第 3/5/8 次给出建议性提醒，不阻断合法重试 | `packages/guard/repeat-tool-reminder` |
| 目标轮次 | `goal-round-driver` 在空闲时自动续跑目标，轮次上限由目标定义，耗尽记录 blocker | `packages/goal/goal-round-driver` |

`DeepSeek-V3.2-Exp` 的 DSA 则从模型侧解决长上下文效率：细粒度稀疏注意力在几乎不损失质量的前提下降低长文本训练/推理成本。它属于模型/推理框架层能力，现有 Java 服务无法直接复用，但说明了"长程能力 = 上下文管理 + 模型侧效率"两条腿。

**可复用点**：现有 `AgentMemoryStore` 只按固定轮数（6 轮）压缩，且摘要上限 400 字；`AgentToolCallGuard` 只有 6000 字截断和重复调用复用，没有"压力触发""先裁后摘""重复升级提醒"。本次先补自校验与推理通道，压缩与护栏列为 P1。

### 2.4 工具调用联动：schema、可见性与执行模式

`deepseek-harness` 的工具链路有三条硬约束：

1. **模型可见 ⟺ 已记录**：任何进入模型请求的内容都必须能从 session log 重建；
2. **system prompt 与工具 schema 一起装配**：`system-prompt/assemble` 接收本步的 `ToolStep`，工具 guidance 随工具可见性一起出现或消失；
3. **执行模式分类**：工具调用按 `executionMode` 分为可并行、需屏障、需串行；只读并行、写操作串行，结果按模型给出的顺序回填。

`dsh-superagent-prototype` 进一步把"角色"拆开：主会话只做路由（≤30 词的路由备注），执行器读原始来源、判断范围、实现与验证；执行器无人值守，因此拿不到 `ask_user_question`、`present` 这类需要人的工具。

**可复用点**：现有 `AgentToolSelector` 已做渐进式工具披露（默认 12 个），`executeRound` 已做只读并行/写串行与顺序回填，`AgentToolCallGuard` 已做重复签名复用。缺口在"工具 guidance 与可见性绑定"和"路由/执行角色分离"，前者可低成本补齐，后者与当前单智能体定位不符，暂不引入。

---

## 三、可复用点提炼

| # | 机制 | 来源 | 复用方式 | 适配成本 |
| --- | --- | --- | --- | --- |
| 1 | `reasoning_effort` 按步配置 | Harness agent-loop | `LlmProperties` 增加推理强度，请求体按需发送 | 低，已实施 |
| 2 | `reasoning_content` 与正文分离 | Harness LLM 适配器 | `ChatResult` 增加 `reasoning` 字段，只解析不外露 | 低，已实施 |
| 3 | 生成-校验-修订 | DeepSeekMath-V2 | 新增 `AgentReasoningVerifier`，定稿前复核并按数字校验决定是否采纳修订 | 中，已实施 |
| 4 | 推理协议写进系统提示 | Superagent `004-prompts` | `AgentPrompt` 增加"取数前明确证据、定稿前自检"两条 | 低，已实施 |
| 5 | 压力触发压缩 + 先裁后摘 | Harness compaction | 在 `AgentMemoryStore`/`AgentToolCallGuard` 上增加 token 压力与分级裁剪 | 中，P1 |
| 6 | 重复工具调用升级提醒 | Harness repeat-tool-reminder | 现有签名复用之外，第 3/5 次注入"换方法或收尾"提示 | 低，P1 |
| 7 | 工具 guidance 随可见性绑定 | Harness system-prompt | `toolSchemas` 裁剪时同步裁剪提示段 | 中，P1 |
| 8 | 目标轮次驱动 | Harness goal-round-driver | 为长任务（如周报生成、批量随访）引入轮次预算与 blocker | 高，P2 |
| 9 | 子智能体/团队协作 | Harness subagent/team | 与当前单智能体产品定位不符 | 暂不引入 |
| 10 | DSA 稀疏注意力 | DeepSeek-V3.2-Exp | 模型/推理框架侧能力，服务端不可直接改 | 不适用 |

---

## 四、现有 Agent 的差距分析

| 维度 | 现状 | 差距 | 证据 |
| --- | --- | --- | --- |
| 推理模型通道 | 只发送 `messages/tools/temperature`，只解析 `content` | 未利用 `reasoning_effort`，推理模型的 `reasoning_content` 被丢弃 | [LlmClientService.java](../src/main/java/com/example/ylysh/service/LlmClientService.java) |
| 自校验 | 生成后只做数字存在性/归属校验；不通过才定向重写 | 没有独立的"是否答到点上、是否漏证据、是否越界"复核 | [GroundingGuard.java](../src/main/java/com/example/ylysh/agent/GroundingGuard.java)、`finalizeReply` |
| 长程上下文 | 固定 6 轮 + 400 字摘要；工具结果 6000 字截断 | 无 token 压力触发、无先裁后摘、摘要不区分任务状态 | [AgentMemoryStore.java](../src/main/java/com/example/ylysh/agent/AgentMemoryStore.java)、[AgentToolCallGuard.java](../src/main/java/com/example/ylysh/agent/AgentToolCallGuard.java) |
| 工具循环 | 重复签名复用上次结果，`MAX_ROUNDS=3`、`MAX_TOOL_CALLS=8` | 无"重复第 N 次"升级提醒，无目标轮次预算 | [CareAgentService.java](../src/main/java/com/example/ylysh/agent/CareAgentService.java) |
| Prompt 装配 | 字符串拼接 + 版本号/变更记录 | 无分节注册、无"工具可见性绑定 guidance" | [AgentPrompt.java](../src/main/java/com/example/ylysh/agent/AgentPrompt.java) |
| 角色分工 | 单智能体，规则意图规划 + 模型自主选工具 | 无路由/执行分离，无子智能体 | `AgentIntentPlanner`、`CareAgentService` |

---

## 五、已实施的推理能力升级（P0）

### 5.1 推理模型通道

- `LlmProperties` 新增 `reasoningEffort`，对应配置 `agent.llm.reasoning-effort` / 环境变量 `AGENT_LLM_REASONING_EFFORT`。
- 只有显式配置时才向请求体写入 `reasoning_effort`，普通对话模型不受影响。
- `LlmClientService.doChat` 解析 `message.reasoning_content` 到 `ChatResult.reasoning`，与正文分离，避免内部思考被直接展示给家属。
- `/llm/status` 暴露当前推理强度，便于运维核对。

### 5.2 生成-校验-修订

新增 [AgentReasoningVerifier.java](../src/main/java/com/example/ylysh/agent/AgentReasoningVerifier.java)：

1. 输入：用户问题、本轮工具证据、答复草稿、已有数字校验结果、角色；
2. 复核器按 `AgentPrompt.VERIFY_PROMPT` 输出严格 JSON：`{"pass":..., "issues":[...], "revised":"..."}`；
3. 只有 `pass=false` 且给出修订稿时才尝试替换；
4. 修订稿必须重新通过 `GroundingGuard`，且不得比原答复更差；
5. 复核失败、超时、JSON 解析失败一律保留原答复。

接入点在 `CareAgentService.finalizeReply`：数字校验与模板兜底之后、响应组装之前。新增通道标记 `· 自检修正`，便于轨迹与前端区分。

### 5.3 提示词推理协议

`AgentPrompt` 升级到 `2026-12-03.1`，在原有 9 条规则后新增：

- 第 10 条：取数前明确"问的是哪一件事、需要哪些证据、哪条缺失时直接说没查到"；
- 第 11 条：定稿前自检结论、数字归属、越界断言与长度，自检过程不展示给用户。

新增 `VERIFY_PROMPT` 作为复核器唯一提示词来源，与主提示同版本管理。

### 5.4 配置与回退

```yaml
agent:
  llm:
    # 推理模型才配置；普通对话模型留空
    reasoning-effort: ${AGENT_LLM_REASONING_EFFORT:}
care:
  agent:
    reasoning:
      # 关闭后完全回到改造前行为，不额外调用模型
      verify-enabled: ${CARE_AGENT_REASONING_VERIFY:true}
```

回退路径：

1. 关闭 `verify-enabled` → 定稿链路与改造前一致；
2. 不配置 `reasoning-effort` → 请求体不带该字段；
3. 复核模型不可用 → `verify` 捕获异常并返回"通过且不修订"；
4. 修订稿数字校验不通过 → 不采纳，保留原答复。

---

## 六、预期能力提升与验证

### 6.1 预期提升

| 能力 | 改造前 | 改造后 | 说明 |
| --- | --- | --- | --- |
| 复杂问答的推理预算 | 固定 temperature + max_tokens | 可按模型配置 `reasoning_effort` | 需要模型侧支持，未配置时不生效 |
| 答复完整性 | 数字校验通过即交付 | 额外检查是否答到点上、是否漏关键证据、是否越界 | 复核器不引入新事实 |
| 修订安全性 | 仅数字校验 | 修订稿必须再次通过数字校验且不倒退 | 防止"越改越离谱" |
| 可观测性 | 只有事实校验与工具轨迹 | 新增 `· 自检修正` 通道标记；`/llm/status` 暴露推理强度 | 便于质量复盘 |
| 故障隔离 | 大模型失败降级规则引擎 | 复核失败不影响主链路 | 默认静默回退 |

### 6.2 验证证据

- 新增 `AgentReasoningVerifierTest`：6 条，覆盖采纳安全修订、`pass=true` 不替换、拒绝编造数字、JSON 损坏、功能关闭、无证据跳过。
- 新增 `LlmClientServiceReasoningTest`：3 条，覆盖 `reasoning_effort` 发送时机、`reasoning_content` 解析、状态字段。
- 后端全量：`mvn -o test` → **662 通过，2 跳过，0 失败**（2026-12-03 13:25）。
- 现有全量用例未回退；新增与既有测试合计 662 通过、2 跳过。

复现命令：

```powershell
cd e:\ICT\Medical
& ".\.deploy\tools\apache-maven-3.9.9\bin\mvn.cmd" "-o" "-Dtest=AgentReasoningVerifierTest,LlmClientServiceReasoningTest" "test"
& ".\.deploy\tools\apache-maven-3.9.9\bin\mvn.cmd" "-o" "test"
```

---

## 七、后续改造建议（P1 / P2）

### P1：长程上下文与循环护栏

1. **压力触发压缩**：在 `AgentMemoryStore` 增加 token 估算与阈值（先按字符近似），超过阈值才压缩；压缩摘要采用"主诉求 / 关键事实 / 待办 / 下一步"结构，而不是一段自由文本。
2. **先裁后摘**：`AgentToolCallGuard` 从固定 6000 字截断升级为"按工具类型分级裁剪"，照片 OCR、周报等大结果先裁剪再进上下文。
3. **重复调用升级提醒**：在现有签名复用之外，第 3 次重复注入"检查上次结果、换方法或收尾"的建议性提示，不阻断合法重试。
4. **工具 guidance 绑定可见性**：`toolSchemas` 裁剪工具时，同步裁剪只属于该工具的提示段，避免"工具没下发、提示还在"。

### P2：长任务与目标轮次

1. 为周报生成、批量随访等长任务引入 `goal` 状态与轮次预算，轮次耗尽记录 blocker，而不是无限 ReAct。
2. 评估是否需要"路由 / 执行"分离：当前单智能体 + 角色追加段已能满足家属端问答；只有在引入多任务并发（如同时处理多个老人）时，才值得拆出执行器。

### 不引入

- 子智能体、团队协作、DSA 稀疏注意力、模型微调：与当前 Java 服务边界或产品定位不匹配，列为观察项。

---

## 八、风险与边界

1. **复核器不是医学判断**：它只检查"是否答到点上、是否有证据、是否越界"，不判断医学正确性，也不替代人工抽检。
2. **额外模型调用**：自校验默认开启，会增加一次轻量模型调用；对时延敏感的场景可关闭 `verify-enabled`。
3. **修订采纳仍依赖数字校验**：如果工具没有声明 `facts`，修订稿只能做存在性校验，无法发现"指标串位"；这类工具应优先补 `facts` 声明。
4. **推理强度依赖模型支持**：`reasoning_effort` 只在支持该字段的模型上生效；不支持的模型必须留空，否则可能直接返回 400。
5. **克隆仓库仅作研究**：`research/deepseek-reasoning` 不进入构建产物，不引入任何运行时依赖；借鉴的是工程契约与提示词范式，不是复制代码。

---

## 九、参考索引

- 本地源码：`e:\ICT\research\deepseek-reasoning\repos\deepseek-harness\packages\core\agent-loop\README.md`
- 本地源码：`e:\ICT\research\deepseek-reasoning\repos\deepseek-harness\packages\core\system-prompt\README.md`
- 本地源码：`e:\ICT\research\deepseek-reasoning\repos\deepseek-harness\packages\compaction\compaction-basic\README.md`
- 本地源码：`e:\ICT\research\deepseek-reasoning\repos\deepseek-harness\packages\guard\repeat-tool-reminder\README.md`
- 本地源码：`e:\ICT\research\deepseek-reasoning\repos\dsh-superagent-prototype\docs\004-prompts.md`
- 官方仓库：`https://github.com/deepseek-ai/deepseek-harness`
- 官方仓库：`https://github.com/deepseek-ai/DeepSeek-Math-V2`
- 官方仓库：`https://github.com/deepseek-ai/DeepSeek-V3.2-Exp`