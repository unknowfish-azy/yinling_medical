# 变更摘要 · 数字人面部与语音口型专项修复

| 项 | 内容 |
| --- | --- |
| 变更编号 | FACE-FIX-2026-12-13 |
| 分支 | `fix/face-lip-sync`（已推送，跟踪 `github/fix/face-lip-sync`） |
| 提交 | `836c064` · `fix(digital-human): 修复语音播报嘴部异常张开与 O 型残留` |
| 基线 | `main@dfd1b3c` |
| PR 入口 | https://github.com/unknowfish-azy/yinling_medical/pull/new/fix/face-lip-sync |
| 规模 | 101 文件（源码/测试/文档 19，构建产物 82） |
| 状态 | 已推送待评审，**未合并 `main`、未部署生产** |

---

## 1. 问题背景

### 1.1 现象

老人端 `/guardian` 数字伙伴在语音播报时出现：

1. 嘴巴过度张开，呈明显「惊叫」状；
2. 嘴长期保持 O 型，不随语音节奏变化；
3. 语音停顿处嘴不回落；
4. 播报结束无法自然闭嘴；
5. 切换表情后残留上一个表情。

### 1.2 根因（GLB 二进制实测，非推测）

直接解析 `guardian-b.min.glb` 的 BIN chunk 得到动画 weights 通道原始值：

| clip | 形态键 | 均值 | 峰值 |
| --- | --- | ---: | ---: |
| `Speak` | `Mouth_O` | **0.753** | 1.000 |
| | `Mouth_Wide` | 0.375 | 1.000 |
| | `Jaw_Open` | 0.346 | 1.000 |
| | `Mouth_Open` | 0.231 | 0.450 |

即：**只要播放 `Speak` clip，`AnimationMixer` 每帧就把嘴写成大圆张口**。而旧实现：

```js
// useGuardianTwin.js（修改前）
if (state.character.state === 'speaking' && lipLevel.value > 0) {
  anim?.setMouthOpen(lipLevel.value)   // 只写 Mouth_Open
}
```

存在三重缺陷：

- 条件含 `> 0`：`lipLevel` 归零时**不写回 0**，嘴停在上一帧；
- 只写 `Mouth_Open`：无法抵消 clip 烘焙的 `Mouth_O / Jaw_Open / Mouth_Wide`；
- 无仲裁：`AnimationMixer`、`applyExpression()`、口型驱动三处直写同一批形态键，**写序决定结果**。

另：表情预设 `surprise` 含 `Mouth_O 0.8 + Jaw_Open 0.3`，`frown` 含 `Mouth_Close 0.5`，`smileTeeth` 的 `Mouth_Wide 0.9` 易致牙齿穿模。

---

## 2. 修改文件列表

### 2.1 新增（3 个源码/测试 + 3 份文档 + 7 张截图）

| 文件 | 作用 |
| --- | --- |
| `ylysh-web/src/three/guardianTwin/faceController.js` | 面部唯一写入方：合成、限幅、平滑、眨眼、Viseme、手动覆盖 |
| `ylysh-web/src/views/DigitalHumanFaceLab.vue` | Face Lab 调试页（`/digital-human/face-lab`） |
| `ylysh-web/tests/face-controller.test.js` | 11 例面部控制单测 |
| `docs/digital-human/FACE_ASSET_AUDIT.md` | 资产实测审计（12 形态键、10 clip、缺失能力） |
| `docs/digital-human/FACE_CONTROLLER_DESIGN.md` | 控制器设计（优先级、合成规则、限幅、平滑） |
| `docs/digital-human/FACE_LAB_TEST_REPORT.md` | 验收报告（PASS/FAIL/NOT TESTED 逐项） |
| `docs/digital-human/assets/face-lab-01…07-*.png` | 7 张真实 Chrome 实测截图 |

### 2.2 修改（6 个源码/测试）

| 文件 | 改动要点 |
| --- | --- |
| `ylysh-web/src/composables/useLipSync.js` | 动态静音门限、连续静音检测、三频段 Viseme、会话号；新增 `lipRms/lipSilent/lipViseme/lipSession/lipState/lipFloor` 与 `gateLevel/estimateViseme/rawRms` 导出 |
| `ylysh-web/src/three/guardianTwin/animationController.js` | 表情/口型/眨眼全部委托 `FaceController`；`update` 中 `face.update` 置于 `mixer.update` 之后；移除 `applyExpression`/`setMorph` 直写 |
| `ylysh-web/src/composables/useGuardianTwin.js` | 口型接管/交还（`lipDriven` 标志）、`setLipSync/clearLipSync/setBlink/setAutoBlink/getFaceController/getFaceState`；卸载时复位 |
| `ylysh-web/src/components/GuardianTwinScene.vue` | `defineExpose` 新增面部控制方法 |
| `ylysh-web/src/router/index.js` | 新增 `/digital-human/face-lab`（`standalone`） |
| `ylysh-web/tests/lip-sync.test.js` | 新增动态门限与 Viseme 用例（3 例） |

### 2.3 构建产物

`src/main/resources/static/**`（`index.html` 哈希更新、82 个 `assets/*` 重命名/新增，含新 chunk `DigitalHumanFaceLab-*.js`、`useLipSync-*.js`），由 `npm run build` 自动同步，**未手工编辑**。

---

## 3. 核心修复逻辑

### 3.1 单一写入方（消除写序竞争）

```
mixer.update(dt)        ← clip 每帧重写面部权重
      ↓
face.update(dt)         ← 唯一写入方：读基线 → 合成 → 限幅 → 平滑 → 写回
      ↓
morph.update(dt)        ← 手指/关节，键位不重叠
      ↓
rig.update(dt)          ← 骨骼
```

因为写入发生在 `mixer.update` **之后**，口型可以覆盖 `Speak` clip 烘焙的 O 型。

### 3.2 合成优先级与冲突规则

优先级：**自然闭合 > 语音口型 > 情绪表情 > 自然眨眼 > clip 辅助动势**（非简单覆盖）。

| 形态键组 | 规则 |
| --- | --- |
| 嘴部 5 通道 | 播报时 = `viseme权重 × 强度`（限幅）；**非播报时强制 0，丢弃 clip 贡献** |
| `Blink_Both` / `Blink_L` | `max(自主眨眼, clip)` |
| `Brow_*` | `表情 + clip × 0.7` |
| `Smile` / `Cheek_Raise` | `表情 + clip × 0.45`（避免 Gentle_Smile 叠成夸张笑） |

### 3.3 防累积漂移

clip 不含某通道时不会重写它，直接读取会读到自己上一帧写入值，形成正反馈。故：

```js
base = clamp01(influence - lastWritten[name])
```

### 3.4 限幅与平滑

| 通道 | 上限 | | 场景 | 时间常数 |
| --- | ---: | --- | --- | ---: |
| `Jaw_Open` | 0.35 | | 张嘴 | 45 ms |
| `Mouth_O` | 0.25 | | 闭嘴 | 130 ms |
| `Mouth_Wide` | 0.20 | | 表情 | 120 ms |
| `Mouth_Close` | 0.30 | | 眨眼 | 30 ms |
| `Mouth_Open` | 0.40 | | | |

均按 `1 - exp(-dt/τ)` 计算，帧率无关。

### 3.5 口型输入链路

- **动态静音门限** `max(0.012, 底噪×1.9)`：底噪下降即时、上升极缓，避免环境噪声顶开嘴；
- **静音判定**：连续 120 ms 低于门限才算停，字间换气不闭嘴；
- **分速平滑**：音频层张嘴 26 ms / 闭嘴 95 ms，面部层再平滑一次；
- **会话号** `session`：`start/stop` 自增，旧 `requestAnimationFrame` 回调下一帧自弃，防止旧音频覆盖新状态；与 `useSpeechQueue.token` 双重保障。

### 3.6 表情预设重定

| 名称 | 变更 |
| --- | --- |
| `surprise` | **删除 `Jaw_Open 0.3`**，`Mouth_O` 由 0.8 降至 0.18 |
| `frown` | **删除 `Mouth_Close 0.5`**（皱眉不动嘴） |
| `smileTeeth` | `Mouth_Wide` 0.9 → 0.18，`Smile` 1.0 → 0.72 |
| `smile` | `Smile` 1.0 → 0.55，`Cheek_Raise` 0.4 → 0.20 |
| `wink` | 仅用 `Blink_L`（模型无 `Blink_R`） |

### 3.7 生命周期收口

| 事件 | 处理 |
| --- | --- |
| 播放开始 | 底噪/静音计时清零，`speaking` 置真 |
| 播放结束 | `stopLipSync()` → `lipActive=false` → 主循环 `clearLipSync()` → 嘴平滑归零 |
| 用户打断 | `stopLipSync()` + 会话号自增 |
| 播放失败 | 分析器抛错退音节包络，仍有口型，不静默 |
| 组件卸载 | `dispose()` → `resetFace(true)` 立即归零后释放 |

---

## 4. 验证测试结果

### 4.1 自动化

| 项 | 结果 |
| --- | --- |
| `npx vitest run` | **PASS** · 60 文件 / 763 用例 |
| `tests/face-controller.test.js` | **PASS** · 11 例 |
| `tests/lip-sync.test.js` | **PASS** · 13 例 |
| `npm run build` | **PASS** · 产物已同步两处 static |

### 4.2 真实 Chrome 实测（1440×1000，Playwright 驱动本机 Chrome）

| 场景 | 实测 | 判定 |
| --- | --- | --- |
| 初始 idle | 12 个形态键全 0.00 | PASS |
| 点击 Smile | `Smile 0.48`、`Cheek_Raise 0.17` | PASS |
| speaking（无音频） | 嘴部 5 通道全 0.00 | PASS |
| 手动 `Mouth_O` 推 0.35 | 实际写回 **0.25**（限幅） | PASS |
| 手动 `Jaw_Open` 推 0.35 | 实际写回 **0.35**（上限） | PASS |
| 音频驱动（2s 类语音） | `Mouth_O` 峰值 0.21，14 次采样 8 次张口 | PASS |
| 停止后 1.8s | **全部 0.00**，Viseme `REST` | PASS |
| console error | 0 条 | PASS |

### 4.3 未覆盖项（如实标注）

`FACE_LAB_TEST_REPORT.md` §4 中标为 **NOT TESTED** 的 8 项：Smile 穿模目视、牙齿/舌头突出目视、连续 10 段播报、暂停恢复、播放失败构造、长句、多段快速切换压测、真机卸载。这些需人工目视或真机复测，未计入 PASS。

---

## 5. 影响范围说明

### 5.1 受影响模块

| 模块 | 影响 | 风险 |
| --- | --- | --- |
| `/guardian` 老人端 3D 形象 | 嘴部行为重写（本意） | 低，状态映射未改 |
| `/guardian-twin-showcase` 展示页 | 表情表现随预设重定变化 | 低，接口兼容 |
| 语音播报链（`useSpeech` / `useSpeechQueue`） | 仅消费 `lipActive/lipViseme` 等新增只读导出 | 低，接口未删改 |
| 2D 形象（`AgentAvatar` / `Avatar3D` / `RealTalkingHead`） | 继续使用 `lipLevel/lipWide/mouthShape` | **无变化**，纯函数签名与行为未改 |

### 5.2 接口兼容性

- `rmsToLevel`、`spectrumToWide`、`mouthShape`、`smoothLevel`、`syllablePlan`、`planLevelAt`、`planDuration`、`startLipSync`、`simulateLipSync`、`stopLipSync` **签名与语义保持不变**；
- `AnimationController.setExpression/setMouthOpen/setBlink` 保留，内部改走 `FaceController`；
- `EXPRESSION_MORPH` 仍可导入（转出 `EXPRESSIONS`），旧引用不破坏；
- 仅新增导出与新增路由，未删除任何公开 API。

### 5.3 不受影响

- 后端、数据库、Flyway 迁移：**零改动**；
- 路由守卫、鉴权、业务状态机：未触碰；
- `/digital-human/face-lab` 为 `standalone` 调试路由，不进业务导航，无权限要求，可随时移除。

### 5.4 回滚方式

```bash
# 方式一：放弃分支
git checkout main && git branch -D fix/face-lip-sync

# 方式二：若已合并，回退单次提交
git revert 836c064
```

构建产物由 `npm run build` 重新生成，回滚后需重跑一次构建同步。

---

## 6. 后续建议

1. 人工目视确认牙齿/舌头无异常（验收项 6、10）；
2. 真机复测连续 10 段播报与多段快速切换；
3. 若 TTS 后续可提供音素时间戳，可在 `estimateViseme` 之上叠加时间轴驱动以提升口型精度；
4. 如需单眼眨动，需模型侧补 `Blink_R` 形态键，前端已按 MISSING 处理。