# 灵犀守护 · Lingxi Guardian

> 面向全人群、全场景的多模态 AI 健康照护与用药安全平台
>
> Spring Boot 3.3.5 + JDK 17 + MySQL 8 + Vue 3 + Vite 6

灵犀守护是一个面向全人群、全场景的多模态健康照护与用药安全平台。系统把语音、照片、位置轨迹与 IoT 时序统一为可追溯的多模态证据，由可解释风险模型与工具编排智能体给出"先关注谁、先做什么"的建议，联动家庭、社区与基层卫生机构完成处置，并将干预结局回写用于评测与模型迭代。

平台覆盖居家、社区、机构三类场景与老人、儿童、慢病、孕产等家庭成员：首个落地场景是**居家用药安全**（漏服、错服、重复服药、异常未响应），同一套机制可扩展到跌倒、走失、静默异常等风险场景。

> **定位边界**：本系统是辅助风险排序与照护决策的工具，不用于疾病诊断，不替代医生判断，也未经过前瞻性临床验证。相关说明见 [`docs/model-evaluation.md`](docs/model-evaluation.md)。

---

## 文档导读

本 README 按开源项目文档惯例组织，覆盖以下核心模块：

| 核心模块 | 对应章节 |
| --- | --- |
| 项目概述（定位 / 特性 / 场景） | [项目简介](#灵犀守护--lingxi-guardian)、[一、核心能力](#一核心能力)、[二、系统架构](#二系统架构) |
| 环境依赖（语言 / 第三方 / 系统） | [五、快速开始 · 5.1 环境要求](#51-环境要求) |
| 快速开始（安装 / 配置 / 启动） | [五、快速开始](#五快速开始) |
| 使用指南（功能 / 命令 / 场景） | [三、功能说明](#三功能说明)、[四、目录结构](#四目录结构) |
| 配置说明（配置项 / 取值） | [六、配置说明](#六配置说明) |
| 常见问题（排查 / 解决） | [十三、常见问题](#十三常见问题) |
| 贡献指南（流程 / 规范） | [十四、贡献指南](#十四贡献指南) |

文首的「交接速览」集中说明项目是什么、怎么跑、3D 数字人进度与下一步建议，适合新接手的同学优先阅读。

如需可直接复制的代码与配置，见 [十五、核心功能代码示例](#十五核心功能代码示例可直接运行) 与 [十六、配置文件与依赖片段](#十六配置文件与依赖片段)。

---

## 交接速览（给接手的 AI / 工程伙伴）

> 本节面向「读取本仓库继续推进项目」的 AI 或工程人员，集中说明项目是什么、怎么跑、3D 数字人做到哪一步、下一步做什么。

![3D 数字人 guardian-b 舞台形象（科技风深色舞台）](docs/digital-human/assets/digital-human-stage-16x9-20261212.png)

*图为 3D 数字人 guardian-b 舞台渲染：深空蓝科技风舞台上的数字伙伴（`guardian-b.min.glb`，6.4MB，10 段动画 / 12 形态键，自然站姿修正）。WebGL / 模型不可用时无感回退 2D 形象 `GuardianAvatar`。*

### 1. 项目是什么

- **业务定位**：面向全人群、全场景的多模态 AI 健康照护与用药安全平台；首个落地场景为**居家用药安全**（漏服、错服、重复服药、异常未响应）。
- **三端**：老人端 H5（大字 + 语音，`/elder-login`、`/elderly`、`/guardian`）、家属 Web、社区工作台，另有管理后台。
- **后端**：`src/main/java/com/example/ylysh/`；**前端**：`ylysh-web/`（Vue 3 + Vite 6）；**数据库**：MySQL 8 + Flyway 迁移（`src/main/resources/db/migration/`）。

### 2. 怎么跑起来

```bash
# 后端（JDK 17 + Maven 3.9 + MySQL 8）
cp scripts/env.example scripts/env    # Windows: Copy-Item scripts\env.example scripts\env
mvn -DskipTests package
$env:APP_PROFILE='dev'; .\scripts\start-app.ps1   # 健康检查 :8081/actuator/health

# 前端
cd ylysh-web && npm install && npm run dev       # http://localhost:5173，/backend 代理到 :8081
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
| 模型 | `ylysh-web/public/digital-human/guardian-b/guardian-b.min.glb`（6,721,724 B ≈ 6.4MB，含骨架：54 bones / 23 joints / 11 skinned meshes / 21,842 顶点，10 段动画 / 12 形态键） |
| 模型清单 | `ylysh-web/public/digital-human/guardian-b/guardian-manifest.json`（骨架 / 动画清单，供加载器读取） |
| 场景配置 | `ylysh-web/public/digital-human/scene-config.json`（`home` 老人端 / `showcase` 独立展示；科技风深空蓝） |
| Blender 生产管线 | `lingxi-digital-human/blender/`（`scripts/` 脚本、`source/` 参数、`working/` 中间产物、`renders/` 验收渲染） |
| 2D 兜底形象 | `ylysh-web/src/assets/digital-human/elder-female-3d.png`（3D 不可用时降级，非 3D 模型） |
| 回滚资产 | `ylysh-web/public/digital-human/elder-female.glb`、`guardian-manifest.json`（旧模型，仅保留回滚，无运行时引用） |

**前端封装**

| 项 | 位置 |
| --- | --- |
| 场景组件 | `ylysh-web/src/components/GuardianTwinScene.vue`（进度 / 降级 / 重试 / 状态注入） |
| 组合式函数 | `ylysh-web/src/composables/useGuardianTwin.js`（模型加载、口型、动画、降级；装载 guardian-b 时注入自然站姿 `basePose`） |
| 动画映射 | `ylysh-web/src/three/guardianTwin/animationController.js`（`STATE_CLIP`） |
| 姿态控制 | `ylysh-web/src/three/guardianTwin/rigController.js`（`leftArmDown` / `rightArmDown` 自然站姿修正，逐帧不累积） |
| 场景配置加载 | `ylysh-web/src/three/guardianTwin/sceneConfig.js`（异常回落内置默认） |
| 环境控制 | `ylysh-web/src/three/guardianTwin/environmentController.js` |
| 老人端入口 | `ylysh-web/src/views/GuardianSpace.vue`（`/guardian`） |
| 展示页 | `ylysh-web/src/views/GuardianTwinShowcase.vue`（`/guardian-twin-showcase`） |

**状态机**：`GuardianSpace.vue` 的 `avatarState`（离线→`idle`；`sosArmed`→`speaking`；否则 speaking > listening > thinking > idle）经 `watch` 注入 `twinRef.setState({ character: { state } })`；口型由 `useLipSync` 的 `lipLevel` 驱动。

**降级链**：WebGL 初始化失败 / 模型下载失败（含 3 次重试）/ 上下文丢失 → `GuardianTwinScene` `emit('unsupported')` → `avatar3dOk=false` → 渲染 2D `GuardianAvatar`；降级后「刷新」会重建 3D 组件重试（不整页刷新）。

### 5. 当前进度（截至 2026-12-13）

- 数字人二部曲 W4 已闭环（评审 PASS）：体型比例 6.13（口径 5.5–6.5）、待机动画循环连续、四视图验收通过。
- **第三阶段 `/guardian` 接入 3D**：
  - **S1 接入 + S2 状态联动：已完成**（`GuardianSpace.vue` 用 `GuardianTwinScene` 替换原程序化 3D，状态链接入）。
  - **S3 布局精细化微调：已完成**（4px 间距令牌、圆角对齐设计系统、断点 1024/900/720/480/1600、热区 ≥44px、孤字折行修复）。
  - **S4 降级链与配置降级：已完成**（A4 降级兜底 / A5 配置降级真实浏览器实测通过，Chrome 全场景 + Firefox 抽测，含「刷新重试 3D」方案外增补）。
  - **S5 构建产物同步：已完成**（`guardian-b.min.glb` 与 `scene-config.json` 同步两处 static，字节一致）。
  - **S6 浏览器实测与 A1–A8 汇总：已完成**（12 个状态节点 + 减少动效共 37 个场景，1440×900 / 820×1180 / 390×664 三档设备仿真逐状态出图，A1–A8 全部通过）。
- **guardian-b 模型切换（2026-12-12）**：`/guardian` 与展示页模型引用 100% 统一为 `guardian-b/guardian-b.min.glb`（6.4MB，含骨架，10 段动画 / 12 形态键）；场景改为深空蓝科技风；新增 `rigController` 自然站姿修正（T-pose → 双臂垂下）；`PCFSoftShadowMap` 改用 `PCFShadowMap`（three r187）。线上 `/guardian` 加载 730ms、console error 0。
- 质量证据：前端 748 例通过（59 文件）；`npm run build` 通过（87 个 JS chunk，无旧模型引用）并同步两处 static；Chrome / Edge / Firefox / WebKit(Safari 同源) × 1440×900、820×1180、390×844 全部 PASS（无溢出 / 无重叠 / 无孤字）；S6 真实 Chrome 设备仿真 37 场景零 pageerror、横向溢出恒为 0、交互响应 ≤50ms。

### 6. 下一步建议

1. 第三阶段 S1–S6 已全部完成，具备验收条件；详见 [S6 复核报告](docs/digital-human/第三阶段_S6浏览器实测与真机仿真复核报告.md) §9 验收汇总。
2. 物理真机复核：本阶段真机复核为**本机设备仿真**（真实 Chrome 内核 + 机型描述符），**物理手机 / 平板上的 GPU 帧率、实体触摸、系统 TTS 音色、macOS Safari 真机**需发布前补做。
3. 遗留：弱口令改密方案、预发布门禁验收报告、W4 计划变更干系人确认单待发、周度任务 `4ee52d9b` 继续/关闭待确认。

### 7. 关键约束（改动前必读）

- 第三阶段**不新增后端、不动数据库、不重写渲染器**（JS-only，复用 `guardianTwin/*`）。
- 适老化优先：字号 / 对比度 / 文字优先 / 颜色非唯一风险区分 / `prefers-reduced-motion`；3D 仅占 `.g-stage`，不得遮挡 `.g-bubble` 与 `.g-actions`。
- 仓库不含真实密钥；`.env`、`scripts/env`、`config/application-dev.yml` 已忽略。
- 改动数字人模型或场景配置需重跑字节一致性核对（`guardian-b.min.glb` 与 `scene-config.json` 在 `public/` 与两处 static 应一致；旧 `elder-female.glb` 仅作回滚资产，无运行时引用）。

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
| [`docs/digital-human/数字人guardian-b实测报告_2026-12-12.md`](docs/digital-human/数字人guardian-b实测报告_2026-12-12.md) | guardian-b 模型切换实测（模型统一、科技风场景、自然站姿、线上数据） |
| [`docs/digital-human/舞台背景深色评估与结论_V1.0.md`](docs/digital-human/舞台背景深色评估与结论_V1.0.md) | 舞台深色科技风背景评估与结论 |
| [`docs/digital-human/数字人放松站姿调整方案_V1.0.md`](docs/digital-human/数字人放松站姿调整方案_V1.0.md) | 自然站姿（T-pose 修正）调整方案 |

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
| PWA 支持 | `assets/manifest.webmanifest` + Service Worker，可添加到主屏 |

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

### 3.9 新工作台页面使用说明

数字人工作室（Studio）是 3D 数字人的「制作台」，与老人端 `/guardian` 完全隔离：这里改的是预览实例，不影响老人端的用药确认、紧急呼救与语音问答。技术栈仍是 Vue 3 + Three.js，没有引入新渲染框架。

**页面入口**

| 项 | 值 |
| --- | --- |
| 路由路径 | `/digital-human/studio` |
| 路由名称 | `DigitalHumanStudio` |
| 本地地址 | `http://localhost:5173/digital-human/studio`（先执行 `cd ylysh-web && npm run dev`） |
| 页面文件 | `ylysh-web/src/views/DigitalHumanStudio.vue` |
| 3D 容器 | `ylysh-web/src/components/GuardianTwinScene.vue` |
| 场景配置 | `ylysh-web/public/digital-human/scene-config.json` |
| 访问边界 | 独立验收页，未接入老人端业务流程，不需要登录态 |

**功能模块拆解**

| 区域 | 模块 | 能力 |
| --- | --- | --- |
| 左栏 · 角色 | 人物信息 | 展示模型文件、骨骼数、形态键数、动画数、场景配置来源 |
| 左栏 · 角色 | 外观切换 / 服装 / 发型 | 切换右侧材质页签，进入对应外观参数 |
| 左栏 · 动作 | 待机 / 挥手 / 聆听 / 点头 / 播报 / 思考 / 关切 | 对应模型自带 clip：`Idle_Breathing`、`Greet`、`Listen`、`Nod`、`Speak`、`Think`、`Concerned` |
| 左栏 · 场景 | 科技舞台 / 暖光客厅 / 对话坐姿 | 三套程序化场景，切换时重建灯光、道具与机位 |
| 中部 · 预览 | 3D 角色预览区 | 拖拽旋转、滚轮缩放、表情与动作实时生效 |
| 右栏 · 表情 | 自然 / 微笑 / 惊讶 / 倾听 / 关切 / 开心 | 经 `FaceController` 统一合成，不与口型互相覆盖 |
| 右栏 · 材质 | 皮肤 / 头发 / 服装 | 配色预设 + 发型显隐（完整 / 轻盈发丝 / 无头发） |
| 底部 · 控制栏 | 播放控制 / 语音测试 / 截图 / 镜头 / 设置 | 播放暂停与进度、浏览器 TTS 口型联调、PNG 截图、自动旋转与复位、身高体型调节 |

**从进入页面到完成基础操作**

1. 启动后端（可选）与前端：`cd ylysh-web && npm run dev`，浏览器打开 `http://localhost:5173/digital-human/studio`。
2. 等待右上角状态标签从「加载中 xx%」变为「场景就绪」，中部出现 3D 角色（首次需下载约 6.4 MB 模型，弱网会自动重试 3 次）。
3. 在左栏「场景」选择一套布景：默认「科技舞台」，可切到「暖光客厅」或「对话坐姿」；切换后机位、灯光与道具会一起更新，镜头复位基准同步刷新。
4. 在左栏「动作」点选动作：一次性动作（挥手 / 点头）播完自动回到待机，循环状态（聆听 / 播报 / 思考 / 关切）保持到再次切换。
5. 在右栏「表情」点选表情；「倾听」会同时把状态切到 listening，便于观察头部与眼神变化。
6. 在右栏「材质」选择皮肤 / 头发 / 服装页签，点击色块即时预览；切到「头发」页签可再选发型显隐。
7. 点击底部「设置」，用滑杆微调身高与体型（0.90×–1.10×），或点「恢复默认外观」还原。
8. 点击底部「语音测试」，输入播报文本后点「开始播报」，可观察口型跟随与静音回落；点「停止」立即收口。
9. 点击底部「截图」保存当前画面为 PNG；点「镜头」开启自动旋转，点「设置 → 复位镜头」回到该场景的默认机位。

**验收截图**（1440×900 实测）

| 场景 | 截图 |
| --- | --- |
| 科技舞台 | [studio-tech.png](docs/digital-human/studio/studio-tech.png) |
| 暖光客厅 | [studio-room.png](docs/digital-human/studio/studio-room.png) |
| 对话坐姿 | [studio-seat.png](docs/digital-human/studio/studio-seat.png) |
| 表情 + 动作 | [studio-action.png](docs/digital-human/studio/studio-action.png) |

> 能力边界：guardian-b 只有 12 个表情形态键，没有脸型、五官与服装的独立网格，因此本页提供的是「外观参数」（肤色 / 发色 / 服装配色 / 发型显隐 / 身高体型），不是真正的捏脸。脸型捏合需要 VRM 资产 + `three-vrm` 的 blendshape，属于后续独立迭代。

### 3.10 工作台参数配置文档

工作台的可配置项分三层：场景配置（JSON 文件，改完刷新即生效）、外观参数（页面交互或组件方法）、页面枚举（动作 / 表情 / 场景取值）。配置文件地址固定为 `/digital-human/scene-config.json`，请求带 `no-store`，校验不通过时整体降级到内置默认场景，不阻断渲染。

**① 场景配置：顶层结构**

| 参数名 | 数据类型 | 默认值 | 取值范围 | 说明与使用场景 |
| --- | --- | --- | --- | --- |
| `version` | number | `1` | 仅 `1` | 配置版本号，非 1 时整份配置判为非法并降级 |
| `scenes` | object | 内置三套场景 | 至少 1 个键 | 场景字典，键即场景名；工作台使用 `studioTech`、`studioRoom`、`studioSeat`，另有 `home`、`homeTech`、`showcase` |
| `scenes.<mode>.background` | string | 各场景不同 | `#rrggbb` / `0xrrggbb` | 画布背景色，需与页面主题明暗一致 |
| `scenes.<mode>.fog` | object \| null | `null` | `{ color, near, far }` | 线性雾，用于拉开科技场景纵深；`null` 表示关闭 |
| `scenes.<mode>.lights` | array | 见各场景 | 至少 1 项 | 主灯光列表，逐项见下表 |
| `scenes.<mode>.stage` | array | 见各场景 | 可为空数组 | 舞台道具列表，逐项见下表 |
| `scenes.<mode>.camera` | object | 全身取景参数 | 见相机参数表 | 机位与缩放范围 |
| `scenes.<mode>.lighting` | object | 见光照参数表 | — | 曝光、环境贴图、阴影与补光 |
| `scenes.<mode>.character` | object | 不配置（原点站立） | `{ position, rotationY }` | 人物整体位移与转向；坐姿场景用 `position: [0, -0.42, 0]` 下沉，靠桌面遮住下半身 |
| `scenes.<mode>.effects` | object | 未配置即无效果 | `{ enabled, tier, items }` | 效果层，`tier` 为 `auto`/`low`/`medium`/`high`，`items[]` 逐项含 `type`、`stage`、`minTier`、`enabled`、`options` |

**② 灯光项 `lights[]`**

| 参数名 | 数据类型 | 默认值 | 取值范围 | 说明与使用场景 |
| --- | --- | --- | --- | --- |
| `type` | string | 必填 | `hemisphere` / `ambient` / `directional` / `point` | 灯光类型，写错该灯被跳过并记录错误日志 |
| `name` | string | `''` | 任意字符串 | 灯光名，便于排查与截图标注 |
| `color` | string | `#ffffff` | `#rrggbb` | 非半球光的颜色 |
| `skyColor` / `groundColor` | string | `#ffffff` | `#rrggbb` | 仅 `hemisphere` 使用，天空色与地面反射色 |
| `intensity` | number | 必填 | ≥ 0 | 光强；主光常用 2.0–2.8，点光常用 10–18 |
| `position` | number[3] | `[0,0,0]` | 三个有限数字 | 光源位置 `[x, y, z]`，单位米 |
| `distance` | number | `0` | ≥ 0 | 仅 `point` 使用，光照衰减距离，0 表示不衰减 |
| `castShadow` | boolean | `false` | `true` / `false` | 是否投影；建议每个场景只开一盏，控制移动端开销 |

**③ 舞台道具 `stage[]`**

| 参数名 | 数据类型 | 默认值 | 取值范围 | 说明与使用场景 |
| --- | --- | --- | --- | --- |
| `kind` | string | 必填 | `disc` / `plant` / `stool` / `grid` / `ring` / `panel` / `desk` / `shelf` / `sofa` / `window` | 道具类型；非法类型被跳过 |
| `name` | string | `''` | 任意字符串 | 道具名 |
| `position` | number[3] | `[0,0,0]` | 三个有限数字 | 摆放位置，单位米 |
| `rotation` | number[3] | `[0,0,0]` | 三个数字（角度制） | 绕 X/Y/Z 旋转，内部转弧度 |
| `size` | number[2] \| number[3] | 随类型 | 正数数组 | 宽度/高度/深度，`desk`、`shelf`、`sofa` 用三元组 |
| `color` | string | 随类型 | `#rrggbb` | 主色；`backColor`、`legColor`、`cushionColor`、`frameColor` 分别覆盖背板 / 桌腿 / 抱枕 / 窗框 |
| `roughness` / `metalness` | number | `0.82` / `0.04` | 0–1 | PBR 材质参数，科技场景提高金属度、降低粗糙度 |
| `opacity` | number | `1` | 0–1 | 透明度；`< 1` 时自动开启透明渲染 |
| `emissive` / `emissiveIntensity` | string / number | `#000000` / `1` | 颜色 / ≥ 0 | 自发光，用于发光台面与屏幕 |
| `radius` / `thickness` / `segments` | number | 随类型 | 正数 / 正数 / 整数 | `disc`、`stool`、`ring` 的半径、环宽与分段数 |
| `size`（grid） | number | `10` | 正数 | 科技网格边长 |
| `divisions`（grid） | number | `20` | 正整数 | 网格分割数，越大越密 |
| `shelves`（shelf） | number | `4` | ≥ 1 的整数 | 书架层数 |
| `books`（shelf） | boolean | `true` | `true` / `false` | 是否生成程序化书本（关闭可减少移动端实例数） |
| `bookColors`（shelf） | string[] | 内置 5 色 | `#rrggbb` 数组 | 书本配色池 |
| `top` / `leg` / `back`（desk） | number / number / boolean | `0.06` / `0.06` / `false` | 正数 / 正数 / 布尔 | 桌面厚度、桌腿厚度、是否加挡板（默认不加，避免遮挡人物） |

**④ 相机参数 `camera`**

| 参数名 | 数据类型 | 默认值 | 取值范围 | 说明与使用场景 |
| --- | --- | --- | --- | --- |
| `distanceHeight` | number | `1.75` | > 0 | 机位距离 = 身高 × 该系数，控制全身取景 |
| `distanceRadius` | number | `3.0` | > 0 | 机位距离 = 模型半径 × 该系数，二者取较大值 |
| `minDistance` / `maxDistance` | number | `0.7` / `3.6` | > 0 | 缩放范围（再乘身高），防止钻到地板下或人物出画 |
| `minPolar` / `maxPolarExtra` | number | `0.28` / `0.12` | 弧度 | 俯仰限制，`maxPolar = π/2 + maxPolarExtra` |
| `targetYOffset` | number | `0.1` | -1–1 | 视线目标在身高上的偏移比例，正值看向躯干中段 |
| `target` | number[3] | 不配置 | 三个数字 | 绝对视线目标；配置后改用近景机位（坐姿对话场景用 `[0, 1.06, 0]`） |
| `distance` | number | 不配置 | > 0 | 绝对机位距离，配合 `target` 使用，坐姿场景取 `1.7` |
| `lift` | number | `0` | 数字 | 近景机位的垂直抬升，微调平视 / 俯视感 |

**⑤ 光照参数 `lighting`**

| 参数名 | 数据类型 | 默认值 | 取值范围 | 说明与使用场景 |
| --- | --- | --- | --- | --- |
| `exposure` | number | `1` | > 0 | 色调映射曝光；暖光客厅约 1.05，科技舞台约 1.12 |
| `environment.enabled` | boolean | `true` | 布尔 | 是否生成 PMREM 环境贴图（RoomEnvironment） |
| `environment.intensity` | number | `0.6` | ≥ 0 | 环境贴图强度，金属材质主要靠它出反射 |
| `environment.anisotropy` | number | `4` | 1–16 | 各向异性过滤，斜视时贴图清晰度 |
| `shadow.enabled` | boolean | `true` | 布尔 | 是否启用阴影 |
| `shadow.mapSize` | number | `2048` | ≥ 256 | 阴影贴图分辨率，移动端可降到 1024 |
| `shadow.bias` / `shadow.normalBias` | number | `-0.0005` / `0.02` | 小数 | 消除阴影条纹与自阴影 |
| `shadow.radius` / `shadow.blurSamples` | number | `3` / `12` | ≥ 1 | 软阴影半径与采样数 |
| `shadow.camera.left/right/top/bottom/near/far` | number | `-3/3/4/-1/0.5/12` | 数字 | 正交阴影相机范围，人物比例变化时同步调整 |
| `fills` | array | `[]` | 灯光项数组 | 不投影的补光，结构与 `lights[]` 相同 |

**⑥ 效果层 `effects.items[]`**

| 参数名 | 数据类型 | 默认值 | 取值范围 | 说明与使用场景 |
| --- | --- | --- | --- | --- |
| `type` | string | 必填 | `particle` / `material-xray` / `annotation` / `section` / `timeline` / `roam` | 效果类型，未登记的类型不挂载 |
| `stage` | string | `data` | `material` / `motion` / `render` / `annotation` / `interaction` / `data` | 效果所属阶段，仅用于诊断展示 |
| `minTier` | string | `low` | `low` / `medium` / `high` | 低于当前画质档位时跳过，避免低端机卡顿 |
| `enabled` | boolean | `false` | 布尔 | 是否启用；缺省视为关闭 |
| `options.count`（particle） | number | 档位上限 | 0–800 | 粒子数量，科技舞台取 260 |
| `options.range`（particle） | object | 2m 立方 | `{ x:[min,max], y:[min,max], z:[min,max] }` | 粒子分布范围 |
| `options.size` / `color` / `speed`（particle） | number / string / number | `0.03` / `#bfe8ff` / `1` | 正数 / 颜色 / 数字 | 粒子尺寸、颜色与上升速度 |

**⑦ 外观参数（页面交互 / 组件方法 `setAppearance`）**

| 参数名 | 数据类型 | 默认值 | 合法取值范围 | 功能与使用场景 |
| --- | --- | --- | --- | --- |
| `skin` | string | `#ffffff` | `#rrggbb` | 肤色乘子，作用于 `Head_Mesh`、`Body_Mesh`；`#ffffff` 为原始贴图 |
| `hair` | string | `#ffffff` | `#rrggbb` | 发色乘子，作用于两层头发网格；只能压暗，不能凭空提亮 |
| `outfit` | string | `#ffffff` | `#rrggbb` | 服装配色乘子，作用于 `avaturn_look_0` |
| `hairStyle` | string | `full` | `full` / `light` / `none` | 发型显隐：完整 / 隐藏发丝层 / 隐藏全部头发 |
| `height` | number | `1` | `0.9`–`1.1` | 整体身高缩放，超出范围会被夹紧 |
| `build` | number | `1` | `0.9`–`1.1` | 体型（水平方向）缩放，仅影响 X/Z 轴 |

**⑧ 页面枚举取值**

| 参数名 | 数据类型 | 默认值 | 合法取值范围 | 功能与使用场景 |
| --- | --- | --- | --- | --- |
| `scene` | string | `studioTech` | `studioTech` / `studioRoom` / `studioSeat` | 当前布景，切换时重建灯光、道具、机位与效果 |
| `action` | string | `idle` | `idle` / `greet` / `listen` / `nod` / `speak` / `think` / `care` | 动作入口，映射到模型自带 clip |
| `expression` | string | `neutral` | `neutral` / `smile` / `surprise` / `listening` / `concerned` / `happy` | 表情入口，`listening` 会同时切到倾听状态 |
| `materialTab` | string | `skin` | `skin` / `hair` / `outfit` | 右侧材质页签 |

> 修改场景配置后无需改代码：保存 `scene-config.json` 并刷新页面即可看到效果；若配置校验失败，控制台会打印具体字段路径，页面自动回退到内置默认场景。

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

**关键第三方依赖**（版本以 `pom.xml` 与 `ylysh-web/package.json` 为准）：

| 依赖 | 版本 | 用途 |
| --- | --- | --- |
| Spring Boot | 3.3.5 | 后端框架 |
| MyBatis-Plus | 3.5.7 | ORM（Spring Boot 3 专用 starter） |
| 华为云 SDK | 3.1.221 | SIS 语音 / OCR / Moderation |
| jjwt | 0.12.6 | JWT 签发与校验 |
| Flyway | 由 Spring Boot BOM 管理 | 数据库版本迁移 |
| Vue | 3.5.x | 前端框架 |
| Vite | 6.x | 前端构建工具 |
| Three.js | 0.187.x | 3D 数字人渲染 |
| Element Plus / ECharts | 2.9.x / 6.1.x | UI 组件与图表 |
| Python（可选） | 3.8+ | 远程运维脚本 `scripts/remote_ops.py`，依赖 Paramiko |

**系统要求**：Windows 10/11、macOS 12+ 或 Linux；后端需可监听 `8081`（dev/eval）或 `8080`（prod/容器），前端开发服务器使用 `5173`；Docker 方式需 Docker Desktop 24+ 与 Compose v2。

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

健康检查：`http://127.0.0.1:8081/actuator/health`（dev/eval 默认 8081，prod 默认 8080，可用 `SERVER_PORT` 覆盖）

配置优先级、退出码与排错说明见 [`docs/runbook-startup.md`](docs/runbook-startup.md)。

### 5.4 启动前端

```bash
cd ylysh-web
npm install
npm run dev        # http://localhost:5173
```

开发服务器会把 `/backend/**` 代理到 `http://localhost:8081`（dev/eval profile 的端口，见 `ylysh-web/vite.config.js`）。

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

> 根目录 `docker-compose.yml` 默认使用 `dev` 演示配置（数据库口令为演示值 `yinling-demo-only`，可用 `DB_PASSWORD` 覆盖；容器内仍监听 8080），仅用于本地演示。生产环境必须改用 `.deploy/server/docker-compose.yml` 的 `prod` 编排并注入 `JWT_SECRET`、数据库凭据与云服务密钥。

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
| [`docs/architecture/五层架构代码示例_V1.0.md`](docs/architecture/五层架构代码示例_V1.0.md) | 接入/网关/业务/数据/基础设施五层的代码与配置示例 |
| [`docs/db/rollback/U32__medication_plan_versioning_rollback.sql`](docs/db/rollback/U32__medication_plan_versioning_rollback.sql) | V32 迁移回滚脚本 |
| [`docs/digital-human/`](docs/digital-human/) | 3D 数字人总规范、场景环境适配、第三阶段 `/guardian` 接入方案与验收报告 |
| [`docs/digital-human/虚拟仿真效果能力设计与优化方案_V1.0.md`](docs/digital-human/虚拟仿真效果能力设计与优化方案_V1.0.md) | 场景级仿真效果能力矩阵、效果层架构、档位预算与分期路线 |
| [`docs/digital-human/虚拟仿真效果-Web端接入指南_V1.0.md`](docs/digital-human/虚拟仿真效果-Web端接入指南_V1.0.md) | 效果层 Web 端环境依赖、初始化、配置与排查 |
| [`docs/digital-human/虚拟仿真效果-团结引擎接入指南_V1.0.md`](docs/digital-human/虚拟仿真效果-团结引擎接入指南_V1.0.md) | 团结工程激活、C# 脚本与双端参数对齐 |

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
| 前端接口 404/502 | 后端未启动或代理目标错误 | 确认 dev/eval 的 8081 可访问（prod 为 8080），检查 `vite.config.js` 代理 |
| 智能体回答退化为规则结果 | 未配置 `AGENT_LLM_*` | 配置大模型或接受本地规则引擎降级 |
| 运维脚本认证失败 | 私钥未授权 / 用户名错误 | 核对 `authorized_keys`，或使用 `--ask-password` |
| 运维脚本拒绝连接 | `known_hosts` 指纹不一致 | 更新 known_hosts，或 `--known-hosts` 指定正确文件 |

---

## 十四、贡献指南

### 14.1 分支与提交规范

- 默认分支为 `main`；功能开发请从最新 `main` 切出特性分支，例如 `feat/guardian-lipsync`、`fix/risk-score`。
- 提交信息采用 Conventional Commits 风格：`<type>(<scope>): <中文描述>`，示例：

```text
feat(agent): 新增用药冲突工具
fix(security): 修复越权访问
docs(guardian): 补充 S6 复核报告
```

- 常用 `type`：`feat` / `fix` / `docs` / `refactor` / `perf` / `test` / `build` / `chore`；`scope` 可用 `agent`、`web`、`knowledge`、`guardian`、`twin`、`security`、`rag` 等。
- 一次提交只做一件事，禁止提交构建产物（`target/`、`ylysh-web/dist/`、`node_modules/`）。

### 14.2 本地开发与自测

```bash
# 后端单元测试
mvn -B test

# 智能体基线门禁（离线规则通道 + 知识检索）
mvn -B -Dtest=BaselineEvaluationTest -Dbaseline.gate=true test

# 前端
cd ylysh-web
npm ci
npx vitest run        # 逻辑回归
npm run build         # 生产构建并同步 static
npm run a11y:check    # 无障碍门禁（需 Chromium）
```

### 14.3 提交前检查清单

- [ ] 未提交 `.env`、`scripts/env`、`config/application-dev.yml`、`.deploy/` 等敏感文件；
- [ ] 代码与文档中不含真实密钥、数据库口令或患者隐私数据；
- [ ] 前端改动通过 `npx vitest run` 与 `npm run build`；
- [ ] 后端改动通过 `mvn test`；涉及智能体 / 知识检索时额外跑基线门禁；
- [ ] 改动数字人模型或场景配置后，已重跑 `guardian-b.min.glb` 与 `scene-config.json` 字节一致性核对；
- [ ] 适老化与无障碍：字号 / 对比度 / 热区 ≥44px / `prefers-reduced-motion`，axe serious/critical 为 0。

### 14.4 Pull Request 流程

1. 从最新 `main` 切出分支，完成开发与自测；
2. 推送分支并创建 PR，目标分支为 `main`；
3. PR 描述说明「改了什么、为什么、如何验证」，并附关键证据（命令输出、截图或报告链接）；
4. CI 会自动执行：P0 功能状态校验、后端 `mvn test`、智能体基线门禁、前端 `vitest` + `build`、axe 无障碍门禁；
5. 评审通过后由维护者合并；合并前保持分支与 `main` 同步。

### 14.5 代码与文档规范

- 后端遵循现有分层（`controller` / `service` / `agent` / `config`），优先复用已有组件，不引入 Spring Security 全套过滤器；
- 前端使用 Vue 3 `<script setup>`，按域拆分 API 模块，3D 渲染复用 `src/three/guardianTwin/*` 封装；
- 统一 UTF-8 编码；中文注释说明「为什么」，不重复代码字面含义；
- 机器可读输出统一采用「单行 `<NAME>_RESULT ` + JSON（`ensure_ascii=False`）」约定，例如 `P1_RESULT`、`P2_RESULT`、`RELEASE_RESULT`；
- 文档变更同步更新 `docs/` 下对应说明，保证示例命令可直接复制执行。

### 14.6 行为准则

- 以老人与家属的使用体验为先，适老化与可达性优先于视觉效果；
- 不提交真实患者数据、隐私数据或生产凭据；
- 保持尊重与建设性的沟通，对本仓库提供的能力共同维护。

---

## 十五、核心功能代码示例（可直接运行）

以下示例均基于仓库真实的接口路径与模块命名，按使用场景分类。后端默认地址 `http://localhost:8080`；前端开发环境通过 Vite 代理 `/backend` 访问后端（见 16.4）。示例中的账号、老人 ID 请替换为实际数据。

### 15.1 快速开始：最小可运行闭环

```powershell
# 终端 1：启动后端（JDK 17）
cd E:\ICT\Medical
$env:APP_PROFILE='dev'; .\scripts\start-app.ps1

# 终端 2：启动前端
cd E:\ICT\Medical\ylysh-web
npm ci
npm run dev

# 终端 3：健康检查
curl http://localhost:8080/actuator/health
```

预期输出（HTTP 200）：

```json
{"status":"UP","groups":["liveness","readiness"]}
```

浏览器打开 `http://localhost:5173`，使用 5.6 节演示账号登录。

### 15.2 后端接口调用（curl）

**① 登录获取 Token**

```bash
curl -s -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"<家属账号>","password":"<密码>"}'
```

预期输出：

```json
{"code":0,"message":"success","data":{"token":"eyJ...","tokenType":"Bearer","userId":1}}
```

**② 智能体问答（文本）**

```bash
TOKEN=eyJ...   # 上一步返回的 token
curl -s -X POST http://localhost:8080/api/agent/chat \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $TOKEN" \
  -d '{"message":"王阿姨最近血压怎么样？","elderId":1,"role":"safety"}'
```

预期输出：`data` 中包含 `answer`、`steps`（工具调用轨迹）、`pendingAction`（待确认动作，如有）。

**③ 智能体流式问答（SSE）**

```bash
curl -N -X POST http://localhost:8080/api/agent/chat/stream \
  -H "Content-Type: application/json" \
  -H "Accept: text/event-stream" \
  -H "Authorization: Bearer $TOKEN" \
  -d '{"message":"帮我总结一下今天的用药情况","elderId":1}'
```

预期输出：按 `meta` / `delta` / `done` / `error` 事件逐段推送。

**④ 风险预测与用药冲突**

```bash
# 当前家属绑定老人的风险预测（无需传 elderId，后端按登录态解析）
curl -s http://localhost:8080/api/risk/prediction -H "Authorization: Bearer $TOKEN"

# 拟新增药品与在服计划的冲突检测
curl -s "http://localhost:8080/api/medication-plan/conflict-check?elderId=1&medicineName=%E9%98%BF%E5%8F%B8%E5%8C%B9%E6%9E%97" \
  -H "Authorization: Bearer $TOKEN"
```

预期输出：风险接口返回 `score` 与主要影响因素；冲突接口返回 `conflicts` 数组，无冲突时为 `[]`。

**⑤ 知识检索（证据分级）**

```bash
curl -s "http://localhost:8080/api/knowledge/search?keyword=%E8%80%81%E5%B9%B4%E9%AB%98%E8%A1%80%E5%8E%8B%E7%9A%84%E9%A5%AE%E9%A3%9F%E6%B3%A8%E6%84%8F" \
  -H "Authorization: Bearer $TOKEN"
```

预期输出：命中条目带 `evidenceLevel`（A/B/C），供安全闸门判断能否支撑高风险用药表述。

### 15.3 前端 API 封装与调用

新增一个 API 模块（与 `src/api/plan.js` 同风格）：

```js
// ylysh-web/src/api/risk.js
import request from './request'

/**
 * 风险预测：GET /api/risk/prediction
 * 后端按登录态解析当前家属绑定的老人，无需传 elderId。
 */
export async function getRiskPrediction() {
  const response = await request.get('/api/risk/prediction')
  const body = response?.data ?? {}
  if (body.code !== 0) {
    throw new Error(body.message || '风险预测失败')
  }
  return body.data ?? null
}
```

在 Vue 页面中调用（导入路径按组件所在目录调整）：

```vue
<script setup>
import { ref, onMounted } from 'vue'
import { getRiskPrediction } from '../../api/risk'

const prediction = ref(null)
const error = ref('')

async function load() {
  try {
    prediction.value = await getRiskPrediction()
  } catch (e) {
    error.value = e.message
  }
}

onMounted(load)
</script>

<template>
  <section>
    <p v-if="error" class="error">{{ error }}</p>
    <p v-else-if="prediction">风险分：{{ prediction.score }}</p>
    <p v-else>加载中…</p>
  </section>
</template>
```

预期输出：请求失败时 `error` 有值；成功时页面渲染 `prediction.score` 与影响因素。

### 15.4 智能体流式对话（完整组件）

使用仓库封装的 `streamChatWithAgent`，返回 `abort` 便于组件卸载时中断连接：

```vue
<script setup>
import { ref, onBeforeUnmount } from 'vue'
import { streamChatWithAgent } from '../../api/agent'

const answer = ref('')
const streaming = ref(false)
let runner = null

function onDelta(event) {
  answer.value += event.data?.delta ?? ''
}
function onDone() {
  streaming.value = false
}
function onError(event) {
  streaming.value = false
  answer.value = event.data?.message || '智能助手暂时不可用'
}

async function ask() {
  answer.value = ''
  streaming.value = true
  runner = streamChatWithAgent(
    { message: '王阿姨今天血压如何？', elderId: 1, role: 'safety' },
    { onDelta, onDone, onError }
  )
  await runner.done
}

onBeforeUnmount(() => runner?.abort())
</script>
```

预期输出：回答逐字追加到 `answer`；请求异常时显示友好提示；离开页面自动断开 SSE。

### 15.5 3D 数字人组件用法

`GuardianTwinScene` 是仓库封装的 3D 场景组件，真实 `props` / `emits` 如下：

```vue
<template>
  <GuardianTwinScene
    subject-id="elder-1"
    scene="home"
    :model-url="modelUrl"
    @ready="onReady"
    @unsupported="onUnsupported"
    @loading="onLoading"
    @progress="onProgress"
  />
</template>

<script setup>
import { ref } from 'vue'
import GuardianTwinScene from '../../components/GuardianTwinScene.vue'

const modelUrl = ref('')

function onReady(payload) {
  // payload: { clips, morphs, manifest, meta }
  console.log('可用动作：', payload.clips)
}
function onUnsupported(message) {
  console.warn('当前浏览器不支持 3D：', message)
}
function onLoading(loading) {
  console.log('加载状态：', loading)
}
function onProgress(progress) {
  console.log('加载进度：', progress)
}
</script>
```

组件通过 `ref` 暴露 `setState`、`setScene`、`setExpression`、`playAnimation`、`setFinger`、`setJoint` 等方法，可在业务页面中按需调用。

### 15.6 自定义扩展

**① 后端新增一个接口**（与现有 `Result` 返回体、分层约定一致）：

```java
// src/main/java/com/example/ylysh/controller/HelloController.java
package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.HelloService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class HelloController {

    private final HelloService helloService;

    @GetMapping("/api/hello")
    public Result<String> hello(@RequestParam(defaultValue = "world") String name) {
        return Result.ok(helloService.hello(name));
    }
}
```

```java
// src/main/java/com/example/ylysh/service/HelloService.java
package com.example.ylysh.service;

import org.springframework.stereotype.Service;

@Service
public class HelloService {
    public String hello(String name) {
        return "hello, " + name;
    }
}
```

验证：`curl "http://localhost:8080/api/hello?name=lingxi"` → `{"code":0,"message":"success","data":"hello, lingxi"}`。

**② 前端新增 API 模块**：参考 15.3，统一通过 `src/api/request.js` 发起请求，并在函数内校验 `body.code !== 0` 抛错。

**③ 数字人发布编排自定义回调**（`digital-human/tools/release_orchestration/`）：

```python
# 在现有项目中接入发布编排，并追加一个自定义回调
from release_orchestration import ReleaseOrchestrator
from release_orchestration.callbacks import Callback

class DingTalkCallback(Callback):
    type_name = "dingtalk"
    options: dict = {}

    def on_event(self, event) -> None:
        if event.type == "flow.finished":
            print(f"[dingtalk] 发布结束：{event.flow.state}")

orch = ReleaseOrchestrator.load("digital-human/tools/release_orchestration/examples/orchestration.config.example.json")
orch.add_callback(DingTalkCallback("release-notify"))
result = orch.run(work_dir="digital-human/out/solution-b-rig")
print(result.to_dict())
```

### 15.7 预期输出速查

| 场景 | 接口 / 方法 | 预期 |
| --- | --- | --- |
| 登录 | `POST /api/auth/login` | `code=0`，`data.token` 为 JWT |
| 智能体问答 | `POST /api/agent/chat` | `data.answer` + `data.steps`，高风险动作带 `pendingAction` |
| 流式问答 | `POST /api/agent/chat/stream` | SSE 事件 `meta`/`delta`/`done`/`error` |
| 风险预测 | `GET /api/risk/prediction` | `data.score` 与影响因素列表 |
| 冲突检测 | `GET /api/medication-plan/conflict-check` | `data.conflicts`，无冲突为 `[]` |
| 知识检索 | `GET /api/knowledge/search` | 命中条目含 `evidenceLevel`（A/B/C） |

---

## 十六、配置文件与依赖片段

本节给出常用配置文件的**关键片段**与配置项说明。完整配置以仓库内文件为准；所有含密钥的文件（`.env`、`scripts/env`、`config/application-dev.yml`）均已被 `.gitignore` 忽略，禁止提交真实值。

### 16.1 环境变量：`scripts/env`

- **文件路径**：`scripts/env`（由 `scripts/env.example` 复制）
- **生效条件**：`scripts/start-app.ps1` / `start-app.sh` 启动时读取；优先级 **进程环境变量 > `--env-file` > `scripts/env` > 根目录 `.env`**
- **使用场景**：本地开发与容器部署的数据库、密钥、大模型开关

```bash
# 运行环境：prod（默认）/ dev / eval
APP_PROFILE=prod
SERVER_PORT=8080

# 数据库（方式 A：拆分参数）
DB_HOST=127.0.0.1
DB_PORT=3306
DB_NAME=ylysh_db
DB_USERNAME=ylysh_app
DB_PASSWORD=change-me-in-local-env-file
DB_PARAMS=useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
# 方式 B：完整 JDBC 串，优先于方式 A
# DB_URL=jdbc:mysql://host:3306/ylysh_db?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai

# 安全（prod 必填，至少 32 位）
JWT_SECRET=replace-with-openssl-rand-base64-48-output

# 华为云能力（留空则语音/OCR 降级）
HUAWEI_REGION=cn-north-4
HUAWEI_PROJECT_ID=
HUAWEI_AK=
HUAWEI_SK=

# 大模型通道（可选）
# AGENT_LLM_ENABLED=true
# AGENT_LLM_ENDPOINT=http://127.0.0.1:11434/v1
# AGENT_LLM_API_KEY=ollama
# AGENT_LLM_MODEL=llama3.1:8b
```

| 变量 | 含义 | 可选值 / 默认值 |
| --- | --- | --- |
| `APP_PROFILE` | 运行环境 | `dev` / `prod` / `eval`，默认 `prod` |
| `SERVER_PORT` | 服务端口 | 默认 `8080` |
| `DB_HOST`/`DB_PORT`/`DB_NAME` | 拆分式数据库配置 | 默认 `127.0.0.1` / `3306` / `ylysh_db` |
| `DB_URL` | 完整 JDBC 串 | 优先级高于拆分式，留空则用方式 A |
| `DB_USERNAME`/`DB_PASSWORD` | 数据库账号 | 必填，禁止提交 |
| `JWT_SECRET` | JWT 签名密钥 | prod 必填，≥32 位；`openssl rand -base64 48` 生成 |
| `HUAWEI_*` | 华为云 AK/SK/区域/项目 | 留空则语音与 OCR 自动降级 |
| `AGENT_LLM_ENABLED` | 是否启用大模型 | 默认 `false`，启用后失败自动回退本地规则 |

### 16.2 应用配置：`src/main/resources/application.yml`

- **文件路径**：`src/main/resources/application.yml`（公共配置）+ `application-dev.yml` / `application-prod.yml`（环境差异） / `application-eval.yml`（离线评测）
- **生效条件**：Spring Boot 启动时加载，`spring.profiles.active` 决定叠加哪个环境文件；同名字段以环境文件与环境变量为准
- **使用场景**：端口、编码、数据库连接池、Flyway、JWT、华为云、智能体、业务阈值

```yaml
server:
  port: 8080
  servlet:
    encoding: { charset: UTF-8, enabled: true, force: true }

spring:
  application:
    name: yinling-medguard
  profiles:
    active: dev            # 本地 dev；华为云部署改 prod
  jackson:
    time-zone: GMT+8
    default-property-inclusion: non_null
  flyway:
    enabled: true
    baseline-on-migrate: true
    clean-disabled: true   # 严禁部署时清空业务库

jwt:
  secret: ${JWT_SECRET:yinling-medguard-dev-secret-key-change-me-please}
  expire-hours: ${JWT_EXPIRE_HOURS:12}

huawei:
  cloud:
    region: ${HUAWEI_REGION:cn-north-4}
    ak: ${HUAWEI_AK:}
    sk: ${HUAWEI_SK:}

agent:
  llm:
    enabled: ${AGENT_LLM_ENABLED:false}
    provider: ${AGENT_LLM_PROVIDER:auto}
    endpoint: ${AGENT_LLM_ENDPOINT:}
    api-key: ${AGENT_LLM_API_KEY:}
    model: ${AGENT_LLM_MODEL:}
    light-model: ${AGENT_LLM_MODEL_LIGHT:}
    timeout-seconds: ${AGENT_LLM_TIMEOUT:20}
    embedding-model: ${AGENT_LLM_EMBEDDING_MODEL:}

risk:
  model:
    path: ${RISK_MODEL_PATH:./model/risk-model.json}

app:
  cors:
    allowed-origins: ${APP_CORS_ALLOWED_ORIGINS:http://localhost:5173,http://127.0.0.1:5173}
```

| 配置项 | 含义 | 取值 / 默认 |
| --- | --- | --- |
| `server.port` | 服务端口 | 默认 `8080` |
| `spring.profiles.active` | 激活的环境配置 | `dev` / `prod` / `eval` |
| `spring.flyway.enabled` | 启动时自动执行迁移 | 默认 `true` |
| `jwt.secret` / `jwt.expire-hours` | JWT 密钥与有效期 | 默认值仅用于本地；prod 用环境变量覆盖 |
| `huawei.cloud.ak/sk` | 华为云凭证 | 留空则相关能力降级 |
| `agent.llm.enabled` | 大模型开关 | 默认 `false`，留空 API Key 时回退本地规则 |
| `agent.llm.timeout-seconds` | 大模型超时 | 默认 `20` 秒 |
| `risk.model.path` | 风险模型文件路径 | 默认 `./model/risk-model.json` |
| `app.cors.allowed-origins` | 允许跨域的前端来源 | 默认 `http://localhost:5173,http://127.0.0.1:5173` |

更多业务阈值（漏服时长、预警分、OCR 置信度、RAG 参数等）见 `application.yml` 的 `care:` 段，每项均带默认值与环境变量覆盖。

### 16.3 后端依赖：`pom.xml`

- **文件路径**：`pom.xml`
- **生效条件**：`mvn` 构建时解析；版本属性集中在 `<properties>`
- **使用场景**：新增依赖时保持与 Spring Boot 3.3.5 兼容

```xml
<properties>
    <java.version>17</java.version>
    <mybatis-plus.version>3.5.7</mybatis-plus.version>
    <huaweicloud.sdk.version>3.1.221</huaweicloud.sdk.version>
</properties>

<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
        <groupId>com.baomidou</groupId>
        <artifactId>mybatis-plus-spring-boot3-starter</artifactId>
        <version>${mybatis-plus.version}</version>
    </dependency>
    <dependency>
        <groupId>com.huaweicloud.sdk</groupId>
        <artifactId>huaweicloud-sdk-sis</artifactId>
        <version>${huaweicloud.sdk.version}</version>
    </dependency>
    <dependency>
        <groupId>io.jsonwebtoken</groupId>
        <artifactId>jjwt-api</artifactId>
        <version>0.12.6</version>
    </dependency>
    <dependency>
        <groupId>org.flywaydb</groupId>
        <artifactId>flyway-core</artifactId>
    </dependency>
</dependencies>
```

### 16.4 前端配置：`ylysh-web/vite.config.js` 与 `package.json`

- **文件路径**：`ylysh-web/vite.config.js`、`ylysh-web/package.json`、`ylysh-web/src/config.js`
- **生效条件**：`npm run dev` / `npm run build` 时读取；环境变量前缀为 `VITE_`
- **使用场景**：接口代理、构建分包、Mock 开关、演示模式、地图 Key

```js
// ylysh-web/vite.config.js（节选）
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      // /backend/api/xxx -> http://localhost:8080/api/xxx
      '/backend': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/backend/, '')
      }
    }
  }
})
```

```json
{
  "scripts": {
    "dev": "vite",
    "build": "vite build && node scripts/sync-dist.mjs",
    "test": "vitest run",
    "visual:check": "node scripts/visual-check.mjs",
    "a11y:check": "node scripts/a11y-check.mjs"
  },
  "dependencies": {
    "axios": "^1.7.9",
    "echarts": "^6.1.0",
    "element-plus": "^2.9.3",
    "three": "^0.187.0",
    "vue": "^3.5.13",
    "vue-router": "^4.5.0"
  }
}
```

`src/config.js` 中的常用开关：

| 配置 | 含义 | 取值 / 默认 |
| --- | --- | --- |
| `USE_MOCK` | 是否走本地模拟数据 | 默认 `false`，联调时保持 false |
| `DEMO_MODE` | 登录页演示账号与管理入口 | 由 `VITE_DEMO_MODE` 控制，默认开启，正式打包设 `false` |
| `API_BASE` | 接口前缀 | 开发环境 `/backend`；同域部署可置空 |
| `AMAP_KEY` / `AMAP_SECURITY_CODE` | 高德地图 Key 与安全密钥 | 两者齐全才启用真实底图，否则用内置轨迹图 |

### 16.5 容器编排：`docker-compose.yml`

- **文件路径**：`docker-compose.yml`
- **生效条件**：`docker compose up -d` 时读取；`${VAR:-default}` 表示可用宿主环境变量覆盖
- **使用场景**：MySQL 初始化、API / Worker / Web 三服务编排

```yaml
services:
  api:
    build: { context: ., target: api }
    environment:
      SPRING_PROFILES_ACTIVE: ${SPRING_PROFILES_ACTIVE:-dev}
      DB_URL: ${DB_URL:-jdbc:mysql://mysql:3306/ylysh_db?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai}
      JWT_SECRET: ${JWT_SECRET:-change-me-in-production-please-32-bytes-min}
      AGENT_LLM_ENABLED: ${AGENT_LLM_ENABLED:-false}
      EDA_WORKER_ENABLED: "false"
    ports:
      - "8080:8080"
```

### 16.6 数字人发布配置：`digital-human/tools/release.config.json`

- **文件路径**：`digital-human/tools/release.config.json`
- **生效条件**：`release_solution_b.py --config <路径>` 加载；路径变量 `${MEDICAL_ROOT}` / `${TOOLS_DIR}` / `${WEB_ROOT}` 由编排层解析
- **使用场景**：方案 B 数字人导出与发布门禁（形态键法线开关、通道索引、产物上限、发布目标）

```json
{
  "schema": "lingxi.guardianTwin.release.v1",
  "export": { "morphNormals": false, "keepSourceMorphs": false, "imageFormat": "AUTO", "imageQuality": 100 },
  "channelIndex": { "status": "pending", "resolver": "index", "strict": true, "maxIndex": 255 },
  "gates": { "maxBytes": 9437184, "minFreeDiskBytes": 268435456, "forbidMorphNormalTargets": true },
  "publish": { "enabled": false, "mode": "local", "target": "${WEB_ROOT}/public/digital-human/solution-b" }
}
```

| 配置项 | 含义 | 取值 / 默认 |
| --- | --- | --- |
| `export.morphNormals` | 是否导出形态键法线 | 默认 `false`（形变数据体积约减半），确认前端通道索引后再开启 |
| `export.imageFormat` | 贴图格式 | `AUTO` / `JPEG` / `WEBP`，默认 `AUTO`（PNG 保持无损） |
| `channelIndex.status` | 通道索引确认状态 | `pending` / `confirmed`，未确认时发布门禁拦截 |
| `gates.maxBytes` | 单产物体积上限 | 默认 `9437184`（9 MB） |
| `publish.enabled` | 是否真正发布 | 默认 `false`（仅本地归档），启用后才会写入 `publish.target` |

---

<p align="center">灵犀守护 · 让照护从"事后询问"走向"主动发现与协同处置"</p>