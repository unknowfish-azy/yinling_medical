# 照片核验评测集（OCR verify benchmark）

回答一个问题：**"照片对不上"到底是 0.62 这个阈值说了算，还是数据说了算？**

以前阈值是手调的，改完只能等线上出问题。这里把它变成可复现的回归。

## 两层评测，别混着说

| 层 | 内容 | 状态 | 用途 |
| --- | --- | --- | --- |
| 文本层 | 100 例"OCR 文字 × 计划药名 × 标准答案" | ✅ 已建，进 CI | 卡阈值、防回归 |
| 图像层 | 100 张真实药盒照片（正拍/斜拍/反光/错药） | ⏳ 待社区采集 | 评估 OCR 引擎本身的识别率 |

为什么先做文本层：线上判定的最后一步是 `OcrTextMatcher` 的相似度 + 阈值，
**文本层正好覆盖这一步**，而且完全可复现。图像层额外引入的是 OCR 识别误差，
它属于另一个变量（引擎能力），混在一起算反而说不清是谁的问题。

**没有伪造图片。** 用合成图去证明识别率是自证，这里只给采集模板。

## 怎么跑

```bash
bash scripts/ocr-benchmark/run.sh
```

即 `mvn -Dtest=OcrVerifyBenchmarkTest test`，会打印：

```
[OCR-CASE] {same=45 例：一致 44 / 复核 1 / 判错 0, different=40 例：判错 0 / 复核 4 / 正确 36,
            unreadable=15 例：正确 15, missRate=0.0, falseAlarmRate=0.0, reviewRate=0.059, agreement=0.95}
```

## 指标定义（与临床风险对齐）

| 指标 | 定义 | 门槛 | 为什么这么定 |
| --- | --- | --- | --- |
| **漏检率** | 不同药被判成"一致"的比例 | ≤ 5% | 这是安全红线。判错药比多复核一次严重得多 |
| **误判率** | 同一药被判成"不一致"的比例 | ≤ 10% | 高了老人会反复重拍，最后干脆不用 |
| **统一率** | 三类标注全部判对的比例 | ≥ 85% | 整体可信度 |
| **复核率** | 落到"需人工复核"的比例 | ≤ 35% | 复核不致命，但每张都要人看就没有自动化价值 |

## 数据集构成（100 例）

| 类型 | 例数 | 说明 |
| --- | --- | --- |
| 完全一致 `exact` | 25 | 药盒正面印通用名 + 规格 |
| 只印商品名 `brand_only` | 10 | 拜阿司匹灵 / 格华止 / 波立维…靠药品词典归一 |
| 形近字 `typo` | 10 | 阿司匹材、二甲双瓜、氨氯地乎… |
| 同类不同药 `same_class` | 20 | 硝苯地平 vs 氨氯地平、美托洛尔 vs 比索洛尔（难例） |
| 跨类不同药 `cross_class` | 20 | 完全无关的药（易例） |
| 不可读 `blurred` | 15 | 只识别到英文/数字，应提示重拍而不是判吃错药 |

## 改阈值前先看这张表

`OcrVerifyBenchmarkTest.shouldBeStableAroundThreshold` 会把阈值 0.55 / 0.62 / 0.70 各跑一遍，
输出对应的漏检率。要调阈值，先改这段，让数字说话；只改 `care.photo.match-threshold`
而不跑回归，等于把安全边界交给了运气。

## 图像层怎么补

图像层已经是**可执行的通道**，不再是"以后再说"：

```
photos/ + photo-manifest.csv
        │
        ▼  python scripts/ocr-benchmark/image-layer.py     ← 只做「读图 → OCR → JSON」
image-ocr-results.json
        │
        ▼  mvn -Dtest=OcrImageLayerBenchmarkTest test     ← 判定复用 OcrTextMatcher
漏检率 / 误判率 / 统一率 / 复核率（门槛与文本层完全一致）
```

为什么拆成两步：识别用 Python（Pillow + tesseract 生态成熟），判定留在 Java
（线上就是 `OcrTextMatcher`），中间用 JSON 交接。**规则只有一份**，不会出现评测口径与线上口径漂移。

1. 打开 `photo-manifest.csv`（100 行，字段：`caseId / photoFile / expectedDrug / planDosage / truth / variant`）；
2. 按 `truth` 拍对应照片，存到 `photos/`，文件名与 `caseId` 一致；
3. 反光、逆光、折叠、只拍药板各占一部分，**不要只拍清晰正面**；
4. `pip install pillow pytesseract` 并装好 tesseract 的 `chi_sim` 语言包；
5. `bash scripts/ocr-benchmark/run.sh`，缺照片时脚本会打印 `SKIP` 且**不产出任何指标**。

采集要求写在 `photo-manifest.csv` 的 `remark` 列里，逐例对应。

没有照片时测试是 `@Disabled` 式的跳过（JUnit `Assumptions`），CI 不会因此变红，
但也**不会**用合成图凑一个好看的数字出来——那是自证。

## 图像质量前置校验（已上线）

`service/ImageQuality` 在调用云端 OCR 之前先算三个客观指标：

| 指标 | 口径 | 阈值 |
| --- | --- | --- |
| 亮度 | 灰度均值 | 40 ~ 230，超出判过暗/过曝 |
| 清晰度 | 4 邻域拉普拉斯响应平均绝对值 | ≥ 4.0 |
| 尺寸 | 解码后宽高 | 任一边 ≥ 480 |

不满足时直接返回 `status=unreadable` + `statusText=照片质量不足`，并给出具体重拍建议
（"打开灯重拍" / "拿稳手机停顿一秒"），**不再调用云端 OCR**——同一张糊照片反复识别只会浪费调用量。
格式无法解码时放行（`verdict=unknown`），不能因为解析不了就判家属照片不合格。
