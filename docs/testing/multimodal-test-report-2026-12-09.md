# 多模态知识库入库测试报告

- 版本：1.0
- 日期：2026-12-09
- 架构说明：[multimodal-ingestion-2026-12-09.md](../architecture/multimodal-ingestion-2026-12-09.md)
- 验证目标：图片 / 音频 / 视频场景均正常工作，且原有文本检索与回答能力没有退化

## 1. 结论

| 范围 | 用例数 | 失败 | 错误 | 跳过 |
| --- | --- | --- | --- | --- |
| 多模态新增用例 | 119 | 0 | 0 | 0 |
| 文本 / 知识库回归 | 205 | 0 | 0 | 0 |
| 全量 `mvn test` | 1309 | 1 | 0 | 2 |

- 多模态 119 个用例全部通过，覆盖三种媒体类型的识别、校验、抽取、切片、索引、召回、溯源与四类错误处理。
- 其中 14 个是**真实 ffmpeg / ffprobe** 端到端用例（§2.7），此前完全没验证过的命令行参数已实跑确认。
- **V49 已在真实 MySQL 8 上验证**：在独立临时库跑完 V1 → V51 共 51 个迁移，两张新表结构与唯一键断言全部通过，临时库已清理（§4）。
- 文本回归 205 个用例全部通过，**文本检索与回答链路零退化**（其中含 `KnowledgeMediaControllerTest` 11 + `RagMultimodalRetrievalTest` 13 个多模态用例）。
- 全量 1309 个用例中唯一失败为 `AuthPathExclusionTest.publicPathsAreActionScoped`，**与多模态无关**，详见 §5。

执行命令：

```bash
mvn -B -o test-compile
mvn -B -o surefire:test                      # 全量
mvn -B -o surefire:test "-Dtest=*Rag*,*Knowledge*,CareKnowledgeServiceTest"   # 文本回归
```

> 注：仓库正被并行开发改动，`target/` 会被反复清空；若遇 `NoSuchFileException` 或 surefire 发现失败，先重跑 `test-compile` 再跑 `surefire:test`（跳过编译阶段）。

## 2. 多模态新增用例（119）

### 2.1 媒体类型与校验

**`MediaKindTest`（6）** —— 扩展名白名单与类型判定

- 扩展名映射：三种类型各自覆盖约定的格式，大小写与点号不影响判定
- 未知格式明确拒绝：返回 `null`，而不是猜成某一种类型
- 扩展名提取：带目录片段时只认最后一段，堵住路径穿越式判定
- 按枚举名读回：库里存的是 `IMAGE`/`AUDIO`/`VIDEO`，与扩展名不是一回事
- 白名单全集：三种类型的扩展名互不重叠，避免类型判定出现二义
- 中文类型名：直接用于错误文案与溯源标注

**`MediaAssetValidatorTest`（13）** —— 上传五道关卡

- 空文件：明确提示「不能为空」，与其他失败区分
- 缺少扩展名：单独提示，与「类型不支持」区分
- 不支持的格式：文案带出实际扩展名，方便管理端判断该转成什么
- 超过体积上限：文案带出媒体类型与具体上限
- 体积上限按媒体类型分别生效：视频上限远大于图片
- 文件头与扩展名不符：伪装文件直接拒绝
- 截断的 JPEG：能过文件头校验，但解码失败判为损坏
- 正常图片：五道关卡全部放行
- 无文件头的裸流格式不误杀：`pcm` 没有 magic，不能判成伪装
- 落盘后复核：文件丢失、读不到、长度为 0 各有独立文案
- 落盘后复核：ffprobe 能起但解析不了，判为音视频损坏
- 落盘后复核：没有 ffprobe 时放行，抽取阶段的失败会收敛成明确状态
- `kindOf`：按文件名取类型，不支持的类型返回 `null`

### 2.2 三条抽取链路

**`ImageMediaExtractorTest`（8）**

- 识别成功：整图作为单个片段，locator 记为「整图」
- OCR 可用但没有文字：判为「内容为空」，与解析失败区分
- OCR 未配置：降级并给出可执行的修复提示，不让上传接口失败
- OCR 调用失败：降级并带上原因摘要，便于定位
- 文件不存在：判为失败而不是降级，重试也救不回来
- 零字节文件：判为内容为空
- 超长截图：截断并如实标记，避免一条切片把索引撑爆
- 抽取器标识：类型与名称用于排查是哪条链路出的问题

**`AudioMediaExtractorTest`（13）**

- 短音频直送：格式受支持且不超过 60 秒时一次识别，不付转码开销
- 长音频切段：逐段识别并带上时间区间，拼接后时间码连续
- 语音识别未配置：降级并提示补凭证，文件保留可重新处理
- 长音频且没有 ffmpeg：降级并明确指出要装什么
- 直送失败且无 ffmpeg 兜底：降级并同时说明两个原因
- 超过时长上限：只抽前 N 分钟并如实标记截断，不让一次入库跑上几小时
- 部分片段识别失败：有内容照样入库，同时报告失败段数
- 所有片段都失败：判为失败并汇总原因，不写入空索引
- ffmpeg 也解析不了：按文件损坏处理，重试无意义
- 识别成功但没有语音：判为内容为空，与识别能力缺失区分
- 时长探测失败：按未知时长处理，探测不该让整份素材失败
- 文件不存在与零字节：各自给出明确文案
- 抽取器标识：类型与名称用于排查是哪条链路出的问题

**`VideoMediaExtractorTest`（12）**

- 两条链路都成功：画面与语音合并成一份带时间码的文本
- 没有 ffmpeg：直接降级并说明要装什么，不去硬跑一堆失败进程
- 无声视频：画面有字照样入库，音轨失败只记降级原因
- 画面无字但有语音：语音内容入库，画面链路只记原因
- OCR 凭证缺失：首帧失败后立即停止，不白刷 24 次云端调用
- 部分帧 OCR 失败：统计失败帧数并保留成功帧
- 抽帧失败但音轨可用：降级保留语音，不整份丢弃
- 画面与语音都没有内容：判为内容为空，与解析失败区分
- 两条链路都报错且没有内容：判为失败并汇总原因
- 帧数触顶且视频更长：如实标记截断，不假装抽全了
- 文件不存在：判为失败
- 抽取器标识：类型与名称用于排查是哪条链路出的问题

### 2.3 切片与索引

**`MediaTextChunkerTest`（9）**

- locator 逐片保留：切片可跨窗口，但不能丢掉自己来自哪一段
- 窗口边界：按窗口切分并按重叠回退，窗口不越界、不重复覆盖全量
- 重叠配置过大时夹到窗口一半以内，保证窗口单调前进不死循环
- 零重叠：窗口首尾相接，不产生冗余切片
- 空文本与空片段：返回空列表，不生成只有时间码的空条目
- 切片键唯一：有资产 ID 时带 ID 前缀，跨资产天然不冲突
- 切片键兜底：没有资产 ID 时退回文件名哈希，仍然稳定且唯一
- 内容哈希基于文件名+正文：文件名不同则哈希不同，向量复用不会串台
- 配置非法时回落到默认值，不因配置写错而抛异常

**`MediaVectorStoreTest`（9）**

- 余弦排序：与查询向量最接近的切片排第一
- topN 截断：只返回请求的条数，排序不受影响
- 维度不符的切片直接跳过：换过嵌入模型后旧向量不应参与打分
- 没有向量的切片不参与召回：embedding 不可用时媒体检索整体降级
- 非正相似度不返回：方向相反的切片是噪声，不该进上下文
- 零向量不产生虚假高分：归一化分母为 0 时相似度记 0
- 空库与非法入参：返回空列表而不是抛异常，文本问答不受影响
- `ready()`：有切片且至少一条带向量才算就绪
- `stats()`：条数、带向量条数、模型与就绪状态，供管理端自检

### 2.4 检索接入与溯源

**`RagMultimodalRetrievalTest`（13）** —— 三条验收线：文本配额不被压缩、溯源可回答「哪个文件 / 哪种媒体 / 哪一段」、时间码不进复核证据

- 文本 topN 不被压缩：媒体是追加召回，文本命中一条不少
- 媒体命中进入 citations：带媒体类型、文件名与定位，可溯源到具体时间点
- 参考来源渲染：媒体条目格式与文献来源区分
- 媒体条目进入提示词：标明媒体类型、文件与定位，让模型知道这是素材而非指南
- 复核证据剥离时间码：locator 与 assetId 不进 verifier，文本命中原样不动
- 低分媒体不进入上下文：媒体噪声代价更高，阈值比文本更严
- 媒体库未就绪：完全等价于关闭，文本问答逐字不变
- 媒体库抛异常：降级为纯文本召回，不能拖垮问答
- 嵌入不可用时不做媒体召回：没有查询向量就没有可比对的语义
- 只有媒体命中：模型不可用时兜底文案标明是素材而非知识库条目
- 兼容构造（不注入媒体库）：行为与升级前完全一致
- 媒体命中不被文本去重吞掉：不同文件的切片各自保留，溯源不能丢
- 文本命中列表本身不被改写：追加媒体不破坏原有 hit 对象

### 2.5 管理接口

**`KnowledgeMediaControllerTest`（11）**

- 上传校验失败：直接把可执行的中文文案返回给管理端，并记审计
- 上传成功：立即返回 `PENDING`，抽取在后台跑
- 上传命中同内容去重：仍然算成功，审计里带出去重标记
- 列表：按状态与类型过滤并分页
- 详情：存在时返回抽取文本与切片概况
- 详情：不存在时返回明确文案而不是 500
- 重新处理：存在时复位为 `PENDING` 并记审计
- 重新处理：不存在时拒绝
- 删除：文件、切片与记录一并清理，并记审计
- 删除：不存在时拒绝
- 统计：暴露各类型 / 各状态数量与 ffmpeg、向量库可用性

### 2.6 错误处理与降级矩阵

**`MediaIngestErrorHandlingTest`（11）** —— 按需求点名的四类失败对照验收

- 不支持的格式：上传入口直接拒绝，文案带出实际扩展名
- 文件损坏：图片试解码失败即拒绝，与「没有文字」区分
- 文件伪装：扩展名与文件头不符一律拒绝，不给绕过留口子
- 解析失败：抽取器读不到文件时判为失败，重试无意义
- 解析失败：ffmpeg 也读不动的音视频判为损坏
- 内容为空：文件没问题但没文字，判为「内容为空」而非失败或降级
- 内容为空：零字节文件在抽取入口也要拦住
- 降级：OCR / ASR / ffmpeg 缺失都标降级，文件保留可重新处理
- 降级与失败的标记可区分：管理端据此决定是否开放「重新处理」
- 体积超限：文案带出媒体类型与上限，管理端知道该压缩还是该拆分
- 视频抽帧上限：超长视频截断并如实标记，不假装抽全了

### 2.7 真实 ffmpeg 端到端

**`FfmpegToolIntegrationTest`（14）** —— 整类 `@EnabledIf("ffmpegInstalled")`，未安装 ffmpeg 时跳过（与 `FlywayMigrationTest` 的 `disabledWithoutDocker` 同一思路）。素材由 ffmpeg 自己用 `lavfi` 合成，编码器只选内置的 `mpeg4` 与 `pcm_s16le`，不依赖 `libx264`。

打桩只能验「参数传对了」，验不了「参数真的能让 ffmpeg 干成这件事」；下面几条只有真跑一遍才知道：

- 能力探测：ffmpeg 与 ffprobe 都真的在 PATH 上
- 时长探测：读出真实时长，与合成参数一致（12s / 6s / 130s）
- 时长探测：文件不存在时抛可读异常，而不是返回 0 冒充未知时长
- 时长探测：随机字节冒充不了视频，ffprobe 报错即判损坏
- 抽帧：`fps=1/N` 真的按间隔出帧，且每帧都是可读的 JPEG（12 秒 / 4 秒 = 3 帧，FFD8 文件头）
- 抽帧：`-frames:v` 真的封顶，长视频不会把磁盘和 OCR 调用量打爆
- 抽帧：源文件不存在时抛异常，由调用方转成降级原因
- 音轨抽取：真的转成 16kHz 单声道 16bit WAV，这是 SIS 的硬要求
- 音轨抽取：无声视频必须报错，不能把空文件当成有效音轨
- 切段：**`-f segment -c copy` 在 WAV 上真的成立**，130 秒按 55 秒得 3 段且总时长不丢
- 视频抽取：真实抽帧与音轨，时间码与素材时长对得上（`00:00 画面` / `00:04 画面` / `00:08 画面` / `00:00-00:12 语音`）
- 无声视频：真实抽不到音轨，画面照样入库并如实记降级原因
- 长音频抽取：真实转码切段后逐段识别，时间区间与真实时长一致（`00:00-00:55` / `00:55-01:50` / `01:50-02:10`）
- 落盘后复核：真实音视频放行，随机字节判损坏

## 3. 文本 / 知识库回归（205，零失败）

| 测试类 | 用例数 | 测试类 | 用例数 |
| --- | --- | --- | --- |
| `RagBoundaryTest` | 19 | `KnowledgeLexiconTest` | 12 |
| `CareKnowledgeServiceTest` | 17 | `KnowledgeQuizBuilderTest` | 14 |
| `RagIngestionCompatibilityTest` | 13 | `KnowledgeGraphExtractorTest` | 9 |
| `RagMultimodalRetrievalTest` | 13 | `RagQueryPlannerTest` | 9 |
| `RagGenerationQualityTest` | 7 | `CareKnowledgeGraphTest` | 7 |
| `RagRetrievalValidatorTest` | 7 | `KnowledgeGraphStoreTest` | 7 |
| `GraphRagQualityTest` | 6 | `RagAnswerGraphTest` | 6 |
| `KnowledgeMasteryCalculatorTest` | 6 | `KnowledgeRagControllerTest` | 5 |
| `KnowledgeGraphAdminControllerTest` | 5 | `KnowledgeReasonerTest` | 5 |
| `RagParentChildTest` | 5 | `KnowledgeMediaControllerTest` | 11 |
| `RagAnswerServiceTest` | 4 | `RagPerformanceTest` | 4 |
| `RagRetrievalQualityTest` | 4 | `KnowledgeEvidenceGradeTest` | 4 |
| `KnowledgeVectorStoreTest` | 3 | `VoiceKnowledgeConsistencyTest` | 3 |

`RagAnswerGraphTest` 已使用 10 参构造且 `mediaVectorStore = null`，`appendMedia` 第一条件即返回，文本链路零影响。

## 4. 全量回归重点项

计划点名的三个重点项全部通过：

| 测试类 | 用例数 | 结果 |
| --- | --- | --- |
| `OcrControllerTest` | 10 | 通过 |
| `RecordControllerTest` | 3 | 通过 |
| `FlywayMigrationTest` | 1 | **跳过**（`@Testcontainers(disabledWithoutDocker = true)`，本机无 Docker 守护进程） |

`FlywayMigrationTest` 的建表断言已补上 `knowledge_media_asset` 与 `knowledge_media_chunk`：有 Docker 的 CI 环境会实际校验 V49 的两张表存在，而不是只校验到 V48 为止。

### V49 的一次性真实 MySQL 验证

本机 Docker Desktop 在当前环境下起不来（进程无法存活、守护进程管道不出现），因此改用本机真实 MySQL 8（`127.0.0.1:3307`）做了一次性验证：

- 新建独立临时库 `ylysh_flyway_verify`，**全程不碰业务库 `ylysh_db`**；
- Flyway 从 V1 跑到当前最新（**51 个迁移全部成功**，`knowledge_media` 为 V49）；
- 断言两张表存在、**列集合与 V49 完全一致**、`uk_content_sha256` / `uk_chunk_key` 两个唯一键存在、文本侧 `knowledge_chunk_vector` 同时存在；
- `finally` 里 `DROP DATABASE` 清理。

验证类用完即删：它会往真实数据库建库删库，不适合留在仓库里；常驻覆盖仍由 Docker 门控的 `FlywayMigrationTest` 承担。

> 顺带确认：仓库已被并行开发推进到 **V51**（`V50__knowledge_parent_child` / `V51__rag_trace_hit_details`），V49 夹在 V48（GraphRAG）与 V50 之间，版本号无冲突。

**回滚脚本** `db/rollback/V49__knowledge_media.rollback.sql` 只有两条 `DROP TABLE IF EXISTS`（先切片后资产），经人工审阅，**未实际执行验证**。

## 5. 唯一失败项（与多模态无关）

```text
AuthPathExclusionTest.publicPathsAreActionScoped:97
非事件流的放行路径必须是具体动作：/api/auth/elder/demo-login ==> expected: <true> but was: <false>
```

- 断言要求 `WebMvcConfig.PUBLIC_API_PATHS` 里非事件流路径必须以 `/login` 或 `/register` 结尾，`/api/auth/elder/demo-login` 不满足。
- `git status` 显示 `WebMvcConfig.java` 存在**未提交改动**（他人并发开发加入的演示登录放行项），`AuthPathExclusionTest.java` 本身未被修改。
- 本次多模态改动未触碰 `WebMvcConfig` 与 `AuthInterceptor`，该失败是**既有的、并行开发引入的**，不属于本次交付范围，未做修改。

## 6. 测试过程中发现并修复的实现缺陷

`VideoMediaExtractor.extractAudioText` 原先把「音轨里没识别到语音」也记进降级原因：

```java
} else if (!audio.message().isBlank()) {   // 修复前
} else if (audio.degraded() && !audio.message().isBlank()) {   // 修复后
```

后果：画面也没内容时，整份视频被判为 `FAILED`（文案「视频内容抽取失败：音轨：音频中未识别到任何语音内容」），而正确语义应是「内容为空」。无声视频是屏幕录制、动画的常态，不构成降级理由。修复后：

- 画面有字、声音为空 → 有内容入库，音轨不记降级原因；
- 画面与声音都空 → 判为「内容为空」而非「抽取失败」；
- ASR 未配置 / ffmpeg 缺失 / 部分片段失败 / 超长截断 → 仍记降级原因，行为不变。

由 `VideoMediaExtractorTest.noContentAtAllIsReportedAsEmpty` 与 `partialFrameFailureIsReported` 两个用例守护。

## 7. 未覆盖 / 需人工验证

1. **真实云端链路未跑**：OCR（华为云）与 ASR（SIS）均以 Mockito 打桩，未消耗真实额度。真实凭证下的识别质量、限流行为与超时表现需在预发环境人工验证。
2. **素材是合成的**：`FfmpegToolIntegrationTest` 的素材由 `lavfi` 合成（测试图案 + 440Hz 正弦波），验证的是 ffmpeg 命令行与抽取器编排，不是真实宣教视频的识别效果。
3. **回滚脚本未实际执行**：`V49__knowledge_media.rollback.sql` 未经真实执行验证；正向迁移已在真实 MySQL 上验证（§4）。
4. **管理端前端未联调**：`KnowledgeMediaController` 六个接口仅有控制器级测试，未接入实际管理页面。
5. **检索质量未做人工评测**：媒体召回阈值 `0.30` 与条数 `top-n = 2` 是初始取值，需用真实素材集做一轮召回率 / 噪声率评估后调整。
6. **未在 Linux 容器验证**：`ffmpeg` 路径、超时与进程强杀行为只在 Windows 上实跑过。
