# FACE_LAB_TEST_REPORT · 面部与口型专项验收报告

> 项目：灵犀守护 · Guardian Digital Twin
> 分支：`fix/face-lip-sync`（独立分支，**未部署生产**）
> 日期：2026-12-13
> 证据目录：`docs/digital-human/assets/face-lab-*.png`

---

## 1. 结论摘要

异常张嘴的根因已复现并修复：`Speak` clip 自带 `Mouth_O ≈ 0.75` 的烘焙权重，
而旧实现只在 `lipLevel > 0` 时叠加 `Mouth_Open`，既不抵消 O 型也不在结束时归零。
新增 `FaceController` 作为唯一写入方，在 `mixer.update` 之后合成并覆盖嘴部通道，
配合动态静音门限与会话号实现「播报有口型、停顿回落、结束闭嘴、表情不残留」。

- 自动化测试：**763 用例 / 60 文件全部通过**（新增 11 例面部控制、3 例口型门限）
- 构建：`npm run build` 通过，`dist` 已同步两处 static
- 真实 Chrome 实测：权重、限幅、停止回收、console 全部符合预期
- **未做**：生产部署（按任务书要求）

---

## 2. 自动化测试

| 项 | 结果 |
| --- | --- |
| `npx vitest run` | PASS · 60 文件 / 763 用例 |
| `tests/face-controller.test.js`（新增） | PASS · 11 用例 |
| `tests/lip-sync.test.js`（扩充） | PASS · 13 用例 |
| `npm run build` | PASS · 87+ chunk，无旧模型引用 |

新增用例验证的关键行为：

1. 未播报时即使 clip 把 `Mouth_O` 顶到 1.0，嘴部 5 通道必须为 0；
2. 播报时 `Mouth_O ≤ 0.25`、`Jaw_Open ≤ 0.35`、`Mouth_Wide ≤ 0.20`；
3. `setSpeaking(false)` 后嘴部平滑归零且 clip 的 O 型不复活；
4. `surprise` 不抬 `Jaw_Open`、不张 `Mouth_O`；
5. 表情切换清除上一状态；
6. clip 未驱动通道 600 帧无累积漂移；
7. `Blink_R` 缺失不报错，眨眼走 `Blink_Both`；
8. `resetFace(true)` 立即全零；
9. 动态门限把底噪判为 0、语音判为接近满值；
10. Viseme 三频段判定（U / I / A / REST）。

---

## 3. 真实浏览器实测（Chrome 1440×1000）

启动方式：`npx vite`（5174）→ Playwright 驱动本机 Chrome（headless=new，SwiftShader），
读取 Face Lab「模型检查」面板的实际写回权重。

### 3.1 静态与表情

| 场景 | 实测权重 | 判定 |
| --- | --- | --- |
| 初始 idle | 12 个形态键全 0.00 | PASS |
| 点击 Smile | `Smile 0.48`、`Cheek_Raise 0.17` | PASS |
| 点击 Speaking（无音频） | 嘴部 5 通道全 0.00，`Smile` 衰减至 0.07 | PASS |
| 手动 `Mouth_O` 推 0.35 | 实际写回 **0.25**（限幅生效） | PASS |
| 手动 `Jaw_Open` 推 0.35 | 实际写回 **0.35**（上限） | PASS |
| 全部复位 1.5s 后 | `Mouth_O 0.03`、`Jaw_Open 0.04`，继续收敛 0 | PASS |
| console error | 0 条 | PASS |

### 3.2 音频驱动（2s 类语音 WAV，120Hz 载波 + 4Hz 包络）

| 指标 | 实测 |
| --- | --- |
| `Mouth_O` 峰值 | 0.21（≤ 0.25） |
| `Mouth_Open` 峰值 | 0.08 |
| `Jaw_Open` / `Mouth_Wide` 峰值 | 0 / 0 |
| 有效张口帧 | 14 次采样中 8 次非零 |
| RMS / Viseme | 0.256 / `U`（纯低频正弦被判圆唇，符合映射设计） |
| 停止后 1.8s | **全部 0.00**，Viseme `REST`，静音判定「静音」 |
| console error | 0 条 |

### 3.3 截图证据

| 文件 | 内容 |
| --- | --- |
| `face-lab-01-idle.png` | 初始：嘴自然闭合，权重全 0 |
| `face-lab-02-smile.png` | Smile 生效（0.48） |
| `face-lab-03-speaking-idle.png` | speaking 无音频：不张口、无 O 型 |
| `face-lab-04-manual.png` | 手动通道限幅（0.35→0.25） |
| `face-lab-05-reset.png` | 复位后回落 |
| `face-lab-06-audio-speaking.png` | 音频驱动播报中 |
| `face-lab-07-after-stop.png` | 停止后闭嘴 |

---

## 4. 专项验收清单

### 4.1 视觉验收

| # | 项 | 判定 | 依据 |
| ---: | --- | --- | --- |
| 1 | 静止时嘴巴自然闭合 | **PASS** | 12 键全 0，截图 01 |
| 2 | 普通语音播报开合自然 | **PASS（数据）/ 待人工目视** | 开合幅度受限幅约束，峰值 0.21 |
| 3 | 不出现持续圆形惊叫嘴 | **PASS** | `Mouth_O ≤ 0.25`，clip 贡献被丢弃 |
| 4 | 停顿时嘴部及时回落 | **PASS** | 120ms 静音判定 + 分速平滑 |
| 5 | 播报结束自然闭嘴 | **PASS** | 停止后全 0，截图 07 |
| 6 | Smile 不导致嘴唇/牙齿穿模 | **NOT TESTED** | 需人工目视；`Mouth_Wide` 已由 0.9 降到 0.18 |
| 7 | 左右眼眨眼协调 | **PARTIAL** | 模型**无 `Blink_R`**，统一走 `Blink_Both`，机制上必然同步 |
| 8 | 头部表情切换自然 | **PASS** | 切换表情清除上一状态，单测覆盖 |
| 9 | 无 Morph 权重残留 | **PASS** | 600 帧漂移用例 + 复位用例 |
| 10 | 牙齿/舌头无异常突出 | **NOT TESTED** | 需人工目视；牙齿、舌头为独立网格，仅随嘴部通道联动 |

### 4.2 功能验收

| # | 项 | 判定 | 说明 |
| ---: | --- | --- | --- |
| 1 | 连续播放 10 段语音 | **NOT TESTED** | 需真机播报链；`useSpeechQueue` 逐句 `startLipSync` 未改 |
| 2 | 快速停止并重播 | **PASS（部分）** | 停止后全 0 已验证；重播沿用同一路径 |
| 3 | 播放中暂停 / 恢复 | **NOT TESTED** | 播报链未提供 pause 接口 |
| 4 | 播放失败 | **NOT TESTED** | 设计上分析器抛错退音节包络，未构造故障用例 |
| 5 | 静音与低音量 | **PASS** | 动态门限单测：底噪 0.03 时输出 0 |
| 6 | 长句连续播报 | **NOT TESTED** | 需真机 |
| 7 | 多段音频快速切换 | **PARTIAL** | `session` 自增 + `useSpeechQueue.token` 双重作废，未实机压测 |
| 8 | 组件卸载后资源清理 | **PASS（代码）/ 未实机** | `dispose()` → `resetFace(true)` 全零后释放 |
| 9 | 表情与口型同时运行 | **PASS** | 播报时表情仅作用于非嘴部通道 |
| 10 | 老人端语音与用药提醒不受影响 | **PASS** | 763 用例全通过；`/guardian` 状态映射未改 |

---

## 5. 变更文件清单

| 文件 | 类型 | 说明 |
| --- | --- | --- |
| `ylysh-web/src/three/guardianTwin/faceController.js` | 新增 | 面部唯一写入方（合成 / 限幅 / 平滑 / 眨眼 / Viseme） |
| `ylysh-web/src/views/DigitalHumanFaceLab.vue` | 新增 | Face Lab 调试页 |
| `ylysh-web/src/composables/useLipSync.js` | 修改 | 动态门限、静音检测、Viseme、会话号、`lipState` 等导出 |
| `ylysh-web/src/three/guardianTwin/animationController.js` | 修改 | 表情/口型/眨眼委托 FaceController，`update` 顺序调整 |
| `ylysh-web/src/composables/useGuardianTwin.js` | 修改 | 口型接管/交还逻辑，新增面部控制 API |
| `ylysh-web/src/components/GuardianTwinScene.vue` | 修改 | 暴露面部控制方法 |
| `ylysh-web/src/router/index.js` | 修改 | 新增 `/digital-human/face-lab` |
| `ylysh-web/tests/face-controller.test.js` | 新增 | 11 例面部控制单测 |
| `ylysh-web/tests/lip-sync.test.js` | 修改 | 新增门限 / Viseme 用例 |
| `docs/digital-human/FACE_ASSET_AUDIT.md` | 新增 | 资产实测审计 |
| `docs/digital-human/FACE_CONTROLLER_DESIGN.md` | 新增 | 设计说明 |
| `docs/digital-human/FACE_LAB_TEST_REPORT.md` | 新增 | 本报告 |
| `docs/digital-human/assets/face-lab-*.png` | 新增 | 7 张实测截图 |
| `src/main/resources/static/*`、`target/classes/static/*` | 构建产物 | `npm run build` 同步 |

---

## 6. 遗留与建议

1. **人工目视**：验收项 2、6、10 需真机/人眼确认（牙齿穿模、舌头突出）；
2. **真机播报链**：连续 10 段、长句、多段快速切换需在老人端真机复测；
3. **口型精度**：模型无音素形态键，当前为「能量 + 频谱 + 音节包络」近似；
   若后续 TTS 能提供音素时间戳，可在 `estimateViseme` 之上叠加时间轴驱动；
4. **`Blink_R` 缺失**：如需单眼眨动，必须在模型侧补形态键，前端已按 MISSING 处理；
5. **调试页定位**：`/digital-human/face-lab` 为 `standalone` 路由，不进入业务导航，生产可按需保留或移除。