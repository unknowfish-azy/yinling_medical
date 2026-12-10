# 灵犀守护 3D 数字人 · 第三阶段 `/guardian` 接入 3D 实施方案

| 项 | 内容 |
| --- | --- |
| 文档版本 | V1.0 |
| 编制日期 | 2026-12-10 |
| 适用阶段 | 第三阶段：老人端 `/guardian` 接入 3D 数字人 |
| 状态 | **已启动（2026-12-10）；S1+S2 已完成并通过测试与构建（2026-12-10）；S3 布局精细化微调已完成并通过 4 引擎 × 3 视口验证（2026-12-10），见 [第三阶段_S3布局微调报告.md](第三阶段_S3布局微调报告.md)；S4 降级链与配置降级已实测通过（2026-12-10），见 [第三阶段_S4降级与配置降级验证报告.md](第三阶段_S4降级与配置降级验证报告.md)；方案外补充 `onTwinReady` 首帧注入已评审确认** |
| 上游依据 | [DESIGN-SPEC-V2.md](file:///e:/ICT/Medical/docs/digital-human/DESIGN-SPEC-V2.md) §2.2、§3.2、§6、§0.4；[场景环境适配说明_V1.0.md](file:///e:/ICT/Medical/docs/digital-human/场景环境适配说明_V1.0.md) §3、§7；[数字人设计与实施_V1.0.md](file:///e:/ICT/docs/数字人设计与实施_V1.0.md) |
| 前置阶段 | 二部曲 W4 已闭环（评审结论：通过 PASS，2026-12-10），见 [W4执行日志.md](file:///e:/ICT/Medical/docs/digital-human/W4执行日志.md) §5 |
| 范围说明 | 本阶段**只处理** `/guardian` 老人端 3D 接入；不新增后端、不动数据库、不重写渲染器 |

---

## 1. 阶段目标

把已在 `/guardian-twin-showcase` 验证生效的 3D 数字人（`elder-female.glb` + 场景配置层）接入老人端主入口 `/guardian`，让长者在用药确认、紧急呼救、语音问答三种核心流程中看到「会呼吸、会聆听、会应答」的 3D 数字伙伴，同时完整保留适老体验与 2D 兜底链路。

**验收口径（本阶段唯一目标）**：

1. `/guardian` 页面默认渲染 3D 数字人，且随真实业务状态（待机 / 聆听 / 思考 / 播报 / 呼救 / 离线）联动；
2. 3D 不可用时无感回退到既有 2D 形象 `GuardianAvatar`，页面不白屏、不阻塞任何操作；
3. 场景随 `scene-config.json` 的 `home`（家庭陪伴）模式生效，配置异常时降级到内置默认；
4. 全程满足适老化约束（字号 / 对比度 / 文字优先 / `prefers-reduced-motion`），不遮挡业务面板。

**不在本阶段范围**：后端接口与数据库变更、数字人外貌重制、展示页改造、并发工作区他方 WIP。

---

## 2. 现状与接入点分析（已核验代码）

| 项 | 当前实际 | 位置 |
| --- | --- | --- |
| 老人端数字形象 | **程序化 3D** `Avatar3D.vue`（非 GLB 数字人），WebGL 失败时 `emit('unsupported')` | [GuardianSpace.vue](file:///e:/ICT/Medical/ylysh-web/src/views/GuardianSpace.vue#L19) |
| 2D 兜底 | `GuardianAvatar.vue`，由 `avatar3dOk` 控制显隐 | [GuardianSpace.vue](file:///e:/ICT/Medical/ylysh-web/src/views/GuardianSpace.vue#L426-L431) |
| 降级开关 | `const avatar3dOk = ref(true)` | [GuardianSpace.vue](file:///e:/ICT/Medical/ylysh-web/src/views/GuardianSpace.vue#L123-L124) |
| 状态链 | `effectiveAvatarState`（speaking > listening > thinking > idle）→ `avatarState`（离线→idle；`sosArmed`→speaking） | [GuardianSpace.vue](file:///e:/ICT/Medical/ylysh-web/src/views/GuardianSpace.vue) 脚本段 |
| 舞台容器 | `.g-stage`（flex 列居中），含 `.is-alert` / `.is-offline` 视觉态 | [GuardianSpace.vue](file:///e:/ICT/Medical/ylysh-web/src/views/GuardianSpace.vue#L678-L693) |
| 可复用 3D 组件 | `GuardianTwinScene.vue`（封装 `useGuardianTwin`，含进度 / 降级 / 重试 / 状态注入） | [GuardianTwinScene.vue](file:///e:/ICT/Medical/ylysh-web/src/components/GuardianTwinScene.vue) |
| 可复用动画映射 | `AnimationController.STATE_CLIP`：idle→`Idle_Breathing`、listening→`Listen`、thinking→`Think`、speaking→`Speak`、alert/concerned/emergency→`Concerned`、reminding→`Nod`、confirmed→`Gentle_Smile` | [animationController.js](file:///e:/ICT/Medical/ylysh-web/src/three/guardianTwin/animationController.js#L14-L24) |
| 模型 | `elder-female.glb`（5,599,656 B，36 形态键 / 9 clip / 0 骨架），`DEFAULT_MODEL` 已指向 | [useGuardianTwin.js](file:///e:/ICT/Medical/ylysh-web/src/composables/useGuardianTwin.js#L26) |
| 场景配置 | `scene-config.json` 含 `home` / `showcase` 两模式，已随构建同步三处 | [sceneConfig.js](file:///e:/ICT/Medical/ylysh-web/src/three/guardianTwin/sceneConfig.js) |

**结论**：接入本质是「**用 `GuardianTwinScene` 替换 `Avatar3D`，把既有 `avatarState` 状态链接到 `setState()`**」，并补一层适老布局 / 降级衔接。核心 3D 模块（`guardianTwin/*`）已在展示页验证，本阶段不改动这些模块。

---

## 3. 实施步骤

### S1 接入点替换（`GuardianSpace.vue`）

1. 移除 `Avatar3D` 的 `defineAsyncComponent` 引入，改为引入 `GuardianTwinScene`：

   ```js
   import GuardianTwinScene from '../components/GuardianTwinScene.vue'
   ```

2. 在 `.g-stage` 内用 `GuardianTwinScene` 替换原 `Avatar3D` 分支，保留 `GuardianAvatar` 作为 `v-else` 兜底：

   ```vue
   <GuardianTwinScene
     v-if="avatar3dOk"
     ref="twinRef"
     class="g-stage-3d"
     scene="home"
     @unsupported="onTwinUnsupported"
   />
   <GuardianAvatar
     v-else
     :size="216"
     :status="sosArmed ? 'alert' : effectiveAvatarState"
     label="灵犀守护照护助手"
   />
   ```

3. 保留 `const avatar3dOk = ref(true)` 作为总开关，新增 `onTwinUnsupported` 处理函数（置 `false` 并记录原因）。

### S2 状态联动（把真实业务状态接到 3D）

1. 用 `ref` 持有组件实例：`const twinRef = ref(null)`。
2. 监听 `avatarState`，调用组件暴露的 `setState`：

   ```js
   watch(
     avatarState,
     (state) => {
       twinRef.value?.setState({ character: { state } })
     },
     { immediate: true }
   )
   ```

3. 口型由 `useGuardianTwin` 内部读取 `useLipSync` 的 `lipLevel` 驱动（`speaking` 时自动生效），无需页面额外传参。
4. 离线 / 呼救的视觉强调沿用既有 `.g-stage.is-offline` / `.is-alert` 样式（`:deep(canvas)` 对新画布同样生效），不新增动画。

### S3 场景模式与布局适配（适老优先）

> **执行完成（2026-12-10）**：间距令牌化（4px 基准，对齐 `--app-radius-*`）、断点体系 `1024/900/720/480/1600`、交互热区 ≥44px、`aspect-ratio:1/1` 舞台、孤字折行修复；Chrome / Edge / Firefox / WebKit 四引擎 × 三视口全部 PASS。详见 [第三阶段_S3布局微调报告.md](第三阶段_S3布局微调报告.md)。

1. 场景固定为 `home`（家庭陪伴），与 `scene-config.json` 的 `home` 模式一致；不暴露场景切换入口给老人。
2. 新增 `.g-stage-3d` 容器样式：限定舞台高度（建议 `min(340px, 46vw)`，宽屏可放大），宽度撑满 `.g-stage`；3D 容器只占舞台区域，**不得挤压或遮挡** `.g-bubble` 与 `.g-actions`。
3. 相机取景按 `home` 场景的 `camera` 段自动推算（`useGuardianTwin` 已按身高/包围盒计算距离），确保全身入画、双脚落地；若小尺寸下全身过小，可在 `scene-config.json` 的 `home.camera` 中调整 `targetYOffset` / `distanceHeight` 做半身特写，不改代码。
4. 适老偏好沿用页面既有本地键（`elder-font-step` / `elder-contrast` / `elder-voice`），3D 侧只遵循系统 `prefers-reduced-motion`（`useGuardianTwin` 已 detectReducedMotion 并在动画层停止 clip、保留口型）。

### S4 降级链与配置降级

> **执行完成（2026-12-10）**：A4 降级兜底、A5 配置降级全部实测通过（Chrome 全场景 + Firefox 抽测），并增补「刷新重试 3D」。详见 [第三阶段_S4降级与配置降级验证报告.md](第三阶段_S4降级与配置降级验证报告.md)。

1. 降级路径：WebGL 初始化失败 / 模型下载失败（含 3 次重试）/ 上下文丢失 → `GuardianTwinScene` `emit('unsupported')` → `onTwinUnsupported` → `avatar3dOk = false` → 渲染 `GuardianAvatar` 2D 形象。
2. 加载期间由 `GuardianTwinScene` 自带进度层（2D 头像 + 百分比 + 重试）占位，避免白屏；老人可在 `.g-tools` 使用既有「刷新」触发页面级重试（由 `twinRemountKey` 强制重建 3D，不整页刷新）。
3. 场景配置异常（非法 JSON / 缺字段）由 `sceneConfig.js` 独立降级到内置默认，不影响 3D 渲染与业务操作。

### S5 构建与产物同步

1. `npm run build`，确认 `scene-config.json` 与 `elder-female.glb` 进入 `dist/`，并由 `sync-dist.mjs` 同步到后端 `src/main/resources/static`。
2. 复核四处 `elder-female.glb` 字节一致（当前基线 5,599,656 B，SHA256 前 16 `53EC749EFCC33120`）。

### S6 浏览器实测与留痕

> **执行完成（2026-12-10）**：12 个状态节点 + 减少动效共 37 个场景，在 3 种设备环境（1440×900 / 820×1180 / 390×664）逐状态实测通过，A1–A8 全部通过。真机复核采用**本机设备仿真**（真实 Chrome 内核 + 机型描述符），物理真机未验证。详见 [第三阶段_S6浏览器实测与真机仿真复核报告.md](第三阶段_S6浏览器实测与真机仿真复核报告.md)。

1. 本地后端 `8080` + 前端 `5174`，演示账号登录 `/guardian`（elder4/5/6，密码 123456）。
2. 按 §5 验收标准逐项实测并记录证据（控制台日志、截图、网络面板字节数）。
3. 逐状态设计输出：每个状态节点出完整设计效果图，再按 §5 逐项复核适配、交互响应、切换流畅度与清晰度，问题同步修正。

---

## 4. 时间节点（以 W4 闭环日 2026-12-10 为 D0）

| 日 | 日期 | 任务 | 责任角色 | 交付物 |
| --- | --- | --- | --- | --- |
| D0 | 2026-12-11 | 方案确认：范围、接入点、适老约束 | 项目负责人 + 开发 | 方案评审记录 |
| D1 | 2026-12-12 | S1 接入点替换 + S2 状态联动 | 前端 3D 集成 | 改造后的 `GuardianSpace.vue` |
| D2 | 2026-12-13 | S3 场景 / 布局 / 适老适配 | 前端 3D 集成 + 设计 | 布局与取景调整记录 |
| D3 | 2026-12-14 | S4 降级链与配置降级验证（✅ 2026-12-10 完成） | 前端 3D 集成 | [降级实测记录](第三阶段_S4降级与配置降级验证报告.md) |
| D4 | 2026-12-15 | S5 构建与四处产物同步 | 开发 + 构建 | 构建产物 + 字节比对 |
| D5 | 2026-12-16 | S6 浏览器实测 + 验收 + 文档归档（✅ 2026-12-10 完成） | 评审组 + 开发 | [S6 复核报告](第三阶段_S6浏览器实测与真机仿真复核报告.md) + 逐状态效果图 |

> 若 D0 方案确认延迟，D1–D5 顺延；本阶段与二部曲 W4 无并行冲突（W4 已闭环）。

---

## 5. 验收标准

对照 W4 计划 §4.2 六维规则并补充适老专项，逐项给出可观测判定：

| # | 验收项 | 通过标准 | 证据形式 |
| --- | --- | --- | --- |
| A1 | 3D 加载 | `/guardian` 进入后 3D 数字人渲染成功；控制台可见 36 形态键 / 9 clip；模型字节数 5,599,656 B | 控制台日志 + 网络面板 |
| A2 | 场景生效 | `home` 家庭场景（背景 / 灯光 / 地面 / 道具）随 `scene-config.json` 渲染；临时改配置数值刷新后可见变化 | 浏览器实测截图 |
| A3 | 状态联动 | 聆听→`Listen`、思考→`Think`、播报→`Speak`（口型跟随 `lipLevel`）、待机→`Idle_Breathing`；呼救→`speaking` + 红色告警环；离线→`idle` + 降饱和 | 逐状态截图 |
| A4 | 降级兜底 | WebGL 不可用 / 模型加载失败 → 2D `GuardianAvatar`，页面不白屏，操作可用，有重试或刷新入口（**S4 实测通过**） | 断网 / 屏蔽 WebGL 实测 |
| A5 | 配置降级 | 非法 `scene-config.json` → 不白屏、控制台结构化告警、回落内置默认（**S4 实测通过**） | 非法配置实测 |
| A6 | 适老约束 | 不遮挡 `.g-bubble` / `.g-actions`；字号 / 对比度偏好生效；`prefers-reduced-motion` 下不晃头不眨眼（保留口型）；关键提醒有文字；颜色不作为唯一风险区分 | 偏好设置实测 |
| A7 | 一致性 | 四处 `elder-female.glb` 字节一致；`scene-config.json` 三处同步；文档声明与代码一致 | 字节比对 + 文档核对 |
| A8 | 构建 | `npm run build` 通过 | 构建日志 |

**判定口径**：以真实浏览器实测为准（happy-dom 无 WebGL）；**真机复核采用本机设备仿真**（真实 Chrome 内核 + 机型描述符），结论标注「设备仿真」，物理真机需发布前另行复核。

**准出判定**：A1–A8 全部通过；任一 Must 级（A1 / A3 / A4 / A6）不通过则本阶段不验收。**（S6 实测：A1–A8 全部通过，见 [S6 复核报告](第三阶段_S6浏览器实测与真机仿真复核报告.md) §9。）**

---

## 6. 依赖条件

| # | 依赖 | 确认方式 | 当前状态 |
| --- | --- | --- | --- |
| P1 | W4 已闭环、材料归档 | [W4执行日志.md](file:///e:/ICT/Medical/docs/digital-human/W4执行日志.md) §5 结论 PASS | 已满足 |
| P2 | `GuardianTwinScene.vue` / `useGuardianTwin.js` / `sceneConfig.js` 已就绪并经展示页验证 | G1 实测记录（适配说明 §7.1） | 已满足 |
| P3 | 四处 `elder-female.glb` 同步、`DEFAULT_MODEL` 指向生效模型 | 字节比对 | 已满足 |
| P4 | 不新增后端、不动数据库；复用既有 `/guardian` 接口与状态链 | 代码核对 | 已满足（约束） |
| P5 | 遵循 `DESIGN-SPEC-V2.md` §3.2 分层与 §0.4 落地修正（JS-only、不重写渲染器） | 分层对照 | 已满足（约束） |
| P6 | 适老 UI 规范（字号 / 对比度 / 文字优先 / 颜色非唯一） | 规范核对 | 已满足（约束） |
| P7 | 演示账号与本地服务可用（8080 / 5174，elder4/5/6，密码 123456） | 登录实测 | 已满足（S4 实测登录 elder4 通过） |

---

## 7. 风险评估与应对

| # | 风险 | 触发信号 | 影响 | 应对预案 |
| --- | --- | --- | --- | --- |
| R1 | 舞台尺寸与全身入画冲突 | 216px 方框内 3D 过小 / 脚被裁 | 视觉验收不通过 | 用 `.g-stage-3d` 限定高度并按需调整 `home.camera`；必要时改半身特写取景 |
| R2 | 弱网首屏 5.6MB 加载慢 | 进度条长时间停滞 | 老人误以为卡死 | 自带进度层 + 2D 占位 + 刷新重试；不阻塞操作按钮 |
| R3 | 状态映射错位 | 思考与播报状态无对应动作 | 联动验收不通过 | 对照 `STATE_CLIP` 逐状态核对；缺失语义用 `setExpression` 补 |
| R4 | 3D 遮挡适老面板 | 舞台扩张挤压文字 / 按钮 | 适老验收不通过 | 3D 仅占 `.g-stage`，高度设上限；实测核对 `.g-bubble` / `.g-actions` 完整可见 |
| R5 | `prefers-reduced-motion` 未生效 | 系统开启后仍晃头眨眼 | 适老合规问题 | 复用 `useGuardianTwin` 的 detectReducedMotion + `anim.setReduced`，实测验证 |
| R6 | WebGL 上下文丢失 | 移动端切后台后白屏 | 需手动刷新 | 复用既有 `webglcontextlost` → 降级链路 |
| R7 | 与并发工作区他方 WIP 冲突（`DESIGN-SPEC-V2.md` §0.4） | 他方同时改动 `GuardianSpace.vue` | 合并冲突 | 仅改本页与新增局部样式，不触碰 `guardianTwin/*` 核心模块与他方文件 |
| R8 | 演示账号 / 登录态限制 | 无法进入 `/guardian` | 实测受阻 | 使用演示账号并记录；必要时请后端协助 |
| R9 | 以本地数据冒充预发布验收 | 验收环境与声明不符 | 结论不可信 | 验收以实际运行环境为准，缺环境则如实标注「未验证」 |
| R10 | 场景配置被误改 | 线上效果与验收基线不符 | 一致性受损 | 改配置须走评审并重跑 A2；异常即删改回退内置默认 |

---

## 8. 交付物清单

| # | 交付物 | 路径 |
| --- | --- | --- |
| E1 | 本实施方案 | `Medical/docs/digital-human/第三阶段_guardian接入3D实施方案.md` |
| E2 | 接入后的老人端页面 | `ylysh-web/src/views/GuardianSpace.vue` |
| E3 | 验收实测记录 | 本方案 §5 证据（截图 / 日志）归档至 `docs/digital-human/` |
| E4 | 索引更新 | `场景环境适配说明_V1.0.md` §8 参考文件索引 |
| E5 | S4 降级与配置降级验证报告 | `docs/digital-human/第三阶段_S4降级与配置降级验证报告.md` |
| E6 | S6 浏览器实测与真机仿真复核报告 + 逐状态设计效果图 | `docs/digital-human/第三阶段_S6浏览器实测与真机仿真复核报告.md`、`docs/digital-human/screenshots/S6/`（37 张） |

---

## 9. 与既有文档的关系

- 本方案是 [场景环境适配说明_V1.0.md](file:///e:/ICT/Medical/docs/digital-human/场景环境适配说明_V1.0.md) §3.1 所记差异（`/guardian` 未接 3D）的正式 closing 动作；
- 验收口径沿用 [W4验收归档执行计划.md](file:///e:/ICT/Medical/docs/digital-human/W4验收归档执行计划.md) §4.2 六维规则并补充适老专项；
- 接入完成后，`DESIGN-SPEC-V2.md` §0.3 所述「`GuardianSpace.vue` 已接 3D 优先 + 2D 回退」将与实际代码一致。
