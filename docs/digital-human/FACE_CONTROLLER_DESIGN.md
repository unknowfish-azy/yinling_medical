# FACE_CONTROLLER_DESIGN · 统一面部控制器设计

> 项目：灵犀守护 · Guardian Digital Twin
> 关联：[FACE_ASSET_AUDIT.md](file:///E:/ICT/Medical/docs/digital-human/FACE_ASSET_AUDIT.md)（资产实测）
> 代码：[faceController.js](file:///E:/ICT/Medical/ylysh-web/src/three/guardianTwin/faceController.js)
> 日期：2026-12-13

---

## 1. 问题与设计目标

`guardian-b` 的 `Speak` clip 每帧烘焙 `Mouth_O ≈ 0.75`、`Jaw_Open ≈ 0.35`、`Mouth_Wide ≈ 0.38`。
改造前有三个写入方（AnimationMixer、表情映射、口型驱动）各自直接写 `morphTargetInfluences`，
写序决定结果，于是出现「播报时嘴一直张成 O 型」「停顿不回落」「播完不闭嘴」「表情残留」。

目标：**面部形态键只有一个写入方**，且每帧在 `mixer.update` 之后统一合成，从而可以覆盖 clip 烘焙值。

---

## 2. 架构

```
AnimationMixer ──clip 权重──► influences（每帧被重写）
                                  │
AnimationController.update(dt)    │
  1. mixer.update(dt) ───────────┘
  2. face.update(dt)  ◄── 唯一写入方：合成 + 限幅 + 平滑 → 写回 influences
  3. morph.update(dt)（手指 / 关节，互不重叠）
  4. rig.update(dt)（骨骼）
```

调用方只发指令，不碰权重：

| 调用方 | 指令 |
| --- | --- |
| `useGuardianTwin.tick` | `anim.setLipSync(viseme, level, true)` / `anim.clearLipSync()` |
| `AnimationController.setState` | 离开 `speaking` 时 `face.setSpeaking(false)` |
| `useGuardianTwin.setExpression` | `anim.setExpression(name)` |
| Face Lab | `setViseme` / `setManualWeights` / `setBlink` / `setAutoBlink` |

---

## 3. 状态与优先级

FaceController 维护：当前口型（`viseme` + `visemeWeight`）、当前表情、眨眼权重、是否播报、
最终写入值 `weights[]`、上一帧写入值 `lastWritten[]`、可用形态键、手动覆盖 `manual`。

合成优先级（高 → 低）：

1. **模型安全 / 自然闭合**：非播报时嘴部通道强制 0；
2. **语音口型**：播报时嘴部通道由 viseme 独占；
3. **情绪表情**：只作用于 `Smile` / `Cheek_Raise` / 眉部，永不动下颌；
4. **自然眨眼**：独立控制眼部，与 clip 眨眼取较大值；
5. **辅助动势**：clip 的眉部 / 微笑贡献衰减后叠加。

### 3.1 冲突规则（非简单覆盖）

| 形态键组 | 合成规则 |
| --- | --- |
| 嘴部 5 通道 | 播报时 = `viseme权重 × 强度`（限幅）；非播报 = 0，**丢弃 clip 贡献** |
| `Blink_Both` / `Blink_L` | `max(自主眨眼, clip)` |
| `Brow_*` | `表情 + clip × 0.7`（保留 clip 细微动势，不叠加成夸张） |
| `Smile` / `Cheek_Raise` | `表情 + clip × 0.45`（Gentle_Smile 不叠成咧嘴） |

---

## 4. 关键技术点

### 4.1 消除读回自累积

读取 clip 基线时，`influence` 里可能已经是我们上一帧写入的值（clip 不含该通道时不会被重写）。
直接读取会形成正反馈，权重逐帧爬升。解决办法：

```
base = clamp01(influence - lastWritten[name])
```

只保留 clip 真正贡献的部分，因此 `Brow_Frown` 在 600 帧后仍稳定在表情设定值（已单测覆盖）。

### 4.2 限幅

| 通道 | 上限 |
| --- | ---: |
| `Jaw_Open` | 0.35 |
| `Mouth_O` | 0.25 |
| `Mouth_Wide` | 0.20 |
| `Mouth_Close` | 0.30 |
| `Mouth_Open` | 0.40 |

### 4.3 平滑

| 场景 | 时间常数 |
| --- | ---: |
| 张嘴 | 45 ms |
| 闭嘴 | 130 ms |
| 表情 | 120 ms |
| 眨眼 | 30 ms |

全部按 `1 - exp(-dt/τ)` 计算，帧率无关；`dt` 上限 0.1s，切后台回来不会跳变。

### 4.4 Viseme 映射

| Viseme | 权重（乘当前强度后限幅） |
| --- | --- |
| REST | 全 0 |
| MBP | `Mouth_Close 0.45` |
| A | `Mouth_Open 0.30`、`Jaw_Open 0.22`、`Mouth_Wide 0.12` |
| I | `Mouth_Open 0.12`、`Mouth_Wide 0.20` |
| U | `Mouth_O 0.22`、`Mouth_Open 0.08` |
| O | `Mouth_O 0.25`、`Mouth_Open 0.12`、`Jaw_Open 0.10` |
| FV | `Mouth_Close 0.25`、`Mouth_Open 0.06` |
| OTHER | `Mouth_Open 0.16` |

模型无音素形态键，以上为**可达近似**，不宣称音素级识别。

---

## 5. 口型输入链路

```
<audio> ──► AnalyserNode(512) ──► RMS ──► 动态门限 ──► gateLevel ──► 张嘴强度
                              └──► 三频段 ──► estimateViseme ──► Viseme
speechSynthesis ──► syllablePlan ──► 音节包络强度 + OTHER
```

- **动态静音门限**：`max(0.012, 底噪 × 1.9)`，底噪下降即时、上升极缓，避免环境噪声顶开嘴；
- **静音判定**：连续 120 ms 低于门限才算停，字间换气不闭嘴；
- **分速平滑**：张嘴 26 ms、闭嘴 95 ms（音频层），再经面部层二次平滑；
- **会话号**：`start/stop` 自增，旧 `requestAnimationFrame` 回调在下一帧自弃，防止旧音频覆盖新状态。

---

## 6. 表情预设（重定）

| 名称 | 权重 | 变更 |
| --- | --- | --- |
| neutral / resting | 空 | 自然闭嘴 |
| smile | `Smile 0.55`、`Cheek_Raise 0.20` | 原 1.0 / 0.4 过强 |
| smileTeeth | `Smile 0.72`、`Cheek_Raise 0.30`、`Mouth_Wide 0.18` | `Mouth_Wide` 由 0.9 降到 0.18，避免牙齿穿模 |
| wink | `Blink_L 0.9`、`Smile 0.35` | 模型无 `Blink_R`，只用左眼 |
| blink | `Blink_Both 1` | — |
| surprise | `Brow_Raise_L/R 0.55`、`Mouth_O 0.18` | **删除 `Jaw_Open 0.3`**，不再强制张口 |
| sadness | `Brow_Frown 0.55`、双侧眉抬 0.15 | — |
| frown | `Brow_Frown 0.6` | **删除 `Mouth_Close 0.5`**，皱眉不动嘴 |
| happy | `Smile 0.7`、`Cheek_Raise 0.25`、眉抬 0.18 | — |
| concerned | `Brow_Frown 0.45`、`Brow_Raise_L 0.10` | 不张嘴 |
| alert | 双侧眉抬 0.35 | 不默认张口 |

---

## 7. 生命周期

| 事件 | 处理 |
| --- | --- |
| 播放开始 | `startLipSync(media, text)`：会话号不变，底噪/静音计时清零，`speaking` 置真 |
| 音频数据到达 | 每帧读时域 + 频域，更新 RMS / Viseme / 静音 |
| 暂停 | 无独立接口；`stopLipSync()` 后 `lipActive=false`，`useGuardianTwin` 立刻 `clearLipSync()` |
| 播放结束 | `onended` → `stopLipSync()` → 主循环 `clearLipSync()` → 嘴部平滑归零 |
| 播放失败 | 分析器抛错 → 退到音节包络，仍有口型，不静默 |
| 用户停止 / 打断 | `stopLipSync()` + 会话号自增，旧回调自弃 |
| 组件卸载 | `AnimationController.dispose()` → `face.resetFace(true)` 立即归零后释放 |

`useSpeechQueue` 的 `token` 与 `useLipSync` 的 `session` 双重保证：新文本打断旧文本时，
旧音频的 `onended` 无法把新一段的状态抹掉。