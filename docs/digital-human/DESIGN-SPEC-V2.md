# 灵犀守护 3D 智能数字伙伴 · 场景建模详细设计文档（V2.0 落地版）

| 项 | 内容 |
| --- | --- |
| 文档版本 | V2.0（落地详细设计） |
| 编制日期 | 2026-12-08 |
| 参考方案 | 《灵犀守护 3D 智能数字伙伴设计与开发实施方案 V2.0》（ChatGPT 会话分享 `6b17d3c6-81c4-83ec-b17e-9a3d789482d7`，助手消息 `bc8a6af8-9bce-4677-8bc9-7fb82cb7912d`，正文 28308 字符） |
| 本地基线 | 主仓库 `e:\ICT\Medical`（本地 main `4dae4bc`）；前端 `ylysh-web`；已部署 `http://47.110.73.0` |
| 适用范围 | 老人端家庭陪伴场景、独立展示（调试/验收）场景的 3D 数字人建模、状态驱动与业务联动 |
| 对齐声明 | 本文档**严格遵循参考方案的技术路径、架构设计、实现步骤与约束条件**，并在此基础上补齐“本地代码落地映射、接口定义、实现优先级、验证标准”四类可执行内容 |
| 约束继承 | 复用 Vue 3 + Vite + Three.js；Blender → GLB；Three.js 只管表现；后端负责鉴权/业务/风险/Agent/审计/高风险确认；不擅自升级依赖、不改数据库、不重构无关页面 |

---

## 0. 来源与对齐说明

### 0.1 参考方案来源与提取口径

- 参考来源为 ChatGPT 分享会话，完整正文存于分享后端接口 `https://chatgpt.com/backend-api/share/6b17d3c6-81c4-83ec-b17e-9a3d789482d7` 返回 JSON 的 `mapping["bc8a6af8-9bce-4677-8bc9-7fb82cb7912d"].message.content.text`（`content_type=code`，Python `md = r'''…'''` 包裹，正文 28308 字符）。
- 本文档不复制参考方案原文，而是将其框架**映射为可落地的详细设计**；凡参考方案与本地代码不一致处，按参考方案“开发纪律”第 10 条（“以实际代码为准，并先报告差异”）处理，并在 §0.4 与 §12 显式列出。

### 0.2 与参考方案的章节映射

| 参考方案（V2.0） | 本文档 | 说明 |
| --- | --- | --- |
| 0. 仓库审阅结论与边界 | §0.1、§0.3、§12 | 来源口径、本地基线、差异清单 |
| 第一部分 产品目标与角色体验 | §1 | 定位、设计目标、两场景 |
| 第二部分 设计规范 | §2 | 角色/场景/材质/验收 |
| 第三部分 技术架构与系统集成（§6-8） | §3、§5 | 架构、目录、状态机 |
| 第四部分 建模与资产制作（§9-10） | §7 | 生产流程、资产规范、动画清单 |
| 第五部分 Three.js 实现代码（§11-15） | §4、§5.4 | 接口定义与状态机落地 |
| 第六部分 业务系统联动（§16-18） | §6 | 接口集成、时序、医疗安全 |
| 第七部分 性能、兼容与无障碍（§19-21） | §8 | 性能目标、降级、适老化 |
| 第八部分 测试与验收（§22） | §10 | 验收清单与测试策略 |
| 第九部分 Codex 分阶段开发任务（§23-31） | §9 | 实现优先级与阶段门禁 |
| 第十部分 风险清单与决策记录（§32-33） | §11 | 风险与 ADR |
| 附录 A 文档与资源清单 | §3.5、§12.1 | 目录结构与文件映射 |
| 附录 B 总约束提示词 | §0.4、§9.1 | 工程边界与开发纪律 |

### 0.3 本地基线事实（已核验）

| 层 | 事实 | 证据 |
| --- | --- | --- |
| 前端 | Vue 3.5.13、Vite 6.0.7、three 0.187.0、element-plus 2.9.3；**JS-only，无 tsconfig、无 typescript 依赖** | `ylysh-web/package.json` |
| 3D 组件 | `components/Avatar3D.vue` + `three/agentAvatar3d.js`（程序化几何，4 态，`emit('unsupported')`）；`components/DigitalHumanGLB.vue`（GLB + AnimationMixer + 形态键口型，`emit('unsupported'/'ready')`，props `src/state`） | 见 §12.1 |
| 2D 兜底 | `components/GuardianAvatar.vue`、`components/AgentAvatar.vue`、`components/AiRobot.vue`（全局挂载于 `App.vue`） | `views/GuardianSpace.vue`、`App.vue` |
| 数字孪生 | `src/three/guardianTwin/*`（5 文件，`modelLoader.js` 支持可选 `guardian-manifest.json`）；`components/guardian-twin/*`（5 组件） | 已实现 |
| 口型 | `composables/useLipSync.js`（导出 `lipLevel/lipWide/lipActive/startLipSync/simulateLipSync/stopLipSync` 等），被 8 处消费 | 已核验 |
| 状态管理 | 无 Pinia/Vuex；`stores/` 仅 `careSubject.js`、`elder.js` | `package.json` |
| 资产 | `public/digital-human/elder-female.glb`（915 KB，**无骨架**，仅 4 形态键 `Mouth_Open/Mouth_Smile/Blink/Brow_Raise`，5 个 clip 只驱动形态键）；`src/assets/digital-human/nurse-avatar.jpg / nurse-head.webp / nurse-real.webp` | GLB 二进制解析 |
| 后端 | `AgentController`（`/api/agent/chat`、`/chat/stream`、`/tts`、`/persona`、`/roles`、`/pending`…）、`AvatarController`（`/api/avatar/**`）、`VoiceCommandController`、`McpController`（`/api/agent/mcp`，25 工具）、`RiskController`、`EmergencyController` | 见 §12.2 |
| 前端 API 封装 | `api/agent.js`：`chatWithAgent`、`streamChatWithAgent`、`synthesizeSpeech`、`getAgentPersona`、`getAgentRoles`、`listAgentAlerts`、`listPendingActions`、`confirmPendingAction`、`listProactiveDialogs` 等 | 已核验 |

### 0.4 落地修正声明（参考方案 → 本地可执行）

1. **语言**：参考方案示例为 TypeScript（`.ts`）。本地为 JS-only 且“不擅自升级依赖”，故落地为 **JSDoc 类型标注 + `.js`**，不引入 TypeScript 工具链。接口契约以 JSDoc `typedef` 表达。
2. **状态管理**：参考方案未指定状态库。本地无 Pinia/Vuex，采用 **`reactive()` 模块级单例**（`stores/avatar.js`）作为单一状态源，零新增依赖。
3. **渲染器归一**：参考方案给出 `AvatarScene` 独立封装。本地已有两套渲染器且行为已分叉，故**不重写渲染器**，而是新增 **`useDigitalHuman` 装配层**定义统一 `DigitalHumanRenderer` 接口，由父组件选择实现（GLB 优先 → 程序化 3D 兜底 → 2D），修复降级断点。
4. **资产**：参考方案假设“三种模型并存 + 预览海报”。本地仅 1 个无骨架 GLB，故 §7.5 给出**资产重做/增强决策**，并保留程序化 3D 与 2D 作为兜底。
5. **保护既有实现**：`Avatar3D.vue` 与 `agentAvatar3d.js` 按既有约定**不清理、不重写**，仅通过接口对接。
6. **并发工作区**：工作区存在并发进程未提交改动（`docs/evaluation/*`、`router/index.js`、`guardian-twin/*` 等）。本文档为新增文件，不触碰、不提交他方 WIP。

---

## 1. 产品目标与场景

### 1.1 产品定位

“灵犀守护”数字伙伴是既有健康照护系统的**自然交互入口**，不是独立 3D 展示页。职责：自然播报提醒与解释信息；接收文字/语音/照片输入；将意图交给既有后端智能体与业务 API；展示系统状态、风险提示、待办与下一步操作；在用户明确授权后触发既有业务动作；对高风险医疗建议保持谨慎。

**数字伙伴不拥有独立于业务系统的医疗决策权。** 健康数据、用药计划、服药记录、风险事件、工单一律以后端为准。

### 1.2 设计目标

- **视觉**：半写实、温暖、可信赖；约 5.5～6.5 头身；面部可识别情绪；皮肤/头发/衣物材质分层；有地面接触、环境光、阴影与空间深度；家庭陪伴与独立展示两场景可切换；不做低幼卡通、不做塑料人、不做“穿护士服的机器人”。
- **交互**：待机自然呼吸、眨眼、微小注视；用户说话进入聆听；智能体生成回答进入思考；TTS 播报有嘴型或节奏同步；提醒为轻量动作；紧急事件优先显示明确可读的操作信息，不用夸张动画掩盖内容。

### 1.3 两种展示场景

| 场景 | 目的 | 视觉结构 | 本地落点 |
| --- | --- | --- | --- |
| 家庭陪伴场景 | 老人日常使用、语音提醒、健康问答 | 温暖客厅、地面、窗光、家具、数字人、简化交互面板 | `views/GuardianSpace.vue`（已接 3D 优先 + 2D 回退） |
| 独立展示场景 | 产品介绍、形象展示、模型调试 | 中性摄影棚背景、完整角色、旋转查看、动作与表情控制 | `views/DigitalHumanPreview.vue`（需补降级接管）+ 新增调试入口 |

---

## 2. 设计规范

### 2.1 角色设定（第一阶段）

第一阶段只做**一个成熟、亲切、可信任的老人陪伴型角色**，不并行开发多套角色。

| 项目 | 规范 |
| --- | --- |
| 角色定位 | 智能健康陪伴伙伴 |
| 风格 | 半写实 + 轻度风格化（+约 20% 卡通柔和 + 10% 科技感点缀） |
| 身高比例 | 5.5～6.5 头身 |
| 体态 | 自然站姿，肩颈放松，重心稳定 |
| 面部 | 眼、眉、鼻、唇结构完整；虹膜、瞳孔、高光、眼睑与眼球运动 |
| 头发 | 分组发束或发片，不用单一球体代替 |
| 手部 | 每手五指，具备基础手势骨骼 |
| 服装 | 现代、舒适、柔和配色的生活服饰 |
| 材质 | 皮肤、头发、衣物、鞋材分别 PBR 材质 |
| 配色 | 暖米白、低饱和青绿、柔和木色为主 |

**角色验收**：正/侧/背/45° 比例一致；头颈肩躯干连接自然；臂长、掌大、腿长协调；眼睛不呆滞、不穿模；站立双脚接地不悬浮；表情变化不崩坏；720p/1080p/高 DPI 均清晰。

### 2.2 场景设计

- **家庭陪伴场景**：柔和墙面/窗/窗帘；沙发、边桌、绿植、地毯等少量家具；有粗糙度与轻微反光的木地板或哑光地面；主光 + 环境补光 + 轻微轮廓光；数字人位于中部偏左/右，避免遮挡交互面板；UI 面板独立于 3D 世界，保证文字可读。首版不堆叠大量家具。
- **独立展示场景**：中性浅/深色渐变背景；角色全身可见；鼠标拖动旋转、滚轮缩放（移动端触控）；重置视角按钮；可切换待机/聆听/说话/微笑；模型加载失败显示静态占位图与明确错误提示。

### 2.3 素材与文档管理

```
docs/digital-human/
├── design/        # 角色与场景参考图、表情表、UI 布局
├── diagrams/      # system-architecture / runtime-flow / state-machine
└── decisions/     # ADR-00x
```

参考图与最终模型分开管理；素材来源必须记录授权，最终角色应为原创或具备明确商业授权。

---

## 3. 技术架构与模块划分

### 3.1 技术选型原则

- 复用现有 **Vue 3 + Vite + Three.js** 工程；Vue 负责页面/表单/状态面板/聊天与业务交互，Three.js 负责 3D 场景/模型/灯光/相机/动画。
- **GLB** 作为运行时角色模型格式；**Blender** 负责建模、UV、材质、骨骼、动作与导出。
- 后端继续使用现有 Spring Boot API、JWT、SSE、智能体接口；前端通过现有 API 封装层访问，**不在 3D 组件内散落请求代码**。
- 第一阶段不引入 Unity/Unreal/独立 Electron 客户端。

### 3.2 总体架构（分层）

```
用户（触控/键盘/麦克风）
  → Vue 页面与业务 UI（GuardianSpace / DigitalHumanPreview / …）
    → 数字人装配层 useDigitalHuman（状态源 + 生命周期 + 降级选择）
      → 渲染器 DigitalHumanRenderer（GLB 优先 → Avatar3D → GuardianAvatar 2D）
        → Three.js 场景与动画控制器（AvatarScene / AvatarController）
          → GLB 角色模型与动画资源（AvatarAssetLoader）
    → 前端 API 层（api/agent.js 等，沿用 JWT/错误处理/取消）
      → Spring Boot 后端（Agent / 风险引擎 / 知识库 / MySQL / SSE）
```

### 3.3 前后端职责边界

| 模块 | 职责 | 不应承担 |
| --- | --- | --- |
| Vue 页面 | 业务布局、聊天、提醒、按钮、权限展示 | 自行计算医疗风险 |
| Three.js | 角色渲染、动作、场景、镜头 | 直接写库或绕过业务 API |
| AvatarController | 把业务状态映射为角色动作 | 产生医疗结论 |
| API 层 | 统一请求、鉴权、错误处理 | 在模型组件内重复实现 |
| Spring Boot | 业务规则、权限、持久化 | 依赖前端传来的风险分数作为最终依据 |
| Agent | 意图理解、工具编排、证据组织 | 未经授权执行高风险动作 |
| 风险引擎 | 输出可解释风险结果 | 替代临床诊断 |

### 3.4 模块划分

| 模块 | 职责 | 落地形态 | 优先级 |
| --- | --- | --- | --- |
| `stores/avatar.js` | 数字人单一状态源（role/state/lipLevel/emotion/speakingId/source） | 新增，reactive 单例 | P0 |
| `composables/useDigitalHuman.js` | 装配 renderer + 状态 + 生命周期 + 降级选择 | 新增 | P0 |
| `components/digital-human/DigitalHumanView.vue` | 场景容器（画布 + 加载/错误遮罩 + 工具条） | 新增 | P0 |
| `components/digital-human/DigitalHumanToolbar.vue` | 语音/文字/重置视角/场景切换 | 新增 | P1 |
| `components/digital-human/DigitalHumanStatus.vue` | 状态与来源展示（在线/思考/播报/告警） | 新增 | P1 |
| `three/digital-human/AvatarScene.js` | Three.js 场景封装（渲染器/相机/灯光/地面/阴影/resize/dispose） | 新增 | P0 |
| `three/digital-human/AvatarController.js` | 状态→动画映射、crossFade、动作缓存、优先级仲裁 | 新增 | P0 |
| `three/digital-human/AvatarAssetLoader.js` | GLB 加载、进度、Draco/压缩、缓存 | 新增 | P1 |
| `three/digital-human/AvatarStateMachine.js` | 状态定义、迁移表、订阅、超时回退 | 新增 | P0 |
| `three/digital-human/AvatarAnimationMap.js` | 状态→clip 名映射与优先级 | 新增 | P0 |
| `three/digital-human/AvatarPerformance.js` | 帧率采样、像素比/阴影降级、离屏暂停 | 新增 | P1 |
| `three/digital-human/types.js` | JSDoc typedef 与常量 | 新增 | P0 |
| `services/digitalHumanService.js` | 事件源接入（SSE/提醒/SOS）→ 状态动作 | 新增 | P1 |
| `components/DigitalHumanGLB.vue`（改造） | 接口归一、修 D1（口型覆盖）、补 alert 态 | 改造 | P0 |
| `components/Avatar3D.vue`（改造） | 接口归一、补 alert 态 | 改造 | P1 |
| `views/DigitalHumanPreview.vue`（改造） | 补降级接管（GLB 失败 → Avatar3D） | 改造 | P1 |

> 说明：参考方案目录为 `components/digital-human/*`、`composables/useDigitalHuman.ts` 等 `.ts`。本地落地为 `.js`，`three/` 子目录与现有 `three/agentAvatar3d.js`、`three/guardianTwin/` 保持一致。

### 3.5 目标目录结构

```
ylysh-web/src/
├── components/
│   ├── digital-human/                 # 新增：场景容器/工具条/状态
│   │   ├── DigitalHumanView.vue
│   │   ├── DigitalHumanToolbar.vue
│   │   └── DigitalHumanStatus.vue
│   ├── DigitalHumanGLB.vue            # 改造：接口归一 + 修 D1 + alert
│   ├── Avatar3D.vue                   # 改造：接口归一 + alert
│   └── GuardianAvatar.vue             # 保持（2D 兜底）
├── three/
│   ├── agentAvatar3d.js               # 保持（不清理）
│   ├── guardianTwin/                  # 保持（已实现）
│   └── digital-human/                 # 新增
│       ├── AvatarScene.js
│       ├── AvatarController.js
│       ├── AvatarAssetLoader.js
│       ├── AvatarStateMachine.js
│       ├── AvatarAnimationMap.js
│       ├── AvatarPerformance.js
│       └── types.js
├── composables/
│   ├── useLipSync.js                  # 保持复用
│   └── useDigitalHuman.js             # 新增
├── services/
│   └── digitalHumanService.js         # 新增
├── stores/
│   └── avatar.js                      # 新增（reactive 单例）
└── views/digital-human/               # 新增
    ├── CompanionHome.vue              # 家庭陪伴
    └── AvatarStudio.vue               # 独立展示/调试
```

---

## 4. 接口定义

> 以下签名以 JSDoc 表达（本地 JS-only）。所有新增代码必须包含错误处理与资源释放（参考方案附录 B）。

### 4.1 统一渲染器接口 `DigitalHumanRenderer`

用于归一现有两套渲染器，父组件面向接口编程：

```js
/**
 * @typedef {Object} DigitalHumanRenderer
 * @property {(state: AvatarState) => void} setState   业务状态 → 表现
 * @property {(level: number, wide?: number) => void} setLip 口型幅度 0..1
 * @property {() => void} resetView                    重置视角（仅展示场景）
 * @property {() => void} dispose                      释放 renderer/监听/动画帧
 * @property {(cb: () => void) => void} onReady
 * @property {(cb: (err: unknown) => void) => void} onUnsupported
 */
```

- `Avatar3D.vue` 与 `DigitalHumanGLB.vue` 通过 `useDigitalHuman` 的**适配器**暴露该接口；适配器负责订阅 `stores/avatar` 并转发 `setState/setLip`，不修改渲染器内部实现。
- `DigitalHumanGLB` 需修复 D1：`speaking` 时 Mouth_Open 由 `useLipSync` 驱动，**不再被 clip 内 Mouth_Open 轨道覆盖**（二者取 max 或由状态机二选一）。

### 4.2 `AvatarScene`（场景封装）

```js
/**
 * @typedef {Object} AvatarSceneOptions
 * @property {HTMLElement} container
 * @property {string} [modelUrl]
 * @property {'high'|'low'} [quality]
 * @property {() => void} [onLoaded]
 * @property {(error: unknown) => void} [onError]
 */
export class AvatarScene {
  constructor(/** @type {AvatarSceneOptions} */ options)
  setState(state)          // 委托 AvatarController
  playOnce(clipName)       // 单次动作（Greet/Smile/Concerned）
  resetView()
  setQuality('high'|'low') // 调像素比/阴影
  resize()
  dispose()                // 释放 renderer/geometry/material/mixer/observer
}
```

实现要点：`WebGLRenderer({ antialias, powerPreference:'high-performance' })`、`setPixelRatio(min(devicePixelRatio,2))`、`PCFSoftShadowMap`、`SRGBColorSpace`、`ACESFilmicToneMapping`；HemisphereLight + DirectionalLight(主光投影) + 补光；地面 `MeshStandardMaterial` 接收阴影；`OrbitControls` 限制距离与极角；`ResizeObserver` 监听容器；`dispose` 遍历释放 geometry/material 并 `remove()` canvas。

### 4.3 `AvatarController`（状态→动画映射）

```js
export const AVATAR_ANIMATION_MAP = {
  idle: 'Idle_Breathing',
  listening: 'Listen',
  thinking: 'Think',
  speaking: 'Speak',
  notifying: 'Greet',
  concerned: 'Concerned',
  error: 'Idle_Breathing',
  alert: 'Alert'
}

export class AvatarController {
  constructor(scene, mixer, clips)   // clips: { name: AnimationAction }
  applyState(state, { fade = 0.25 } = {})  // crossFadeTo，缓存 action，不重建 mixer
  playOnce(clipName, { fade = 0.2 } = {})
  update(delta)                      // 由场景 rAF 驱动
  dispose()
}
```

约束：切换动画使用 `crossFadeTo`；模型加载后**缓存 `AnimationAction`**，不得每次状态变化重建 `AnimationMixer`。

### 4.4 `AvatarStateMachine`（状态机）

```js
export const AVATAR_STATES = ['idle','listening','thinking','speaking','notifying','concerned','alert','error']

export const ALLOWED_TRANSITIONS = {
  idle:       ['listening', 'notifying', 'concerned', 'alert', 'error'],
  listening:  ['thinking', 'idle', 'alert', 'error'],
  thinking:   ['speaking', 'idle', 'concerned', 'alert', 'error'],
  speaking:   ['idle', 'concerned', 'alert', 'error'],
  notifying:  ['idle', 'concerned', 'alert'],
  concerned:  ['idle', 'listening', 'thinking', 'alert'],
  alert:      ['idle', 'concerned', 'error'],
  error:      ['idle']
}

export class AvatarStateMachine {
  get state()
  transition(next, meta = {})  // 非法迁移抛错并 warn；记录来源
  subscribe(listener)          // 返回取消函数
  reset()
}
```

正式版本需增加：事件来源、优先级、超时回退（如 `thinking` 超 N 秒无响应自动回 `idle`）、并发事件处理、日志。

### 4.5 `AvatarAssetLoader`

```js
export function loadAvatarGLB(url, {
  onProgress, dracoDecoderPath, fetchOptions
} = {}) // → Promise<{ scene, animations, clips, manifest }>
```

- 基于 `GLTFLoader`（`three/examples/jsm/loaders/GLTFLoader.js`）；可选 Draco 解码器路径（不引入则跳过压缩格式并给出明确错误）。
- 校验清单：是否包含骨架/蒙皮、动画片段名集合、Morph Target 名称集合、单位与朝向、包围盒高度（用于接地与相机）。
- 模型加载失败必须 reject 并触发降级，不得留白板。

### 4.6 与现有 API / 事件源的契约

数字人**不直接调用后端**，只消费前端已有事件；接口调用统一走 `api/*`：

| 事件源（前端） | 数字人状态动作 |
| --- | --- |
| 语音识别开始（`useSpeech`/`wakeWord`/`recorder`） | `listening` |
| ASR 完成、请求发出 | `thinking` |
| SSE `meta`/`delta`（`streamChatWithAgent`） | 保持 `thinking` |
| SSE `done` 且开始 TTS（`synthesizeSpeech`/`useSpeechQueue`） | `speaking` |
| TTS 播放结束 | `idle` |
| 提醒/待办事件（`listProactiveDialogs`/提醒轮询） | `notifying` |
| 风险/告警（`listAgentAlerts`/风险结果） | `concerned` |
| SOS/紧急事件（`useSosState`/`useSosAlarm`） | `alert`（并保证文本操作入口可见） |
| 任意错误/超时 | `error` → 自动回 `idle` |

契约约束：状态变化必须携带 `source` 与时间戳；高风险动作（剂量/停药/处方变更）仍由后端安全闸门与人工确认（`/api/agent/pending/{id}/confirm`）负责，数字人仅表达。

### 4.7 类型定义（`types.js` 摘要）

```js
/**
 * @typedef {'idle'|'listening'|'thinking'|'speaking'|'notifying'|'concerned'|'alert'|'error'} AvatarState
 * @typedef {{ role: string, state: AvatarState, lipLevel: number, lipWide: number,
 *             emotion: string, speakingId: string|null, source: string, updatedAt: number }} AvatarStore
 */
```

---

## 5. 数据流转与状态机

### 5.1 状态定义与 UI 表现

| 状态 | 动作表现 | UI 表现 |
| --- | --- | --- |
| idle | 呼吸、随机眨眼、微小注视 | 在线/待机 |
| listening | 轻微点头、注视用户 | 麦克风波形、聆听提示 |
| thinking | 轻微思考姿态、视线偏移 | 思考中、可取消 |
| speaking | 嘴型或节奏动作 | 语音播放、文字同步 |
| notifying | 轻微抬手或转向通知面板 | 提醒卡片 |
| concerned | 表情收敛、身体稳定 | 风险等级与操作入口 |
| alert | 稳定、克制的紧张感（不夸张挥舞） | SOS/紧急文本、时间、来源、操作与确认状态 |
| error | 停止复杂动作，保持稳定 | 错误原因、重试入口 |

> 参考方案原状态集不含 `alert`；本地因 SOS 存在而扩展，`alert` 由 `useSosState` 驱动，且**紧急事件必须显示文本/颜色/时间/来源/操作/确认状态**，不只靠表情。

### 5.2 允许的状态迁移

见 §4.4 `ALLOWED_TRANSITIONS`。非法迁移（如 `speaking → listening`）必须被拒绝并记录，不得静默跳转。

### 5.3 数据流（端到端时序）

```
用户开始语音 → UI 设 listening → 数字人注视/点头
  → 上传音频/识别文本 → 后端 Agent 意图理解
  → SSE meta/delta → UI thinking → 流式文字
  → SSE done → TTS 播放 → 数字人 speaking（useLipSync 驱动口型）
  → 播放结束 → idle
用户确认操作 → 前端 API → 后端安全闸门/人工确认 → 业务结果 → idle
```

### 5.4 单一状态源 `stores/avatar.js`

采用 `reactive()` 模块级单例（零新增依赖）：

```js
import { reactive, readonly } from 'vue'
export const avatarState = readonly(reactive({
  role: 'companion', state: 'idle', lipLevel: 0, lipWide: 0,
  emotion: 'calm', speakingId: null, source: 'init', updatedAt: Date.now()
}))
export function setAvatarState(next, meta = {}) { /* 经状态机校验后写入 */ }
```

- `useDigitalHuman` 订阅 `avatarState`，驱动 renderer 的 `setState/setLip`。
- `useLipSync` 的 `lipLevel/lipWide` 通过 `services/digitalHumanService.js` 写入 `avatarState`。
- 事件源（SSE/提醒/SOS）统一经 `digitalHumanService` 调用 `setAvatarState`，禁止组件内散落直接改状态。

### 5.5 降级链（固定顺序）

```
DigitalHumanGLB（正式 GLB，含骨架/动画）
  → 失败/不支持 → Avatar3D（程序化 3D 兜底）
    → WebGL 不可用 → GuardianAvatar（2D）
      → 全部失败 → 静态海报 + 文字交互入口（业务不中断）
```

必须修复 `views/DigitalHumanPreview.vue` 的断点：`DigitalHumanGLB` 抛 `unsupported` 后接管到 `Avatar3D`（当前仅一行文字）。

---

## 6. 交互规范

### 6.1 语音交互

- 输入优先浏览器 WebSpeech，不支持时降级录音上传 `POST /api/voice/asr`（16 kHz 单声道 WAV，`utils/recorder.js`）。
- 输出优先后端 `POST /api/agent/tts`（华为云 SIS），失败回退 `speechSynthesis`（`utils/browserSpeech.js`）。
- 语音识别错误时必须允许用户确认/修改识别文本。
- 语音不是唯一交互方式，必须保留文字输入与文字回复。

### 6.2 业务联动

- 统一通过 `api/agent.js` 等现有封装调用：`/api/agent/chat`、`/api/agent/chat/stream`、`/api/agent/tts`、`/api/agent/persona`、`/api/agent/roles`、`/api/agent/pending`、`/api/agent/mcp`、`/api/avatar/**`。
- 数字人组件不自行拼接 URL，沿用 JWT、错误处理与请求取消。
- 打断：流式当前无主动 abort 端点，需补齐中断语义与打断时状态回退（`speaking/listening → idle`）。

### 6.3 医疗安全边界（必须继承）

- 可解释系统记录的提醒与风险摘要，不得冒充医生。
- 不得仅凭低可信度 OCR 或不完整描述给出补服/加量/减量/停药指令。
- 剂量、停药、处方变更必须走既有安全闸门与人工确认。
- 风险提示必须显示数据来源、时间戳与不确定性。
- SOS/紧急事件提供清晰求助入口，不能仅播报一句话。
- 语音、照片、位置、健康信息按现有隐私策略处理，不在浏览器日志打印敏感内容。

### 6.4 适老化与无障碍

- 沿用老人端适老化规范（字号/按钮/对比度）；关键提醒必须有文字；颜色不能作为唯一风险区分手段。
- 动画可关闭（`prefers-reduced-motion`），避免眩晕；`reduced-motion` 下不得让数字人“僵住”，应保留可用状态。
- 支持键盘焦点与屏幕阅读器可识别的按钮标签；重要操作不藏在悬浮面板或角色身体后面。

---

## 7. 建模与资产流程

### 7.1 生产流程

角色概念设计 → Blender 高/低模 → Retopology 与 UV → PBR 材质与贴图 → 骨骼 Rig → 面部控制/BlendShapes → 动作制作 → GLB 导出 → Three.js 加载测试 → 性能与视觉验收。

### 7.2 Blender 建模步骤（摘要）

1. 用正/侧/背设定图建立参考平面；2. 先做人体大形（头颈胸骨盆四肢）；3. 调比例与关节，再做人手/耳/鼻/唇细节；4. 头发用发束/发片；5. 低模拓扑，肩肘膝嘴角眼周留足边线；6. 展 UV、烘焙贴图；7. 建骨骼与权重绘制；8. 建面部形态键（眨眼/微笑/张嘴/抬眉等）；9. 制作 Idle/Listen/Think/Speak/Greet/Concerned/Alert；10. 导出 GLB 并在 Three.js 验证材质/骨骼/动画/缩放。

> 参考方案附带 `scripts/blender/create_lingxi_blockout.py` 程序化灰盒脚本，仅用于先验证比例/相机/灯光/空间，**不是最终角色**。落地时脚本保存为 `scripts/blender/create_lingxi_blockout.py`，不纳入前端构建。

### 7.3 模型资产规范

| 项目 | 规范 |
| --- | --- |
| 格式 | GLB 优先 |
| 单位 | 米 |
| 朝向 | 统一正面方向，导出前验证 |
| 原点 | 双脚中间地面位置或项目统一约定 |
| 材质 | PBR Metallic-Roughness；皮肤/头发/衣物/鞋材分离 |
| 贴图 | WebP/PNG，运行时优先压缩 |
| 动画 | 名称清晰无重名；建议 `Idle_Breathing/Listen/Think/Speak/Gentle_Smile/Concerned/Greet/Alert` |
| 骨骼 | 命名稳定并记录映射表；**必须含骨架与蒙皮**（呼吸/微动依赖） |
| 面部 | 优先 Morph Targets；建议扩展至 ARKit 52 键集 |
| 大小 | 首版尽量 10–20 MB 内，以实测为准；超限时用 Draco/Meshopt + 贴图压缩 + 延迟加载 |

### 7.4 动画清单

| 动画 | 时长 | 循环 | 说明 |
| --- | ---: | --- | --- |
| Idle_Breathing | 3–5 s | 是 | 轻微胸腔与肩部起伏（**依赖骨架**） |
| Blink | 0.12–0.22 s | 否 | 随机触发，不固定机械频率 |
| Listen | 1.5–3 s | 可循环 | 轻微点头、专注注视 |
| Think | 2–4 s | 可循环 | 轻微视线偏移 |
| Speak | 按语音时长 | 是 | 嘴型或节奏动作（与 `useLipSync` 协同） |
| Gentle_Smile | 1–2 s | 否 | 自然微笑 |
| Concerned | 1–2 s | 可循环 | 表情收敛，不制造恐惧 |
| Greet | 1.5–2.5 s | 否 | 小幅挥手 |
| Alert | 1–2 s | 可循环 | 克制紧张，配合文本操作入口 |

动作间需淡入淡出；多动作同时触发按优先级仲裁：**紧急状态 UI（alert/concerned）> 说话/聆听 > 提醒 > 待机**。

### 7.5 现有资产处置（关键决策）

| 资产 | 现状 | 处置 |
| --- | --- | --- |
| `elder-female.glb` 网格/材质/纹理 | 干净、915 KB、风格亲切 | **保留复用**为外形/贴图基底 |
| `elder-female.glb` 5 个 clip | 仅形态键权重，无骨骼 | **丢弃片段时间轴**，改由状态机驱动；Blink 循环由程序接管 |
| 4 个形态键 | Mouth_Open/Mouth_Smile/Blink/Brow_Raise | **扩充**为更完整情绪/口型键集 |
| 骨架/蒙皮 | 不存在 | **需重做**（呼吸/头部/身体微动前提） |
| 呼吸/微动/情绪集 | 不存在 | **需重做**，纳入阶段 3 资产清单 |
| `Avatar3D` + `agentAvatar3d.js` | 已实现，含眨眼/摇摆/口型 | **保留复用**为兜底，补 alert 态 |
| 2D 立绘（`AgentAvatar`/`GuardianAvatar`） | 已实现 | **保留复用** |
| 预览海报 | 不存在 | 由新模型渲染导出（可选） |

---

## 8. 性能指标与降级

### 8.1 性能目标（首版，需真机实测）

| 指标 | 目标 |
| --- | --- |
| 首屏 UI 可交互 | 3 秒内（不等完整模型下载） |
| 模型加载 | 显示进度或占位，不阻塞业务 UI |
| 桌面帧率 | 常见设备稳定 45–60 FPS |
| 低性能设备 | 自动降级 30 FPS 或静态角色图 |
| GPU 资源 | 页面卸载时释放 |
| 模型大小 | 首版尽量 10–20 MB 内 |
| 页面切换 | 不重复创建 WebGL context |
| 错误恢复 | 模型失败不影响用药、SOS 等业务功能 |

### 8.2 降级策略

1. WebGL 不可用 → 角色静态海报 + 正常业务 UI。
2. 模型加载失败 → 重试 + 文字交互入口。
3. 设备性能不足 → 降像素比、关高成本阴影/后处理。
4. 网络较慢 → 延迟加载模型，优先核心业务信息。
5. 用户关闭动画 → 保留静态角色与全部交互能力。
6. 语音不可用 → 保留文字输入/回复。
7. Agent 不可用 → 沿用现有规则兜底，3D 组件不自行模拟医疗建议。

### 8.3 资源释放

- `dispose()` 必须释放：`renderer`、`geometry`、`material`、`Texture`、`AnimationMixer`、`OrbitControls`、`ResizeObserver`、`requestAnimationFrame`、事件监听。
- 页面卸载/路由离开时调用 `dispose`；多次进入页面不得重复创建 canvas 或 WebGL context（复用同一实例或严格单例）。
- 离屏（`IntersectionObserver` 或路由不可见）时暂停 rAF。

---

## 9. 实现优先级（分阶段）

### 9.1 开发纪律（继承参考方案）

一次只执行一个阶段；修改前 `git status` 保护未提交内容；先读代码/审计再改；不重构无关模块；不改数据库（除非阶段明确要求）；不改现有 API 合同（除非先给兼容方案并获批）；不写入密钥/真实账号/健康信息；每阶段执行构建、测试与差异检查；每阶段结束输出修改文件清单、测试结果、未完成事项与回滚方法；发现仓库与方案不一致以实际代码为准并先报告。

### 9.2 优先级总表

| 优先级 | 阶段 | 目标 | 交付物 | 出口标准 |
| --- | --- | --- | --- | --- |
| **P0** | 阶段 0 审计 | 建立准确基线 | `docs/digital-human/STAGE-0-AUDIT.md`（已有 `docs/STAGE-0-AUDIT-3D数字人V2.md`，需并入本目录） | 业务代码无变化；结论引用真实路径/符号 |
| **P0** | 阶段 1 组件隔离与生命周期 | `DigitalHumanView` + `useDigitalHuman` + `stores/avatar.js` | 新增容器/装配层/状态源 | 多次进出无重复 canvas；卸载释放全部资源；不改业务接口/库 |
| **P0** | 阶段 4 状态机（前置） | `AvatarStateMachine` + `AvatarAnimationMap` + `AvatarController` | 新增 | 非法迁移被拒绝；crossFade 生效；动作缓存复用 |
| **P1** | 阶段 2 空间场景与灯光 | `AvatarScene` 地面/背景/主光/补光/阴影/相机 | 新增 | 脚底接地；有空间深度；不过曝；两场景可切换 |
| **P1** | 阶段 3 正式模型接入 | `AvatarAssetLoader` + GLB 重做（含骨架） | 新增 + 资产 | 比例/材质/骨骼/动画正常；失败有降级；记录大小与耗时 |
| **P1** | 阶段 5 语音与 Agent 联动 | `services/digitalHumanService.js` 接入 SSE/TTS/提醒/SOS | 新增 | 语音+文字输入；流式显示；TTS 期间 speaking；失败回退文字 |
| **P2** | 阶段 6 家庭陪伴 UI | `CompanionHome.vue` + 工具条/状态组件 | 新增 | UI 不遮挡角色；大字高对比；SOS 易找；风险/用药有来源与时间 |
| **P2** | 阶段 7 性能与发布 | `AvatarPerformance.js` + 压缩/离线/稳定性 | 新增 | 桌面/移动通过；WebGL 不可用业务可用；30 分钟稳定；HTTPS 部署 |

> 说明：参考方案阶段顺序为 0→1→2→3→4→5→6→7。本地将**状态机（阶段 4）提前**到场景（阶段 2）与模型（阶段 3）之前或并行，因为现有最大缺口是“无统一状态源、状态漂移”，且状态机可先用程序化 3D/灰盒验证，无需等待正式模型。这是对参考方案顺序的**最小必要调整**，已在 §0.4 声明。

### 9.3 阶段任务与验收（对齐参考方案）

- **阶段 0**：只审计，不写业务代码；输出 `docs/digital-human/STAGE-0-AUDIT.md`（含架构图、已有能力、可复用组件/接口、现有问题、风险/技术债、推荐改造点、不应修改的业务边界、下一阶段最小任务）；验收：工作区业务代码无变化、结论可复核、不确定项标“待验证”。
- **阶段 1**：建立独立 `DigitalHumanView`，加载已有模型或灰盒；多次进出无重复 canvas；卸载释放 renderer/controls/mixer/ResizeObserver；不改业务接口与数据库。
- **阶段 2**：地面、背景、主光、补光、相机、阴影；脚底接地；空间深度；不过曝/塑料感；家庭与独立展示可切换。
- **阶段 3**：用最终授权 GLB 替换灰盒；比例/材质/骨骼/动画正常；失败降级；记录资源大小与加载耗时。
- **阶段 4**：Idle/Listening/Thinking/Speaking/Notifying/Concerned（+本地 Alert）；切换有淡入淡出；无非法转换；Agent 回复与 TTS 驱动对应状态；业务状态优先于装饰动画。
- **阶段 5**：复用现有语音与 Agent 接口，不另造问答后端；语音+文字输入；流式显示；TTS 期间 speaking；失败回退文字。
- **阶段 6**：聊天、提醒、健康摘要、SOS 整合进家庭场景；UI 不遮挡角色；适老可用；SOS 易找；风险/用药有来源与时间。
- **阶段 7**：设备兼容、模型压缩、错误恢复、生产发布；桌面/移动通过；WebGL 不可用业务可用；30 分钟稳定；安全配置与 HTTPS。

---

## 10. 验证标准

### 10.1 功能验收清单（对齐参考方案 §22）

**3D 场景**
- [ ] 模型可加载，加载失败有可见错误提示。
- [ ] 人物脚底与地面接触，不悬浮。
- [ ] 相机缩放/旋转范围合理。
- [ ] resize 后画面比例正确。
- [ ] 页面离开后 renderer、监听器、动画帧释放。
- [ ] 家庭场景与独立展示场景可切换。
- [ ] 低性能模式可正常显示。

**角色**
- [ ] 正/侧/背比例协调。
- [ ] 头发/皮肤/衣物材质有层次。
- [ ] 眼睛有高光与自然眨眼。
- [ ] Idle 循环平稳。
- [ ] 聆听/思考/说话/提醒/关注（+告警）状态可切换。
- [ ] 动画切换无明显跳帧。
- [ ] 无明显穿模或关节扭曲。

**业务联动**
- [ ] 语音入口仍使用现有语音 API。
- [ ] Agent 回复可驱动数字人 speaking。
- [ ] SSE 事件能驱动 UI 提醒。
- [ ] 角色状态与真实业务状态一致。
- [ ] 高风险动作仍要求后端确认。
- [ ] JWT 权限隔离未被绕过。
- [ ] 审计记录保持完整。
- [ ] 3D 加载失败不影响业务功能。

### 10.2 自动化测试策略

| 类型 | 内容 | 工具 |
| --- | --- | --- |
| 单元测试 | 状态机迁移表（合法/非法）、动画映射、异常回退、超时回退 | `vitest`（已具备） |
| 组件测试 | 加载中/成功/失败/卸载、降级链切换、props→renderer 转发 | `@vue/test-utils` + vitest |
| E2E | 老人端进入陪伴页、文字交流、语音入口、提醒显示、SOS 入口 | `playwright-core`（已具备）/ 浏览器实测 |
| 视觉回归 | 家庭场景、独立展示、窄屏/大屏 | 截图对比 |
| 性能测试 | 连续运行 30 分钟观察内存与 GPU；帧率采样 | `AvatarPerformance.js` + 手动 |

### 10.3 性能与稳定性验证

- 首屏可交互 < 3s（不等模型下载完成）。
- 桌面常见设备 45–60 FPS；低性能设备降级 30 FPS 或静态图。
- 30 分钟连续运行无内存持续增长、无 context 泄漏。
- WebGL 不可用/模型失败时，用药、SOS 等业务功能仍可用。

### 10.4 阶段验证门禁

每阶段必须通过：构建（`npm run build`）、单测（`npx vitest run`）、差异检查（`git diff --stat` / `git status`），并输出修改文件清单、测试结果、未完成事项与回滚方法；未达出口标准不得进入下一阶段。

---

## 11. 风险与决策

### 11.1 主要风险

| 风险 | 影响 | 处理方式 |
| --- | --- | --- |
| 线上版本与仓库不一致 | 修改错误版本 | 先核对 commit、构建版本与部署时间；上线前以 HEAD 重新构建并核对分块哈希 |
| 模型质量不足/无骨架 | 呼吸/微动不可实现 | 先定角色规范，阶段 3 重做带骨架 GLB |
| GLB 体积过大 | 首屏慢 | Draco/Meshopt、贴图压缩、延迟加载 |
| WebGL 资源泄漏 | 长时间卡顿 | 明确 `dispose` 与生命周期；30 分钟稳定性测试 |
| 动画与语音不同步 | 角色机械 | 先状态级同步，再评估音素级口型；复用 `useLipSync` |
| 3D UI 遮挡业务 | 适老体验下降 | 业务 UI 与 3D 分层；UI 不遮挡角色关键区域 |
| 高风险医疗表达 | 安全风险 | 复用后端安全闸门、证据分级与人工确认 |
| HTTP 登录页 | 凭证泄露 | 不输入真实账号，改用 HTTPS 测试环境 |
| 无统一状态源 | 多页状态漂移 | `stores/avatar.js` 单一状态源 + 事件驱动 |
| 流式无主动中断端点 | 打断体验差 | 补中断语义与打断状态回退 |
| 并发工作区 WIP | 基线漂移 | 每阶段先 `git status`；不提交他方 WIP |

### 11.2 技术决策记录（ADR）

- **ADR-001 继续使用 Vue + Three.js**：复用现有路由、鉴权与业务 API，改造范围小；复杂资产仍需专业 3D 制作。替代方案 Unity/Unreal 仅在浏览器方案不满足时评估。
- **ADR-002 GLB 作为运行时模型格式**：适合 Web 加载，打包网格/材质/骨骼/动画；需验证 three 0.187.0 与导出选项。
- **ADR-003 数字人只负责表达，不负责医疗决策**（必须遵守）：医疗安全、审计、权限由现有后端负责。
- **ADR-004 JS-only 落地**：不引入 TypeScript 工具链，接口以 JSDoc 表达；遵守“不擅自升级依赖”。
- **ADR-005 reactive 单例状态源**：无 Pinia/Vuex 前提下用 `reactive()` 模块级单例，零新增依赖。
- **ADR-006 状态集扩展 `alert`**：因本地 SOS 存在，在参考方案 7 态上扩展 `alert`，由 `useSosState` 驱动。
- **ADR-007 渲染器不重写、加装配层**：保留 `Avatar3D.vue`/`agentAvatar3d.js`/`DigitalHumanGLB.vue`，以 `useDigitalHuman` 适配器统一接口并修复降级断点。

---

## 12. 附录

### 12.1 文件映射表（参考方案建议 → 本地现状 → 处置）

| 参考方案建议 | 本地现状 | 处置 |
| --- | --- | --- |
| `components/digital-human/DigitalHumanView.vue` | 无 | 新增 |
| `components/digital-human/AvatarScene.ts` | 无（`three/agentAvatar3d.js` 为程序化实现） | 新增 `three/digital-human/AvatarScene.js` |
| `components/digital-human/AvatarController.ts` | 无 | 新增 `AvatarController.js` |
| `components/digital-human/AvatarAssetLoader.ts` | `three/guardianTwin/modelLoader.js`（支持可选 manifest） | 新增通用 `AvatarAssetLoader.js`，复用/对齐 `modelLoader` |
| `components/digital-human/AvatarStateMachine.ts` | 无（状态散落 5+ 处） | 新增 `AvatarStateMachine.js` |
| `components/digital-human/AvatarAnimationMap.ts` | 无 | 新增 `AvatarAnimationMap.js` |
| `components/digital-human/AvatarPerformance.ts` | `Avatar3D.vue` 含离屏停 rAF | 新增 `AvatarPerformance.js` |
| `components/digital-human/types.ts` | 无 | 新增 `types.js`（JSDoc） |
| `composables/useDigitalHuman.ts` | 无 | 新增 `useDigitalHuman.js` |
| `services/digitalHumanService.ts` | 无 | 新增 `digitalHumanService.js` |
| `assets/digital-human/models/lingxi-companion.glb` | `public/digital-human/elder-female.glb`（无骨架） | 阶段 3 重做正式模型，保留旧 GLB 为兜底/基底 |
| `views/digital-human/CompanionHome.vue` | `views/GuardianSpace.vue` | 复用并增强，新增独立 `CompanionHome.vue` 承载场景 |
| `views/digital-human/AvatarStudio.vue` | `views/DigitalHumanPreview.vue` | 改造为独立展示/调试场景 |
| `stores/avatar.js`（方案未列，本地新增） | 无（无 Pinia/Vuex） | 新增 reactive 单例 |
| `scripts/blender/create_lingxi_blockout.py` | 无 | 新增（不纳入前端构建） |

### 12.2 现有可复用能力清单

| 能力 | 入口 | 复用方式 |
| --- | --- | --- |
| Agent 对话（流式） | `POST /api/agent/chat/stream`（SSE：meta/delta/reset/step/evidence/done/error） | 驱动 thinking/speaking |
| Agent 对话（同步） | `POST /api/agent/chat` | 文字问答 |
| TTS | `POST /api/agent/tts`（华为云 SIS，失败回退） | 驱动 speaking + 口型 |
| ASR | `POST /api/voice/asr` | 语音输入 |
| 语音指令 | `/api/agent/voice/{command,audio,catalog,status}` | 免手操作 |
| OCR | `/api/ocr/**` | 图片输入 |
| 风险 | `GET /api/risk/prediction` | concerned 状态 |
| 用药 | `/api/medication-plans/**`、`/api/medication-events/**` | 提醒/展示 |
| 紧急 | `POST /api/emergency/sos`、`/{id}/ack`、`/{id}/handle` | alert 状态 |
| Agent 工具 | `POST /api/agent/mcp`（25 工具） | 业务编排，不新建接口 |
| 待确认动作 | `/api/agent/pending`、`/{id}/confirm` | 高风险人工确认 |
| 口型 | `composables/useLipSync.js` | 两渲染器共用，直接复用 |
| 兜底 | `Avatar3D.vue`、`GuardianAvatar.vue`、`AgentAvatar.vue` | 降级链复用 |
| 数字孪生 | `three/guardianTwin/*`、`components/guardian-twin/*` | 阶段 6+ 场景可视化复用 |

### 12.3 术语表

| 术语 | 含义 |
| --- | --- |
| 数字伙伴/数字人 | 面向用户的 3D 交互形象，只做表达与入口 |
| GLB | 运行时角色模型格式（GLTF 二进制） |
| Morph Target/形态键 | 面部表情驱动（如 Mouth_Open/Blink） |
| 状态机 | 驱动角色动作的唯一合法迁移集合 |
| 单一状态源 | `stores/avatar.js`，避免多页状态漂移 |
| 降级链 | GLB → 程序化 3D → 2D → 静态图，业务不中断 |
| L1/L2/L3 | 数字孪生结合层级：展示层/状态映射/孪生映射（L1、L2 已实现，L3 未开始） |

---

## 13. 最终实施建议

不要一开始追求“完整数字生命”。正确顺序：

1. 先确认现有代码与线上版本（阶段 0）。
2. 把 Three.js 场景生命周期做稳定（阶段 1）。
3. 建立单一状态源与状态机（阶段 4 前置）。
4. 用灰盒/程序化模型验证比例、相机、灯光与空间（阶段 2）。
5. 再制作带骨架的正式半写实角色（阶段 3）。
6. 接入基础动画与状态机并联动 Agent/语音/提醒/紧急事件（阶段 4-5）。
7. 整合家庭陪伴 UI 与适老化（阶段 6）。
8. 最后做性能、移动端与视觉精修并发布（阶段 7）。

**第一条真正应该执行的任务是阶段 0 架构审计，而不是直接重建人物。**
