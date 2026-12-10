# 灵犀守护 · Lingxi Guardian

> 面向全人群、全场景的多模态 AI 健康照护与用药安全平台
>
> Spring Boot 3.3.5 + JDK 17 + MySQL 8 + Vue 3 + Vite 6

灵犀守护是一个面向全人群、全场景的多模态健康照护与用药安全平台。系统把语音、照片、位置轨迹与 IoT 时序统一为可追溯的多模态证据，由可解释风险模型与工具编排智能体给出"先关注谁、先做什么"的建议，联动家庭、社区与基层卫生机构完成处置，并将干预结局回写用于评测与模型迭代。

平台覆盖居家、社区、机构三类场景与老人、儿童、慢病、孕产等家庭成员：首个落地场景是**居家用药安全**（漏服、错服、重复服药、异常未响应），同一套机制可扩展到跌倒、走失、静默异常等风险场景。

> **定位边界**：本系统是辅助风险排序与照护决策的工具，不用于疾病诊断，不替代医生判断，也未经过前瞻性临床验证。相关说明见 [`docs/model-evaluation.md`](docs/model-evaluation.md)。

---

## 交接速览（给接手的 AI / 工程伙伴）

> 本节面向「读取本仓库继续推进项目」的 AI 或工程人员，集中说明项目是什么、怎么跑、3D 数字人做到哪一步、下一步做什么。

![老人端 `/guardian` 3D 数字人形象（家庭陪伴场景）](docs/digital-human/assets/guardian-3d-elder-female.png)

*图为 `/guardian` 实际渲染：浅色舞台上的老年女性 3D 数字伙伴（`elder-female.glb`）。WebGL / 模型不可用时无感回退 2D 形象 `GuardianAvatar`。*

### 1. 项目是什么

- **业务定位**：面向全人群、全场景的多模态 AI 健康照护与用药安全平台；首个落地场景为**居家用药安全**（漏服、错服、重复服药、异常未响应）。
- **三端**：老人端 H5（大字 + 语音，`/elder-login`、`/elderly`、`/guardian`）、家属 Web、社区工作台，另有管理后台。
- **后端**：`src/main/java/com/example/ylysh/`；**前端**：`ylysh-web/`（Vue 3 + Vite 6）；**数据库**：MySQL 8 + Flyway 迁移（`src/main/resources/db/migration/`）。

### 2. 怎么跑起来

```bash
# 后端（JDK 17 + Maven 3.9 + MySQL 8）
cp scripts/env.example scripts/env    # Windows: Copy-Item scripts\env.example scripts\env
mvn -DskipTests package
$env:APP_PROFILE='dev'; .\scripts\start-app.ps1   # 健康检查 :8080/actuator/health

# 前端
cd ylysh-web && npm install && npm run dev       # http://localhost:5173，/backend 代理到 :8080
```

- **演示账号**：`sql/demo_data.sql`（老人端 elder4/5/6，密码 123456）；详见 [`docs/competition.md`](docs/competition.md)。
- **构建同步**：`npm run build` 后由 `ylysh-web/scripts/sync-dist.mjs` 把 `dist/` 同步到后端 `src/main/resources/static` 与 `target/classes/static`。
- **Docker**：`docker compose up -d --build`。完整说明见 §五。

### 3. 测试

```bash
mvn test                     # 后端单元测试
cd ylysh-web && npm test     # 前端 Vitest（含 guardian 3D 接入与集成用例）
```

### 4. 3D 数字人（当前交接重点）

**资产与管线**

| 项 | 位置 |
| --- | --- |
| 模型 | `ylysh-web/public/digital-human/elder-female.glb`（5,599,656 B，36 形态键 / 9 段动画 / 0 骨架） |
| 场景配置 | `ylysh-web/public/digital-human/scene-config.json`（`home` 家庭陪伴 / `showcase` 独立展示） |
| Blender 生产管线 | `lingxi-digital-human/blender/`（`scripts/` 脚本、`source/` 参数、`working/` 中间产物、`renders/` 验收渲染） |
| 2D 兜底形象 | `ylysh-web/src/assets/digital-human/elder-female-3d.png`（由 Blender 中性姿态导出） |

**前端封装**

| 项 | 位置 |
| --- | --- |
| 场景组件 | `ylysh-web/src/components/GuardianTwinScene.vue`（进度 / 降级 / 重试 / 状态注入） |
| 组合式函数 | `ylysh-web/src/composables/useGuardianTwin.js`（模型加载、口型、动画、降级） |
| 动画映射 | `ylysh-web/src/three/guardianTwin/animationController.js`（`STATE_CLIP`） |
| 场景配置加载 | `ylysh-web/src/three/guardianTwin/sceneConfig.js`（异常回落内置默认） |
| 环境控制 | `ylysh-web/src/three/guardianTwin/environmentController.js` |
| 老人端入口 | `ylysh-web/src/views/GuardianSpace.vue`（`/guardian`） |
| 展示页 | `ylysh-web/src/views/GuardianTwinShowcase.vue`（`/guardian-twin-showcase`） |

**状态机**：`GuardianSpace.vue` 的 `avatarState`（离线→`idle`；`sosArmed`→`speaking`；否则 speaking > listening > thinking > idle）经 `watch` 注入 `twinRef.setState({ character: { state } })`；口型由 `useLipSync` 的 `lipLevel` 驱动。

**降级链**：WebGL 初始化失败 / 模型下载失败（含 3 次重试）/ 上下文丢失 → `GuardianTwinScene` `emit('unsupported')` → `avatar3dOk=false` → 渲染 2D `GuardianAvatar`；降级后「刷新」会重建 3D 组件重试（不整页刷新）。

### 5. 当前进度（截至 2026-12-10）

- 数字人二部曲 W4 已闭环（评审 PASS）：体型比例 6.13（口径 5.5–6.5）、待机动画循环连续、四视图验收通过。
- **第三阶段 `/guardian` 接入 3D**：
  - **S1 接入 + S2 状态联动：已完成**（`GuardianSpace.vue` 用 `GuardianTwinScene` 替换原程序化 3D，状态链接入）。
  - **S3 布局精细化微调：已完成**（4px 间距令牌、圆角对齐设计系统、断点 1024/900/720/480/1600、热区 ≥44px、孤字折行修复）。
  - **S4 降级链与配置降级：已完成**（A4 降级兜底 / A5 配置降级真实浏览器实测通过，Chrome 全场景 + Firefox 抽测，含「刷新重试 3D」方案外增补）。
  - **S5 构建产物同步：已完成**（四处 `elder-female.glb` 与 `scene-config.json` 字节一致）。
  - **S6 浏览器实测与 A1–A8 汇总：已完成**（12 个状态节点 + 减少动效共 37 个场景，1440×900 / 820×1180 / 390×664 三档设备仿真逐状态出图，A1–A8 全部通过）。
- 质量证据：前端 529 用例通过；`npm run build` 通过并同步两处 static；Chrome / Edge / Firefox / WebKit(Safari 同源) × 1440×900、820×1180、390×844 全部 PASS（无溢出 / 无重叠 / 无孤字）；S6 真实 Chrome 设备仿真 37 场景零 pageerror、横向溢出恒为 0、交互响应 ≤50ms。

### 6. 下一步建议

1. 第三阶段 S1–S6 已全部完成，具备验收条件；详见 [S6 复核报告](docs/digital-human/第三阶段_S6浏览器实测与真机仿真复核报告.md) §9 验收汇总。
2. 物理真机复核：本阶段真机复核为**本机设备仿真**（真实 Chrome 内核 + 机型描述符），**物理手机 / 平板上的 GPU 帧率、实体触摸、系统 TTS 音色、macOS Safari 真机**需发布前补做。
3. 遗留：弱口令改密方案、预发布门禁验收报告、W4 计划变更干系人确认单待发、周度任务 `4ee52d9b` 继续/关闭待确认。

### 7. 关键约束（改动前必读）

- 第三阶段**不新增后端、不动数据库、不重写渲染器**（JS-only，复用 `guardianTwin/*`）。
- 适老化优先：字号 / 对比度 / 文字优先 / 颜色非唯一风险区分 / `prefers-reduced-motion`；3D 仅占 `.g-stage`，不得遮挡 `.g-bubble` 与 `.g-actions`。
- 仓库不含真实密钥；`.env`、`scripts/env`、`config/application-dev.yml` 已忽略。
- 改动数字人模型或场景配置需重跑字节一致性核对（四处 `elder-female.glb` 应一致）。

### 8. 相关文档

| 文档 | 内容 |
| --- | --- |
| [`docs/digital-human/DESIGN-SPEC-V2.md`](docs/digital-human/DESIGN-SPEC-V2.md) | 数字人设计总规范（分层、口径、落地修正） |
| [`docs/digital-human/场景环境适配说明_V1.0.md`](docs/digital-human/场景环境适配说明_V1.0.md) | 场景环境适配（模型、配置、验收） |
| [`docs/digital-human/第三阶段_guardian接入3D实施方案.md`](docs/digital-human/第三阶段_guardian接入3D实施方案.md) | 第三阶段方案（S1–S6、验收 A1–A8、风险） |
| [`docs/digital-human/第三阶段_S1改造进度报告与联调测试结果.md`](docs/digital-human/第三阶段_S1改造进度报告与联调测试结果.md) | S1+S2 进度与联调 |
| [`docs/digital-human/第三阶段_S3布局微调报告.md`](docs/digital-human/第三阶段_S3布局微调报告.md) | S3 布局微调与四引擎验证证据 |
| [`docs/digital-human/第三阶段_S4降级与配置降级验证报告.md`](docs/digital-human/第三阶段_S4降级与配置降级验证报告.md) | S4 降级兜底 / 配置降级实测记录与结论 |
| [`docs/digital-human/第三阶段_S6浏览器实测与真机仿真复核报告.md`](docs/digital-human/第三阶段_S6浏览器实测与真机仿真复核报告.md) | S6 逐状态实测与设备仿真复核（37 张效果图、A1–A8 汇总） |
| [`docs/digital-human/W4执行日志.md`](docs/digital-human/W4执行日志.md) | 二部曲 W4 执行与评审闭环 |
| [`docs/digital-human/W4验收归档执行计划.md`](docs/digital-human/W4验收归档执行计划.md) | W4 验收归档计划 |

---

## 一、核心能力

| 能力 | 说明 |
| --- | --- |
| 多模态证据链 | 语音 ASR、药盒照片 OCR、位置轨迹、IoT 上报统一归档，证据可追溯 |
| 可解释风险引擎 | 依从性、异常、位置、健康、照护支持等维度 + 个体基线，输出风险分与主要影响因素 |
| 工具编排智能体 | 可插拔工具注册表 + Function Calling 编排，未配置大模型时自动降级为本地规则引擎 |
| 知识证据分级 | 检索命中按 A/B/C 标注来源权威性与复核状态，C 级不得单独支撑补服/加减量/停药建议 |
| 用药方案版本化 | 计划变更生成版本快照，支持历史版本列表、指定版本查询与任意两版对比（V32） |
| OCR 结构化识别 | 文字块坐标/置信度还原版式，文档分类、字段抽取与清洗，原 `/api/ocr` 兼容保留 |
| 主动巡检 | 定时扫描高风险老人，系统先开口给出风险摘要与快捷处置入口 |
| 协同处置 | 家属转单 → 社区工单 → SLA 时限（15/60/240 分钟）→ 结果回填 |
| 效果评估与进化 | 干预前后对比、双重差分（DID）与倾向得分匹配（PSM）双口径、模型版本与漂移监控 |
| 三端隔离与审计 | 老人端 / 家属端 / 社区端 JWT 隔离，关键操作全量审计，日志脱敏 |
| 华为云能力接入 | SIS 语音合成/识别、OCR 药盒识别、Moderation 内容审核，未配置凭证时自动降级 |
| 知识库与 KMS | 护理知识检索、知识导入、词库与审核台账，支持版本化管理 |
| 药物图片素材库 | 72 款药物通用名—图片映射，仅收录自由授权来源，逐条记录授权与作者，缺失项占位待补（见 `docs/drug-assets/README.md`） |

---

## 二、系统架构

```mermaid
flowchart LR
    E[老人端 H5<br/>大字 + 语音] --> N[Nginx / Vite Proxy]
    F[家属 Web<br/>风险看板] --> N
    C[社区工作台<br/>网格员 / 家庭医生] --> N
    N --> A[Spring Boot API<br/>JWT 三端隔离]
    A --> DB[(MySQL 8)]
    A --> AG[照护决策智能体<br/>工具编排 / 规则兜底]
    A --> SSE[SSE 实时事件]
    SSE --> F
    AG --> KB[知识库 / KMS]
    AG --> R[风险引擎]
    A --> HC[华为云 SIS / OCR / Moderation]
    A --> W[异步 Worker<br/>提醒播报 / 任务执行]
    W --> DB
```

### 技术栈

| 层级 | 技术 |
| --- | --- |
| 后端 | Java 17、Spring Boot 3.3.5、MyBatis-Plus 3.5.7、Flyway、HikariCP |
| 数据库 | MySQL 8（utf8mb4） |
| 前端 | Vue 3.5、Vue Router 4、Vite 6、Element Plus、ECharts 6、Three.js |
| 鉴权 | JWT（老人 / 家属 / 社区三端隔离） |
| 云能力 | 华为云 SIS、OCR、Moderation、ModelArts（可选） |
| 大模型 | OpenAI 兼容接口（阿里云百炼等），可关闭并降级 |
| 部署 | Docker Compose、Nginx、华为云 CCE/K8s 清单 |
| 运维 | Python 3 + Paramiko（`scripts/remote_ops.py`） |

---

## 三、功能说明

### 3.1 功能全景

| 维度 | 数量 | 说明 |
| --- | ---: | --- |
| 后端 REST 控制器 | 62 | 覆盖鉴权、风险、用药、事件、工单、知识库、模型、审计、数字孪生快照等（截至 2026-12-09） |
| 业务服务类 | 105 | `service/` 下的核心业务实现（截至 2026-12-09） |
| 前端页面 | 48 | Vue 路由页（含登录、工作台、各业务中心、3D 数字人预览）（截至 2026-12-09） |
| 前端 API 模块 | 34 | 按域拆分的请求封装（截至 2026-12-09） |
| 数据库迁移脚本 | 45 | Flyway `V1–V45`，可重复执行升级（V45 起为数字孪生来源/采集时间/可信度字段） |
| 项目文档 | 58 | 架构、接口、评测、部署、交付报告 |

四个端共用的能力：三端 JWT 隔离登录、操作审计、SSE 实时推送、离线兜底（离线确认/SOS 缓存重试）、适老化交互（大字、语音播报、唤醒词）。

### 3.2 老人端（H5，大字 + 语音）

面向独居老人的极简入口，强调"看得清、听得懂、一键求助"。

| 功能 | 说明 |
| --- | --- |
| 适老化登录 | `/elder-login`，绑定家属后免密进入；支持扫码/手机号 |
| 用药提醒与确认 | `/elderly` 大字卡片展示当前该服药物与剂量，语音播报，老人可一键"已服用/稍后提醒"；支持离线确认后网络恢复补传 |
| 语音交互 | 唤醒词唤醒 + 语音问答（`/api/agent/wake`、`/api/agent/chat`），TTS 合成回复（华为云 SIS，可降级） |
| 拍照上传 | 药盒/药品照片 OCR 识别（华为云 OCR），回写服药证据 |
| SOS 求助 | 一键紧急呼叫，本地告警音 + SSE 实时上报，弱网下 `offlineSos` 队列重试 |
| 位置与健康 | 位置轨迹卡片、生命体征面板展示（`ElderLocationCard`、`VitalsPanel`） |
| PWA 支持 | `manifest.webmanifest` + Service Worker，可添加到主屏 |

### 3.3 家属端（Web）

| 功能模块 | 路由 | 说明 |
| --- | --- | --- |
| 首页/总览 | `/home`、`/dashboard` | 家庭照护概览、待办、风险摘要 |
| 智能体助手 | `/agent` | 对话式照护决策助手，流式回答、工具调用轨迹、反馈闭环 |
| 用药安全 | `/plan/safety`、`/plan`、`/records` | 用药计划管理、服药记录、漏服/错服核对 |
| 照护沟通 | `/care`、`/caregiver` | 家庭照护任务分配、照护者支持、沟通演练 `/rehearsal` |
| 健康与周报 | `/health-track`、`/weekly` | 健康趋势、周报自动生成与查看 |
| 消息与提醒 | `/remind`、`/notify-settings` | 家属侧提醒配置、消息中心、通知治理偏好 |
| 位置轨迹 | `/location` | 轨迹地图回放、越界提示 |
| 风险与事件 | `/alerts`、`/emergency` | 风险名单、紧急事件处置与转单 |
| 病例档案 | `/cases`、`/medical-report` | 就诊记录归档、医疗报告查看 |
| 出行包 | `/travel-pack` | 外出用药携带清单 |
| EDA 任务中心 | `/tasks` | 事件驱动异步任务状态跟踪 |
| 效果评估 | `/effect` | 干预前后对比（DID/PSM）结果展示 |
| 决策深度 | `/depth` | 不确定性、因果稳健性、最优分配、知识推理四层决策视图 |
| 用药知识 | `/kg`、`/kg/library`、`/kg/quiz`、`/kg/review` | 知识图谱、知识库、素养测评、错题本与成长档案 |
| 隐私记录 | `/audit` | 个人数据访问记录查询 |

### 3.4 社区端（网格员 / 家庭医生）

| 功能模块 | 路由 | 说明 |
| --- | --- | --- |
| 工作台 | `/community` | 风险名单、工单池、SLA 倒计时 |
| 社区关怀 | `/community-care` | 走访计划、关怀记录 |
| 工单流转 | 由 `/api/community-extension/**` 支撑 | 接单→上门→回填→关闭，超时升级 |
| 老人画像 | `CommunityElderProfile` | 老人基础信息、风险标签、依从性历史 |
| 登录 | `/community/login` | 社区账号独立鉴权 |

### 3.5 管理 / 运营后台

| 功能模块 | 路由 | 说明 |
| --- | --- | --- |
| 管理控制台 | `/admin` | 用户、角色、设备、数据总览 |
| 数据大屏 | `/screen` | 实时运行指标可视化（Three.js/ECharts） |
| AI 模型中心 | `/model` | 模型版本、灰度、评测对照、漂移监控 |
| 华为云能力中心 | `/cloud` | SIS/OCR/Moderation/ModelArts 状态与调试 |
| IoT 设备模拟 | `/device` | 设备上报数据注入与场景模拟 |
| 通知治理 | `AdminNotifyGovernance` | 通知策略、频次限制、静默时段 |
| 药品库管理 | `AdminDrugLibrary` | 药品字典维护 |
| 审计日志 | `AuditLog` | 全量操作审计与检索 |
| 知识审核 | `KnowledgeReview` | 知识条目版本审核（KMS 台账） |

### 3.6 智能体与风险引擎

- **工具编排**：`agent/` 下提供可插拔工具注册表，Function Calling 风格调用，`/api/agent/tools`、`/api/agent/mcp/tools` 暴露能力清单；
- **证据分级**：知识命中返回 `evidenceLevel`（A/B/C），`AgentEvidenceChain` 汇总最高级别与各级数量，安全闸门据此判断能否支撑高风险用药表述（`AnswerSafetyGuard` v1.2）；
- **多模态输入**：`/api/agent/chat` 文本、`/api/agent/image` 图片、`/api/agent/tts` 语音合成、`/api/agent/stream` SSE 流式输出；
- **主动巡检**：`/api/agent/proactive` 定时扫描高风险对象并生成"系统先开口"的摘要与快捷处置入口；
- **安全闸门**：高风险动作（如停药建议、剂量变更）需人工确认，`/api/agent/pending` 待确认队列；
- **记忆与偏好**：`/api/agent/preferences` 支持按老人记录偏好并可删除；
- **质量闭环**：`/api/agent/feedback`、`/bad-cases`、`/trajectory/*` 收集反馈与执行轨迹，用于评测与迭代；
- **风险引擎**：`RiskController` + `model/` 输出风险分与主要影响因素，支持个体基线与可解释维度权重；
- **降级策略**：未配置大模型时自动切换本地规则引擎，`/api/agent/llm/status` 可查状态。

### 3.7 关键业务流程

```text
① 主动巡检
   定时任务 → 风险扫描 → 高风险摘要 → 家属/社区通知 → 处置入口

② 用药异常处置
   提醒未响应/漏服/重复 → 风险升级 → 家属 App 提醒 → 电话/上门核实 → 结果回填

③ 家属转单 → 社区处置
   家属发起转单 → 社区工单 → SLA 时限(15/60/240 分钟) → 处理 → 结果同步 → 评价

④ 紧急事件
   老人 SOS / 设备异常 → 实时告警(SSE) → 家属+社区同时触达 → 一键呼叫/派单 → 闭环归档

⑤ 效果评估
   干预记录回写 → DID/PSM 双口径对比 → 模型迭代 → 版本化上线
```

### 3.8 接口模块（部分示例）

| 前缀 | 领域 |
| --- | --- |
| `/api/auth`、`/api/elder-*`、`/api/family-*`、`/api/community-*` | 三端鉴权与档案 |
| `/api/risk`、`/api/dose-task`、`/api/medication-plan` | 风险与用药计划（含 `/{id}/versions`、`/versions/compare` 版本接口） |
| `/api/emergency`、`/api/event`、`/api/eda-*` | 紧急事件与事件驱动 |
| `/api/knowledge`、`/api/knowledge-graph` | 知识库与图谱（命中含证据级别） |
| `/api/model`、`/api/report`、`/api/statistics` | 模型、报表与统计 |
| `/api/audit`、`/api/iot`、`/api/location`、`/api/voice-*`、`/api/ocr`、`/api/ocr/structured` | 审计、IoT、定位、语音、OCR 与 OCR 结构化 |
| `/api/admin*`、`/api/cloud-capability` | 管理与云服务 |

---

## 四、目录结构

```text
Medical/
├── src/main/java/com/example/ylysh/     后端源码
│   ├── agent/                            智能体、工具注册、提示词、安全闸门、证据链
│   ├── controller/                       REST 接口
│   ├── service/                          业务服务、知识库、模型与评估
│   │   ├── knowledge/                    知识索引、词库、证据分级
│   │   └── ocr/                          OCR 结构化：分类、字段抽取、版式分析、文本清洗
│   ├── config/                           JWT、CORS、鉴权拦截器、示例数据
│   └── ...
├── src/main/resources/
│   ├── db/migration/                     Flyway 迁移脚本（V1–V45）
│   ├── knowledge/                        护理知识库与词库
│   ├── evaluation/                       评测集（智能体、OCR、检索）
│   └── application*.yml                  多环境配置
├── ylysh-web/                            前端工程（Vue 3 + Vite）
│   ├── src/                              页面、组件、API、状态
│   ├── tests/                            Vitest 单元测试与视觉基线
│   └── scripts/                          构建产物同步、视觉检查
├── sql/                                  建表、演示数据与增量升级脚本
├── scripts/                              启动、运维、评测、冒烟脚本
├── tools/                                知识库导入与台账校验工具
├── model/                                风险模型文件
├── deploy/huawei-cloud/                  华为云 K8s 部署清单
├── docs/                                 架构、接口、评测、部署与交付文档
│   ├── api/                              OCR 结构化接口说明
│   ├── db/rollback/                      迁移回滚脚本（Flyway 社区版无 undo）
│   └── optimization/                     优化实施方案
├── Dockerfile / docker-compose.yml       容器化构建与编排
└── nginx.conf                            前端静态资源与 /backend 反向代理
```

---

## 五、快速开始

### 5.1 环境要求

| 依赖 | 版本 |
| --- | --- |
| JDK | 17+（`JAVA_HOME` 指向 JDK 17） |
| Maven | 3.9+ |
| MySQL | 8.0+ |
| Node.js | 18+（推荐 20+） |
| npm | 9+ |
| Docker（可选） | 24+，用于 Compose 一键启动 |

### 5.2 准备数据库

```sql
CREATE DATABASE ylysh_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

- 手动启动时由 **Flyway** 自动执行 `src/main/resources/db/migration/` 下的迁移脚本；
- 需要演示数据时，可执行 `sql/demo_data.sql`、`sql/demo_risk_scenario.sql`。

### 5.3 启动后端

```bash
# 1) 复制配置模板并填写数据库、JWT 等参数
cp scripts/env.example scripts/env
# Windows: Copy-Item scripts\env.example scripts\env

# 2) 构建
mvn -DskipTests package

# 3) 启动（本地演示使用 dev 配置）
APP_PROFILE=dev ./scripts/start-app.sh
# Windows PowerShell:
# $env:APP_PROFILE='dev'; .\scripts\start-app.ps1
```

也可以直接运行 jar：

```bash
java -jar target/yinling-medguard-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev
```

健康检查：`http://127.0.0.1:8080/actuator/health`

配置优先级、退出码与排错说明见 [`docs/runbook-startup.md`](docs/runbook-startup.md)。

### 5.4 启动前端

```bash
cd ylysh-web
npm install
npm run dev        # http://localhost:5173
```

开发服务器会把 `/backend/**` 代理到 `http://localhost:8080`（见 `ylysh-web/vite.config.js`）。

构建与产物同步：

```bash
npm run build      # 构建并同步到后端 static 目录
npm run preview    # 本地预览构建产物
```

### 5.5 Docker Compose 一键启动

```bash
docker compose up -d --build
```

| 服务 | 地址 |
| --- | --- |
| Web（Nginx） | http://localhost |
| API | http://localhost:8080 |
| MySQL | 容器内 `mysql:3306` |

> 根目录 `docker-compose.yml` 默认使用 `dev` 演示配置（空数据库密码），仅用于本地演示。生产环境必须切换到 `prod` 并注入 `JWT_SECRET`、数据库凭据与云服务密钥。

### 5.6 演示账号

演示账号见 `sql/demo_data.sql` 与 [`docs/competition.md`](docs/competition.md)；不同角色的登录入口分别为老人端、家属端、社区端与管理后台。

---

## 六、配置说明

配置来源优先级：**进程环境变量 > `--env-file` 指定文件 > `scripts/env` > 根目录 `.env`**。

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `APP_PROFILE` | 否 | `dev` / `prod` / `eval`，默认 `prod` |
| `SERVER_PORT` | 否 | 默认 `8080` |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | 二选一 | 拆分式数据库配置 |
| `DB_URL` | 二选一 | 完整 JDBC 串，优先级更高 |
| `DB_USERNAME` / `DB_PASSWORD` | 是 | 数据库账号，禁止提交到仓库 |
| `JWT_SECRET` | prod 必填 | ≥32 位随机串；`openssl rand -base64 48` 生成 |
| `HUAWEI_AK` / `HUAWEI_SK` / `HUAWEI_PROJECT_ID` | 否 | 不配置则语音/OCR 自动降级 |
| `AGENT_LLM_ENABLED` / `AGENT_LLM_*` | 否 | 不配置则智能体使用本地规则引擎 |
| `VOICE_UPLOAD_DIR` / `HUAWEI_TTS_OUTPUT_DIR` | 否 | 录音与语音合成产物目录 |

安全约定：

- `.env`、`scripts/env`、`config/application-dev.yml`、`.deploy/` 已在 `.gitignore` 中，禁止提交真实密钥；
- 生产环境建议由 KMS / Vault / 容器 Secret 注入；
- `JWT_SECRET` 轮换会使已签发 Token 全部失效，需在低峰期执行。

---

## 七、测试与质量

```bash
# 后端单元测试
mvn test

# 前端单元测试（Vitest）
cd ylysh-web && npm test

# 前端视觉回归（需要浏览器环境）
cd ylysh-web && npm run visual:check

# MCP 冒烟、EDA 冒烟、OCR 评测（按需，依赖对应环境）
bash scripts/mcp-smoke.sh
bash scripts/eda-smoke.sh
bash scripts/ocr-benchmark/run.sh
```

测试覆盖智能体意图路由、安全闸门、知识库检索、用药计划、紧急事件、通知治理等核心链路；评测集位于 `src/main/resources/evaluation/`。

---

## 八、远程运维脚本

`scripts/remote_ops.py` 用于通过 SSH 对云服务器执行部署自检，默认执行三条只读命令：

1. `docker ps` 容器状态；
2. 首页 HTTP 状态码；
3. 后端 `/backend/actuator/health` 健康检查。

```bash
pip install paramiko

# 默认三条自检（自动查找私钥）
python scripts/remote_ops.py

# 指定私钥 / 密码 / 超时
python scripts/remote_ops.py --key ~/.ssh/id_ed25519 --command-timeout 90
python scripts/remote_ops.py --ask-password
python scripts/remote_ops.py --connect-timeout 15

# 自定义命令（可重复）
python scripts/remote_ops.py --cmd "docker logs --tail 100 yinling-api"

# 查看全部参数
python scripts/remote_ops.py --help
```

脚本特性：

- 分类捕获认证失败、主机指纹不匹配、连接超时、协议异常、网络不可达、命令超时、连接中断，并给出中文排查建议；
- 支持 `known_hosts` 严格校验；私钥按 `YLYSH_SSH_KEY` → 脚本目录 → `.deploy/` → `~/.ssh/` 顺序查找；
- 单条命令输出上限 64 KB，超时与退出码可被自动化流程判定（`0` 成功、`1` 命令失败、`2` 连接/参数错误、`130` 用户中断）；
- 私钥与密码不进入仓库，建议使用 `--ask-password` 避免命令行历史泄露。

---

## 九、部署

| 方式 | 说明 |
| --- | --- |
| Docker Compose | 根目录 `docker-compose.yml`，包含 `mysql`、`api`、`worker`、`web` |
| 华为云 CCE/K8s | `deploy/huawei-cloud/` 下的命名空间、Secret 示例、Deployment、Service/Ingress 清单 |
| 传统主机 | `scripts/start-app.sh` / `start-app.ps1`，或 systemd（见启动手册） |

上线前请对照：

- [`docs/release/deployment-checklist.md`](docs/release/deployment-checklist.md)
- [`docs/release/multi-env-deployment.md`](docs/release/multi-env-deployment.md)
- [`docs/release/production-env-inventory-2026-12-04.md`](docs/release/production-env-inventory-2026-12-04.md)

Nginx 将 `/backend/**` 反向代理到后端（`nginx.conf`），并关闭 SSE 缓冲以支持实时事件。

---

## 十、文档索引

| 文档 | 内容 |
| --- | --- |
| [`docs/competition.md`](docs/competition.md) | 作品定位、架构、能力对比、演示脚本 |
| [`docs/brand-and-positioning.md`](docs/brand-and-positioning.md) | 品牌与主题重定位说明（灵犀守护） |
| [`docs/drug-assets/README.md`](docs/drug-assets/README.md) | 药物图片素材库规范与接入方式 |
| [`docs/api.md`](docs/api.md) | 接口清单、请求响应、错误码 |
| [`docs/runbook-startup.md`](docs/runbook-startup.md) | 启动脚本、配置项、退出码与排错 |
| [`docs/startup-invocation-examples.md`](docs/startup-invocation-examples.md) | 多语言启动调用示例 |
| [`docs/model-evaluation.md`](docs/model-evaluation.md) | 模型与风险引擎评估口径 |
| [`docs/release/deployment-checklist.md`](docs/release/deployment-checklist.md) | 部署前检查清单 |
| [`docs/release/multi-env-deployment.md`](docs/release/multi-env-deployment.md) | 多环境部署说明 |
| [`docs/compliance-mapping.md`](docs/compliance-mapping.md) | 合规与数据安全映射 |
| [`docs/prospective-study-protocol.md`](docs/prospective-study-protocol.md) | 前瞻性验证方案 |
| [`docs/eda-实施方案对照表.md`](docs/eda-实施方案对照表.md) | 事件驱动架构实施对照 |
| [`docs/kms-vault-implementation-2026-12-05.md`](docs/kms-vault-implementation-2026-12-05.md) | 知识库/KMS 实现说明 |
| [`docs/release/production-deployment-report-2026-12-05.md`](docs/release/production-deployment-report-2026-12-05.md) | 生产部署与验收记录 |
| [`docs/video-script-3min.md`](docs/video-script-3min.md) | 3 分钟演示视频脚本 |
| [`docs/agent-evaluation/report-2026-12-05.md`](docs/agent-evaluation/report-2026-12-05.md) | 智能体评测报告 |
| [`docs/api/ocr-structured-api-2026-12-05.md`](docs/api/ocr-structured-api-2026-12-05.md) | OCR 结构化接口说明 |
| [`docs/optimization/full-optimization-implementation-plan-2026-12-05.md`](docs/optimization/full-optimization-implementation-plan-2026-12-05.md) | 全量优化实施方案 |
| [`docs/db/rollback/U32__medication_plan_versioning_rollback.sql`](docs/db/rollback/U32__medication_plan_versioning_rollback.sql) | V32 迁移回滚脚本 |
| [`docs/digital-human/`](docs/digital-human/) | 3D 数字人总规范、场景环境适配、第三阶段 `/guardian` 接入方案与验收报告 |

更多文档见 `docs/` 目录。

---

## 十一、安全与合规

- **最小化采集**：仅采集照护决策所需信息，敏感字段脱敏存储与展示；
- **访问控制**：老人端、家属端、社区端 JWT 隔离，越权访问拦截；
- **全量审计**：关键操作记录 `traceId`，支持问题追溯；
- **密钥管理**：仓库不包含真实密钥；本地使用环境变量或 `scripts/env`，生产使用 KMS/Secret；
- **模型边界**：风险分与建议仅用于辅助排序，不作为诊断结论；缺少数据时明确提示"信息不足"；
- **地图 Key**：开发环境通过 `ylysh-web/.env.local` 注入高德 JS API Key（该文件已忽略）；构建产物中的客户端 Key 属于浏览器端公开凭据，请在控制台配置域名白名单并定期轮换。

---

## 十二、仓库说明

- 本仓库包含后端、前端、SQL、脚本、模型文件、部署清单与项目文档的完整源码；
- 以下内容因体积或敏感性**不纳入仓库**（见 `.gitignore`）：
  - `release/`（便携版运行包）、`发布材料/`、`.shots/`、根目录历次压缩包；
  - `ylysh-web/node_modules/`、`ylysh-web/dist-*/`、`target/`；
  - `.deploy/`（SSH 私钥）、`.env*`、`scripts/env`、`config/application-dev.yml`；
  - `.tmp/`、`data/`、`logs/` 等运行产物。
- 如需便携版或发布材料，请通过独立压缩包获取，不在此仓库内分发；
- 本仓库未附带开源许可证（无 `LICENSE` 文件），默认保留所有权利；如需开源请补充许可证后再公开分发。

---

## 十三、常见问题

| 现象 | 可能原因 | 处理 |
| --- | --- | --- |
| `Unknown database 'ylysh_db'` | 数据库未创建 | 执行 `CREATE DATABASE ylysh_db ...` |
| `Access denied for user` | 账号/密码错误或无权限 | 核对 `scripts/env` 与 MySQL 授权 |
| `JWT_SECRET 必须是...` | 未配置或仍是占位符 | 用 `openssl rand -base64 48` 生成 |
| 端口 8080 被占用 | 旧实例未停止 | `stop-app.ps1` 或 `kill $(cat logs/app.pid)` |
| 前端接口 404/502 | 后端未启动或代理目标错误 | 确认 8080 可访问，检查 `vite.config.js` 代理 |
| 智能体回答退化为规则结果 | 未配置 `AGENT_LLM_*` | 配置大模型或接受本地规则引擎降级 |
| 运维脚本认证失败 | 私钥未授权 / 用户名错误 | 核对 `authorized_keys`，或使用 `--ask-password` |
| 运维脚本拒绝连接 | `known_hosts` 指纹不一致 | 更新 known_hosts，或 `--known-hosts` 指定正确文件 |

---

<p align="center">灵犀守护 · 让照护从"事后询问"走向"主动发现与协同处置"</p>