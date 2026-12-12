# 多模态知识库入库架构说明

- 版本：1.0
- 日期：2026-12-09
- 适用代码：`com.example.ylysh.service.multimodal`、`com.example.ylysh.controller.KnowledgeMediaController`、`com.example.ylysh.service.rag.RagAnswerService`
- 目标：让图片 / 音频 / 视频素材能像文本知识一样被检索、被引用、被溯源，且**原有文本检索链路逐字不变**

## 1. 设计约束

多模态是**叠加**而非改造。三条约束决定了「新建独立链路」而不是「扩展文本链路」：

| 约束 | 现状 | 结论 |
| --- | --- | --- |
| 文本重建会清表 | `KnowledgeVectorStore.rebuild()` 末尾 `deleteAbsent(current)` 删除「不在当前文档里的所有行」 | 媒体切片必须独立表，否则一次文本重建就把媒体索引清空 |
| 构造签名被测试锁定 | `RagAnswerService` 5 参构造、`KnowledgeRagController` 4 参构造均被既有测试使用 | 原签名必须保留，媒体能力走新增重载 |
| 复核证据会被时间码污染 | `GroundingGuard.evidenceOf()` 把 hit 的所有 value 拼成证据文本 | `locator`（如 `00:05`）与 `assetId` 必须在进复核前剥离 |

## 2. 链路总览

```text
POST /api/admin/knowledge/media
        │
        ▼
UploadSecurityInterceptor        路径含 /knowledge/media → 放行视频 + 200MB 上限
        │
        ▼
KnowledgeMediaController.upload  只做登记，不等抽取
        │
        ▼
MediaAssetService.upload
        ├── MediaAssetValidator.validate       扩展名白名单 + 文件头 + 体积上限 + 可解码性
        ├── SHA-256 去重                        同内容复用已有记录，不重复消耗云端额度
        ├── 落盘  {upload-dir}/knowledge-media/{kind}/{uuid}.{ext}
        ├── MediaAssetValidator.validateStored 落盘后二次校验（ffprobe 探测）
        └── INSERT knowledge_media_asset (status = PENDING)
        │
        ▼  CompletableFuture.runAsync
MediaAssetService.process
        ├── extractorFor(kind)                  按 MediaKind 选抽取器
        ├── MediaExtractor.extract              见 §3
        ├── MediaTextChunker.chunk              固定窗口 + 重叠，locator 逐片保留
        ├── MediaVectorStore.indexAsset         复用未变更切片向量，批量 EMBED_BATCH = 16
        └── 回写 status / extracted_text / error_message / segment_count

（问答时）
RagAnswerService.answer
        ├── 文本检索 + 图谱融合                  原链路，未改动
        ├── appendMedia(hits, vectors.raw())    追加，不压缩文本 topN
        ├── verificationHits(hits)              剥离媒体 locator / assetId 后再进复核
        └── citations()                         媒体条目带 mediaKind / fileName / locator / assetId
```

## 3. 三条抽取链路

| 媒体 | 抽取器 | 手段 | locator 形态 | 片段语义 |
| --- | --- | --- | --- | --- |
| 图片 | `ImageMediaExtractor` | `HuaweiOcrService.recognizeLines(byte[])` | `整图` | 识别出的全部文字 |
| 音频 | `AudioMediaExtractor` | `HuaweiCloudService.speechToText(File)`（SIS 一句话识别，≤60 秒/次）；超长先 `FfmpegTool.splitAudio` 切段 | `00:00-00:55` | 该时间段内的语音文本 |
| 视频 | `VideoMediaExtractor` | `FfmpegTool.extractFrames` 抽帧 → 逐帧 OCR；`FfmpegTool.extractAudioTrack` 抽音轨 → 复用音频抽取器 | `00:05 画面` / `00:00-00:20 语音` | 该帧画面文字 / 该段语音文本 |

视频是两路并行取并集：画面有字、声音为空时仍算有内容。**音轨「没识别到语音」不构成降级理由**——屏幕录制、动画这类无声视频是常态，只有能力缺失（ASR 未配置、ffmpeg 缺失、部分片段失败、超长截断）才记降级原因。

## 4. 支持的文件类型

| 类型 | 扩展名 |
| --- | --- |
| 图片 | `jpg` `jpeg` `png` `webp` `bmp` `gif` `heic` |
| 音频 | `mp3` `wav` `m4a` `aac` `ogg` `oga` `flac` `opus` `amr` `pcm` |
| 视频 | `mp4` `mov` `m4v` `webm` `mkv` `avi` `flv` |

未登记的扩展名一律拒绝并返回明确文案，不做静默入库。类型判定是**扩展名 + 文件头双重**：`MediaMagic` 按容器家族做兼容表（`ftyp` brand 为 `isom` 的文件同时允许 `.mp4` / `.mov` / `.m4v`），避免把合法文件误判为伪装；无文件头的裸流（`pcm`）不参与文件头比对。

## 5. 存储

两张表，与文本侧 `knowledge_chunk_vector` 完全独立（迁移脚本 `V49__knowledge_media.sql`，回滚脚本 `db/rollback/V49__knowledge_media.rollback.sql`）。

`knowledge_media_asset` —— 资产台账：

| 列 | 说明 |
| --- | --- |
| `id` / `title` / `note` | 标题留空时取文件名；备注最多 500 字符 |
| `file_name` / `stored_path` / `mime_type` / `file_size` | 原始文件名进向量文本与溯源展示；落盘为绝对路径 |
| `media_kind` | `IMAGE` / `AUDIO` / `VIDEO` |
| `content_sha256` | 内容指纹，唯一键，用于同内容去重 |
| `status` | `PENDING` / `DONE` / `DEGRADED` / `FAILED` |
| `extractor` | 实际生效的抽取器标识，排查用 |
| `extracted_text` | 抽取文本（截断到 8000 字符），供管理端快速浏览；全文在切片表 |
| `error_message` | 失败或降级原因，可直接展示 |
| `duration_seconds` / `segment_count` | 时长与片段数 |
| `uploaded_by` / `uploaded_name` | 操作人 |

`knowledge_media_chunk` —— 切片向量存储：

| 列 | 说明 |
| --- | --- |
| `chunk_key` | `media-{assetId}#{序号}`，唯一键 |
| `asset_id` / `file_name` / `media_kind` / `locator` | 溯源四要素：召回什么就能标注什么 |
| `content` / `content_hash` | 正文与 MD5；`content_hash` + `embedding_model` 一致时复用旧向量 |
| `embedding_model` / `vector_json` / `dim` | 向量以 JSON 数组存储，检索时读进内存做余弦排序，与文本侧口径一致；`dim = 0` 表示没有向量 |

## 6. 检索接入

媒体召回是**追加**，不是替换：

1. 查询向量复用检索循环里已经算好的 `CareKnowledgeService.QueryVectors.raw()`，媒体召回不额外付一次嵌入往返；
2. `appendMedia` 在文本与图谱融合**之后**追加，文本 `topN` 配额一条不少；
3. 媒体相似度阈值 `MIN_MEDIA_SEMANTIC_SCORE = 0.30`，比文本的 `MIN_SEMANTIC_SCORE = 0.25` 更严——媒体切片没有标题层级，噪声代价更高；
4. 媒体条数是独立配额 `care.multimodal.top-n`（默认 2），与 `care.rag.top-n` 互不干扰；
5. `mediaEnabled = false`、`mediaVectorStore == null`、查询向量为空或媒体库 `ready() == false` 时，`appendMedia` 第一条件即返回，行为与升级前逐字一致。

### 溯源形态

| 位置 | 文本条目 | 媒体条目 |
| --- | --- | --- |
| 提示词 | `[n] 标题\n来源…\n正文` | `[n] 文件名\n媒体类型：视频 ｜ 文件：术后宣教.mp4 ｜ 定位：00:05 画面\n正文` |
| 参考来源 | `1. 《标题》，来源，证据等级…` | `1. 《术后宣教.mp4》（视频 · 00:05 画面）。` |
| citations | `title` / `source` / `evidenceLevel` … | 额外带 `fromMedia` / `mediaKind` / `mediaLabel` / `assetId` / `fileName` / `locator` / `chunkKey` |
| 复核证据 | 原样 | 剥离 `locator` 与 `assetId`，保留 `fileName`（证据不能被剥空） |
| 兜底回答 | `根据现有资料…` | `媒体素材《术后宣教.mp4》提到：…（以上为素材原文要点，具体用药请遵医嘱）` |

## 7. 错误处理与降级

状态语义把「重试能救回来」和「重试也没用」分开，管理端据此决定是否开放「重新处理」：

| 状态 | 语义 | 典型场景 |
| --- | --- | --- |
| `PENDING` | 已登记，抽取进行中 | 上传刚返回 |
| `DONE` | 抽取完整且已进索引 | 正常完成 |
| `DEGRADED` | 有内容入库但存在瑕疵 | 缺 OCR/ASR 凭证、缺 ffmpeg、内容被截断、向量模型不可用 |
| `FAILED` | 什么都没抽到，**不写切片、不进索引** | 内容为空、文件损坏、解析失败 |

四类失败的文案各自独立、可执行：

| 类别 | 文案示例 | 判定点 |
| --- | --- | --- |
| 不支持的格式 | `不支持的文件类型：pdf（仅支持图片、音频与视频）` | `MediaAssetValidator.validate` |
| 文件损坏 | `图片文件已损坏，无法解析` / `文件内容与扩展名不符，可能经过伪装` | 上传前试解码 + `MediaMagic` 比对 |
| 解析失败 | `不存在或不可读` / `音频解析失败：…` | 抽取器 |
| 内容为空 | `图片中未识别到任何文字` / `图片文件内容为空` | 抽取器返回 `empty` |

降级与失败可区分：凭证缺失标 `DEGRADED`（补齐后可重新处理），没识别到文字标 `FAILED`（重新处理也不会有内容）。

## 8. 接口

全部挂在 `/api/admin/knowledge/media`，由 `AuthInterceptor` 统一强制管理员身份；`KnowledgeRagController` 一行未改。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/admin/knowledge/media` | 上传；`file` 必填，`title` / `note` 可选。校验失败返回可直接展示的中文文案并记审计 `knowledge.media.upload.reject`；成功立即返回 `status = PENDING` |
| GET | `/api/admin/knowledge/media` | 列表；`status` / `kind` 过滤，`page`（默认 1）/ `size`（默认 20，上限 100） |
| GET | `/api/admin/knowledge/media/{id}` | 详情；含 `extractedText`、`chunkCount` 与每片的 `locator` / `chars` / `vectorReady` |
| POST | `/api/admin/knowledge/media/{id}/reprocess` | 清掉旧切片后重跑抽取，用于补齐凭证或安装 ffmpeg 之后 |
| DELETE | `/api/admin/knowledge/media/{id}` | 磁盘文件 + 切片 + 记录一并清理，避免留下检索得到的「幽灵内容」 |
| GET | `/api/admin/knowledge/media/stats` | 各类型 / 各状态数量，以及 `ffmpegAvailable` / `ffprobeAvailable` / `vectorStore` |

上传、重新处理、删除均写审计。

## 9. 配置

`care.multimodal.*`，全部带默认值，缺省即可安全启动：

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 媒体召回总开关；媒体库为空时等价关闭 |
| `upload-dir` | 空 | 落盘根目录；留空用 `${java.io.tmpdir}/media` |
| `ffmpeg-path` / `ffprobe-path` | `ffmpeg` / `ffprobe` | 未安装时视频降级为不可解析而非硬失败 |
| `process-timeout-seconds` | `60` | 单次 ffmpeg 进程超时 |
| `max-image-bytes` | `20971520`（20MB） | 图片体积上限 |
| `max-audio-bytes` | `52428800`（50MB） | 音频体积上限 |
| `max-video-bytes` | `209715200`（200MB） | 视频体积上限，同时是 `/knowledge/media` 路径的拦截器上限 |
| `max-audio-minutes` | `30` | 音频只抽前 N 分钟，超出截断并标记 `truncated` |
| `video-frame-interval-seconds` | `5` | 每 N 秒抽一帧 |
| `video-max-frames` | `24` | 最多 M 帧；触顶且视频更长时标记 `truncated` |
| `chunk-chars` | `400` | 切片窗口 |
| `chunk-overlap-chars` | `60` | 切片重叠 |
| `top-n` | `2` | 媒体召回条数，独立配额 |

## 10. 已知限制

1. **ASR 单次 ≤60 秒**：长音频靠 `FfmpegTool.splitAudio` 切段后逐段识别，段边界处的句子会被切开，跨段语义可能不完整。
2. **视频只抽前 `video-max-frames` 帧**：24 帧 × 5 秒 ≈ 2 分钟画面。超过部分截断并标记 `truncated`，不假装抽全了。
3. **图片只做 OCR，不做视觉理解**：无文字的纯图形（示意图、曲线图）不会产生任何可检索内容，判为「内容为空」。
4. **视频不做关键帧检测**：按固定间隔抽帧，镜头切换密集的素材可能漏帧、静态画面可能重复抽帧。
5. **向量检索在内存中完成**：`MediaVectorStore` 启动时把全部切片与向量读进内存做余弦排序，与文本侧口径一致；切片量级很大时需要评估内存占用。
6. **需要 ffmpeg / ffprobe**：视频链路与长音频切段依赖外部二进制；缺失时降级并在 `error_message` 中说明，安装后可「重新处理」。
7. **`FlywayMigrationTest` 需要 Docker**：无 Docker 时自动跳过。V49 的建表语句已在真实 MySQL 8 上用独立临时库一次性验证通过（V1 → V51 共 51 个迁移），但常驻回归仍依赖有 Docker 的 CI。
