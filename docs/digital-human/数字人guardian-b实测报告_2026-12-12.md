# 数字人 guardian-b 模型切换实测报告

| 项 | 内容 |
| --- | --- |
| 报告版本 | V1.0 |
| 实测日期 | 2026-12-12 |
| 实测环境 | `http://47.110.73.0`（yinling-web / yinling-api / yinling-mysql，Docker） |
| 前端构建 | `index.html` SHA256 `dc855633fc73…`（dist → 两处 static 已同步；线上为全量替换部署） |
| 部署备份 | `/opt/yinling/web/releases/dist-20261212191559`（回滚直接改回该目录） |
| 被测模型 | `/digital-human/guardian-b/guardian-b.min.glb`（6,721,724 B ≈ 6.4MB） |
| 实测账号 | 老人端 `elder4` |
| 提交状态 | **未提交**（按要求，验证全部确认前禁止任何提交操作） |
| 关联文档 | [数字人开发进度与阶段计划_V1.1.md](数字人开发进度与阶段计划_V1.1.md)、[DESIGN-SPEC-V2.md](DESIGN-SPEC-V2.md)、[T7-T8-待办计划_V1.0.md](T7-T8-待办计划_V1.0.md) |

---

## 1. 模型引用统一（100% 指向 guardian-b）

### 1.1 改动清单

| 位置 | 改前 | 改后 |
| --- | --- | --- |
| [useGuardianTwin.js](../../ylysh-web/src/composables/useGuardianTwin.js) `DEFAULT_MODEL` | `/digital-human/elder-female.glb`（无骨架，3.0MB） | `/digital-human/guardian-b/guardian-b.min.glb` |
| [DigitalHumanPreview.vue](../../ylysh-web/src/views/DigitalHumanPreview.vue) `MODEL` | `/digital-human/elder-female.glb` | 同上 |
| [GuardianTwinShowcase.vue](../../ylysh-web/src/views/GuardianTwinShowcase.vue) | 试点期硬编码 `SHOWCASE_MODEL` | 移除硬编码，统一走 `DEFAULT_MODEL`（单一配置源） |
| `public/digital-human/guardian-b/` | 不存在 | 新增 `guardian-b.min.glb` + `guardian-manifest.json`（与模型同目录，供加载器读取骨架/动画清单） |

### 1.2 全量核查结果

- 源码内 `.glb` 引用仅剩 **1 处**：`/digital-human/guardian-b/guardian-b.min.glb`（`src/**/*.{js,vue}` 全量扫描）。
- `elder-female.glb` 在源码中 **0 处引用**；`public/digital-human/elder-female.glb` 与 `guardian-manifest.json` 仅作为回滚资产保留，无任何运行时引用。
- `GuardianAvatar.vue` 仍引用 `assets/digital-human/elder-female-3d.png`，这是 **2D 兜底静态图**（3D 不可用时使用），不是 3D 模型，按设计保留。
- 线上产物核验：服务端 `assets/` 共 87 个 JS chunk，**0 个**包含 `digital-human/elder-female.glb`；`GuardianTwinScene-*.js` 含 `leftArmDown` 站姿修正；`index.html` SHA256 与本地一致。
- 部署方式改为**全量替换**（旧版本目录整体移入 `releases/` 备份后解包新 dist），避免历史 hash chunk 残留导致的旧模型引用。

---

## 2. 科技感未来科技风场景

| 场景 | 项 | 改前 | 改后 |
| --- | --- | --- | --- |
| home（老人端） | 背景 | `#f3ece2` 暖米白 | `#070d1a` 深空蓝 |
| home | 地板 / 背板 | `#e8ddd0` / `#f6efe6` | `#10203a` / `#0a1526`（金属度 0.15） |
| home | 灯光 | 暖白平行光 + 暖色窗光 | 冷白主光 `#e6f7ff`（2.4）+ 青蓝窗光 `#5fd8ff`（14）+ 青蓝天光 |
| home | 环境反射 | 0.45 | 0.60（曝光 1.06） |
| showcase（验收页） | 背景 / 地板 | `#1d232a` / `#2b3138` | `#050a14` / `#0b1520`（金属度 0.35） |
| showcase | 灯光 | 暖白天光 | 冷白主光 + 青色轮廓光 `#5fd8ff`（1.9），曝光 1.14 |
| 效果 | 老人端效果 | 六效果全开 | 仅保留 `particle` 粒子氛围（X 光/剖切/标注/时间轴/漫游默认关闭） |

说明：老人端页面容器本身是深绿科技风渐变 + 网格底纹，3D 舞台改为深空蓝后与页面风格一致；`home` 改深色属于对 PRD「温暖客厅」的一处偏离，配置可一键回退，已在 §6 标注。

---

## 3. 肢体摆放修正（T-pose → 自然站姿）

### 3.1 根因（资产层证据）

解析 `guardian-b.min.glb` 的动画通道：

| 动画 | 上臂旋转相对静置姿态的最大偏差 | 结论 |
| --- | --- | --- |
| Idle_Breathing | 左 0 / 右 0 | 完全不驱动双臂 |
| Listen / Speak / Think / Nod / Blink / Remind | 左 0 / 右 0（Remind 右臂 0.308） | 基本不驱动双臂 |
| Greet | 左 0 / 右 0.384 | 仅右臂挥手 |

即：模型静置姿态为 T-pose（`LeftArm` 旋转 ≈ 单位四元数），且 10 条 clip 中 7 条不改上臂，因此运行时必然呈「张开双臂」，并非渲染或绑定失效。

### 3.2 修正方式（代码层，不动资产）

- [rigController.js](../../ylysh-web/src/three/guardianTwin/rigController.js) 新增语义姿态 `leftArmDown` / `rightArmDown`（上臂 local Z 轴，-1.15 / +1.15 rad ≈ 66°），并支持构造参数 `basePose` 作为**常驻基础姿态**。
- [useGuardianTwin.js](../../ylysh-web/src/composables/useGuardianTwin.js) 在装载 `guardian-b` 时传入 `{ leftArmDown: 1, rightArmDown: 1 }`；`RigController.update()` 每帧先回静止位再叠加 clip 与基础姿态，**不产生累积偏移**（已有单测覆盖）。
- 挥手类 clip（Greet/Remind）仍可动，表现为「从自然垂下位置起手」，不冲突。

单测：`tests/guardian-twin-rig.test.js` 新增「basePose 常驻姿态把 T-pose 双臂放下，且逐帧不累积」，11 例全通过。

---

## 4. 实测数据

### 4.1 输出效果

| 项 | 数据 | 判定 |
| --- | --- | --- |
| 模型加载 | `/guardian`：6.4MB / **730ms**；展示页：6.4MB / 1998ms | 符合（<3s 首屏可交互口径内） |
| 骨架就绪 | 54 bones / 23 joints / 11 skinned meshes / 21842 顶点 | 符合 |
| 动画与形态键 | 10 clips（Idle_Breathing/Listen/Think/Speak/Greet/Gentle_Smile/Concerned/Nod/Remind/Blink）、12 morphs | 符合 |
| 控制台 | **error = 0**；warn 仅剩 `THREE.Clock` 弃用（`PCFSoftShadowMap` 告警已通过改用 `PCFShadowMap` 消除） | 无致命错误 |
| 状态联动 | 进入页面注入 `idle → Idle_Breathing`；展示页点「聆听」注入 `listening → Listen` | 符合 |
| 肢体摆放 | 已实施双臂放下修正并通过单测；**像素级截图复核未完成**（见 §5） | 待视觉复核 |

### 4.2 接口与资源响应延迟

| 项 | 采样 | 结果 |
| --- | --- | --- |
| `/backend/actuator/health` | 5 次 | 200，0.005–0.008s |
| 模型静态资源（nginx 直出） | 3 次 | 200，6,721,724B，0.008–0.010s |
| `/backend/api/auth/me`（浏览器已登录会话） | 3 次 | 71ms / 76ms / 129ms（本轮采样时会话已过期返回 401，属鉴权短路路径） |
| 模型解析与建场景 | 1 次 | 730ms（含 6.4MB 下载 + 骨架/材质初始化） |

### 4.3 服务稳定性

| 项 | 数据 | 判定 |
| --- | --- | --- |
| 容器状态 | yinling-web Up 4 天、yinling-api Up 6 小时、yinling-mysql Up 7 天 (healthy) | 正常 |
| API 重启次数 | `RestartCount = 0`，`State = running` | 正常 |
| 前端 60 秒稳性（含 3D 渲染） | JS 堆 90.37MB → 91.03MB（**+0.66MB**），采样 14,323 帧，**error 0** | 无泄漏迹象 |
| 帧率 | rAF 平均 231–240 FPS（无 vsync 的自动化浏览器环境） | **不作为真机性能结论** |

### 4.4 核心交互回归

| 场景 | 结果 |
| --- | --- |
| 老人端登录 → `/guardian` | PASS：canvas 340×340 渲染，模型日志完整 |
| 紧急呼救（二次确认） | PASS：首次点击进入「再按一次，立即呼救」，6 秒未再按**自动复位且未发送**任何请求 |
| 用药确认 | **受限**：账号当前无待确认提醒，页面提示「现在没有待确认的用药提醒」，未触发 `thinking` 状态（属数据前置条件，非缺陷） |
| 语音问答（聆听/播报状态） | **受限**：需麦克风授权，自动化环境不可用；改用展示页按钮验证了 `listening → Listen` 注入链路 |
| 3D 不可用降级 | PASS（单测）：`unsupported` 后切换 2D 形象，页面不白屏 |

---

## 5. 未覆盖项与限制（须在提交前知悉）

1. **像素级视觉复核未完成**：本轮自动化浏览器的截图能力多次返回 `Screenshot is currently unavailable`，因此「双臂下垂后无穿模、双脚接地、深色科技风满铺」仅有代码 + 单测 + DOM 证据，缺最终截图。建议在前台浏览器打开 `http://47.110.73.0/guardian`（elder4）确认一次。
2. **FPS 非真机结论**：231–240 FPS 来自无 vsync 的自动化浏览器，真机（Redmi 12 / 荣耀 90 / 小米 14）帧率仍需按 T8 口径实测。
3. **用药确认链路**依赖「存在待确认的用药提醒」数据，本轮无数据可触发 `thinking`。
4. **阴影修正已落地**：three r187 移除 `PCFSoftShadowMap`，已改为 `PCFShadowMap`（保留 `scene-config` 的 `radius`/`mapSize` 控制柔和度），告警消除；脚底接地阴影由此恢复。

---

## 6. 结论与建议

- **可判定通过**：模型引用 100% 统一、带骨架模型线上加载正常、状态联动可用、服务与前端稳定性无异常、console error 0、单测与构建全部通过。
- **提交前建议补一项**：前台浏览器截图确认站姿与背景（自动化截图能力不稳定，本轮缺最终像素证据）。
- **回退方式**：前端整包回退用 `/opt/yinling/web/releases/dist-20261212191559`；模型回退把 `DEFAULT_MODEL` 改回 `elder-female.glb`；场景配色均为 `scene-config.json` 配置项，可单场景回退；`home` 深色科技风与 PRD「温暖客厅」存在偏离，如需适老暖色请告知。

---

## 7. 本轮验证汇总

| 验证项 | 结果 |
| --- | --- |
| 全量单测 | 59 文件 / 748 例通过（含新增 `basePose` 用例、老人端 3D 接入改造后的 70 例） |
| 生产构建 | `npm run build` 通过（清空 dist 全量重建，87 个 JS chunk，无旧模型引用），dist 同步两处 static |
| 部署 | 全量替换部署成功：`index` SHA256 `dc855633…` 与本地一致，旧版本已备份至 `releases/dist-20261212191559`；`/`、`scene-config.json`、`guardian-b.min.glb` 均 200 |
| 线上实测 | `/guardian` 3D 加载 730ms、0 error；呼救二次确认与 6 秒复位正常；60 秒稳定性堆增长 +0.66MB |
| 代码提交 | **未执行**（按要求冻结） |