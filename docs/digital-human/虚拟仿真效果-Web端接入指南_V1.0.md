# 虚拟仿真效果层 · Web 端接入指南 V1.0

| 项 | 内容 |
| --- | --- |
| 文档版本 | V1.0 |
| 编制日期 | 2026-12-11 |
| 适用范围 | `ylysh-web`（Vue 3.5 + Vite 6 + Three.js 0.187）中的 3D 场景接入 |
| 对应设计 | [`虚拟仿真效果能力设计与优化方案_V1.0.md`](./虚拟仿真效果能力设计与优化方案_V1.0.md) |
| 代码位置 | `ylysh-web/src/three/guardianTwin/effects/`（详见该目录 `README.md`） |
| 约束 | JS-only、不新增依赖、不重写渲染器、效果失败只降级自身 |

> **当前接入状态（2026-12-12）：运行时接入已实现。**
> 效果层、P1 六效果与 `useGuardianTwin` 的运行时接入（装载 / 每帧驱动 / 切换重载 / 释放）均已完成，
> `scene-config.json` 中的 `effects` 配置已可生效。
> 尚存：数据源（`pushData` / `loadFrames`）未接业务数据、low 档真机帧率未实测。
> 方案与验收口径见
> [`运行时接入方案框架_V1.0.md`](./运行时接入方案框架_V1.0.md)。

---

## 1. 环境依赖

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| Node.js | 18+（推荐 20+） | 与现有前端工程一致 |
| npm | 9+ | 使用 `npm ci` 安装锁定依赖 |
| 浏览器 | 支持 WebGL2 | 低端设备由档位预算自动降档 |
| three | 0.187.0（已有） | 不新增任何 3D 依赖 |
| Vitest | 3.2.4（已有） | 单测与覆盖率 |

> 效果层为纯 JS 模块，**不需要**新增 npm 包；`@vitest/coverage-v8` 已在 `package.json` 中。

---

## 2. 接入前检查

```powershell
cd E:\ICT\Medical\ylysh-web
node -v            # 应为 v18 以上
npm ci             # 首次接入或依赖变更后执行
npm run test -- tests/guardian-twin-effects.test.js   # 应全部通过
```

三份测试文件均通过即表示效果层可用：

```text
tests/guardian-twin-effects.test.js
tests/guardian-twin-effects-edge.test.js
tests/guardian-twin-effects-data.test.js
tests/guardian-twin-effects-runtime.test.js
```

---

## 3. 初始化流程

五层顺序固定：**配置 → 装配 → 效果 → 数据 → 运行时**。

```text
① 场景就绪（renderer / scene / camera / 模型根节点）
        ↓
② new EffectRuntime({ context })          // 装配层，自动登记内置效果
        ↓
③ runtime.load(sceneConfig.scenes[mode].effects)   // 配置层
        ↓
④ runtime.pushData({ value })             // 数据层（实时）
   或 runtime.loadFrames(frames); runtime.play()   // 数据层（离线）
        ↓
⑤ 每帧 runtime.update(dt)                 // 运行时
        ↓
⑥ 组件卸载 runtime.dispose()              // 逆序释放，避免显存泄漏
```

### 3.1 最小可运行 Vue 组件

```vue
<template>
  <div ref="host" class="twin-host"></div>
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount } from 'vue'
import * as THREE from 'three'
import { EffectRuntime } from '../../three/guardianTwin/effects'
import { loadSceneConfig } from '../../three/guardianTwin/sceneConfig'

const host = ref(null)
let renderer = null
let runtime = null
let rafId = 0
let last = 0

onMounted(async () => {
  renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true })
  renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2))
  renderer.setSize(host.value.clientWidth, host.value.clientHeight)
  host.value.appendChild(renderer.domElement)

  const camera = new THREE.PerspectiveCamera(45, 1, 0.1, 100)
  camera.position.set(0, 1.2, 4)

  // 场景由既有 EnvironmentController 构建，这里直接复用其 scene
  const scene = new THREE.Scene()
  scene.background = new THREE.Color('#f3ece2')

  // ② 装配层：context 里放效果可能用到的对象
  runtime = new EffectRuntime({
    tier: 'auto',
    context: { scene, camera, renderer, root: scene }
  })

  // ③ 配置层：读 public/digital-human/scene-config.json，缺失时降级内置默认
  const config = await loadSceneConfig()
  const mode = 'home'
  runtime.load(config?.scenes?.[mode]?.effects ?? null)

  // ④ 数据层：示例为实时注入，数值可由接口 / SSE 提供
  runtime.pushData({ value: 36.5 })

  // ⑤ 运行时
  const loop = (time) => {
    const dt = last ? (time - last) / 1000 : 0
    last = time
    runtime.update(dt)
    renderer.render(scene, camera)
    rafId = requestAnimationFrame(loop)
  }
  rafId = requestAnimationFrame(loop)
})

onBeforeUnmount(() => {
  cancelAnimationFrame(rafId)
  runtime?.dispose()
  renderer?.dispose()
  renderer?.domElement?.remove()
})
</script>

<style scoped>
.twin-host { width: 100%; height: 420px; }
</style>
```

### 3.2 接入既有场景的推荐位置

| 既有模块 | 接入点 | 说明 |
| --- | --- | --- |
| `environmentController.js` | 构建完 `scene` 后 | 把 `scene` 传给 `EffectRuntime.context` |
| `GuardianTwinScene.vue` | `mount()` 成功后 | 此时模型与相机已就绪 |
| 业务页面 | 数据变更回调 | 调 `runtime.pushData(...)` |
| 页面卸载 | `onBeforeUnmount` | 调 `runtime.dispose()` |

> 不要在 `EnvironmentController` 内部创建运行时：效果是场景之上的叠加层，应与业务页面同生命周期。

---

## 4. 关键配置项

配置写在 `ylysh-web/public/digital-human/scene-config.json` 的 `scenes.<mode>.effects`，由 `sceneConfig.normalizeSceneConfig` 原样透传。

### 4.1 `effects` 节点

| 字段 | 含义 | 取值 | 默认 |
| --- | --- | --- | --- |
| `enabled` | 效果层总开关 | `true` / `false` | `true` |
| `tier` | 设备档位 | `auto` / `low` / `medium` / `high` | `auto` |
| `items` | 效果列表 | 数组 | `[]` |
| `items[].type` | 效果类型（注册表键） | `scalar-field` / `material-xray` / `particle` / `annotation` / `section` / `timeline` / `roam` | 必填 |
| `items[].stage` | 效果所属域 | `geometry` / `material` / `environment` / `motion` / `data` / `render` / `interaction` / `ui` / `annotation` | `data` |
| `items[].enabled` | 单效果开关 | 布尔 | `true` |
| `items[].minTier` | 最低生效档位 | `low` / `medium` / `high` | `low` |
| `items[].options` | 效果私有参数 | 对象 | `{}` |

### 4.2 `scalar-field` 参数

| 参数 | 含义 | 取值 | 默认 |
| --- | --- | --- | --- |
| `ramp` | 色带名或颜色数组 | `thermal` / `stress` / `traffic` / `['#000','#fff']` | `thermal` |
| `min` | 数值下限（映射到色带起点） | 任意有限数 | `0` |
| `max` | 数值上限（映射到色带终点） | 任意有限数，需 `> min` | `100` |
| `opacity` | 写入材质的透明度 | `0`~`1`；不传则不修改 | 不修改 |
| `key` | 样本字段名 | 字符串 | `value` |
| `getValue` | 按网格取不同数值（代码注入，非配置） | `(mesh) => number` | 无 |

### 4.3 运行时构造参数

| 参数 | 含义 | 默认 |
| --- | --- | --- |
| `tier` | 档位，`auto` 走设备判定 | `auto` |
| `env` | 设备判定依据（可注入，便于测试） | `{}` |
| `context` | `scene` / `camera` / `renderer` / `root` | `{}` |
| `maxEffects` | 覆盖档位预算的同屏效果数 | 按档位 |
| `dataMode` | 数据模式 | `realtime` |
| `key` | 数据字段名 | `value` |

---

## 5. 完整配置示例

`ylysh-web/public/digital-human/scene-config.json`（可直接替换同名文件）：

```json
{
  "version": 1,
  "scenes": {
    "home": {
      "background": "#f3ece2",
      "fog": { "color": "#efe6da", "near": 4, "far": 12 },
      "effects": {
        "enabled": true,
        "tier": "auto",
        "items": [
          {
            "type": "scalar-field",
            "stage": "data",
            "enabled": true,
            "minTier": "low",
            "options": { "ramp": "thermal", "min": 18, "max": 32 }
          },
          {
            "type": "scalar-field",
            "stage": "material",
            "enabled": false,
            "minTier": "high",
            "options": { "ramp": "stress", "min": 0, "max": 100, "opacity": 0.85 }
          }
        ]
      }
    }
  }
}
```

> 同一 `type` 重复挂载时后者覆盖前者，因此多色阶场景请按网格区分（`getValue`）而不是配两条同类型效果。

---

## 6. 常见问题排查

| 现象 | 可能原因 | 排查与处理 |
| --- | --- | --- |
| 控制台无 `effects` 日志 | 配置未读到或被 `enabled=false` | 看 `[guardian-twin] effects` 日志；确认 `scene-config.json` 路径与 `version: 1` |
| 效果 `skipped` | `minTier` 高于当前档位，或超出预算 | `runtime.status()` 查看 `state`；调低 `minTier` 或显式 `tier` |
| 效果 `failed` | `create` 抛错或选项非法 | 日志带具体原因；先修 `options`，再看 `status().effects[].error` |
| 模型整体变色 | 配置了整批着色且 `getValue` 返回了值 | 改用 `getValue` 按网格取值，或缩小 `root` 范围 |
| 颜色不生效 | 材质无 `color`（如 ShaderMaterial） | 该效果只写入带 `color.set()` 的材质；改用顶点色方案 |
| 数值一直不变 | 实时样本时间戳未递增被丢弃 | `push` 时传入递增 `ts`，或省略 `ts` 走自增 |
| 内存持续上涨 | 未调用 `dispose` | 页面卸载时 `runtime.dispose()`；与 `renderer.dispose()` 成对出现 |
| 单测报 `window is not defined` | 测试环境未用 happy-dom | 文件首行加 `// @vitest-environment happy-dom` |
| 低端机卡顿 | 档位过高或效果过多 | 显式 `tier: 'low'`；单测验证 `maxEffects` 生效 |
| 透明物件穿插 | 示意材质未排序 | 设 `depthWrite=false` 并按 `renderOrder` 分层（P1 效果） |

---

## 7. 本地验证

```powershell
cd E:\ICT\Medical\ylysh-web

# 效果层单测
npx vitest run tests/guardian-twin-effects.test.js tests/guardian-twin-effects-edge.test.js tests/guardian-twin-effects-data.test.js tests/guardian-twin-effects-runtime.test.js

# 覆盖率（仅效果层）
npx vitest run tests/guardian-twin-effects*.test.js --coverage --coverage.include="src/three/guardianTwin/effects/**" --coverage.reporter=text

# 开发预览
npm run dev
```

覆盖率基线：语句 ≥ 99%、分支 ≥ 90%、函数 100%（当前实测 99.62% / 91.37% / 100%）。

浏览器内可在控制台执行：

```js
// 查看效果装载与运行状态（runtime 需挂到 window 上）
window.__twinRuntime?.status()
```