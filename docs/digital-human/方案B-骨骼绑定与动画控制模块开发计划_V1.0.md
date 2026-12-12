# 方案 B 骨骼绑定与动画控制模块 · 详细开发计划 V1.0

| 项目 | 内容 |
| --- | --- |
| 文档版本 | V1.0（2026-12-11） |
| 适用范围 | 方案 B（avaturn 形象）在 Guardian 3D 场景中的骨骼绑定、动画控制与联调发布 |
| 关联资产 | 形象母版 `E:\ICT\research\TalkingHead\avatars\avaturn.glb`（13.18 MB / 66 节点 / 11 网格 / 1 skin / 54 骨骼 / 0 动画 / **187 个 ARKit 形态键通道** / 27 张贴图）；方案 B 4K 成品 `digital-human\out\solution-b\frame_0001.png`（4096² RGBA） |
| 关联代码 | `ylysh-web/src/three/guardianTwin/{rigController,animationController,modelLoader,environmentController,sceneConfig,morphController}.js`；`src/composables/useGuardianTwin.js`；`src/components/GuardianTwinScene.vue`、`guardian-twin/TwinPlaybackControls.vue`；`src/views/GuardianTwinShowcase.vue` |
| 关联文档 | `docs/digital-human/DESIGN-SPEC-V2.md`、`第三阶段_guardian接入3D实施方案.md`、`场景环境适配说明_V1.0.md` |
| 责任人 | 角色制（R1–R6 见 §1.4），具体人名由项目负责人在 T0 指派并回填本表 |

---

## 1. 目标、范围与角色

### 1.1 目标

把方案 B 从「静态 4K 贴图」升级为「可驱动、可播放、可验收」的 3D 数字人，复用现有 3D 渲染管线（不新增依赖、不重写渲染器），并满足四条硬指标：

1. **骨骼驱动无异常**：0 个未加权顶点、权重和恒为 1、单顶点影响 ≤ 4；肢体动作与表情无扭曲、无穿模。
2. **动画控制响应流畅**：播放/暂停/进度/速度/循环/过渡/序列全部可用；操作到画面反馈 ≤ 2 帧；切换无姿势跳变。
3. **视觉一致**：绑定与动画不改变方案 B 的造型、比例与配色；与 4K 贴图形象在轮廓、肤色、服装上一致。
4. **性能达标**：桌面 ≥ 55 FPS、移动端 ≥ 50 FPS（中端机型），连续播放 10 分钟无内存单调增长。

### 1.2 范围

**包含**：方案 B 模型绑定与权重校验、10 段状态动画制作与导出、面部表情与口型通道、运行时绑定/动画/播放控制、播放控制条、manifest 与配置、测试与联调、灰度发布与回滚。

**不包含**：方案 A（elder-female）二次返工、语音合成与 ASR、后端业务接口改造、大屏/投屏适配、美术风格升级。

### 1.3 现状与差距

| 维度 | 现状 | 差距（本计划要补齐） |
| --- | --- | --- |
| 方案 B 载体 | 仅 4K 透明贴图（`display_1024/2048`），上屏是 `<img>` | 缺 3D 模型资产、缺骨架可用性验收、缺上屏切换开关 |
| 骨架 | avaturn.glb 自带 Mixamo 54 骨骼、1 skin，但从未接入运行时 | 缺命名归一化验证、缺权重体检报告、缺缺失骨（**无 jaw**）的补偿方案 |
| 动画 | avaturn.glb **0 段动画** | 需制作 10 段状态动画（Blink/Concerned/Gentle_Smile/Greet/Idle_Breathing/Listen/Nod/Remind/Speak/Think） |
| 表情 | avaturn.glb 自带 **187 个 ARKit 形态键通道**（mouthOpen/jawOpen/eyeBlink*/brow*/viseme_* 等，占 8.0 MB），但无下颌骨，且通道命名与运行时契约（12 个键）不一致 | 需把 ARKit 通道按配方**加权混合派生**为 12 个运行时键，并按 `animationController.EXPRESSION_MORPH` 命名冻结；派生后裁剪源通道以压缩体积 |
| 动画控制 | `animationController.js` 已实现状态机 + 播放控制（play/pause/seek/speed/loop/crossFade/sequence），并有单测 | 需接入方案 B、补状态优先级规则、补性能指标与降级策略 |
| 播放控制 UI | `TwinPlaybackControls.vue` 已实现 | 需接方案 B 展示页与业务页，补 reduced-motion 与键盘可达 |
| 资产发布 | `build` 自动 sync-dist 到后端 `static` | 需建立方案 B 资产的版本号与缓存策略，避免旧模型被缓存 |

### 1.4 角色与职责（RACI）

| 角色 | 编号 | 主要职责 | 交付签字项 |
| --- | --- | --- | --- |
| 3D 资产工程师（Blender） | R1 | 绑定校验、权重修正、形态键制作、10 段动画 K 帧、GLB 导出、渲染对照图 | 绑定报告、动画片段、导出物 |
| 前端 3D 渲染工程师 | R2 | rigController/animationController/modelLoader 接入与增强、性能与降级 | 代码 + 单测 + 性能报告 |
| 前端交互工程师 | R3 | 播放控制条、展示页/业务页接入、无障碍与 reduced-motion | 交互验收单 |
| 测试工程师（QA） | R4 | 用例设计、视觉回归、兼容性矩阵、性能基线 | 测试报告 |
| 后端/运维 | R5 | 静态资源发布、缓存头、回滚通道 | 发布单 |
| 设计/产品 | R6 | 造型一致性、动作表意、视觉调性验收 | 视觉验收单 |

> 决策权：技术方案分歧由 R2 提出、R1/R4 会签；造型与动作表意以 R6 意见为准；发布窗口由 R5 排定。

---

## 2. 模块整体架构与核心组件

### 2.1 分层架构

```mermaid
flowchart TB
  subgraph 资产层
    A1[avaturn.glb 绑定+动画+形态键] --> A2[guardian-b.manifest.json]
    A3[scene-config.json 灯光/阴影] --> A2
  end
  subgraph 运行时层
    B1[modelLoader 加载/校验/登记释放]
    B2[rigController 骨架归一化/权重体检/实时驱动]
    B3[animationController 状态机+播放控制]
    B4[environmentController 灯光/阴影/PMREM]
  end
  subgraph 组合层
    C1[useGuardianTwin 编排/降级/指标/播放快照]
  end
  subgraph 视图层
    D1[GuardianTwinScene 3D 舞台]
    D2[TwinControls 动作面板]
    D3[TwinPlaybackControls 播放控制条]
    D4[DigitalHumanFigure 2D 兜底]
  end
  A1 --> B1 --> B2 --> B3 --> C1
  A3 --> B4 --> C1
  C1 --> D1 --> D2 & D3
  C1 -. WebGL 不可用/加载失败 .-> D4
```

### 2.2 核心组件与数据契约

| 组件 | 文件 | 职责 | 关键输入/输出 |
| --- | --- | --- | --- |
| 模型加载 | `modelLoader.js` | 拉取 GLB（超时/取消/进度）→ 解析 → 结构校验 → 汇总 rig/贴图元信息 → 登记释放 | in: `url, mgr, {timeout,onProgress}`；out: `{model, clips, morphs, manifest, frame, meta.rig}` |
| 骨骼控制 | `rigController.js` | 骨架探测、命名归一化、权重体检/归一化、语义姿态实时驱动、clip 时间轴归零、重定向与 FBX/BVH/GLB 导入 | in: `model`；out: `available/jointCount/missingBones/weightStats` |
| 动画控制 | `animationController.js` | 状态机（STATE_CLIP）+ 播放控制（play/pause/resume/seek/seekRatio/setSpeed/setLoopMode/crossFadeTo/playSequence）+ 形态键表情/口型 | in: `model, clips`；out: `currentState/currentName/getPlaybackState()` |
| 环境光照 | `environmentController.js` | 灯组 + 多方向补光 + 阴影参数 + PMREM 环境贴图 | in: `mode, sceneConfig`；out: `scene/lighting` |
| 组合编排 | `useGuardianTwin.js` | 生命周期、降级、`state.playback` 节流同步、暴露播放/姿态 API | out: `state, playAnimation, seekAnimation, setRigPose …` |
| 3D 舞台 | `GuardianTwinScene.vue` | 画布、错误边界、方法转发、`ready` 事件（携 clips 列表） | props/emits 见现有实现 |
| 播放控制条 | `TwinPlaybackControls.vue` | 动作选择、播放/暂停、进度、速度、循环、序列；热区 ≥ 44px | emits: `play/toggle/seek/speed/loop/sequence` |
| 2D 兜底 | `DigitalHumanFigure.vue` | WebGL 不可用或模型失败时展示 `srcset` 贴图 | `imageSrcSet`（1024w/2048w） |

### 2.3 数据契约（必须冻结）

1. **clip 命名**：`Idle_Breathing / Listen / Think / Speak / Greet / Gentle_Smile / Concerned / Nod / Remind / Blink`（与既有 `STATE_CLIP` 完全一致，禁止改名）。
2. **状态映射**：`idle→Idle_Breathing、listening→Listen、thinking→Think、speaking→Speak、alert→Concerned、reminding→Nod、confirmed→Gentle_Smile、concerned→Concerned、emergency→Concerned`。
3. **播放快照**：`{clip,time,duration,progress,speed,loop,paused,playing,reduced,sequence}`，由 `getPlaybackState()` 产出、`useGuardianTwin` 以 120 ms 节流写入 `state.playback`。
4. **manifest**：`schema=lingxi.guardianTwin.asset.v1`，字段 `model/version/stats{bones,morphKeys,clips,bytes}/rig{joints,weights}/clips[{name,duration,loop}]/stateClip/morphKeys[]`（样例见 §8.2）。
5. **循环模式**：`repeat | once | clamp | pingpong`（`LOOP_MODE_NAMES`），全局默认 `repeat`，序列内部临时用 `clamp` 且不得污染默认值。
6. **资源版本**：GLB 与 manifest 同版本号（`version` 字段 + 文件名不含 hash 时用查询串 `?v=` 规避缓存）。

### 2.4 关键时序

```mermaid
sequenceDiagram
  participant U as 用户
  participant S as GuardianTwinScene
  participant C as useGuardianTwin
  participant L as modelLoader
  participant R as rigController
  participant A as animationController
  U->>S: 进入页面
  S->>C: init()
  C->>L: loadGuardianModel(url)
  L-->>C: {model, clips, morphs, meta.rig}
  C->>R: new RigController(model,{normalizeWeights:true})
  R-->>C: weightStats / available
  C->>A: new AnimationController(model, normalizeClips(clips))
  C->>A: setRig(rig); setReduced(prefersReducedMotion)
  C-->>S: ready({clips})
  U->>S: 播放 / 暂停 / 拖动进度 / 切动作
  S->>A: play|toggle|seekRatio|setSpeed|setLoopMode|playSequence
  A-->>C: getPlaybackState（120ms 节流）
  C-->>S: state.playback → 控制条回显
```

---

## 3. 骨骼绑定开发

### 3.1 技术选型

| 环节 | 选型 | 理由 | 备选与结论 |
| --- | --- | --- | --- |
| 绑定工具 | Blender 5.3 headless（`--background --python`） | 与现有 `digital-human/tools/*.py` 一致，可脚本化、可复现、可进 CI | Maya：无授权；不采用 |
| 骨架 | 沿用 avaturn 自带 Mixamo 54 骨骼（Hips…ToeBase + 15 指 ×2 + LeftEye/RightEye） | 与 Mixamo 生态一致，可直接吃标准动作、可被 `normalizeBoneName` 识别 | 自建骨架：无收益且破坏现有蒙皮；不采用 |
| 权重 | 保留原蒙皮 + 归一化修正（不重算自动权重） | 自动权重会破坏服装褶皱与面部贴合 | 手动重刷：仅对问题顶点局部修正 |
| 形态键 | Blender Shape Keys → 导出 glTF `morph targets` | avaturn 无形态键、无 jaw，口型与表情只能靠形态键 | 加 jaw 骨：需重分配头部权重、风险高；仅作 Plan B |
| 运行时 | three r187 的 `SkinnedMesh / AnimationMixer / AnimationClip` | 项目既有依赖，零新增包 | 自研插值：不必要 |
| 动作制作 | Blender 关键帧（24 fps），导出为 glTF 二进制 | 与现有 `33_build_rig.py` 流程一致；可导出 76 通道级骨骼动画 | 动捕：周期与设备不具备 |

### 3.2 开发步骤（S1–S8）

> 每一步都给出输入、动作、产出与门禁，未通过门禁不得进入下一步。命令均可在 `E:\ICT\Medical` 下复现。

| 步骤 | 内容 | 输入 → 产出 | 责任 | 门禁（量化） |
| --- | --- | --- | --- | --- |
| **S1 基线盘点** | 用 Node 直接读 GLB JSON chunk，盘点骨骼名、skin、网格、材质、贴图、动画、形态键（含 `mesh.extras.targetNames`） | `avaturn.glb` → `b_baseline.json`（54 骨骼清单、11 网格、27 贴图、0 动画、**187 个 ARKit 形态键通道**、13.18 MB） | R1 | 盘点结果与本文 §1.3 一致；骨骼名 100% 命中 Mixamo 命名 |
| **S2 命名归一化验证** | 用 `normalizeBoneName()` 跑 54 个骨骼名，输出映射表与未识别项 | 骨骼清单 → `b_bone_map.json` | R2 | 未识别 = 0；`missingBones` 仅允许 `jaw`（已知缺失），其余姿态骨齐全 |
| **S3 权重体检与修正** | `validateSkinWeights(model,{normalize:true})` 跑真实 GLB；异常顶点导出坐标清单，Blender 内局部修正 | 模型 → `b_weights.json` + 修正后 GLB | R1/R2 | 未加权 0；权重和偏差 >0.01 的顶点 0；单顶点影响 ≤4；sum∈[0.999,1.001] |
| **S4 形态键制作** | 不重新雕刻：以源资产 187 个 ARKit 通道为素材，按 `dhb_morph.ARKIT_RECIPES` 加权混合派生 12 个运行时键：`Mouth_Open、Mouth_Wide、Mouth_O、Mouth_Close、Jaw_Open、Smile、Cheek_Raise、Blink_Both、Blink_L、Brow_Raise_L、Brow_Raise_R、Brow_Frown`（由 `animationController.EXPRESSION_MORPH` 反推，V1.0 原写 9 组，实现时细化为 12 个）；派生后裁剪源通道以压缩体积；无 ARKit 通道的资产走程序化区域形变兜底 | 修正后 GLB → 带 12 个 morph 的 GLB + `b_morph_ref.png` 十二宫格 | R1（R6 会签） | 12 个全部导出；每个键至少在一个面部网格上有非零位移（`dhb_morph` 已在 7 个面部网格上实测通过）；形变幅度经渲染对照无破面；与 4K 形象表情一致（R6 签字） |
| **S5 动画制作** | 在 Blender 制作 10 段 clip（见 §3.4 时长表），全部 76+ 通道骨骼关键帧（呼吸用胸/肩微动，点头用颈/头，问候用上臂+肘+前臂），导出 GLB | 带 morph 的 GLB → `guardian-b.glb`（目标 ≤ 9 MB） | R1 | 10 段 clip 全部导出；每段首末帧姿态闭合（循环段）；帧率 24 fps |
| **S6 导出与 manifest** | 导出 glTF Binary（+Y up、米制、含 skin/morph/animations）；生成 `guardian-b.manifest.json` | GLB → GLB + manifest | R1/R2 | manifest 与 GLB 实际数据逐项相等（bones=54、clips=10、morphKeys=12） |
| **S7 运行时接入** | `solution-b.yaml`→代码常量：模型 URL、manifest URL；`useGuardianTwin` 支持按方案切换模型；`AnimationController` 接收 morph 通道 | 代码改动 + 单测 | R2 | 方案 B 上屏可在 3 s 内完成首帧（本机、弱网 4G ≤ 8 s） |
| **S8 视觉对照** | Blender 离线渲染「绑定后静态姿势」与「4K 成品」同构图对照；浏览器截图对照 | 对照图包 | R4/R6 | 轮廓偏差 ≤ 2 px（4096 基准）；肤色/服装色差 ΔE ≤ 3 |

### 3.3 约束条件（违反即退回）

1. **不新增运行时依赖**（three 之外的包一律不引入）；导入 FBX/BVH 走 `importAnimation()` 的动态 import。
2. **不改形象**：网格、UV、材质、贴图、比例、配色不得改动；只允许新增形态键与骨骼动画。
3. **导出规格**：glTF 2.0 Binary、米制、+Y up、无外部引用（贴图内嵌或同目录相对路径）、单文件 ≤ 9 MB。
4. **姿态一致性**：绑定姿势必须仍是 T-pose；导出后运行时首帧为 `Idle_Breathing`，不得残留 T-pose。
5. **命名冻结**：10 段 clip 名与 12 个形态键名与 §2.3 完全一致，不得带前缀。
6. **可重复**：绑定与动画必须由脚本生成（可重跑），不接受只在 `.blend` 里手改而无脚本记录。
7. **安全**：GLB 走同域静态资源，禁止外部 CDN；manifest 缺失时按 GLB 自推导，不阻断加载。

### 3.4 动画片段清单（S5 制作目标）

| clip | 时长(s) | 循环 | 表意 | 主要驱动骨骼 |
| --- | --- | --- | --- | --- |
| Idle_Breathing | 5.0 | 是 | 静息呼吸 | Spine/Spine2/Shoulder 微起伏 + 头微动 |
| Listen | 3.75 | 是 | 倾听 | 颈/头轻侧、肩放松 |
| Think | 5.0 | 是 | 思考 | 头微低、单手轻抬（上臂 8°、肘 20°） |
| Speak | 3.75 | 是 | 说话 | 颈/头小幅点头 + 胸起伏（口型走形态键） |
| Greet | 2.5 | 否 | 打招呼 | 右上臂 55°、肘 35°、腕微转 + 头微侧 |
| Gentle_Smile | 5.0 | 是 | 温和微笑 | 表情形态键为主 + 头微抬 |
| Concerned | 3.75 | 是 | 关切 | 眉形态键 + 头轻低 |
| Nod | 1.875 | 否 | 点头确认 | 颈 6°/头 10° 二次回落 |
| Remind | 3.75 | 否 | 提醒 | 抬臂指示 + 前倾 2° |
| Blink | 0.625 | 否 | 眨眼 | `Blink_L/Blink_R` 形态键（不占骨骼） |

### 3.5 验收标准（骨骼绑定 DoD）

- [ ] `b_baseline.json`、`b_bone_map.json`、`b_weights.json`、`b_morph_ref.png`、`guardian-b.glb`、`guardian-b.manifest.json` 六件套齐全并归档。
- [ ] 权重：未加权 0 / 权重和异常 0 / 影响数 ≤4（脚本输出为证）。
- [ ] 10 段 clip：名称、时长、循环属性与 §3.4 一致；逐段渲染 GIF/连拍图，无穿模、无关节反折。
- [ ] 表情：12 个形态键可单独驱动，权重 0→1 拉满无破面；微笑/关切在 4K 截图下可辨识。
- [ ] 与 4K 形象一致：同构图轮廓偏差 ≤ 2 px，色差 ΔE ≤ 3。
- [ ] `npm test` 全绿（当前基线 633 用例），新增绑定/权重/重定向用例 ≥ 8 条。

---

## 4. 动画控制模块

### 4.1 功能清单

| 编号 | 功能 | API | 边界与约束 | 责任 | 验收 |
| --- | --- | --- | --- | --- | --- |
| F1 | 播放指定动作 | `play(name,{fadeIn,loop})` | clip 不存在返回 false，不抛错；reduced-motion 下返回 false 但记录 `currentName` | R2 | 单测：存在/不存在/降级三分支 |
| F2 | 暂停/恢复/切换 | `pause() / resume() / toggle()` | 无当前动作返回 false；暂停时不推进 mixer，形态键与骨骼平滑继续 | R2 | 暂停后 `time` 不变（±1e-5） |
| F3 | 进度跳转 | `seek(sec) / seekRatio(r)` | 夹在 `[0,duration]`；暂停态立即刷新一帧（`mixer.update(0)`） | R2 | 越界夹取、暂停跳转两用例 |
| F4 | 速度控制 | `setSpeed(v)` | 夹在 `[0.1,3]`，作用于 `mixer.timeScale`；非法值保持原值 | R2 | 2×/99/0/'abc' 四用例 |
| F5 | 循环模式 | `setLoopMode(mode)` | `repeat/once/clamp/pingpong`；单次模式配 `clampWhenFinished` | R2 | 非法值不改变现状 |
| F6 | 平滑过渡 | `crossFadeTo(name,sec)` | 双端 fade（不 `stop()`，否则取消淡出） | R2 | 过渡中两端权重均 ∈(0,1) |
| F7 | 多动作序列 | `playSequence(list,{loop,fadeIn,onEnd})` | 段内按 `clamp` 播一次，`finished` 事件推进；结束回调一次 | R2 | 3 段推进 + 结束回调计数=1 |
| F8 | 播放状态快照 | `getPlaybackState()` | 字段固定（§2.3），`progress∈[0,1]` | R2 | 字段齐全校验 |
| F9 | 状态机映射 | `setState(state)` | 未知状态回落 `Idle_Breathing`；reduced-motion 不播 clip | R2 | 既有集成测试保持通过 |
| F10 | 表情驱动 | `setExpression(name)` | 未登记形态键自动跳过；口型优先级最高 | R2 | 表情切换不覆盖口型 |
| F11 | 口型/眨眼 | `setMouthOpen(v) / setBlink(v)` | 0~1 夹取 | R2 | 与 lipSync 联动（speaking） |
| F12 | 骨骼实时驱动 | `setRigPose(pose) / setJawOpen / resetRigPose` | 作为加法层叠加在 clip 之后；每帧先回静止位再叠加，禁止累积 | R2 | 60 帧叠加角度漂移 < 1e-3 |
| F13 | 控制条交互 | `TwinPlaybackControls` | 热区 ≥44px；键盘可操作；reduced-motion 不自动播 | R3 | 键盘 Tab/Enter 全流程 |
| F14 | 降级与观测 | `state.playback / getRigInfo()` | 无骨架→形态键；WebGL 失败→2D 贴图；指标入 `twinLogger` | R2/R5 | 降级三场景截图 |

### 4.2 状态流转逻辑

```mermaid
stateDiagram-v2
  [*] --> Loading
  Loading --> Idle: 资产就绪 / setState('idle')
  Loading --> Degraded2D: WebGL 不可用 / 加载失败重试 3 次
  Idle --> Listening: 用户开始说话
  Listening --> Thinking: 语义进入思考
  Thinking --> Speaking: 生成回复
  Speaking --> Confirmed: 用户确认
  Confirmed --> Idle: 3 s 后回落
  Idle --> Alert: 异常/风险
  Alert --> Reminding: 触发提醒
  Reminding --> Idle: 播完
  Idle --> Idle: 呼吸循环（LoopRepeat）
  Speaking --> Idle: 中断/超时
```

**优先级（高 → 低）**：序列播放 > 显式 `play()` > 语义状态 `setState()` > reduced-motion 静帧。

**关键规则**：

1. 同一时刻只有一个 `current` action；切换必须先 `fadeOut` 再 `fadeIn`（0.3 s 默认），禁止直接 `stop()` 硬切。
2. 语义状态只映射到循环姿态层；一次性动作（Greet/Nod/Remind/Blink）播完由组合层回 `idle`。
3. 序列期间 `loopMode` 保持用户设定值不变（序列内部临时 `clamp` 不得写回全局）。
4. `setReduced(true)` 立即停 clip、清序列、保留表情与呼吸静帧；恢复时按 `currentState` 重播。
5. 任何 `play()` 失败（clip 缺失/降级）只记日志，不阻断页面。

### 4.3 性能优化要求

| 项 | 要求 | 测量方法 | 责任 |
| --- | --- | --- | --- |
| 帧率 | 桌面 ≥55 FPS、中端移动 ≥50 FPS（连续 60 s） | rAF 采样帧间隔，P95 ≤ 22 ms | R2/R4 |
| 每帧开销 | `mixer.update + morph.update + rig.update` ≤ 2.5 ms（54 骨/9 形态键） | `performance.now()` 包裹，日志聚合 | R2 |
| 渲染调用 | draw calls ≤ 20、三角面 ≤ 60k、骨骼 ≤ 64 | `renderer.info` 快照 | R2 |
| 贴图 | 内嵌贴图 ≤ 2048²、`anisotropy ≤ 8`、总显存增量 ≤ 96 MB | `renderer.info.memory` | R2 |
| 内存 | 连续 10 min 播放：`geometries/textures` 计数波动 ≤ ±2，无单调增长 | DevTools Memory + `renderer.info` | R4 |
| 交互延迟 | 点击到画面变化 ≤ 2 帧（33 ms） | 录屏逐帧核对 | R4 |
| 加载 | 首帧 ≤ 3 s（本机）、≤ 8 s（4G）；GLB ≤ 9 MB | 进度埋点 `meta.elapsedMs` | R2/R5 |
| 空闲 | 页面隐藏（`visibilitychange`）停 rAF 与 mixer | 代码审查 + 耗电对比 | R2 |

**优化手段（按优先级）**：① 贴图压到 1024/2048 并按需加载；② 复用 `AnimationMixer`，不重建 controller；③ 播放快照 120 ms 节流（已实现，禁止提高到每帧）；④ 关闭不必要的阴影投影（仅主光 castShadow）；⑤ 卸载即 `dispose()`（现有 `resourceManager` 登记释放）。

---

## 5. 分阶段排期与里程碑

> T0 = 立项与计划评审通过日；以下为**相对工作日**，节假日与联调窗口由 R5 在发布单中固化。

| 阶段 | 工作日 | 主要内容 | 责任 | 交付物 | 门禁（不通过不进下一阶段） |
| --- | --- | --- | --- | --- | --- |
| P0 计划与冻结 | T0 ~ T0+1 | 计划评审、接口/命名/命名空间冻结、资产申请（avaturn.glb 入库） | R2 主，R1/R4/R6 会签 | 本计划 V1.0（签字版）、命名冻结清单 | 6 项数据契约（§2.3）全员确认 |
| P1 绑定与体检 | T0+2 ~ T0+5 | S1 基线盘点、S2 命名归一化、S3 权重体检与局部修正 | R1（R2 支持） | `b_baseline.json`、`b_bone_map.json`、`b_weights.json` | 未加权 0、权重和异常 0、影响 ≤4 |
| P2 形态键与动画 | T0+6 ~ T0+10 | S4 九个形态键、S5 十段 clip、S6 导出 + manifest | R1（R6 会签） | `guardian-b.glb`、`guardian-b.manifest.json`、九宫格表情图、10 段连拍图 | 10 clip/9 morph 与清单一致；无穿模；≤9 MB |
| P3 运行时接入 | T0+11 ~ T0+14 | S7 模型切换、rig 接入、播放控制对接、单测补齐 | R2（R3 支持） | 代码 + 新增单测 ≥8 条、`npm test` 全绿 | 633 基线全绿 + 新增用例全绿；`npm run build` 通过 |
| P4 联调与验收 | T0+15 ~ T0+18 | S8 视觉对照、兼容矩阵、性能基线、reduced-motion、降级验证 | R4 主，R1/R2/R3 配合 | 测试报告、性能报告、对照图包、缺陷清单（P0/P1 清零） | §7.4 验收门禁全绿 |
| P5 灰度与发布 | T0+19 ~ T0+21 | 静态资源发布与缓存头、灰度 10%→100%、回滚演练 | R5 主，R2 值守 | 发布单、回滚预案、灰度数据 | 灰度 24 h 无 P0/P1；回滚 ≤10 min |

**里程碑**

- **M0（T0+1）**：计划与技术契约冻结，可开工。
- **M1（T0+5）**：绑定可用 —— 骨架/权重体检报告通过，能在 Blender 中驱动方案 B 做任意姿势且无扭曲。
- **M2（T0+10）**：动画资产齐备 —— 10 段 clip + 12 个形态键导出，manifest 与实际一致。
- **M3（T0+14）**：模块功能完备 —— 播放控制 14 项功能 + 单测 + 构建通过。
- **M4（T0+18）**：验收通过 —— 视觉/性能/兼容/降级四类验收全绿。
- **M5（T0+21）**：发布完成 —— 全量上线，回滚通道可用。

**交付物明细（按类型）**

| 类型 | 交付物 | 存放位置 | 责任 |
| --- | --- | --- | --- |
| 资产 | `guardian-b.glb`、`guardian-b.manifest.json` | `ylysh-web/public/digital-human/solution-b/` | R1 |
| 资产 | `.blend` 工程 + 生成脚本（可重跑） | `digital-human/tools/`（新增 `41_bind_avaturn.py`、`42_anim_avaturn.py`） | R1 |
| 报告 | 基线/骨骼映射/权重/表情九宫格/动作连拍/视觉对照 | `docs/digital-human/binding/` | R1/R4 |
| 代码 | `rigController.js`（增强）、`animationController.js`、`useGuardianTwin.js`、`GuardianTwinScene.vue`、`TwinPlaybackControls.vue` | `ylysh-web/src/…` | R2/R3 |
| 测试 | 新增 `tests/guardian-twin-rig.test.js` 扩展、`tests/guardian-twin-playback.test.js` 扩展、资产一致性测试 | `ylysh-web/tests/` | R2/R4 |
| 报告 | 测试报告、性能报告、兼容性矩阵、发布与回滚预案 | `docs/digital-human/` | R4/R5 |

---

## 6. 联调测试方案

### 6.1 测试分层

| 层级 | 范围 | 工具/命令 | 通过标准 | 责任 |
| --- | --- | --- | --- | --- |
| 单元测试 | 绑定归一化/权重体检/重定向/时间轴归零；播放控制 14 项；光照阴影配置 | `npx vitest run tests/guardian-twin-rig.test.js tests/guardian-twin-playback.test.js tests/guardian-twin-lighting.test.js` | 全绿 | R2 |
| 资产一致性 | manifest ↔ GLB 实际（骨骼/形态键/时长）、文件体积、贴图尺寸与透明通道 | Node 脚本 + `verify_solutions.py` | 逐项相等；RGBA；≤9 MB | R1 |
| 集成测试 | 场景组件暴露方法转发、ready 事件、状态机映射、降级 | `npm test`（含 `guardian-twin-integration.test.js`） | 633 基线 + 新增全绿 | R2/R4 |
| 视觉回归 | 9 组表情 + 10 段动作 + 4 视角（正/侧/45°/近景） | Blender 渲染 + 浏览器截图人工比对 | 无穿模、无破面、轮廓偏差 ≤2 px | R4/R6 |
| 性能测试 | 60 s 连续播放、切动作 50 次、序列循环 10 分钟 | rAF 采样脚本 + `renderer.info` | §4.3 全项达标 | R4 |
| 兼容性 | 见 §6.3 矩阵 | 真机 + 浏览器 | 全部通过或命中已知降级 | R4 |
| 构建与发布 | `npm run build`、静态资源可达、缓存头正确 | CI + 冒烟 | 构建通过、首屏 200、无 404 | R5 |

### 6.2 核心用例（节选，完整清单在测试报告）

| 编号 | 场景 | 步骤 | 期望 | 判定 |
| --- | --- | --- | --- | --- |
| T-01 | 绑定完整性 | 加载方案 B，读 `getRigInfo()` | `available=true, joints=54, missing=['jaw']` | 硬性 |
| T-02 | 权重合规 | `validateSkinWeights({normalize:true})` | 未加权 0、异常 0、影响 ≤4 | 硬性 |
| T-03 | 10 段 clip | `getClipNames()` + `getClipMeta()` | 10 项、时长与 §3.4 一致（±0.05 s） | 硬性 |
| T-04 | 播放/暂停 | play→update(0.5)→pause→update(0.5) | 暂停后 `time` 不变 | 硬性 |
| T-05 | 进度 | seek(1.2) / seekRatio(0.5) | 时间与比例准确，越界夹取 | 硬性 |
| T-06 | 速度 | setSpeed(2) 后 1 s 推进量 | ≈2 s 素材时间 | 硬性 |
| T-07 | 循环 | once/clamp/pingpong 各播 2 轮 | 行为符合模式，无跳帧 | 硬性 |
| T-08 | 过渡 | A→B crossFadeTo(0.4) | 过渡期两端权重均 ∈(0,1)，无姿势跳变 | 硬性 |
| T-09 | 序列 | Greet→Nod→Listen | 顺序推进，结束回 idle，回调 1 次 | 硬性 |
| T-10 | 表情 | setExpression 9 组逐个切换 | 形态键权重正确，口型不被覆盖 | 硬性 |
| T-11 | 骨骼实时驱动 | setRigPose 连续 60 帧 | 角度收敛、无累积漂移 | 硬性 |
| T-12 | reduced-motion | 系统开启「减少动态效果」 | 不自动播放，有静帧与表情，控制条可用 | 硬性 |
| T-13 | 降级-无骨架 | 用无 skin 的 GLB 替换 | 不崩溃，形态键/姿态降级，日志有记录 | 硬性 |
| T-14 | 降级-WebGL 失败 | 模拟 context lost ×3 | 切 2D 贴图（2048 srcset），可重试 | 硬性 |
| T-15 | 资源泄漏 | 进入/离开页面 10 次 | `geometries/textures` 回到初值（±2） | 硬性 |

### 6.3 兼容性矩阵

| 维度 | 覆盖 | 通过标准 |
| --- | --- | --- |
| 浏览器 | Chrome 最新、Edge 最新、Firefox 最新、Safari 17+（macOS/iOS） | 无控制台红错；WebGL2 走 3D，否则 2D |
| 视口 | 390×844 / 820×1180 / 1440×900 | 控制条不溢出、热区 ≥44px、画布不变形 |
| DPR | 1 / 2 / 3 | 贴图按 `srcset` 选档，不模糊不拉伸 |
| 设备档位 | 低端 Android（4 GB RAM）、中端、桌面独显 | 帧率 ≥50 / ≥55 / ≥58 |
| 系统偏好 | 减少动态效果、深色模式、大字号 | reduced-motion 生效；对比度达标 |
| 网络 | 4G / 弱网（限速 1 Mbps） | 首帧 ≤8 s；加载超时降级 2D |
| 数据状态 | 首次进入（无缓存）/ 二次进入（缓存命中）/ 强制刷新 | 均正确显示，无旧模型残留 |

### 6.4 验收门禁（P4 放行条件）

1. `npm test` 全绿（633 基线 + 新增 ≥8 条），`npm run build` 通过。
2. T-01 ~ T-15 全绿；遗留缺陷 P0/P1 = 0，P2 ≤ 3 且均有排期。
3. 性能：桌面 ≥55 FPS、中端移动 ≥50 FPS（P95 帧间隔 ≤22 ms），10 分钟无内存单调增长。
4. 视觉：R6 在对照图包上签字（造型/比例/动作表意）。
5. 降级：T-13/T-14 证据截图归档到 `docs/digital-human/`。
6. 发布物：GLB + manifest + 代码 + 报告齐全，版本号一致。

---

## 7. 风险与应对预案

| 编号 | 风险 | 概率/影响 | 触发信号 | 预案 | 责任 |
| --- | --- | --- | --- | --- | --- |
| RK-01 | avaturn **无形态键、无下颌骨**，表情/口型无法自然实现 | 高/高 | S4 雕刻变形破面或工作量超期 | 主案：Blender 生成 12 个形态键；降级：先上 6 组（眨眼/眉/笑/张口/张口圆/闭嘴）→ 后续补齐；兜底：仅头部骨骼微动 + 2D 贴图表情 | R1/R6 |
| RK-02 | 权重修正后服装/面部出现褶皱异常或穿模 | 中/高 | S3 报告异常、S8 对照图偏差 >2 px | 局部顶点权重重刷（影响 ≤2 骨），逐部位渲染复核；必要时对袖口/下摆加校正形态键 | R1 |
| RK-03 | 10 段动画制作超期 | 中/高 | P2 第 3 天仍未完成 6 段 | 用现有 elder-female 骨架动画经 `retargetClip` 重定向（两套均为 Mixamo 命名）；优先保 Idle/Listen/Speak/Nod | R1/R2 |
| RK-04 | GLB 体积超预算（13.8 MB 母版 + 动画） | 高/中 | 导出 >9 MB | 贴图降 2048/1024 并重压；剔除未用材质（EyeAO 等）；动画只保留关键帧（每 2 帧采样） | R1/R2 |
| RK-05 | 54 骨骼 + 4K 贴图导致低端机掉帧 | 中/高 | 性能测试 <50 FPS | 移动端降贴图档、关阴影、降低 mixer 采样频率；提供「性能模式」开关 | R2 |
| RK-06 | 与 4K 贴图形象不一致（发型/服装/肤色偏差） | 中/中 | S8 色差 ΔE >3 | 以 4K 母版为准校色（材质 baseColor 对齐），必要时切回贴图方案在展示页 | R1/R6 |
| RK-07 | 动作循环接缝跳变 | 中/中 | 连播 10 轮出现眨眼抖动 | 首末帧对齐 + `normalizeClipTiming` 归零；必要时用 `crossFadeTo` 补 0.15 s | R1/R2 |
| RK-08 | 静态资源缓存旧模型 | 中/高 | 用户仍看到 A-pose/旧贴图 | 文件名带 `?v=<version>`；manifest 版本校验；发布单附强刷指引 | R5 |
| RK-09 | 后端 static 同步遗漏（build 后未同步） | 低/高 | 线上 404 | 发布前校验 `dist` 与 `static` 的 GLB 哈希一致；回滚用上一版 GLB | R5 |
| RK-10 | reduced-motion / 无障碍不达标 | 中/中 | 审核发现自动播放 | 默认不自动播；控制条键盘可达；拒绝动画时保留静帧与表情 | R3/R4 |

**回滚策略**：模型与 manifest 版本化保留最近 3 版；`solution-b/model.glb` 改为指向 `model.<version>.glb`；前端读 manifest 的 `version` 判断，异常自动回退上一版或 2D 贴图。回滚动作 ≤10 min（R5 演练）。

---

## 8. 附录

### 8.1 环境与命令

```powershell
# Blender（无界面）制作/导出
& "E:\Tools\Blender\blender-5.3.0-windows-x64\blender.exe" --background `
  --python "E:\ICT\Medical\digital-human\tools\42_anim_avaturn.py"

# 资产校验（骨骼/形态键/动画/体积）
node -e "const fs=require('fs');const b=fs.readFileSync('E:/ICT/Medical/ylysh-web/public/digital-human/solution-b/model.glb');const l=b.readUInt32LE(12);const j=JSON.parse(b.subarray(20,20+l).toString('utf8'));console.log(j.skins[0].joints.length,(j.animations||[]).length)"

# 前端验证
cd E:\ICT\Medical\ylysh-web
npx vitest run tests/guardian-twin-rig.test.js tests/guardian-twin-playback.test.js
npm test
npm run build
```

### 8.2 manifest 样例（方案 B）

```json
{
  "schema": "lingxi.guardianTwin.asset.v1",
  "model": "model.glb",
  "version": "1.0.0",
  "stats": { "bytes": 9000000, "bones": 54, "skins": 1, "morphKeys": 12, "clips": 10, "meshes": 11 },
  "rig": {
    "type": "mixamo",
    "joints": ["Hips", "Spine", "Spine1", "Spine2", "Neck", "Head", "LeftEye", "RightEye", "..."],
    "missing": ["jaw"],
    "weights": { "unweighted": 0, "invalidSum": 0, "maxInfluences": 4, "sumMin": 1, "sumMax": 1 }
  },
  "clips": [
    { "name": "Idle_Breathing", "duration": 5, "loop": true },
    { "name": "Greet", "duration": 2.5, "loop": false }
  ],
  "stateClip": {
    "idle": "Idle_Breathing", "listening": "Listen", "thinking": "Think",
    "speaking": "Speak", "alert": "Concerned", "reminding": "Nod",
    "confirmed": "Gentle_Smile", "concerned": "Concerned", "emergency": "Concerned"
  },
  "morphKeys": ["Mouth_Open", "Mouth_Wide", "Mouth_O", "Mouth_Close", "Jaw_Open", "Smile", "Cheek_Raise", "Blink_Both", "Blink_L", "Brow_Raise_L", "Brow_Raise_R", "Brow_Frown"]
}
```

### 8.3 骨骼名映射（avaturn → 内部 humanoid）

| avaturn（Mixamo） | 内部名 | avaturn | 内部名 |
| --- | --- | --- | --- |
| Hips | hips | LeftArm | leftUpperArm |
| Spine / Spine1 / Spine2 | spine / chest / chest | LeftForeArm | leftLowerArm |
| Neck / Head | neck / head | LeftHand + 15 指 | leftHand |
| LeftUpLeg / LeftLeg | leftUpperLeg / leftLowerLeg | LeftFoot / LeftToeBase | leftFoot / leftToes |
| LeftEye / RightEye | leftEye / rightEye（`rigController` 已支持） | **无 jaw** | 用 `Mouth_Open` 形态键替代 |

### 8.4 术语

- **clip**：glTF 动画片段（本模块要求 10 段，名称冻结）。
- **形态键（morph target）**：网格顶点级表情通道，本模块需新建 9 组。
- **播放快照**：`getPlaybackState()` 的固定结构，供控制条与验收日志使用。
- **reduced-motion**：系统「减少动态效果」偏好，命中后不自动播放 clip。

---

**变更记录**

| 版本 | 日期 | 变更 | 作者 |
| --- | --- | --- | --- |
| V1.0 | 2026-12-11 | 首版：架构、绑定、动画控制、排期、测试与风险 | 3D 渲染组 |