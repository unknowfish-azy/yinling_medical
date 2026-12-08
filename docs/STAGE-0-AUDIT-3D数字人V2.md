# 灵犀守护 V2.0 · Stage 0 架构审计报告

| 项目 | 内容 |
| --- | --- |
| 审计名称 | 灵犀守护 3D 智能数字伙伴 V2.0 前期准备与架构审计（Stage 0） |
| 审计对象 | 主项目仓库 `e:\ICT\Medical`（本地 main = `4dae4bc`）及其远端 AtomGit / GitHub / ssh-server、已部署系统 `http://47.110.73.0` |
| 审计日期 | 2026-12-08 |
| 执行方式 | 只读取证：Shell 命令（git / Invoke-WebRequest / python 解析 GLB）、Glob、Grep、Read；两个只读探查代理（前端链路、后端能力） |
| 代码改动 | **本审计未改动任何文件**。注意：审计期间工作区存在**并发产生的未提交改动**（见 §1.3），非本审计所为 |
| 取证口径 | 以**当前工作区**内容为准（含未提交改动），非纯 HEAD 快照；差异已在 §1.3 列明 |
| 计划依据 | 《灵犀守护_3D智能数字伙伴设计与开发实施方案_V2.0.md》第 3 章 3.1 Stage 0 |
| 口径声明 | 所有结论均标注 `文件:行号` 或可复核命令；计划文档中与仓库实际情况不符之处，已在 §9 逐条列出 |

---

## 0. 结论摘要

1. **技术栈与计划一致**：前端 Vue 3.5.13 + Vite 6.0.7 + three 0.187.0 + Element Plus；后端 Spring Boot 3.3.5 / Java 17（`ylysh-web/package.json:9,15`、`pom.xml:15-19,24-28`）。
2. **3D 数字人已有落地基础，不是从零开始**：`DigitalHumanGLB.vue`（GLB 形态键驱动）、`Avatar3D.vue` + `three/agentAvatar3d.js`（程序化 3D 兜底，含眨眼/摇摆/口型）、`AgentAvatar.vue`（2D 轻量版）、`AiRobot.vue`（全局常驻机器人，App.vue 挂载）。
3. **关键硬缺口**：唯一外部模型 `public/digital-human/elder-female.glb` **没有骨架（skin）与骨骼动画**，5 个动作片段全部只驱动 4 个形态键（Mouth_Open / Mouth_Smile / Blink / Brow_Raise）。因此计划要求的「自然呼吸、头部/身体微动、丰富情绪」在该资产上**无法实现**，必须重做资产（详见 §7）。
4. **嘴型与动画存在互相覆盖的缺陷**：`DigitalHumanGLB.tick()` 每帧把 `MORPH.mouthOpen` 写成 `lipLevel`（`DigitalHumanGLB.vue:141`），而 `speaking` 片段本身也含 Mouth_Open 轨道（0.00~0.90），后者被逐帧覆盖，实际不生效。
5. **降级链路存在断点**：`DigitalHumanGLB` 抛出 `unsupported` 后，`DigitalHumanPreview.vue:44-50` 只显示一行文字，没有接管到 `Avatar3D`；而 `GuardianSpace` 内 Avatar3D → GuardianAvatar 的降级是闭环的（`GuardianSpace.vue:123-124`）。
6. **数字人状态没有统一状态源**：`state` 分散在 5+ 个页面/组件内部，无 Pinia/Vuex（`package.json` 无 pinia/vuex 依赖），`AgentRole` 由后端 `/api/agent/roles` 下发。V2.0 需要引入单一状态源，否则「说话/聆听/思考/提醒」四类事件无法一致驱动。
7. **语音与工具调用后端能力真实可用**：TTS/ASR/OCR 为真实华为云集成，LLM 走 `java.net.http.HttpClient`，MCP 有 `tools/call`，工具注册表 25 个工具；但 dev profile 下 `AGENT_LLM_ENABLED=false`、`HUAWEI_AK/SK` 为空，默认是演示态。
8. **计划文档与实际不符（需修订）**：§1 称「三种模型并存」「GLB 生成三张预览海报置于 public/digital-human/posters」，实测 `public/digital-human/` 下**只有 `elder-female.glb` 一个文件**，无 posters、无另外两种模型。

---

## 1. 项目基线确认与三端/部署核验

### 1.1 三个核心地址的基线状态

| 地址 | 角色定位 | 本次核验结果 | 是否可作为唯一实际依据 |
| --- | --- | --- | --- |
| AtomGit 项目仓库（`origin` = `git@atomgit.com:your-org/yinling_medical.git`） | 主项目代码仓库 | `git ls-remote origin main` = `4dae4bc`，与本地 `main` **完全一致** | ✅ 是 |
| GitHub 项目仓库（`unknowfish-azy/yinling_medical`） | 代码与版本历史参考 | **本次不可达**：仓库本地配置 `http.https://github.com.proxy=http://127.0.0.1:7890`，该代理端口无监听（`Test-NetConnection 127.0.0.1 -Port 7890` = False），直连 HTTPS 被重置（curl error 56） | ⚠️ 待网络恢复后补核 |
| 灵犀守护系统登录页面 `http://47.110.73.0/login` | 已部署系统参考基准 | HTTP 200，返回 SPA `index.html`（标题「灵犀守护 · 家属看板」）；`/digital-human/elder-female.glb` 亦 200（937,412 B，`application/octet-stream`） | ✅ 是 |

> 说明：计划要求「将 GitHub 仓库克隆到本地」。本机 `e:\ICT\Medical` 已配置同一 GitHub remote 且与 AtomGit 同步，为避免产生重复副本，本次未重复 clone；GitHub 端内容核验受网络阻塞，已如实记入待办（§10）。

### 1.2 已部署系统与仓库内容比对

抓取线上入口与各懒加载分块（共 80 个 JS 分块，约 3.57 MB 文本）后比对功能标记：

| 功能标记 | 线上 | 本地 HEAD（4dae4bc） | 判定 |
| --- | --- | --- | --- |
| `digital-human-preview` 路由 | 有 | 有 | 一致 |
| `elder-female.glb` 引用 | 有 | 有 | 一致 |
| `用药使用说明` / `usageInstructions` | 有 | 有 | 一致 |
| `Avatar3D`（经 Minified 属性名） | 有 | 有 | 一致 |
| `guardian-twin-showcase` | 无 | 页面与路由均**未提交**（untracked + router 未提交 diff，§1.3） | 一致（预期缺失） |
| 主包文件名 | `index-B5rcS1Iw.js` | 本地 dist 为 `index-B2NYB-7W.js`（81 分块） | **不一致**：线上是较早一次构建产物 |

**结论**：已部署系统内容与当前 HEAD 的功能集合基本对应（差异仅来自未提交的新文件），但**线上不是最新 HEAD 的构建产物**，本地 `ylysh-web/dist` 与线上分块集合不同。V2.0 上线前需以 HEAD 重新构建并核对分块哈希。

### 1.3 仓库工作区卫生（重要）

`git status --porcelain` 当前有 156 项变更，除构建产物（`ylysh-web/dist/**`、`target/**`、`src/main/resources/static/assets/**` 旧哈希删除 + 新哈希新增）外，还包含**并发产生的业务代码改动**（非本审计所为，疑似另一会话/Codex 正在并行修改）：

| 文件 | 未提交改动 | 内容 |
| --- | --- | --- |
| `src/main/java/com/example/ylysh/common/GlobalExceptionHandler.java` | +5 行 | `handleBadRequest` 增加 `@ResponseStatus(HttpStatus.BAD_REQUEST)`，使参数错误返回真实 400（对应 V09「非法 JSON 必须被拒绝」） |
| `ylysh-web/src/router/index.js` | +7 行 | 新增 `/guardian-twin-showcase` 路由（`GuardianTwinShowcase.vue`，standalone） |
| `src/main/resources/static/index.html` | ±1 行 | 指向新构建的 `index-B2NYB-7W.js` |

**影响与建议**：
1. 本审计的路由/后端结论取自**含上述改动的工作区**；其中 `/guardian-twin-showcase` 路由即来自该未提交改动，线上部署尚未包含（§1.2 已印证）。
2. 进入 Stage 1 前，需先明确这批并发改动的归属并提交，否则 V2.0 基线会漂移。
3. 建议将 `dist/`、`target/`、`.vite` 纳入 .gitignore，避免构建产物反复污染工作区。

---

## 2. 技术栈核验（与计划 3.2 节对照）

| 层 | 计划要求 | 仓库实测 | 结论 |
| --- | --- | --- | --- |
| 前端框架 | Vue 3 + Vite | Vue 3.5.13、Vite 6.0.7、@vitejs/plugin-vue 5.2.1（`package.json:9,15-16`） | 一致 |
| 3D 引擎 | Three.js | three 0.187.0（`package.json:15`），源码引用集中于 `components/DigitalHumanGLB.vue`、`components/Avatar3D.vue`、`three/agentAvatar3d.js` | 一致 |
| 语言 | —— | **无 tsconfig.json、无 typescript 依赖**，全部为 `.vue` + `.js`（JS-only） | 计划未提及；补记 |
| UI 库 | —— | element-plus 2.9.3 + @element-plus/icons-vue | 补记 |
| 后端 | Spring Boot 3.3.5 | spring-boot-starter-parent 3.3.5、Java 17（`pom.xml:15-19,24-28`） | 一致 |
| 部署 | —— | 根目录 `nginx.conf`（listen 80，SPA fallback，`/backend/` 反代 `api:8080`，SSE 关缓冲、超时 1h）+ `docker-compose.yml`（mysql 8.0 / api …） | 补记；HTTPS 终结在外层网关（`.deploy/server/web/nginx-https.conf.example`） |
| 接口前缀 | —— | 前端开发态用 Vite proxy `/backend` → `:8080`（`vite.config.js:34-43`），生产由 Nginx 同规则转发 | 一致 |

---

## 3. 现有 3D / 数字人资产盘点（实测）

### 3.1 资产文件清单

| 文件 | 大小 | 作用 | 是否被引用 |
| --- | --- | --- | --- |
| `ylysh-web/public/digital-human/elder-female.glb` | 915.4 KB（937,412 B） | 唯一外部 3D 模型（老年女性卡通形象） | 是：`views/DigitalHumanPreview.vue:12`；`components/DigitalHumanGLB.vue` 由父级传入 src |
| `ylysh-web/src/components/DigitalHumanGLB.vue` | —— | GLB 加载 + AnimationMixer + 形态键口型 | 是：`views/DigitalHumanPreview.vue:10` |
| `ylysh-web/src/components/Avatar3D.vue` | —— | 程序化低多边形人像（无外部模型） | 是：`views/GuardianSpace.vue`、`views/RehearsalPractice.vue` |
| `ylysh-web/src/three/agentAvatar3d.js` | —— | Avatar3D 的人体/材质/绑定实现 | 是：`Avatar3D.vue:9` |
| `ylysh-web/src/components/AgentAvatar.vue` | —— | 2D 轻量数字人 | 是：`AiRobot.vue`、`AgentAssistant.vue`、`VoicePlanAssistant.vue`、`RehearsalPractice.vue` |
| `ylysh-web/src/components/AiRobot.vue` | —— | 全局悬浮机器人（2D 头像 + 语音） | 是：`App.vue` |
| `ylysh-web/src/components/RealTalkingHead.vue` | —— | 侧栏说话头像 | 是：`AiRobot.vue` |
| `ylysh-web/src/composables/useLipSync.js` | —— | AnalyserNode 口型幅度 | 是：8 处消费（见 §4.3） |
| `src/main/resources/static/digital-human/elder-female.glb` | 915.4 KB | 后端静态副本 | 是（随 jar 提供） |

> 实测全仓 `.glb/.gltf/.fbx/.obj` 仅上述 1 个模型（另见 `target/classes`、`dist` 副本）。**计划 §1 的「三种模型并存」不成立。**

### 3.2 GLB 实测结构（python 解析 GLB 二进制）

- Mesh：1 个，命名 `DH_ElderFemale`；材质 10 个；节点 1 个。
- **skins：0（无骨骼、无蒙皮）**；extras.targetNames = `["Mouth_Open","Mouth_Smile","Blink","Brow_Raise"]`。
- 动画片段 5 个：`alert / idle / listening / speaking / thinking`，每个仅 1 条通道（target=`weights`，node=0）。

各片段形态键数值范围（实测）：

| 片段 | 帧数 | 时长(s) | Blink | Mouth_Open | Mouth_Smile | Brow_Raise |
| --- | --- | --- | --- | --- | --- | --- |
| alert | 10 | 0.00~0.83 | 0.00~1.00 | 0.00~0.20 | 0.00~0.42 | 0.00~0.33 |
| idle | 20 | 0.00~0.83 | 0.00~1.00 | 0.00~0.20 | 0.00~0.20 | 0.00~0.33 |
| listening | 10 | 0.00~0.83 | 0.00~1.00 | 0.00~0.50 | 0.00~0.50 | 0.00~0.33 |
| speaking | 10 | 0.00~0.83 | 0.00~1.00 | 0.00~0.90 | 0.00~0.20 | 0.00~0.33 |
| thinking | 10 | 0.00~0.83 | 0.00~1.00 | 0.00~0.10 | 0.00~0.20 | 0.00~1.00 |

**解读（重要）**：
- 「眨眼」由所有片段内嵌 Blink 循环承担，不依赖外部驱动 → 基本眨眼可用。
- **没有任何位移/旋转/缩放轨道** → 头部微动、身体摇摆、呼吸起伏在 GLB 上**完全缺失**。
- 所谓 5 个「动作」本质只是 4 个形态键的不同配比，视觉差异有限，不能当作「丰富的面部表情系统」。

### 3.3 现有数字人相关代码缺陷清单

| # | 缺陷 | 证据 | 影响 |
| --- | --- | --- | --- |
| D1 | 嘴型逐帧覆盖片段动画：`tick()` 每帧写 `MORPH.mouthOpen = Math.max(0.25 + …, lipLevel)` | `DigitalHumanGLB.vue:141`（`MORPH.mouthOpen`）、`:134`（`lipLevel`） | `speaking` 片段的 Mouth_Open 轨道（0~0.90）被覆盖，动画失效 |
| D2 | GLB 无骨架 → 无呼吸/微动 | GLB 解析（§3.2） | 计划核心卖点「自然呼吸」无法实现 |
| D3 | WebGL/加载失败仅提示文字，无兜底接管 | `DigitalHumanPreview.vue:44-50` | 低端机直接失去数字人，非闭环 |
| D4 | `reduced-motion` 时停掉 clip 与口型 | `DigitalHumanGLB.vue:206-218` | 无障碍模式下数字人「僵住」，仅剩手动按钮可切换 |
| D5 | 状态未接入对话生命周期 | 状态仅在 `DigitalHumanPreview.vue:22` 内部；`AiRobot`/`GuardianSpace` 各自维护 | 说话/聆听/思考/提醒不会自动切换 |
| D6 | `AgentRole.alert` 4 态、缺 `guardianAlert` | `three/agentAvatar3d.js`（4 态）、`DigitalHumanGLB.vue:48`（5 态） | 两套渲染器状态集不一致，SOS 时被降级成 speaking |
| D7 | 计划声称的 poster/双模型不存在 | `public/digital-human/` 仅 1 文件 | 计划与实际不符，需修订 |

---

## 4. 现有语音 / 口型链路（实测）

### 4.1 输入链路
- 首选浏览器 WebSpeech（`AiRobot.vue` 语音识别分支、`composables/useSpeech.js:100-101`）。
- 不支持时降级为录音上传：`getUserMedia` + `ScriptProcessor`，16 kHz / 单声道 / 16-bit WAV（`utils/recorder.js`），调用 `POST /api/voice/asr`（`api/record.js`）。
- 唤醒词机制存在（`utils/wakeWord.js`、`AiRobot.vue` 常驻唤醒、`useSpeech` handsFree）。

### 4.2 输出链路
- 浏览器 `speechSynthesis`（`utils/browserSpeech.js`、`useSpeech.js`、`AiRobot.vue`、`ElderlyConfirm.vue`）。
- 后端 `POST /api/agent/tts`（`api/agent.js`），底层为真实华为云 SIS（`ShortTtsService.java` → `HuaweiCloudService.runTts`），失败回退浏览器合成。

### 4.3 口型
- `useLipSync` 基于 `AnalyserNode` 时域/频域，rAF 逐帧；分析器不可用时降级为音节包络。
- 消费者 8 处：`DigitalHumanGLB.vue`、`Avatar3D.vue`、`RealTalkingHead.vue`、`AgentAvatar.vue`、`AiRobot.vue`、`ElderlyConfirm.vue`、`useSpeech.js`、`useSpeechQueue.js`。

### 4.4 状态机现状
- 数字人状态在 `DigitalHumanPreview.vue:22`、`GuardianSpace.vue`、`RehearsalPractice.vue`、`AiRobot.vue`、`ElderlyConfirm.vue` 内各自设置。
- **无 Pinia/Vuex**（`package.json` 无依赖）；`stores/` 仅有 `careSubject.js`、`elder.js`。
- `AgentRole` 无前端枚举，取值 `safety/adherence/communicate/brief` 由后端 `/api/agent/roles` 下发。

### 4.5 降级链断点
- 已闭环：`Avatar3D unsupported → GuardianAvatar（2D）`（`GuardianSpace.vue:123-124`）。
- **断点**：`DigitalHumanGLB unsupported → 仅文字提示`（`DigitalHumanPreview.vue:50`），无人接管到 `Avatar3D`。
- 另：`Avatar3D` 仅 4 态、无 alert，SOS 被映射为 speaking（`GuardianSpace.vue` 状态映射）。

---

## 5. 现有可复用后端能力清单（实测判定）

| 能力 | 入口 | 实现性质 | 证据 |
| --- | --- | --- | --- |
| Agent 对话（流式） | `POST /api/agent/chat/stream` | 真实：`SseEmitter` + 线程池 + 15s 心跳 + 断线回放；事件 meta/delta/reset/step/evidence/done/error | `AgentController.java:234-312`、`agent/stream/AgentStreamProtocol.java:25-49` |
| Agent 对话（同步） | `POST /api/agent/chat` | 真实 | `AgentController.java:115-140` |
| 语音合成 TTS | `POST /api/agent/tts` | 真实华为云 SIS，失败回退 | `ShortTtsService.java`、`HuaweiCloudService.java:167` |
| 语音识别 ASR | `POST /api/voice/asr` | 真实华为云 ASR | `VoiceCommandService.java:189-230` |
| 语音指令 | `/api/agent/voice/{command,audio,catalog,status}` | 真实，含指令目录（plan.list/dose.mark/risk.score/sos.ack/workorder.create…） | `VoiceCommandController.java:36-92`、`VoiceCommandCatalog.java:142-304` |
| OCR | `/api/ocr/{ocr,ocr/structured}`、`/api/ocr/recognize` 等 | 真实华为云 OCR SDK，药名提取为本地规则 | `OcrController.java:41-85`、`HuaweiOcrService.java:140-163` |
| 风险预测 | `GET /api/risk/prediction` | 混合：五维线性规则 + 持久化逻辑回归模型 `model/risk-model.json`（version `risk-lr-20261113-101316`） | `RiskScoringService.java:168-186`、`RiskModel.java:18-101` |
| 用药计划 | `/api/medication-plans/**` | 真实 CRUD + 冲突检查 + 版本对比 | `MedicationPlanController.java:41-179` |
| 用药事件 | `/api/medication-events/**` | 真实（timeline / dose / confirmation） | `MedicationEventController.java:38-65` |
| 紧急事件 | `POST /api/emergency/sos`、`/{id}/ack`、`/{id}/handle` | 真实 + 定时升级任务（30s 扫描，ESCALATE_MINUTES=3） | `EmergencyController.java:103-303`、`EmergencyEscalateTask.java:46-75` |
| Agent 工具 | MCP `POST /api/agent/mcp` | 真实：注册表 25 个工具（elder.profile/plan.list/risk.score/sos.pending/knowledge.search/dose.check/workorder.create…） | `AgentToolRegistry.java:155-259`、`McpServerService.java:46-81` |
| LLM | `care.agent.llm.*` | 真实：`java.net.http.HttpClient`，支持 fallback 链与熔断；**dev 默认 enabled=false、endpoint 空** | `LlmClientService.java`、`LlmProperties.java:26-33` |
| 内容审核 | moderation endpoint | 本地负面词 mock | `HuaweiCloudService.java:216-228` |
| 外部 MCP 服务器 | —— | **未找到**（配置无 mcp 段） | 全仓检索 |

**复用结论**：V2.0 的「无缝调用现有业务能力」可直接复用 MCP `tools/call` + `AgentToolRegistry`，无需新建业务接口；需要补的是**中断/终止语义**（流式当前仅靠客户端断连判定，无主动 abort 端点）与**打断时数字人状态回退**。

---

## 6. 3D 数字人组件在现有 Vue 3 架构中的最优部署位置（建议）

### 6.1 候选位置对比

| 方案 | 落点 | 优点 | 缺点 | 评价 |
| --- | --- | --- | --- | --- |
| A. 全局常驻位 | `App.vue` 内 `AiRobot` 同级（`AiRobot.vue` 已挂 App.vue） | 与现有入口一致，全局可达，天然具备唤醒词/语音 | `AiRobot` 是 2D+面板复合体，直接换 3D 会牵动既有交互 | 推荐改造而非替换 |
| B. 老人端主形象 | `GuardianSpace.vue` / `ElderlyConfirm.vue` / `RehearsalPractice.vue` | 已是 Avatar3D 落点，降级链完整 | 多页各自维护状态，易漂移 | 作为主战场 |
| C. 独立预览页 | `DigitalHumanPreview.vue` | 已存在，验收隔离 | 不接入老人端（文件注释明确「先验收，不接入」） | 仅作验收台 |

### 6.2 推荐落地形态（在不重构现有架构前提下的最小侵入方案）

1. **统一渲染层**：把 `DigitalHumanGLB.vue` 收敛为唯一「表现层」，`Avatar3D.vue` 保留为兜底实现；二者实现同一个 `DigitalHumanRenderer` 接口（`setState/ setLipLevel / dispose / onReady / onUnsupported`），由父组件决定用哪个。理由：现有两渲染器状态集已分叉（5 态 vs 4 态，见 §3.3-D6）。
2. **新增单一状态源**：新建 `stores/avatar.js`（Pinia 需新增依赖；若坚持零新增依赖，可用 `reactive()` 模块级单例替代），承载 `role / state / lipLevel / emotion / speakingId`。理由：计划明确要求「四类事件统一驱动」（方案 §4.3），而现状是 5+ 处各自设置（§4.4）。
3. **落点**：全局层挂在 `App.vue`（与 `AiRobot` 并列，移动端常驻）；老人端在 `GuardianSpace` 内嵌入同一组件实例，避免每页复制。
4. **降级顺序固定为**：`DigitalHumanGLB → Avatar3D → GuardianAvatar(2D)`，并在 `DigitalHumanPreview.vue:50` 补上接管（修复 §3.3-D3）。
5. **不改后端协议**：语音/工具/风险等全部走现有 REST + SSE，数字人仅消费前端事件（开始说话→speaking、收到用户语音→listening、工具执行→thinking、SOS→guardianAlert）。

### 6.3 组件与目录调整建议（不涉及业务逻辑重构）

| 动作 | 对象 | 说明 |
| --- | --- | --- |
| 新增 | `src/stores/avatar.js` | 状态单一来源（或 reactive 单例） |
| 新增 | `src/composables/useDigitalHuman.js` | 装配 renderer + 状态 + 生命周期，替换各页内散落的 state |
| 改造 | `DigitalHumanGLB.vue` | 接口归一；去掉对 clip 内 Mouth_Open 的依赖（修 D1）；补 guardianAlert |
| 改造 | `Avatar3D.vue` | 接口归一；补 alert 态 |
| 改造 | `DigitalHumanPreview.vue` | 增加兜底接管与「四类事件」演示按钮（对齐计划 §4.3） |
| 保持不变 | `AgentAvatar.vue`、`AiRobot.vue`、`RealTalkingHead.vue`、`useLipSync.js`、`recorder.js`、`browserSpeech.js` | 仅通过接口对接，不重写 |

---

## 7. 现有模型资产分类清单

| 资产 | 现状 | 分类 | 处理建议 |
| --- | --- | --- | --- |
| `elder-female.glb` 网格/材质/纹理（10 材质） | 干净、915KB、风格亲切 | **保留复用** | 作为外形与贴图基底 |
| `elder-female.glb` 的 5 个动作片段 | 仅形态键权重，无骨骼 | **优化调整（不可直接使用）** | 丢弃片段时间轴，改为状态机驱动；Blink 循环可由程序接管 |
| `elder-female.glb` 的 4 个形态键 | Mouth_Open/Mouth_Smile/Blink/Brow_Raise | **优化调整** | 扩充为完整 ARKit 52 形态键集，供情绪/口型使用 |
| 骨架/蒙皮 | 不存在 | **需要重新建模** | 增加 armature + 权重绘制，才能实现呼吸、头部/身体微动 |
| 呼吸/微动动画 | 不存在 | **需要重新建模** | 以骨骼动画（breathing、idle sway）制作，纳入 Stage 1 资产清单 |
| 情绪表情集（平静/担忧/专注/鼓励/提醒/紧急） | 不存在 | **需要重新建模** | 按 ARKit 组合制作 6 套，匹配计划 §3.2 六情感 |
| 提醒/紧急专用模型 | 不存在（现被映射为 speaking） | **需要重新建模（或复用同模型+特效）** | 建议复用同一模型，用特效+表情表达紧急，降低资产量 |
| 低面数兜底人像（`Avatar3D` + `agentAvatar3d.js`） | 已实现，含眨眼/摇摆/口型 | **保留复用** | 作为 WebGL 不可用时的兜底，补 alert 态 |
| 2D 立绘/头像（`AgentAvatar.vue`） | 已实现 | **保留复用** | 极简设备/2D 模式 |
| 预览海报（计划称 3 张 PNG） | 不存在 | **需要补充** | 由新模型渲染导出，或修改计划删除该说法 |

---

## 8. 风险与阻塞项

| 级别 | 事项 | 说明 / 证据 |
| --- | --- | --- |
| P0 | 资产无骨架，呼吸/微动不可实现 | §3.2；阻塞计划 §4 第一节全部能力 |
| P0 | 线上构建与 HEAD 不一致 | §1.2；验收前必须重新构建并核对 |
| P0 | GitHub 基线未核验 | §1.1；网络阻塞，需补 |
| P1 | 无统一状态源，多页状态漂移 | §4.4 |
| P1 | 降级链断点（预览页） | §3.3-D3 |
| P1 | 计划文档与实际资产不符 | §9；不修订会导致 Stage 1 资产数量失真 |
| P1 | 流式对话无主动中断端点 | §5；影响「打断」体验 |
| P2 | dev 环境 LLM/TTS/OCR 需显式注入凭据 | `application.yml` 中 `AGENT_LLM_ENABLED=false`、`HUAWEI_AK/SK` 空 |
| P2 | 工作区 149 项未提交变更（含构建产物） | §1.3；建议清理 .gitignore |

---

## 9. 计划文档与仓库实际不符清单（需修订 V2.0 方案）

| # | 计划表述 | 实测 |
| --- | --- | --- |
| M1 | §1 称「目前项目中有三种模型并存」 | 仅 1 个模型 `elder-female.glb` |
| M2 | §1 称「GLB 生成三张预览海报，置于 public/digital-human/posters」 | `public/digital-human/` 仅有 glb，无 posters 目录 |
| M3 | §2.1 称「结合已跑通的 Avatar3D / DigitalHumanGLB 及 facial-landmarks 接口」 | `facial-landmarks` 接口在仓库中未检索到（无 MediaPipe/face-landmarks 相关依赖与代码） |
| M4 | §4.1 称「与《老年端口数字人专项设计与落地指引》§6.2 同步更新对应条目」 | 该指引不在本仓库内，需确认其存放位置与版本 |

---

## 10. 逐文件审计清单（附录）

### 10.1 前端 `ylysh-web/src` 全量文件（169 个，按目录分组）

> 计数口径：`ylysh-web/src` 下全部文件（排除 `assets/` 目录）。其中 `views/` 48 个 `.vue`、`components/` 35 个 `.vue`、`api/` 34 个 `.js`。

**数字人/3D 相关（重点）**

| 文件 | 角色 | 备注 |
| --- | --- | --- |
| `components/DigitalHumanGLB.vue` | GLB 渲染 + 口型 + 状态 | 存在 D1~D4 缺陷 |
| `components/Avatar3D.vue` | 程序化 3D 兜底 | 4 态，无 alert |
| `three/agentAvatar3d.js` | Avatar3D 实现 | 含 blink/sway/lip |
| `components/AgentAvatar.vue` | 2D 数字人 | 被 4 处引用 |
| `components/AiRobot.vue` | 全局机器人（2D） | App.vue 挂载 |
| `components/RealTalkingHead.vue` | 说话头像 | AiRobot 子组件 |
| `components/GuardianAvatar.vue` | 守护空间 2D 兜底 | Avatar3D 降级目标 |
| `components/guardian-twin/{TwinPanel,TwinStage,TwinStatusBadge,TwinVoiceBar,TwinFallback}.vue` | 守护 twin 面板族 | 新文件（部分未提交） |
| `views/DigitalHumanPreview.vue` | 数字人预览页 | 降级断点 |
| `views/GuardianSpace.vue` | 守护空间 | Avatar3D 主落点 |
| `views/GuardianTwinShowcase.vue` | twin 展示页 | **未提交** |
| `views/RehearsalPractice.vue` | 智能陪练 | Avatar3D/AgentAvatar 落点 |
| `views/ElderlyConfirm.vue` | 用药确认 | 语音录音直传 |
| `composables/useLipSync.js` | 口型驱动 | AnalyserNode |
| `composables/useSpeech.js`、`useSpeechQueue.js` | 语音合成/队列 | —— |
| `utils/recorder.js`、`browserSpeech.js`、`voicePicker.js`、`wakeWord.js` | 录音/合成/音色/唤醒 | —— |
| `api/agent.js`、`api/avatar.js`、`api/record.js` | 接口封装 | —— |

**其余页面/组件/API/工具**：`App.vue`、`main.js`、`router/index.js`、`config.js`、`constants/{agentStream,privacyPolicy,status}.js`、`stores/{careSubject,elder}.js`、`styles/{global,ios-family,motion}.css`、`mock/index.js`；`api/` 下 34 个模块（admin/adminExt/agent/audit/auth/avatar/care/careMode/caseDoc/cloud/community/communityExt/demo/depth/eda/elder/elderNurse/emergency/evidence/family/familyExt/home/iot/kg/location/model/notify/ocr/plan/record/report/request/risk/statistics）；`views/` 下 48 个页面（含 AdminConsole、AdminDrugLibrary、AdminLoginView、AdminNotifyGovernance、AgentAssistant、AlertBoard、AuditLog、BigScreen、CaregiverSupport、CloudCenter、CommunityCare、CommunityLoginView、CommunityWorkbench、Dashboard、DepthCenter、DeviceSimulator、DigitalHumanPreview、DrugLibrary、EdaTaskCenter、EffectCenter、ElderBind、ElderLoginView、ElderlyConfirm、EmergencyBoard、FamilyCare、FamilyReminder、GuardianModeSettings、GuardianSpace、GuardianTwinShowcase、HealthTrack、HomeIndex、KnowledgeGraph、KnowledgeQuiz、KnowledgeReview、LocationTrajectory、LoginView、MedicalCaseArchive、MedicalReport、MedicationSafety、ModelCenter、NotifySettings、OcrConfirmView、PlanManage、PrivacyPolicyView、RecordList、RehearsalPractice、TravelPack、WeeklyReport 等）；`components/` 下其余组件（AdminDialog、AdminMobileCard、AdminRuleOpsPanel、AdminTrendChart、AgentGraphMini、AgentQualityPanel、AppHero、AuthShell、CameraUpload、CareContextPanel、CaseArchivePanel、CommandPalette、CommunityElderProfile、DemoGuide、ElderLocationCard、EntryTransition、FollowUpPanel、PrivacyConsentDialog、PrivacyPolicyContent、SosAlertWatcher、StateBlock、TrajectoryMap、VitalsPanel、VoicePlanAssistant）；`composables/` 下 `entryTransition/useCareContext/useCareSubject/useEventStream/useIncrementalList(+test)/useIosRefresh/useSosAlarm/useSosState/useLipSync/useSpeech/useSpeechQueue`；`utils/` 下 `agentContext/auth/dateGap/echarts/elder/format/markdown/motion/network/nurseText/ocr/offlineConfirm/offlineSos/pageTheme/quizSession/recorder/ripple/robotStorage/spring/sse/vitals/voicePicker/wakeWord/browserSpeech`。

> 已定义但**无人引用**：`components/AppHero.vue`、`composables/useIncrementalList.test.js`。

### 10.2 后端 Controller 清单（59 个）

路径 `src/main/java/com/example/ylysh/controller/`，全部 `.java`：

AdminAuthController、AdminController、AdminDrugController、AdminExtensionController、AdminNotifyController、AgentController、AuditController、AuthController、AvatarController、ClinicalController、CloudCapabilityController、CommunityAuthController、CommunityController、CommunityExtensionController、DemoController、DepthController、DoseTaskController、EdaAdminController、EdaTaskController、ElderCheckinController、ElderFamilyController、ElderLocationController、ElderNurseController、ElderReminderController、EmergencyController、EventController、EvidenceController、FamilyCareController、FamilyCaregiverController、FamilyCareMessageController、FamilyCommunityOrderController、FamilyController、FamilyFollowUpController、FamilyMessageController、FamilyReminderController、FamilyTravelPackController、FamilyVitalController、HealthController、HomeController、IotController、KnowledgeController、KnowledgeGraphController、LocationController、McpController、MedicalCaseController、MedicationEventController、MedicationPlanController、MedicationStandardizationController、ModelController、NotifyController、OcrController、OcrRecognitionController、RecordController、RehearsalController、ReportController、RiskController、StatisticsController、VoiceCommandController、VoiceRecordController。

与服务/能力对应关系见 §5。其中数字人 V2.0 需直接对称为「伴侣接口」的是：`AgentController`（chat/stream/tts）、`AvatarController`（`/api/avatar/**`，含 broadcast）、`VoiceCommandController`、`VoiceRecordController`、`McpController`。

### 10.3 与本次审计相关的提交历史（新→旧）

| commit | 日期 | 说明 |
| --- | --- | --- |
| `4dae4bc` | 12-08 15:38 | docs(drug): 新增药品结构式补齐技术报告（md + docx） |
| `6957397` | 12-08 15:18 | feat(kg): 药物素材清单补充 84 条中西药知识并接入用药知识库 |
| `bf8e0b2` | 12-08 13:59 | docs(drug): 补充 13 个药品结构式的 PubChem 对照记录 |
| `ca2be0a` | 12-08 13:56 | build(web): 重建并同步静态产物（含 GLB 数字人与药品图库） |
| `c2709ba` | 12-08 13:56 | docs(v2): 更新数字人 GLB 落地文档并归档过程记录 |
| `c81c06b` | 12-08 13:55 | feat(web): 新增 GLB 数字人形象与独立预览页 |
| `bce5bb4` | 12-08 13:55 | fix(web): 守护空间用药确认接入幂等键并完善失败反馈 |
| `ca96159` | 12-08 13:51 | feat(kg): 补充用药使用说明并补齐 13 个缺图药品结构式 |

---

## 11. 待办（Stage 0 收尾）

1. 网络恢复后执行 `git -c http.https://github.com.proxy= push github main`，并核对 GitHub remote SHA = `4dae4bc`。
2. 修订 V2.0 方案 §9 的 M1–M4（§9 表格）。
3. 确认 `model/risk-model.json`、`docs/digital-human-preview/*` 等未随本次审计变动。
4. 补齐 P0 资产决策（是否重做带骨架模型），再进入 Stage 1。
