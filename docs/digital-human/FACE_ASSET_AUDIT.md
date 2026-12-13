# FACE_ASSET_AUDIT · 数字人面部资产审计

> 项目：灵犀守护 · Guardian Digital Twin
> 审计对象：`ylysh-web/public/digital-human/guardian-b/guardian-b.min.glb`
> 审计方式：直接解析 GLB 的 JSON chunk 与 BIN chunk（accessor 原始数据），非猜测
> 审计日期：2026-12-13

---

## 1. 模型基本信息

| 项 | 值 |
| --- | --- |
| 文件 | `guardian-b.min.glb` |
| 字节数 | 6,721,724 |
| glTF 版本 | 2.0 |
| 生成器 | `Khronos glTF Blender I/O v5.3.43` |
| nodes / meshes / materials / skins | 66 / 11 / 11 / 1 |
| animations | 10 |
| 默认 Morph 权重 | 全 0（three.js 加载时 `morphTargetInfluences` 初始化为 0） |

**默认状态结论：ASSET OK。** 模型加载后未施加任何影响时 12 个形态键全为 0，嘴部自然闭合、牙齿不外露、舌头不突出、下颌正常、双眼自然睁开。异常张口不是资产默认值造成的，而是运行时 clip 与写入冲突导致（见第 5 节）。

---

## 2. Morph Target 全量清单（实测）

携带形态键的网格共 7 个，每个均含**完全相同的 12 个 target**：

| # | Morph Target 名称 | 类型判断 | 存在性 |
| ---: | --- | --- | --- |
| 0 | `Mouth_Open` | 嘴部开口 | PRESENT |
| 1 | `Mouth_Wide` | 展唇 | PRESENT |
| 2 | `Mouth_O` | 圆唇（O/U） | PRESENT |
| 3 | `Mouth_Close` | 闭唇/抿唇 | PRESENT |
| 4 | `Jaw_Open` | 下颌下压 | PRESENT |
| 5 | `Smile` | 嘴角上扬 | PRESENT |
| 6 | `Cheek_Raise` | 颊部提升 | PRESENT |
| 7 | `Blink_Both` | 双眼闭合 | PRESENT |
| 8 | `Blink_L` | 左眼闭合 | PRESENT |
| 9 | `Brow_Raise_L` | 左眉上扬 | PRESENT |
| 10 | `Brow_Raise_R` | 右眉上扬 | PRESENT |
| 11 | `Brow_Frown` | 皱眉 | PRESENT |

### 2.1 携带形态键的网格

| mesh index | 名称 | targets | 备注 |
| ---: | --- | ---: | --- |
| 4 | `Body_Mesh` | 12 | 身体主体 |
| 5 | `Eye_Mesh` | 12 | 眼球 |
| 6 | `EyeAO_Mesh` | 12 | 眼周 |
| 7 | `Eyelash_Mesh` | 12 | 睫毛 |
| 8 | `Head_Mesh` | 12 | 头面 |
| 9 | `Teeth_Mesh` | 12 | **牙齿独立网格** |
| 10 | `Tongue_Mesh` | 12 | **舌头独立网格** |

### 2.2 不含形态键的网格

`avaturn_hair_0`、`avaturn_hair_1`、`avaturn_look_0`、`avaturn_shoes_0`（targets = 0）。

### 2.3 缺失能力（MISSING，不得伪造）

| 期望能力 | 结论 | 说明 |
| --- | --- | --- |
| `Blink_R` | **MISSING** | 只有 `Blink_L` 与 `Blink_Both`；右眼单独闭合不可用，需用 `Blink_Both` 替代 |
| `Mouth_Smile` | **MISSING**（命名差异） | 实际键名为 `Smile` |
| 口型音素级形态键（`Viseme_AA`、`Viseme_PP` 等） | **MISSING** | 模型无音素形态键，只能由 5 个嘴部通道组合表达 |
| 下颌横向 / 前伸（`Jaw_Thrust`） | **MISSING** | 仅支持 `Jaw_Open` |
| 舌位控制 | **MISSING** | `Tongue_Mesh` 存在但无独立形态键，舌头随嘴部通道联动 |

> 适配映射：`Mouth_Smile → Smile`；`Blink_R → Blink_Both`。代码中不出现不存在的键名。

---

## 3. 动画 clip 清单

| # | clip | channels | 时长 | 是否烘焙面部 weights |
| ---: | --- | ---: | ---: | --- |
| 0 | `Idle_Breathing` | 162（54×TRS） | — | 否 |
| 1 | `Listen` | 169 | 3.792s | 是（7 条） |
| 2 | `Think` | 169 | 5.042s | 是 |
| 3 | `Speak` | 169 | 3.792s | 是 |
| 4 | `Greet` | 169 | 2.542s | 是 |
| 5 | `Gentle_Smile` | 169 | 5.042s | 是 |
| 6 | `Concerned` | 169 | 3.792s | 是 |
| 7 | `Nod` | 169 | 1.917s | 是 |
| 8 | `Remind` | 169 | 3.792s | 是 |
| 9 | `Blink` | 169 | 0.667s | 是 |

`channels = 54×3 + 7`：7 条正是 7 个形态键网格的 `weights` 通道。**这意味着除 `Idle_Breathing` 外每个 clip 每帧都会覆盖全部 12 个形态键。**

---

## 4. 各 clip 烘焙的面部权重（实测均值 / 峰值）

| clip | 涉及形态键 | 均值 | 峰值 |
| --- | --- | ---: | ---: |
| **`Speak`** | `Mouth_O` | **0.753** | **1.000** |
| | `Mouth_Wide` | 0.375 | 1.000 |
| | `Jaw_Open` | 0.346 | 1.000 |
| | `Mouth_Open` | 0.231 | 0.450 |
| | `Mouth_Close` | 0.159 | 0.250 |
| `Think` | `Mouth_Close` | 0.106 | 0.140 |
| | `Brow_Frown` | 0.392 | 1.000 |
| `Listen` | `Brow_Raise_L/R` | 0.126 | 0.160 |
| `Greet` | `Smile` | 0.304 | 0.420 |
| | `Cheek_Raise` | 0.315 | 1.000 |
| `Gentle_Smile` | `Smile` | 0.330 | 0.580 |
| | `Cheek_Raise` | 0.430 | 1.000 |
| `Concerned` | `Mouth_Close` | 0.146 | 0.200 |
| | `Brow_Frown` | 0.308 | 0.450 |
| `Nod` | `Smile` | 0.097 | 0.120 |
| `Remind` | `Mouth_Open` | 0.111 | 0.150 |
| | `Brow_Raise_L/R` | 0.157 | 0.220 |
| `Blink` | `Blink_Both` | 0.507 | 1.000 |
| | `Blink_L` | 0.609 | 1.000 |

---

## 5. 根因分析（问题复现依据）

### 5.1 主因：`Speak` clip 自带持续 O 型张口

`Speak` clip 的 `Mouth_O` 均值 **0.753**、`Jaw_Open` 均值 0.346、`Mouth_Wide` 均值 0.375。只要 `setState('speaking')` 播放 `Speak`，`AnimationMixer` 每帧就把嘴写成大圆张口状态。这与「播报时嘴巴过度张开 / 长期保持 O 型」的现象完全一致。

### 5.2 次因：运行时只叠加、不归零

`useGuardianTwin.js` 原实现：

```js
if (state.character.state === 'speaking' && lipLevel.value > 0) {
  anim?.setMouthOpen(lipLevel.value)
}
```

- 条件含 `> 0`，`lipLevel` 回落到 0（停顿、播报结束）时**不会**写回 0；
- 只写 `Mouth_Open`，不处理 `Mouth_O` / `Jaw_Open` / `Mouth_Wide`，无法抵消 clip 的 O 型；
- `setMouthOpen` 直接赋值，无平滑，且与 mixer 的写入在同一帧内互相覆盖（写入顺序决定结果）。

### 5.3 三因：多写入方无统一仲裁

| 写入方 | 写入方式 | 涉及键 |
| --- | --- | --- |
| `AnimationMixer`（clip weights） | 每帧覆盖 | 除 idle 外全部 12 个 |
| `AnimationController.setMorph` | 直接赋值 | `Mouth_Open`、`Blink_Both`、表情键 |
| `applyExpression()` | 直接赋值 + 归零 | 表情键 + `Mouth_Open` |
| `useGuardianTwin.tick` | 直接赋值 | `Mouth_Open` |

`applyExpression` 还存在「遍历全部表情组合归零」的实现，导致 `surprise` 的 `Mouth_O/Jaw_Open` 与口型互相覆盖，且切换表情后残留上一状态。

### 5.4 四因：表情预设包含强制张口

原 `EXPRESSION_MORPH.surprise = { Mouth_O: 0.8, Jaw_Open: 0.3 }`、`frown = { Mouth_Close: 0.5 }`，直接抬嘴；`smileTeeth` 的 `Mouth_Wide: 0.9` 易造成牙齿穿模。

---

## 6. 审计结论与整改方向

| 结论 | 内容 |
| --- | --- |
| 资产可用 | 12 个形态键齐全，5 个嘴部通道足以构造 REST/MBP/A/I/U/O/FV/OTHER 口型 |
| 缺 `Blink_R` | 用 `Blink_Both` 替代，禁止引用 `Blink_R` |
| 缺音素形态键 | 口型只能由真实音频能量 + 频谱 + 音节包络组合估算，**不得宣称音素级识别** |
| 必须仲裁 | 需新增唯一写入入口 `FaceController`，在 `mixer.update` 之后统一合成并写入 |
| 必须隔离 | 播报期间必须覆盖 clip 烘焙的 `Mouth_O/Jaw_Open/Mouth_Wide`，否则 O 型无法消除 |
| 必须限幅 | 嘴部通道按任务书区间限幅（Jaw ≤0.35、Mouth_O ≤0.25、Mouth_Wide ≤0.20、Mouth_Close ≤0.30） |

整改设计与验收见 [`FACE_CONTROLLER_DESIGN.md`](file:///E:/ICT/Medical/docs/digital-human/FACE_CONTROLLER_DESIGN.md)。