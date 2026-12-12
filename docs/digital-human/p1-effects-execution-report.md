# 虚拟仿真效果能力设计与优化方案 · P1 执行报告

- 方案文档：[`虚拟仿真效果能力设计与优化方案_V1.0.md`](虚拟仿真效果能力设计与优化方案_V1.0.md)
- 执行范围：P1 全部 6 项效果落地；P2 团结引擎工程（digital-twin-3d）纳入改造
- 执行时间：2026-12-11
- 执行结论：**P1 全部完成并通过验证；P2 因前置条件不满足，以契约文档 + README 标注方式落盘，待工程就绪后对照落地**

---

## 1. 任务来源与范围

依据方案「P1 效果层落地」与「P2 团结引擎接入」两阶段要求执行，逐条对应方案变更点，不额外新增能力。

| 阶段 | 方案要求 | 本次执行 |
| --- | --- | --- |
| P1 | 六项效果（材质 X 光、粒子、标注、剖切、统一时序、自由漫游）接入既有五层架构 | 全部实现并登记 |
| P1 | 配置契约扩展（stage 合法集、minTier、options） | config.js / defaults.js / README 同步 |
| P1 | 运行时补齐时刻读写 | runtime.js 新增 getTime/setTime |
| P2 | 团结引擎工程高保真渲染与离线预计算改造 | digital-twin-3d 为占位工程，改为落盘接入契约 |

---

## 2. 修改文件范围

### 2.1 新增（P1 六效果）

`ylysh-web/src/three/guardianTwin/effects/`

| 文件 | 类型 | 导出 |
| --- | --- | --- |
| `materialXray.js` | 新增 | `createMaterialXrayEffect`、`MATERIAL_XRAY_TYPE` |
| `particle.js` | 新增 | `createParticleEffect`、`PARTICLE_TYPE`、`PARTICLE_TIER_COUNTS` |
| `annotation.js` | 新增 | `createAnnotationEffect`、`ANNOTATION_TYPE` |
| `section.js` | 新增 | `createSectionEffect`、`SECTION_TYPE` |
| `timeline.js` | 新增 | `createTimelineEffect`、`TIMELINE_TYPE` |
| `roam.js` | 新增 | `createRoamEffect`、`ROAM_TYPE` |

### 2.2 修改（契约性追加，未改动既有行为）

| 文件 | 变更 |
| --- | --- |
| `effects/config.js` | `EFFECT_STAGES` 扩展为 9 项（新增 `render` / `ui` / `annotation`） |
| `effects/defaults.js` | 导入六效果工厂并登记（roam 的 `minTier=medium`，其余 `low`） |
| `effects/registry.js` | 接口约定注释补充 `setTime(t)` / `getTime()` |
| `effects/runtime.js` | 新增 `getTime()`、`setTime(t)`（委托 `seek`） |
| `effects/index.js` | 追加六效果导出 |
| `effects/README.md` | §1 职责表、§4 取值、§5.5 参数表、扩展约定同步更新 |

### 2.3 测试

| 文件 | 变更 |
| --- | --- |
| `tests/guardian-twin-effects-p1.test.js` | 新增，20 个用例覆盖六效果与注册表集成 |
| `tests/guardian-twin-effects.test.js` | `拦住非法 stage / tier / minTier` 用例中 `stage:'ui'` → `'unknown-stage'`（`ui` 按方案 5.1 已变为合法值） |

### 2.4 P2（团结引擎侧）

| 文件 | 变更 |
| --- | --- |
| `digital-twin-3d/docs/p2-effects-contract.md` | 新增 P2 契约定稿（命名/options/数据口径/前置条件） |
| `digital-twin-3d/README.md` | 新增「P2 效果接入（团结引擎侧）」小节并指向契约 |

---

## 3. 逐项变更说明

### 3.1 material-xray（材质 X 光）
- 替换网格材质为半透明 X 光材质（`opacity` 默认 0.35 并夹紧到 [0,1]，`color` 默认 `#7fd4ff`）；
- `targets` 缺省时遍历 `context.root` 全部 Mesh；
- `dispose` 精确恢复原材质并释放克隆材质。

### 3.2 particle（粒子）
- `Points` 循环上升粒子，越顶回卷；
- 数量按档位夹紧：`PARTICLE_TIER_COUNTS = { low:0, medium:200, high:800 }`，即 `count = min(档位上限, 请求值)`；
- CanvasTexture 圆形贴图带 try/catch 降级；`dispose` 释放 geometry/material/map 并移出 holder。

### 3.3 annotation（HTML 标注）
- 依赖 `context.camera` + `context.container`，缺失即抛错（由注册表隔离为 failed）；
- 世界坐标投影定位，overlay `pointer-events:none`，label 内联样式；
- `pick` 按世界坐标邻近匹配（`pickRadius` 默认 0.15），返回 `{id,text,position}`。

### 3.4 section（单平面剖切）
- 依赖 `context.renderer`；构造时保存 `previousPlanes` / `previousLocalClippingEnabled`；
- 启用 `localClippingEnabled` 并设置 `clippingPlanes`；`setPlane` / `getPlane` 可调面；
- `dispose` 精确恢复 `previousPlanes ?? null`。

### 3.5 timeline（统一时序回放）
- 控制器取 `context.runtime || context.controller`，必须具备 `getTime/setTime`，否则抛错；
- 方法 `getTime/setTime/play/pause/toggle/stepSize()`，`stepSize` 缺省取 `status().channel.duration*0.05`（最小 0.1）；
- 键盘：Space 切换、ArrowLeft/Right 步进、Home/End；跳过输入框与 `defaultPrevented`。

### 3.6 roam（键盘自由漫游）
- 依赖 `context.camera`；`speed` 默认 0.6，`bounds` 支持 Box3 或 `{min,max}`；
- 存在 `context.orbit.target` 时平移 target，否则平移相机；
- `passable()` 双重过滤（`bounds.containsPoint` + `isWalkable() !== false`）；`reset()` 恢复初始位姿；`dispose` 移除 keydown/keyup。

### 3.7 运行时与配置契约
- `EffectRuntime` 新增 `getTime()` / `setTime(t)`，供 timeline 与外部 UI 读写时刻；
- `EFFECT_STAGES` 扩展至 9 项，配置校验与归一化同步生效；
- 六效果登记进 `installDefaultEffects`，未配置 `effects` 时行为与改造前一致。

---

## 4. 验证证据

### 4.1 单元测试

```
npx vitest run tests/guardian-twin-effects*.test.js
Test Files  5 passed (5)
     Tests  107 passed (107)
  Duration  2.21s
```

覆盖：档位/配置/注册表/色阶（既有）+ 边界/数据/运行时（既有）+ P1 六效果 20 例（新增）。

### 4.2 生产构建

```
npm run build
✓ built in 21.30s
[sync] dist -> src/main/resources/static 完成
[sync] dist -> target/classes/static 完成
EXIT=0
```

仅有既有 chunk 体积提示（`three.module` / `echarts` / `element-plus` > 500kB），非本次引入。

### 4.3 一致性检查
- 未配置 `effects` 时 `runtime.load(...)` 返回空挂载结果，行为与改造前一致（既有测试覆盖）；
- `publish.enabled` 保持 `false`；未导出形态键法线/切线；未改动 `sceneConfig.js` / `environmentController.js` / `modelLoader.js` / `useGuardianTwin` / `effectsDataBridge` 既有行为。

---

## 5. 异常与处置

| # | 异常 | 影响 | 处置 |
| --- | --- | --- | --- |
| 1 | `E:\ICT\digital-twin-3d` 仍为占位目录（仅 README + 握手脚本，无真实团结工程/GLB/渲染管线） | 无法真实执行 P2 引擎改造 | 暂停真实改造，落盘 `docs/p2-effects-contract.md`（命名、options、毫秒/毫米口径、前置条件），README 标注占位状态；待工程就绪后对照契约落地。未编造任何伪 Unity 资产 |
| 2 | 既有测试用例 `stage:'ui'` 随方案 5.1 变为合法值，原断言失败 | 契约演进而非回归 | 用例更新为 `'unknown-stage'` 并加注释说明依据方案 5.1 |
| 3 | 方案验收项「low 档帧率 ≥30fps」未做真机帧率实测 | 该项验收证据缺失 | 报告中如实标注为遗留项，待联调环境实测 |

---

## 6. 红线自查

- [x] 未新增前端依赖
- [x] `publish.enabled` 保持 `false`
- [x] 未导出形态键法线/切线
- [x] 未改动 `sceneConfig.js` / `environmentController.js` / `modelLoader.js` / `useGuardianTwin` / `effectsDataBridge` 既有行为
- [x] 新增均为追加式，未重写渲染器
- [x] 效果异常隔离：单效果失败仅降级自身，不影响场景渲染

---

## 7. 遗留与后续

1. **帧率实测**：方案验收中「low 档 ≥30fps」需在真机/联调环境实测补齐证据。
2. **P2 工程落地**：待 digital-twin-3d 真实团结工程与资产就位后，按 `docs/p2-effects-contract.md` 执行高保真渲染与离线预计算改造。
3. **配置示例**：已在 `scene-config.json` 的 `home` / `showcase` 两个场景补齐六效果示例（见 §3.8）。

---

## 3.8 配置示例（scene-config.json）

在 `public/digital-human/scene-config.json` 的 `scenes.home` 与 `scenes.showcase` 下各新增 `effects` 节点，六效果全部登记（roam 为 `minTier=medium`，其余 `low`）：

| 效果 | stage | options 示例 |
| --- | --- | --- |
| `material-xray` | `material` | `opacity` 0.35、`color` `#7fd4ff`（缺省 targets 即全网格） |
| `particle` | `motion` | `count`、`range{x,y,z}`、`size` 0.03、`color`、`speed` 1 |
| `annotation` | `annotation` | `annotations`（`{id, position, text}` 三条示例） |
| `section` | `render` | `normal` `[0,-1,0]`、`constant` 0.9 |
| `timeline` | `interaction` | `keyboard` true |
| `roam` | `interaction` | `speed` 0.6、`bounds{min,max}` |

- 已通过 `validateSceneConfig` 结构校验，`normalizeSceneConfig` 对未声明的 `effects` 键按扩展字段透传；
- 相关回归测试 66/66 通过，`npm run build` 成功并同步 `dist → src/main/resources/static`；
- **注意**：当前应用集成处（`useGuardianTwin`）尚未实例化 `EffectRuntime`，也未调用 `runtime.load(scene.effects)`，因此该节点暂为**声明式示例**，不改变现有渲染行为；真正启用需在集成处接入运行时。

---

## 8. 操作记录

| 时间 | 动作 | 结果 |
| --- | --- | --- |
| 2026-12-11 | M1 现状核验（effects 五层 + digital-twin-3d） | 完成 |
| 2026-12-11 | M2 P1 六效果实现 | 完成 |
| 2026-12-11 | M3 配置契约扩展与登记、README 更新 | 完成 |
| 2026-12-11 | M4 新增 P1 用例并全量回归 | 107/107 通过 |
| 2026-12-11 | M5 `npm run build` + 无配置行为一致性检查 | 构建成功 |
| 2026-12-11 | M6 P2 契约文档与 README 落盘 | 完成 |
| 2026-12-11 | M7 执行报告归档 | 完成 |
| 2026-12-11 | 追加：scene-config.json 六效果示例配置（home / showcase） | 校验通过、66/66 测试通过、构建成功 |
| 2026-12-12 | 运行时接入方案框架梳理（未实施代码） | 完成，见 [`运行时接入方案框架_V1.0.md`](运行时接入方案框架_V1.0.md) |
| 2026-12-12 | 运行时挂载逻辑实现（T1–T6）+ 挂载单测 | 8/8 通过；全量 748 例通过；构建成功 |

---

## 9. 阶段状态：运行时接入（2026-12-12）

**结论：挂载逻辑已实现（T1–T6）；数据接入与真机实测待办（T7–T8）。**

| 分类 | 项 | 状态 |
| --- | --- | --- |
| 已完成 | 效果层五层架构、P1 六效果、`getTime/setTime`、`scene-config.json` 示例配置 | ✅ |
| 已完成 | 运行时接入方案框架（归属 / 创建时机 / context 契约 / 每帧驱动 / 卸载 / 验收） | ✅ |
| 已完成 | `useGuardianTwin` 创建并持有 `EffectRuntime`（S1–S3） | ✅ |
| 已完成 | `boot()` 装载 `scenes[mode].effects` 配置（S4） | ✅ |
| 已完成 | `tick()` 注入 `fx.update(dt)`（S5） | ✅ |
| 已完成 | `setScene()` 切换时重载效果（S6） | ✅ |
| 已完成 | `cleanupRuntime()` 卸载运行时（S7） | ✅ |
| 已完成 | 挂载单测 8 例 + 全量回归 748 例 + 构建 | ✅ |
| 未实现 | 数据源接入（实时 `pushData` / 离线 `loadFrames`，S8） | ⛔ 当前无业务数据源 |
| 待实测 | low 档真机帧率 ≥30fps（T8） | ⛔ 需联调环境 |

### 9.1 实现要点（`src/composables/useGuardianTwin.js`）

- 新增 `let fx = null`，与 `renderer` / `env` / `anim` / `orbit` 同级；
- `effectsContext()` 组装 `{ scene, camera, renderer, root, container, orbit }`（`scene`/`root` 取渲染场景，
  `container` 取 `host.value`），满足 annotation / section / timeline / roam 的依赖契约；
- `mountEffects()`：先 `disposeEffects()` 再按 `state.scene` 装载；`env` / `renderer` / 相机未就绪时跳过；
  `config.enabled === false` 或未配置时不创建实例；创建后 `fx.registry.setContext({ runtime: fx })` 供 timeline 读写时刻；
  异常统一 `twinError('effects', ...)` 降级为「无效果」，不阻断渲染；
- `disposeEffects()`：`fx.dispose()` 后置空，异常只记录；
- `tick()`：`fx.update(dt)` 外层再兜一层异常；
- `setScene()`：切换后调用 `mountEffects()`，旧实例先卸载，避免材质 / 裁剪面 / DOM overlay 跨场景残留；
- `cleanupRuntime()`：起始处 `disposeEffects()`，先于 `env.dispose()` / `renderer.dispose()`；
- 返回值新增 `getEffectsStatus()` 供诊断。

### 9.2 验证证据

| 项 | 结果 |
| --- | --- |
| 挂载单测 `tests/guardian-twin-effects-mount.test.js` | 8/8 通过（无配置不挂载、六效果生效、档位跳过、总开关、切换无残留、destroy 释放、非法类型隔离、dispose 调用） |
| 全量单测 | 59 文件 / 748 例全部通过 |
| 生产构建 | `npm run build` 成功（55.9s），dist 已同步 `src/main/resources/static` 与 `target/classes/static` |

后续待办见 [`运行时接入方案框架_V1.0.md`](运行时接入方案框架_V1.0.md) §6，
详细执行计划（阶段拆解 / 校验规则 / 设备场景 / 异常判定 / 分工与验收）见
[`T7-T8-待办计划_V1.0.md`](T7-T8-待办计划_V1.0.md)。
