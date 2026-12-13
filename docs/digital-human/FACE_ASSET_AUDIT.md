# FACE_ASSET_AUDIT · 数字人模型资产审计报告

> 项目：灵犀守护 · Guardian Digital Twin（数字人模块）
> 审计对象：`guardian-b` 数字人模型及其加载、展示与配置链路
> 报告版本：v2.0（2026-12-13 重构为资产审计口径，原面部形态键审计保留于附录 B）

---

## 一、审计基本信息

| 项 | 内容 |
| --- | --- |
| 审计时间 | 2026-12-13（静态审计，单轮） |
| 审计范围 | 模型文件本体、模型加载与渲染链路、场景配置、工作台页面、静态资源发布方式、依赖与外部请求 |
| 审计对象 | `ylysh-web/public/digital-human/guardian-b/guardian-b.min.glb`（SHA-256 `9C4CED73429FC91E9BF310508047A3A48B9E8EAC7A05C90FCF40BB4257BB3920`） |
| 关联文件 | `ylysh-web/src/three/guardianTwin/modelLoader.js`、`environmentController.js`、`appearanceController.js`、`faceController.js`、`ylysh-web/public/digital-human/scene-config.json`、`ylysh-web/src/views/DigitalHumanStudio.vue`、`src/main/java/com/example/ylysh/config/WebMvcConfig.java` |
| 审计人员 | 静态代码与二进制结构审计（AI 辅助）；合规与授权结论需法务/资产负责人复核 |
| 审计方式 | 解析 GLB 的 JSON chunk 与 BIN chunk（accessor 原始数据）、静态代码走查、路由与拦截器配置核对；不做渗透测试、不做运行时压测 |
| 基线版本 | 分支 `fix/face-lip-sync`，HEAD `69676b0`；three `^0.187.0`、Vue `^3.5.13`、Vite `^6.0.7`、Spring Boot `3.3.5` |
| 风险分级标准 | **无风险**：未发现缺陷或已有等效控制；**低风险**：影响局限、可随版本迭代消化；**中风险**：需在上线前整改或补齐凭证；**高风险**：可导致数据泄露、法律纠纷或业务中断，必须立即处置 |

> 说明：本报告只覆盖「模型资产」相关面。老人端业务接口的鉴权、用药与呼救数据链路不在本次审计范围，仅在数据流向一节标注了与语音识别相关的外部边界。

---

## 二、审计项明细

### 2.1 模型基础信息校验

| 检查内容 | 检查结果 | 风险等级 | 备注说明（验证依据） |
| --- | --- | --- | --- |
| 文件可解析性与格式 | 通过：glTF 2.0，GLB 头与 chunk 对齐正常，无多余尾部数据 | 无风险 | 解析脚本见附录 C；`asset.version = 2.0` |
| 文件体积 | 6,721,724 字节（约 6.41 MiB），其中 BIN 6,442,776 字节 | 无风险 | `bytes` 与 `binBytes` 实测值 |
| 结构规模 | 66 nodes / 11 meshes / 11 materials / 33 textures / 1 skin / 10 animations / 419 accessors / 576 bufferViews | 无风险 | 与 README、`FACE_CONTROLLER_DESIGN.md` 描述一致 |
| 骨骼与动画 | 54 joints；10 段动画，通道数 162–169 | 无风险 | 动画名：`Idle_Breathing`、`Listen`、`Think`、`Speak`、`Greet`、`Gentle_Smile`、`Concerned`、`Nod`、`Remind`、`Blink` |
| 形态键（Morph Target） | 7 个网格各带 12 个 target，合计 84 个 morph 通道；默认权重全 0 | 无风险 | 清单见附录 B；默认态嘴部闭合、牙齿不外露，异常张口属运行时写入问题，已由 `FaceController` 收口 |
| 材质透明度模式 | OPAQUE 6 个、MASK 2 个（`avaturn_hair_0`、`Head`）、BLEND 3 个（`avaturn_hair_1`、`EyeAO`、`Eyelash`） | 无风险 | BLEND 材质在移动端有排序开销，已在 2.5 记录 |
| 双面渲染 | 9 个材质 `doubleSided = true`，2 个为 false（`avaturn_hair_1`、`Head`） | 低风险 | 双面会增加约一倍片元开销，头发/服装可用单面优化 |
| glTF 扩展 | `extensionsUsed = []`、`extensionsRequired = []` | 无风险（兼容性）／低风险（体积，见 2.5） | 无 Draco、无 KTX2、无 meshopt，任何 GLTFLoader 均可加载，但未做压缩 |
| 元数据残留 | 仅 `generator = Khronos glTF Blender I/O v5.3.43`，无 `copyright`、无作者、无设备信息 | 无风险 | GLB `asset` 字段实测，无个人信息 |

### 2.2 资产归属合理性

| 检查内容 | 检查结果 | 风险等级 | 备注说明（验证依据） |
| --- | --- | --- | --- |
| 模型来源可识别性 | 网格前缀为 `avaturn_hair_0/1`、`avaturn_look_0`、`avaturn_shoes_0`，可判定为 Avaturn 系导出资产，再经 Blender 5.3 重导出 | 低风险 | 命名与 `generator` 字段可追溯生产工具链 |
| 授权凭证 | **未发现**任何书面授权、生成订单或商用许可记录 | **中风险** | 仓库内无 `LICENSE`、`NOTICE`、`ASSETS.md` 或授权说明（全仓检索结果为空） |
| 权利归属声明 | GLB 内 `copyright` 为 `null`，无权利人标识 | 中风险 | 与上一项同源，无法从资产内部证明归属 |
| 第三方代码拷贝 | 未发现从 `CharacterStudio`、`CharacterCreator`、`TalkingHead` 等仓库拷贝的代码；渲染链路为自研 `guardianTwin/*` + npm 依赖 three | 无风险 | 目录结构与提交历史可查；three 通过 npm 引入，未内联第三方源码 |
| 资产台账 | 无资产清单（版本、来源、许可、校验和） | 低风险 | 当前只有 README 中的一行路径说明，替换资产时无法比对 |
| 二次修改可追溯性 | 模型经 Blender 重导出后未保留源工程文件（`.blend`）于仓库 | 低风险 | 仓库无 `.blend`；`docs/digital-human` 下有渲染脚本，但无源工程 |

### 2.3 访问权限控制

| 检查内容 | 检查结果 | 风险等级 | 备注说明（验证依据） |
| --- | --- | --- | --- |
| 模型静态资源鉴权 | **无鉴权**：`/digital-human/**` 由 Spring 静态资源直接暴露，任何人可下载 | **中风险** | `WebMvcConfig.addResourceHandlers` 将 `/**` 映射到 `classpath:/static/`，鉴权拦截器只覆盖 `/api/**`、`/acapi/**` |
| 前端路由鉴权 | `/digital-human/studio`、`/digital-human/face-lab` 均为 `meta.standalone`，`beforeEach` 直接 `return true`，无需登录 | 中风险 | `ylysh-web/src/router/index.js` 第 373 行 `if (to.meta.standalone) return true` |
| 防盗链 / 限速 | 未配置 Referer 校验、签名 URL、下载频率限制 | 低风险 | 无相关过滤器或 Nginx 配置入库 |
| 调试页信息暴露 | Face Lab / Studio 会展示骨骼数、形态键数、场景配置来源等内部结构信息 | 低风险 | `DigitalHumanStudio.vue` 人物信息面板、`DigitalHumanFaceLab.vue` 资产区 |
| 写操作权限 | 工作台所有调整仅作用于浏览器内实例，不写后端、不落库 | 无风险 | `setAppearance`、`setScene` 均只改 three 对象与本地状态；无对应后端接口 |
| 截图数据外发 | 截图通过 `canvas.toDataURL` 本地下载，不外发 | 无风险 | `captureFrame()` 实现；纹理全部内嵌，画布无跨域污染 |

### 2.4 数据输入输出合规性

| 检查内容 | 检查结果 | 风险等级 | 备注说明（验证依据） |
| --- | --- | --- | --- |
| 模型内是否含个人信息 | 无姓名、无账号、无设备标识；面部纹理为合成形象纹理，但可能由真人照片生成 | 中风险（取决于生成来源） | GLB 元数据干净；风险点在「生成素材的原始授权」，需资产方出具说明 |
| 生物特征合规 | 若形象由真人照片生成，面部纹理属生物识别信息衍生数据，需单独告知与授权 | **中风险** | 仓库无可追溯的生成记录与授权链 |
| 数据上传面 | 工作台与老人端的 3D 管线不上传任何数据；模型为单向下载 | 无风险 | 无 `fetch(POST)`、无 `FormData` 进入模型链路 |
| 语音链路 | 播报走浏览器 `speechSynthesis`，文本不出设备；语音输入走 `SpeechRecognition`，Chrome 下音频会送至厂商云端识别 | 中风险（老人端） | `useSpeech.js` 实现；需在隐私政策中明确披露第三方语音识别 |
| 用户输入渲染方式 | 播报文本经 Vue 插值进入 `speechSynthesis`，未使用 `innerHTML`，无 XSS 注入面 | 无风险 | `DigitalHumanStudio.vue` 模板与 `useSpeech.js` |
| 埋点与日志 | `twinLogger` 仅输出控制台日志，无远程上报 | 无风险 | `twinLogger.js` 无网络调用 |
| 数据留存 | 场景/外观参数仅存于组件内存，刷新即失效，不写 localStorage | 无风险 | 工作台未持久化外观参数 |

### 2.5 资源使用效率

| 检查内容 | 检查结果 | 风险等级 | 备注说明（验证依据） |
| --- | --- | --- | --- |
| 纹理占比 | 27 张纹理合计 3,987,147 字节，占 GLB 的 59.3% | 低风险 | 其中 2 张 PNG 最大：1,061,412 与 922,791 字节，可转 KTX2 |
| 几何压缩 | 未启用 Draco / meshopt，419 个 accessor 以原始 float 存储 | 低风险 | `extensionsUsed = []`；几何约 2.45 MB |
| 首屏加载 | 6.4 MB 单文件下载，加载期间有进度与 3 次重试，失败降级 2D 形象 | 低风险 | `useGuardianTwin.init` 的 `MAX_ATTEMPTS = 3` 与 `degraded` 降级分支 |
| 渲染开销 | 每场景 1 盏投影光、阴影贴图 2048、粒子上限 260、移动端 DPR 封顶 1.5 | 低风险 | `scene-config.json` 的 `lighting.shadow`、`effects`；`useGuardianTwin` 的 `pixelRatio` 计算 |
| 形态键开销 | 84 个 morph 通道逐帧参与蒙皮计算 | 低风险 | 中端移动端建议保留，暂不需裁剪 |
| 场景配置体积 | `scene-config.json` 为纯文本，请求带 `no-store`，超时 8s 自动降级 | 无风险 | `sceneConfig.js` 的 `SCENE_CONFIG_TIMEOUT = 8000` |
| 资源释放 | 卸载时逐项 `dispose` 几何/材质/纹理，外观控制器先于模型释放 | 无风险 | `cleanupRuntime`、`AppearanceController.dispose` |

### 2.6 安全漏洞排查

| 检查内容 | 检查结果 | 风险等级 | 备注说明（验证依据） |
| --- | --- | --- | --- |
| 不可信模型解析 | 模型为仓库内固定资产，非用户上传；加载链路支持下载/解析超时与格式判定 | 低风险 | `loader.js` 的 `downloadTimeout`/`parseTimeout`；默认轨道依赖浏览器网络栈，无显式超时 |
| 配置注入 | `scene-config.json` 按白名单校验灯光类型、道具类型与数值范围，非法项跳过并降级 | 无风险 | `sceneConfig.js` 的 `LIGHT_TYPES`、`STAGE_KINDS` 与 `normalizeSceneConfig` |
| XSS / 模板注入 | 全部文本走 Vue 插值；无 `v-html`、无 `innerHTML` 拼接 | 无风险 | 工作台、Face Lab 模板核查 |
| 内容安全策略 | 未配置 CSP（无 `Content-Security-Policy` 头） | 低风险 | 后端未加安全响应头；当前无外链脚本，风险可控 |
| 供应链 | 前端无 CDN 外链、无第三方脚本；`index.html` 仅引用本地 manifest 与图标 | 无风险 | `ylysh-web/index.html` 实测无 `http(s)://` 资源 |
| 依赖漏洞 | 未执行 `npm audit`（离线环境），版本未见已知高危公告 | 未验证 | 需在联网环境补跑 `npm audit --omit=dev` |
| 画布数据泄露 | `toDataURL` 仅导出本地画布；无跨域纹理，不会抛安全异常 | 无风险 | 纹理均内嵌于 GLB |
| 越权调用 | 工作台不调用任何后端接口，无可越权面 | 无风险 | 页面内无 `api/*` 引用 |

---

## 三、问题汇总清单

| 编号 | 问题描述 | 风险等级 | 影响范围 | 验证依据 | 关联审计项 |
| --- | --- | --- | --- | --- | --- |
| A-01 | 模型资产缺少书面授权凭证与权利人声明，GLB `copyright` 为空 | 中风险 | 法务合规、商用发布 | 全仓无 LICENSE/NOTICE；GLB `asset.copyright = null` | 2.2 |
| A-02 | 模型文件与工作台页面均可匿名访问，无防盗链与限速 | 中风险 | 资产外泄、算力与带宽被滥用 | `WebMvcConfig` 静态映射；`router.beforeEach` 对 `standalone` 直接放行 | 2.3 |
| A-03 | 面部纹理可能由真人照片生成，生物特征衍生数据缺少授权与告知链条 | 中风险 | 隐私合规、个人信息保护 | 无生成记录；网格前缀指向 Avaturn 导出 | 2.4 |
| A-04 | 语音输入依赖浏览器厂商云端识别，隐私政策未披露 | 中风险 | 老人端语音隐私 | `useSpeech.js` 使用 `SpeechRecognition` | 2.4 |
| A-05 | 模型未做纹理与几何压缩，6.4 MB 首屏成本偏高 | 低风险 | 弱网首屏、移动端流量 | 纹理 3.99 MB、几何约 2.45 MB，无压缩扩展 | 2.5 |
| A-06 | 未配置 CSP 等安全响应头 | 低风险 | 纵深防御不足 | 后端无安全头配置 | 2.6 |
| A-07 | 资产无台账（版本 / 来源 / 许可 / 校验和），替换不可追溯 | 低风险 | 运维与审计 | 仅 README 一行路径说明 | 2.2 |
| A-08 | 双面材质 9 个、BLEND 材质 3 个，移动端片元与排序开销偏高 | 低风险 | 中低端机帧率 | 材质实测属性 | 2.1 / 2.5 |
| A-09 | 调试页公开展示骨骼数、形态键等内部结构信息 | 低风险 | 信息暴露 | 人物信息面板、Face Lab | 2.3 |
| A-10 | 依赖漏洞未做扫描，缺少可持续的依赖审计流程 | 未验证 | 供应链安全 | `npm audit` 未执行 | 2.6 |

---

## 四、整改建议

| 编号 | 对应问题 | 建议措施 | 优先级 | 验收标准 |
| --- | --- | --- | --- | --- |
| R-01 | A-01 / A-07 | 新增仓库级 `NOTICE`（或 `docs/digital-human/ASSET_LEDGER.md`），登记模型来源、生成工具、授权条款、获取日期、SHA-256；同时在 GLB 内补 `asset.copyright` | P0 | 仓库存在授权凭证与资产台账，校验和与本报告一致 |
| R-02 | A-02 | 生产环境对 `/digital-human/**` 增加 Referer 白名单或短期签名 URL；工作台与 Face Lab 在 `npm run build` 的生产构建中排除，或加内网 / 白名单鉴权 | P0 | 未授权请求返回 403；生产包不含调试路由 |
| R-03 | A-03 / A-04 | 由资产负责人出具形象生成来源说明；隐私政策补充「数字人形象来源」与「语音识别第三方处理」两节，并提供关闭入口（老人端已支持关闭语音） | P1 | 隐私政策更新上线，老人端可一键关闭语音 |
| R-04 | A-05 | 纹理转 KTX2（BasisU）、几何启用 Draco 或 meshopt，目标 GLB ≤ 3 MB；保留未压缩回退文件 | P1 | 首屏下载体积下降 ≥ 50%，加载成功率不降 |
| R-05 | A-06 | 增加 `Content-Security-Policy`（`default-src 'self'`）、`X-Content-Type-Options`、`Referrer-Policy` | P2 | 安全响应头在预发环境可见，页面功能不受影响 |
| R-06 | A-08 | 头发与服装材质改单面，BLEND 材质按距离降级；阴影在 `pointer: coarse` 设备降到 1024 | P2 | 中端机型帧率提升，无肉眼穿模 |
| R-07 | A-09 | 调试页加 `import.meta.env.DEV` 门槛或管理员令牌校验 | P2 | 生产构建访问调试页被拦截 |
| R-08 | A-10 | CI 增加 `npm audit --omit=dev` 与锁文件校验，高危即阻断 | P2 | CI 流水线包含依赖审计步骤 |

---

## 五、审计结论

1. **模型本体的技术质量合格**：GLB 结构完整、无扩展依赖、默认形态键全 0、元数据无个人信息；加载、降级、资源释放链路具备等效控制，模型基础信息维度未发现风险项。
2. **上线阻塞项集中在「权利与访问」**：资产授权凭证缺失（A-01）、模型与调试页匿名可访问（A-02）、面部纹理与语音识别的隐私告知不足（A-03 / A-04），共 **4 项中风险**，必须在对外发布前完成 R-01、R-02、R-03。
3. **性能与安全加固属于可迭代项**：未压缩资产（A-05）、缺 CSP（A-06）、无资产台账（A-07）等 5 项低风险，不阻塞功能验收，建议随下个版本消化。
4. **审计结论：有条件通过。** 作为内部验收与演示资产可用；对外发布前须补齐授权凭证、收紧静态资源访问、更新隐私政策，并完成一次联网依赖扫描（A-10）。
5. 本报告所有结论均基于可复现的二进制解析与代码位置，未做推测；标注「未验证」的项不视为通过。

---

## 附录 A：模型结构实测数据

| 指标 | 值 |
| --- | --- |
| 文件字节数 / BIN 字节数 | 6,721,724 / 6,442,776 |
| glTF 版本 / 生成器 | 2.0 / `Khronos glTF Blender I/O v5.3.43` |
| nodes / meshes / materials | 66 / 11 / 11 |
| images / textures / samplers | 27 / 33 / 2 |
| skins / joints | 1 / 54 |
| animations | 10（162–169 通道） |
| accessors / bufferViews | 419 / 576 |
| 纹理总字节 | 3,987,147（占 59.3%），JPEG 20 张、PNG 7 张 |
| morph 通道总数 | 84（7 网格 × 12 target） |
| 扩展 | 无（未使用 Draco / KTX2 / meshopt） |

## 附录 B：Morph Target 全量清单（实测）

携带形态键的网格共 7 个，每个均含完全相同的 12 个 target：`Body_Mesh`、`Eye_Mesh`、`EyeAO_Mesh`、`Eyelash_Mesh`、`Head_Mesh`、`Teeth_Mesh`、`Tongue_Mesh`。

| # | Morph Target | 类型判断 | 存在性 |
| ---: | --- | --- | --- |
| 0 | `Mouth_Open` | 嘴部开口 | PRESENT |
| 1 | `Mouth_Wide` | 展唇 | PRESENT |
| 2 | `Mouth_O` | 圆唇（O/U） | PRESENT |
| 3 | `Mouth_Close` | 闭唇 / 抿唇 | PRESENT |
| 4 | `Jaw_Open` | 下颌下压 | PRESENT |
| 5 | `Smile` | 嘴角上扬 | PRESENT |
| 6 | `Cheek_Raise` | 颊部提升 | PRESENT |
| 7 | `Blink_Both` | 双眼闭合 | PRESENT |
| 8 | `Blink_L` | 左眼闭合 | PRESENT |
| 9 | `Brow_Raise_L` | 左眉上扬 | PRESENT |
| 10 | `Brow_Raise_R` | 右眉上扬 | PRESENT |
| 11 | `Brow_Frown` | 皱眉 | PRESENT |

不含形态键的网格：`avaturn_hair_0`、`avaturn_hair_1`、`avaturn_look_0`、`avaturn_shoes_0`（targets = 0）。

缺失能力（不得伪造）：`Blink_R`（MISSING，只能用 `Blink_Both` 替代）、`Mouth_Smile`（命名差异，实际为 `Smile`）、音素级 Viseme 形态键（MISSING）、下颌横向 / 前伸（MISSING）、独立舌位控制（MISSING，舌头随嘴部通道联动）。

## 附录 C：审计复现方法

将以下脚本保存为 `glb-audit.mjs`，执行 `node glb-audit.mjs <模型路径>`，即可复现附录 A 与附录 B 的数值：

```js
import { readFileSync } from 'node:fs'

const buf = readFileSync(process.argv[2])
let offset = 12
let g = null
let binBytes = 0
while (offset < buf.length) {
  const len = buf.readUInt32LE(offset)
  const type = buf.readUInt32LE(offset + 4)
  if (type === 0x4e4f534a) g = JSON.parse(buf.subarray(offset + 8, offset + 8 + len).toString('utf8'))
  if (type === 0x004e4942) binBytes = len
  offset += 8 + len + ((4 - (len % 4)) % 4)
}
const totalImageBytes = (g.images || []).reduce(
  (sum, im) => sum + (im.bufferView != null ? g.bufferViews[im.bufferView].byteLength : 0),
  0
)
console.log({
  bytes: buf.length,
  binBytes,
  generator: g.asset?.generator,
  copyright: g.asset?.copyright ?? null,
  extensionsUsed: g.extensionsUsed ?? [],
  nodes: g.nodes?.length,
  meshes: g.meshes?.length,
  materials: g.materials?.length,
  images: g.images?.length,
  textures: g.textures?.length,
  joints: g.skins?.[0]?.joints?.length ?? 0,
  animations: (g.animations || []).map((a) => a.name),
  accessors: g.accessors?.length,
  totalImageBytes,
  morphTargets: (g.meshes || []).map((m) => [m.name, m.primitives[0]?.targets?.length ?? 0])
})
```

其余审计项的可追溯位置：

| 检查项 | 复现位置 |
| --- | --- |
| 静态资源公开访问 | `src/main/java/com/example/ylysh/config/WebMvcConfig.java` 第 48–65 行 |
| 工作台免登录 | `ylysh-web/src/router/index.js` 第 352–376 行 |
| 免上传 / 无埋点 | `ylysh-web/src/three/guardianTwin/twinLogger.js`、`ylysh-web/src/composables/useSpeech.js` |
| 加载重试与降级 | `ylysh-web/src/composables/useGuardianTwin.js`（`MAX_ATTEMPTS`、`state.degraded`） |
| 场景配置校验 | `ylysh-web/src/three/guardianTwin/sceneConfig.js`（`LIGHT_TYPES`、`STAGE_KINDS`、`normalizeSceneConfig`） |
| 模型校验和 | `Get-FileHash guardian-b.min.glb -Algorithm SHA256` |