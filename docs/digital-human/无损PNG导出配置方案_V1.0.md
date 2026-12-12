# 无损 PNG 导出配置方案 V1.0

| 项目 | 内容 |
| --- | --- |
| 文档版本 | V1.0（2026-12-11） |
| 适用对象 | 方案 B（avaturn）GLB 资产、4K 形象贴图、`digital-human/out/**` 下全部 PNG 产物 |
| 关联代码 | `digital-human/tools/png_lossless.py`（校验/压缩/GLB 重打包）、`dhb_common.export_glb()`（Blender 导出参数） |
| 关联流程 | P1 `41_bind_avaturn.py` → P2 `42_anim_avaturn.py` → 发布到 `ylysh-web/public/digital-human/solution-b/` |
| 责任人 | R1（3D 资产工程师）执行，R2（前端渲染）验收运行时无贴图告警 |

---

## 1. 结论先行：四个硬参数

| 参数 | 取值 | 说明 |
| --- | --- | --- |
| 压缩级别 | **zlib level 9**（Blender 的 Compression 写 **100**） | 无损；只影响编码耗时，不改变任何像素 |
| 过滤算法 | **自适应（libpng filter type = 5 / Adaptive）** | 逐行在 None/Sub/Up/Average/Paeth 中择优，通常比固定 Paeth 再省 3%~8% |
| 颜色深度 | **8 bit/通道，RGBA（PNG color type 6）**，禁用调色板与 16 bit | WebGL 只上传 8 bit；16 bit 白白翻倍，调色板/量化必然有损 |
| 元数据 | **全部剥离**：`tEXt/zTXt/iTXt/eXIf/tIME/pHYs/oFFs/iCCP/sRGB/gAMA/cHRM/cICP`；仅保留 `IHDR/PLTE/IDAT/IEND/tRNS` | glTF 与 three.js 都不消费 PNG 元数据；ICC 由材质 `sRGB` 语义承担 |
| 隔行 | **关闭（Interlace = None）** | 隔行让浏览器多趟解码，体积通常还更大 |

判定「无损」的唯一口径：**解码后的 8 bit RGBA 采样值逐像素完全一致**（差集为空），
不是「肉眼看不出」，也不是「PSNR 很高」。工具链已把该断言内置为硬门禁。

---

## 2. 实测数据（本项目资产，非估算）

### 2.1 体积构成（为什么先动形态键，再动 PNG）

`research/TalkingHead/avatars/avaturn.glb` 13.18 MB 的构成：

| 分项 | 体积 | 占比 | 说明 |
| --- | --- | --- | --- |
| 形态键（187 个 ARKit 通道 × POSITION+NORMAL） | **8.00 MB** | 60.7% | 导出时只保留 12 个运行时键即可，是**最大**的体积杠杆 |
| 贴图 27 张 | 3.50 MB | 26.6% | PNG 6 张 1.88 MB + JPEG 21 张 1.62 MB |
| 几何 / 蒙皮 / 索引 | 1.55 MB | 11.8% | 21839 顶点、11 网格、54 骨骼 |
| glTF JSON | 0.17 MB | 1.3% | 节点/材质/动画描述 |

> 只压 PNG 最多省 0.37 MB；先裁形态键可省 7.5 MB。两者不冲突，但顺序不能反。

### 2.2 PNG 重编码实测（compress_level=9 + optimize + 剥离元数据）

GLB 内 6 张 PNG：

| 贴图 | 尺寸 | 优化前 | 优化后 | 节省 |
| --- | --- | --- | --- | --- |
| image[17] | 1024×1024 RGBA | 1.20 MB | 1.01 MB | 15.6% |
| image[5] | 512×512 RGBA | 237.7 KB | 173.8 KB | 26.9% |
| image[7] | 512×512 RGBA | 142.6 KB | 100.4 KB | 29.6% |
| image[8] | 512×512 RGBA | 117.7 KB | 86.8 KB | 26.3% |
| image[15] | 256×256 RGBA | 105.5 KB | 81.1 KB | 23.1% |
| image[14] | 256×256 RGBA | 89.0 KB | 69.0 KB | 22.5% |
| **合计** | — | **1.88 MB** | **1.51 MB** | **19.9%** |

整体 GLB：**13.18 MB → 12.82 MB（-2.8%）**，几何/动画 bufferView 字节 SHA256 未变（工具内断言）。

4K 形象产物与展示图：

| 文件 | 尺寸 | 优化前 | 优化后 | 节省 | 备注 |
| --- | --- | --- | --- | --- | --- |
| `out/solution-b/frame_0001.png` | 4096×4096 RGBA | 7.36 MB | **4.62 MB** | **37.2%** | 原图带 15 个元数据块（含 eXIf/oFFs/pHYs/7×tEXt），压缩级别偏低 |
| `out/solution-b/display_2048.png` | 2048×2048 RGBA | 754.3 KB | 754.0 KB | 0.04% | 已接近最优，只剩 iCCP 冗余 |

两例均通过「像素一致 + 无残留元数据 + 8 bit + 非隔行」校验。

### 2.3 交付物 GLB 实测（P1 → P2 → 重打包，全链路已跑通）

| 阶段 | 体积 | 关键事实 |
| --- | --- | --- |
| 源资产 `avaturn.glb` | 13.18 MB | 187 个 ARKit 形态键占 8.00 MB |
| P1 产物（保留形态键 + 权重归一化） | 10.19 MB | 未加权 0 / 最大影响 4 / 裁剪超 4 影响 256 顶点 / residual 0 |
| P2 产物（派生 12 键 + 裁剪源键 + 10 段 clip） | 6.87 MB | 裁剪 187 个源键；形态键通道已并入同名 clip |
| PNG 重打包后（最终交付） | **6.40 MB** | PNG 2.86 MB → 2.39 MB（-16.7%）；几何/动画 bufferView 字节不变；`manifest.stats.bytes` 自动同步 |

> 6.40 MB 满足开发计划 §3.3「单文件 ≤ 9 MB」门禁；形变数据从 8.00 MB 压到 0.33 MB，
> 贴图占比升至 68%（2.39 MB PNG + 1.41 MB JPEG），此时 PNG 优化才成为第二步的主要杠杆。

---

## 3. 各工具的参数配置路径

### 3.1 Blender 5.3（本项目主链路）

**A. 单帧渲染 / 图片另存**（Output Properties → Output 或 Image → Save As）：

| 项 | 值 |
| --- | --- |
| File Format | PNG |
| Color | RGBA（需要透明）/ RGB（不透明主体） |
| Color Depth | 8 |
| Compression | **100**（Blender 是 0–100 映射到 zlib 1–9，100 = 最高压缩） |
| 隔行 | 无（Blender PNG 不写隔行） |

**B. glTF 导出**（File → Export → glTF 2.0，或本项目脚本）：

| 项 | 值 | 对应 API |
| --- | --- | --- |
| Images | **Automatic** | `export_image_format="AUTO"` |
| Image Quality | **100** | `export_image_quality=100` |
| 形态键 | 开 | `export_morph=True` |
| 形态键法线 | 开（体积敏感可关，见 §6） | `export_morph_normal=True` |
| 场景 PNG 压缩 | 100 | `scene.render.image_settings.compression=100` |

> `Automatic` 的语义是「PNG 存 PNG、JPEG 存 JPEG」，**不做格式互换**。
> 千万别选 `JPEG`：会把所有不透明贴图重压一遍，肉眼可辨且不可逆（本项目曾出现 4K 皮肤贴图掉色）。
> 也不要打开 `Keep Original`：它只保留每材质一张原图，多贴图材质会丢图。

**C. 本项目脚本（推荐，参数已固化）**：

```powershell
# P1 绑定（保留形态键）
blender --background --python tools\41_bind_avaturn.py -- --phase p1 --model <glb> --out <dir>
# P2 表情+动作（AUTO + 100，导出后自动进入 PNG 重打包步骤）
blender --background --python tools\42_anim_avaturn.py -- --phase p2 --model <glb> --out <dir> `
    --pose-library tools\pose-library.template.json --image-format AUTO --image-quality 100
```

**D. 导出后必做的一步**（Blender 的 PNG 编码无法指定过滤器，且会带回元数据）：

```powershell
python tools\png_lossless.py --glb out\solution-b-rig\guardian-b.glb --out out\solution-b-rig\guardian-b.min.glb
python tools\png_lossless.py --verify-glb out\solution-b-rig\guardian-b.min.glb
```

### 3.2 Photoshop

| 目标 | 路径与设置 |
| --- | --- |
| 导出 PNG | 文件 → 导出 → **导出为**：格式 PNG，勾选「透明度」，**取消**「交错」，元数据 = **无** |
| 旧版对话框 | 文件 → 导出 → **存储为 Web 所用格式（旧版）**：预设 **PNG-24**（不要 PNG-8），勾「透明度」，交错 = 无，元数据 = 无 |
| 色彩 | 若文档已是 sRGB，取消「转换为 sRGB」勾选，避免二次转换；文档必须是 8 位/通道（图像 → 模式 → 8 位/通道） |
| 说明 | Photoshop 的 zlib 级别不可调，导出后统一用 `oxipng` 或本工具再压一遍 |

### 3.3 GIMP 3.x

文件 → 导出为 → PNG：

- 压缩级别：**9**
- 勾选「保存透明色值」（取消会清零透明区 RGB —— 视觉无损但像素不一致，禁止）
- 取消「保存色彩配置文件」「保存 Exif/XMP/IPTC」「保存注释」「保存创建时间」
- 取消「隔行」

### 3.4 Krita

文件 → 导出 → PNG：

- 压缩：**9**
- 勾选「透明度」，取消「隔行」
- 「存储元数据」关闭；「强制转换为 sRGB」仅在文档不是 sRGB 时打开
- 位深必须是 8 位整数/通道（图像 → 转换图像颜色空间）

### 3.5 命令行工具（CI 与批量）

| 工具 | 命令 | 说明 |
| --- | --- | --- |
| 本项目 | `python tools/png_lossless.py --optimize in.png out.png` | Pillow level 9 + optimize + 剥元数据，内置像素断言 |
| ImageMagick 7 | `magick in.png -strip -define png:compression-level=9 -define png:compression-filter=5 -define png:compression-strategy=1 out.png` | `filter=5` 即自适应；`-strip` 剥全部辅助块 |
| oxipng | `oxipng -o max --strip safe --alpha in.png` | 多线程穷举过滤器 + zopfli，通常比 libpng 再小 2%~6% |
| optipng | `optipng -o7 -zm1-9 -strip all -preserve in.png` | 老牌无损优化器，速度慢但兼容性好 |
| pngcrush | `pngcrush -ow -brute -rem alla in.png` | `-rem alla` 剥辅助块；**不要加 `-reduce`**（会改通道数） |

---

## 4. 验证方法（五道门禁，全部可脚本化）

| 门禁 | 命令 | 通过标准 |
| --- | --- | --- |
| G0 工具自测 | `python tools/tests/test_png_lossless.py`（5 例）<br>`blender --background --python tools/tests/test_dhb_tools.py`（10 例） | 全部 PASS，退出码 0；覆盖像素一致、GLB 重打包、权重边界、姿势表校验与多键混合 |
| G1 格式审计 | `python tools/png_lossless.py --verify <png>` | 8 bit、非调色板、非隔行、无元数据残留 |
| G2 像素一致 | 同上（内置 `ImageChops.difference` 断言）；外部可用 `magick compare -metric AE a.png b.png null:` | 差集为空 / AE = 0 |
| G3 体积登记 | `--verify` / `--glb` 输出的 before/after | 记录到资产清单，回退时可对比 |
| G4 GLB 回读 | `python tools/png_lossless.py --verify-glb <glb>` | 全部 PNG 合规；非图片 bufferView SHA256 不变 |
| G5 运行时冒烟 | 打开 `http://localhost:5173` 展示页 | 控制台无贴图/色彩空间告警，表情与口型正常驱动 |

补充两条工程约定：

1. **幂等性**：同一文件连续跑两次 `--optimize`，第二次体积不变（证明已到最优且编码稳定）。
2. **可追溯**：`describe()` 会打印每张图的 SHA256 前 16 位，归档进 `b_assets.json`。

---

## 5. 明确禁止的有损操作

| 禁止项 | 后果 |
| --- | --- |
| `pngquant`、TinyPNG/TinyJPG、`--colors N` | 调色板量化，渐变与肤色出现色带，ΔE 明显 |
| PNG-8 / 「较小文件（8 位）」/ GIMP「转换为索引」 | 同上，且 alpha 只剩 1 bit（硬边） |
| 16 bit/通道 | 体积翻倍，WebGL 上传时仍降为 8 bit |
| 隔行（Adam7） | 解码多趟、体积更大 |
| 把 PNG 再转 JPEG（哪怕 q=100） | 不可逆色损，皮肤高光最先崩 |
| 把 JPEG 源贴图转 PNG | 无损但体积常涨 3~5 倍（本项目 211.9 KB → 1.00 MB） |
| 透明区 RGB 清零（GIMP/PS 的「保存透明色值」取消） | 半透明边缘合成发黑，属像素级改动 |

---

## 6. 与本项目流程的集成位置

```
41_bind_avaturn.py  ──┐
                      ├─→ export_glb(image_format="AUTO", image_quality=100, png_compression=100)
42_anim_avaturn.py  ──┘                │
                                       ├─→ png_lossless.py --glb        （贴图无损重打包）
                                       ├─→ png_lossless.py --verify-glb （G1/G4 门禁）
                                       └─→ publish → ylysh-web/public/digital-human/solution-b/
```

配套的两个「体积杠杆」（与本方案叠加，互不替代）：

1. **形态键裁剪（默认已开）**：`42_anim_avaturn.py` 派生完 12 个运行时键后，删除 187 个 ARKit 源键，
   形变数据 8.00 MB → 约 0.5 MB。需要保留源键继续调形时加 `--keep-source-morphs`。
2. **形态键法线（当前阶段已关闭）**：`morph_normals=False` 时导出不含 `NORMAL` 形态键通道
   （`export_morph_normal=False`、`export_morph_tangent=False`），形变数据约再减半；
   基础网格法线 `export_normals=True` 始终保留，光照不受影响。
   **恢复条件**（二者缺一不可）：① 前端通道索引逻辑确认并验证无误；② R6 视觉会签通过。
   满足后仅需加 `--morph-normals`（或在插件的「导出形态键法线」勾选）即可重新开启，无需改代码。

> 当前阶段据此**暂不执行最终导出/发布**：先完成前端通道索引逻辑确认，再按最终方案执行导出。

验收记录模板（贴进发布单）：

| 资产 | 优化前 | 优化后 | 节省 | G1 | G2 | G4 | G5 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| guardian-b.glb | — | — | — | ☐ | ☐ | ☐ | ☐ |
| frame_0001.png | 7.36 MB | 4.62 MB | 37.2% | ☑ | ☑ | — | — |