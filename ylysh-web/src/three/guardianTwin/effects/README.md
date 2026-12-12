# guardianTwin/effects · 场景仿真效果层

配置驱动的 3D 效果层：把「配置里的效果类型」装配成有生命周期的实例，按设备档位裁剪，单效果失败只降级自身。

- 设计文档：[`docs/digital-human/虚拟仿真效果能力设计与优化方案_V1.0.md`](../../../../../docs/digital-human/虚拟仿真效果能力设计与优化方案_V1.0.md)
- 接入指南：[Web 端](../../../../../docs/digital-human/虚拟仿真效果-Web端接入指南_V1.0.md) / [团结引擎端](../../../../../docs/digital-human/虚拟仿真效果-团结引擎接入指南_V1.0.md)
- 约束：JS-only、不新增依赖、不重写渲染器；效果异常不影响场景渲染。

> **运行时接入状态（2026-12-12）**
> 效果层与 P1 六效果已完成，**运行时接入已实现**：`useGuardianTwin` 在 `boot()` 装载
> `scenes[mode].effects`、`tick()` 每帧驱动、`setScene()` 切换重载、`cleanupRuntime()` 释放；
> 未配置或总开关关闭时不创建运行时，行为与接入前一致。
> 尚存两项：数据源（`pushData` / `loadFrames`）未接业务数据、low 档真机帧率未实测。
> 方案与验收口径见
> [`运行时接入方案框架_V1.0.md`](../../../../../docs/digital-human/运行时接入方案框架_V1.0.md)，
> 详细待办计划见
> [`T7-T8-待办计划_V1.0.md`](../../../../../docs/digital-human/T7-T8-待办计划_V1.0.md)。

---

## 1. 模块职责

| 文件 | 层 | 职责 | 对外导出 |
| --- | --- | --- | --- |
| `config.js` | 配置层 | `scenes[mode].effects` 校验与归一化 | `EFFECT_STAGES`、`DEFAULT_EFFECTS_CONFIG`、`validateEffectsConfig`、`normalizeEffectsConfig` |
| `registry.js` | 装配层 | 登记 / 挂载 / 更新 / 释放，档位裁决、预算裁剪、失败隔离 | `EffectRegistry`、`EFFECT_STATES` |
| `scalarField.js` | 效果层 | 标量场色阶：色带、归一化、材质着色、图例、拾取 | `createScalarFieldEffect`、`COLOR_RAMPS`、`rampColor`、`normalizeValue`、`hexToRgb`、`rgbToHex`、`interpolateHex`、`clamp01` |
| `materialXray.js` | 效果层 | P1 技术示意材质：网格半透明 X 光替换与还原 | `createMaterialXrayEffect`、`MATERIAL_XRAY_TYPE` |
| `particle.js` | 效果层 | P1 粒子特效：`Points` 循环上升粒子，数量按档位夹紧 | `createParticleEffect`、`PARTICLE_TYPE`、`PARTICLE_TIER_COUNTS` |
| `annotation.js` | 效果层 | P1 HTML 标注层：世界坐标投影 + 点击拾取 | `createAnnotationEffect`、`ANNOTATION_TYPE` |
| `section.js` | 效果层 | P1 单平面剖切：渲染器局部裁剪与平面调整 | `createSectionEffect`、`SECTION_TYPE` |
| `timeline.js` | 效果层 | P1 统一时序回放抽象：时刻读写与键盘控制 | `createTimelineEffect`、`TIMELINE_TYPE` |
| `roam.js` | 效果层 | P1 键盘自由漫游：碰撞盒 / 可通行过滤 | `createRoamEffect`、`ROAM_TYPE` |
| `dataChannel.js` | 数据层 | 离线序列插值与实时推送，乱序丢弃、模式切换清空 | `DataChannel`、`interpolateFrames`、`readSample`、`DATA_MODES` |
| `runtime.js` | 运行时 | 串接五层，推进时钟、取数、派发、更新 | `EffectRuntime` |
| `defaults.js` | 装配层 | 内置效果登记（拆文件以避开循环依赖） | `installDefaultEffects` |
| `quality.js` | 运行时 | 设备档位判定与三档预算 | `DEVICE_TIERS`、`QUALITY_BUDGETS`、`detectDeviceTier`、`resolveTier`、`budgetOf`、`tierRank`、`collectEnv` |
| `index.js` | 入口 | 汇总导出 | 以上全部 |

测试（`ylysh-web/tests/`）：

| 文件 | 覆盖内容 |
| --- | --- |
| `guardian-twin-effects.test.js` | 档位、配置、注册表、色阶主流程 |
| `guardian-twin-effects-edge.test.js` | 边界与异常分支 |
| `guardian-twin-effects-data.test.js` | 数据通道与插值 |
| `guardian-twin-effects-runtime.test.js` | 运行时回放、倍速、定位、释放 |

---

## 2. 调用关系

```text
页面 / GuardianTwinScene.vue
        │  new EffectRuntime({ tier, env, context })
        ▼
   runtime.js ──────────────► registry.js（装配层）
        │                        │  register / mount / update / dispose
        │                        ▼
        │                   scalarField.js（效果层，实现 IEffect 约定）
        │
        ├── load(config) ──► registry.mountAll ──► config.js（校验 / 归一化）
        │
        ├── pushData / loadFrames ──► dataChannel.js（数据层）
        │                                   │
        └── update(dt) ◄────────────────────┘
                  │  取数 → registry.setData → registry.update
                  ▼
              材质 / 场景
```

要点：

- `runtime` 是唯一入口，页面不直接操作 `registry`；
- `registry` 不认识具体效果，只按 `type` 查工厂；
- 效果实例只依赖 `context`（scene / camera / renderer / root）与 `options`；
- 数据层与效果层解耦，同一效果既能吃离线序列也能吃实时流。

---

## 3. 快速接入

```js
import { EffectRuntime } from '@/three/guardianTwin/effects'

const runtime = new EffectRuntime({
  tier: 'auto',
  context: { scene, camera, renderer, root: scene }
})

// 配置层：传 scenes[mode].effects，缺省/null 表示不启用效果
runtime.load(sceneConfig?.scenes?.home?.effects)

// 数据层（二选一）
runtime.pushData({ value: 36.5 })                       // 实时
// runtime.loadFrames([{ t: 0, value: 20 }, { t: 10, value: 40 }])
// runtime.play()

// 每帧
runtime.update(dt)

// 卸载
runtime.dispose()
```

未配置 `effects` 时 `runtime.load(...)` 返回 `{ mounted: [], skipped: [], failed: [] }`，行为与改造前一致。

---

## 4. 可配置项

### 4.1 `effects` 节点（`public/digital-human/scene-config.json`）

| 字段 | 含义 | 取值 | 默认 |
| --- | --- | --- | --- |
| `enabled` | 效果层总开关 | `true` / `false` | `true` |
| `tier` | 设备档位 | `auto` / `low` / `medium` / `high` | `auto` |
| `items` | 效果列表 | 数组 | `[]` |
| `items[].type` | 效果类型（注册表键） | `scalar-field` / `material-xray` / `particle` / `annotation` / `section` / `timeline` / `roam` | 必填 |
| `items[].stage` | 效果域 | `geometry` / `material` / `environment` / `motion` / `data` / `render` / `interaction` / `ui` / `annotation` | `data` |
| `items[].enabled` | 单效果开关 | 布尔 | `true` |
| `items[].minTier` | 最低生效档位 | `low` / `medium` / `high` | `low` |
| `items[].options` | 效果私有参数 | 对象 | `{}` |

### 4.2 `scalar-field` 参数

| 参数 | 含义 | 取值 | 默认 |
| --- | --- | --- | --- |
| `ramp` | 色带名或颜色数组 | `thermal` / `stress` / `traffic` / `['#000','#fff']` | `thermal` |
| `min` | 数值下限 | 有限数 | `0` |
| `max` | 数值上限 | 有限数且 `> min` | `100` |
| `opacity` | 写入材质的透明度 | `0`~`1`；不传则不改 | 不修改 |
| `key` | 样本字段名 | 字符串 | `value` |
| `getValue` | 按网格取数值（代码注入） | `(mesh) => number \| null` | 无 |

### 4.3 运行时构造参数

| 参数 | 含义 | 取值 | 默认 |
| --- | --- | --- | --- |
| `tier` | 档位 | `auto` / `low` / `medium` / `high` | `auto` |
| `env` | 设备判定依据 | `{ hardwareConcurrency, deviceMemory, coarsePointer, reduceMotion }` | `{}`（自动采集） |
| `context` | 效果上下文 | `{ scene, camera, renderer, root }` | `{}` |
| `maxEffects` | 覆盖同屏效果数预算 | 正整数 | 按档位 |
| `dataMode` | 数据模式 | `realtime` / `offline` | `realtime` |
| `key` | 数据字段名 | 字符串 | `value` |

### 4.4 档位预算（`QUALITY_BUDGETS`）

| 预算 | low | medium | high |
| --- | --- | --- | --- |
| `pixelRatio` | 1 | 1.5 | 2 |
| `shadowMapSize` | 1024 | 2048 | 2048 |
| `fog` | `false` | `true` | `true` |
| `maxParticles` | 0 | 200 | 800 |
| `maxEffects` | 2 | 5 | 12 |
| `maxDrawCalls` | 40 | 90 | 180 |
| `targetFps` | 30 | 45 | 55 |

---

## 5. 自定义扩展

以新增「剖切」效果（`clip-plane`）为例，四步完成，**不需要改渲染器与主流程**。

### 5.1 编写效果工厂

```js
// effects/clipPlane.js
import { twinError } from '../twinLogger'

/**
 * 平面剖切：给 context.renderer 打开局部裁剪，并按配置设置裁剪平面。
 * 约定：create(context, options) 返回带 update / dispose 的对象。
 */
export function createClipPlaneEffect(context, options = {}) {
  const renderer = context?.renderer
  if (!renderer?.localClippingEnabled) {
    // 初始化失败时抛错，由注册表标记 failed 并跳过，不影响其他效果
    throw new Error('renderer 不支持局部裁剪')
  }
  renderer.localClippingEnabled = true
  const normal = options.normal || [0, 1, 0]
  const constant = Number.isFinite(options.constant) ? options.constant : 0
  const plane = { normal: { x: normal[0], y: normal[1], z: normal[2] }, constant }
  return {
    type: 'clip-plane',
    update() {},
    pick() { return null },
    dispose() { renderer.localClippingEnabled = false }
  }
}
```

### 5.2 登记到默认效果表

```js
// effects/defaults.js
import { createClipPlaneEffect } from './clipPlane'

export function installDefaultEffects(registry) {
  registry.register({ type: 'scalar-field', stage: 'data', minTier: 'low',
    create: (_ctx, options) => createScalarFieldEffect(options) })

  registry.register({ type: 'clip-plane', stage: 'interaction', minTier: 'medium',
    create: (ctx, options) => createClipPlaneEffect(ctx, options) })

  return registry
}
```

### 5.3 配置生效

```json
{
  "effects": {
    "enabled": true,
    "tier": "auto",
    "items": [
      { "type": "clip-plane", "stage": "interaction", "minTier": "medium",
        "options": { "normal": [0, 1, 0], "constant": 0.8 } }
    ]
  }
}
```

### 5.4 补测试

在 `tests/guardian-twin-effects-edge.test.js` 增加：正常创建、缺乏 `renderer` 时 `failed`、`dispose` 复位 `localClippingEnabled`。

**扩展约定**：效果实例可选实现 `update(dt)` / `setData(payload)` / `pick(object, point)` / `setTime(t)` / `getTime()` / `dispose()`；不要在效果内部读业务接口或写业务判断。

### 5.5 P1 效果参数

| 效果 | options | 说明 |
| --- | --- | --- |
| `material-xray` | `opacity` / `color` / `targets` | 缺省 targets 时遍历 `context.root` 全部网格 |
| `particle` | `count` / `range` / `size` / `color` / `speed` | count 按档位夹紧到 0 / 200 / 800 |
| `annotation` | `annotations`（或 `items`）/ `className` / `pickRadius` | 需 `context.camera` 与 `context.container` |
| `section` | `normal` / `constant` | 需 `context.renderer`，默认法线 `[0,-1,0]`、过原点 |
| `timeline` | `step` / `keyboard` | 需带 `getTime/setTime/play/pause` 的控制器（如 `EffectRuntime`） |
| `roam` | `speed` / `bounds` / `isWalkable` | 需 `context.camera`；有 `context.orbit` 时平移其 target |

---

## 6. 本地开发调试

```powershell
cd E:\ICT\Medical\ylysh-web

# 效果层全部单测
npx vitest run tests/guardian-twin-effects.test.js tests/guardian-twin-effects-edge.test.js tests/guardian-twin-effects-data.test.js tests/guardian-twin-effects-runtime.test.js

# 仅效果层覆盖率
npx vitest run tests/guardian-twin-effects*.test.js --coverage --coverage.include="src/three/guardianTwin/effects/**" --coverage.reporter=text

# 开发预览
npm run dev
```

当前覆盖率基线：语句 99.62%、分支 91.37%、函数 100%、行 99.62%。

调试手段：

| 手段 | 用法 |
| --- | --- |
| 日志 | 统一前缀 `[guardian-twin] effects：…`，正常与降级都可定位 |
| 状态快照 | `runtime.status()` 返回档位、时钟、数据通道、每个效果的状态与错误 |
| 埋点 | `twinLogger` 同时派发 `window` 事件 `twin-diag`，可接页面诊断面板 |
| 强制档位 | `new EffectRuntime({ tier: 'low' })` 复现低端设备行为 |
| 强制失败 | 配置一个不存在的 `type`，验证失败隔离与日志 |
| 数据注入 | 控制台直接 `window.__twinRuntime.pushData({ value: 40 })`（需页面挂载到 window） |

---

## 7. 设计约束清单

- 不新增 npm 依赖，不引入 TypeScript；
- 效果必须可降级：初始化 / 更新 / 释放任一环节异常只影响自身；
- 不改 `sceneConfig.js` / `environmentController.js` 的既有行为（`effects` 走前向兼容透传）；
- 数字人资产约束仍生效：P2 不导出形态键法线、通道索引未确认不发布、`publish.enabled=false`；
- 新增效果同步补 `defaults.js`、配置说明与本 README 的职责表。