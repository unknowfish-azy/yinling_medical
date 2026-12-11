package com.example.ylysh.service.multimodal;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 多模态知识素材的入库编排：校验 → 落盘 → 登记 → 异步抽取 → 切片 → 建向量 → 回写状态。
 * <p>
 * 与文本知识库「启动时一次性重建」不同，媒体入库是<b>逐个资产</b>的异步流程：
 * 一个 30 分钟视频的抽帧 + OCR + ASR 可能跑几分钟，同步做会把上传接口拖到网关超时。
 * 因此上传接口只负责校验与登记（返回 {@code PENDING}），抽取在后台线程完成，
 * 管理端通过状态与「重新处理」感知结果——与 {@code MedicalCaseService.recognizeAsync} 同一模式。
 * <p>
 * 状态语义：
 * <ul>
 *   <li>{@code PENDING} 已登记，抽取进行中；</li>
 *   <li>{@code DONE} 抽取完整且已进索引；</li>
 *   <li>{@code DEGRADED} 有内容入库但存在瑕疵（缺 OCR/ASR 凭证、缺 ffmpeg、内容被截断、向量不可用）；</li>
 *   <li>{@code FAILED} 什么都没抽到，不写切片、不进索引。</li>
 * </ul>
 */
@Slf4j
@Service
public class MediaAssetService {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_DEGRADED = "DEGRADED";
    public static final String STATUS_FAILED = "FAILED";

    /** 资产详情里回显的抽取文本上限：全文进切片库，这里只留一份便于管理端快速浏览 */
    private static final int MAX_EXTRACTED_TEXT = 8000;

    private static final int MAX_TITLE_CHARS = 200;

    private static final int MAX_NOTE_CHARS = 500;

    private static final String SELECT_COLUMNS =
            "id, title, note, file_name, stored_path, mime_type, media_kind, file_size, content_sha256, "
                    + "status, extractor, extracted_text, error_message, duration_seconds, segment_count, "
                    + "uploaded_by, uploaded_name, created_at, updated_at";

    private final JdbcTemplate jdbc;
    private final MediaAssetValidator validator;
    private final MediaTextChunker chunker;
    private final MediaVectorStore vectorStore;
    private final FfmpegTool ffmpegTool;
    private final List<MediaExtractor> extractors;

    @Value("${care.multimodal.upload-dir:}")
    private String uploadDir;

    public MediaAssetService(JdbcTemplate jdbc,
                             MediaAssetValidator validator,
                             MediaTextChunker chunker,
                             MediaVectorStore vectorStore,
                             FfmpegTool ffmpegTool,
                             List<MediaExtractor> extractors) {
        this.jdbc = jdbc;
        this.validator = validator;
        this.chunker = chunker;
        this.vectorStore = vectorStore;
        this.ffmpegTool = ffmpegTool;
        this.extractors = extractors == null ? List.of() : List.copyOf(extractors);
    }

    /* ------------------------------------------------------------------ */
    /* 上传                                                                */
    /* ------------------------------------------------------------------ */

    /**
     * 校验并登记一个媒体素材，随后异步抽取。
     * <p>
     * 校验放在落盘之前（与病例上传同一原则），避免先写文件再报错留下孤儿文件。
     * 相同内容（SHA-256 相同）直接复用已有记录，不重复占用磁盘与云端识别额度。
     *
     * @param file         上传文件
     * @param title        标题；留空时用文件名
     * @param note         备注，可为空
     * @param uploadedBy   操作人 ID
     * @param uploadedName 操作人展示名
     * @return 入库结果；校验不通过时 {@code accepted=false} 且 {@code message} 为可直接展示的文案
     */
    public UploadOutcome upload(MultipartFile file, String title, String note,
                                Long uploadedBy, String uploadedName) {
        String error = validator.validate(file);
        if (error != null) {
            return UploadOutcome.rejected(error);
        }
        MediaKind kind = validator.kindOf(file);
        if (kind == null) {
            return UploadOutcome.rejected("不支持的文件类型，请上传图片、音频或视频");
        }
        String fileName = originalName(file.getOriginalFilename());
        String extension = MediaKind.extensionOf(fileName);
        String sha256;
        try {
            sha256 = sha256(file);
        } catch (IOException e) {
            return UploadOutcome.rejected("上传文件读取失败，请重新上传");
        }

        AssetRow existing = findBySha256(sha256);
        if (existing != null && Files.isReadable(Paths.get(existing.storedPath()))) {
            // 同内容去重：复用已有记录，避免同一份素材反复占用云端识别额度
            return UploadOutcome.duplicated(summaryOf(existing), "相同内容的素材已存在，已复用现有记录");
        }

        Path target;
        try {
            target = store(kind, extension, file);
        } catch (IOException e) {
            log.warn("媒体文件落盘失败（{}）：{}", fileName, e.getMessage());
            return UploadOutcome.rejected("文件保存失败，请稍后重试");
        }
        String storedError = validator.validateStored(target, kind);
        if (storedError != null) {
            deleteQuietly(target);
            return UploadOutcome.rejected(storedError);
        }

        Long assetId;
        if (existing != null) {
            // 记录还在但磁盘文件丢了：复用这条记录重新落盘，否则会撞上内容指纹唯一键
            rebindAsset(existing.id(), kind, fileName, target, file, title, note, uploadedBy, uploadedName);
            assetId = existing.id();
        } else {
            assetId = insertAsset(kind, fileName, target, sha256, file,
                    title, note, uploadedBy, uploadedName);
        }
        processAsync(assetId);
        AssetRow row = findById(assetId);
        return UploadOutcome.accepted(summaryOf(row));
    }

    /* ------------------------------------------------------------------ */
    /* 抽取与索引                                                          */
    /* ------------------------------------------------------------------ */

    /** 后台抽取；上传与重新处理共用 */
    public void processAsync(Long assetId) {
        CompletableFuture.runAsync(() -> {
            try {
                process(assetId);
            } catch (Exception e) {
                // 后台线程里不能让异常逃逸，否则状态会永远停在 PENDING
                log.error("媒体资产 {} 处理异常", assetId, e);
                markFailed(assetId, "处理异常：" + MediaFiles.abbreviate(MediaFiles.reason(e), 200), null);
            }
        });
    }

    /**
     * 同步执行一次完整处理：抽取 → 切片 → 建向量 → 回写状态。
     * <p>
     * 公开为同步方法是为了让测试可以直接断言最终状态，不必等待异步线程。
     */
    public void process(Long assetId) {
        AssetRow row = findById(assetId);
        if (row == null) {
            log.warn("媒体资产 {} 不存在，跳过处理", assetId);
            return;
        }
        MediaKind kind = MediaKind.ofName(row.mediaKind());
        Path file = Paths.get(row.storedPath());
        String storedError = validator.validateStored(file, kind);
        if (storedError != null) {
            vectorStore.deleteAsset(assetId);
            markFailed(assetId, storedError, null);
            return;
        }
        MediaExtractor extractor = extractorFor(kind);
        if (extractor == null) {
            vectorStore.deleteAsset(assetId);
            markFailed(assetId, "未找到对应的内容抽取器：" + (kind == null ? "未知类型" : kind.label()), null);
            return;
        }

        MediaSource source = new MediaSource(assetId, row.title(), row.fileName(), file, kind);
        MediaExtractResult result;
        try {
            result = extractor.extract(source);
        } catch (Exception e) {
            // 抽取器约定不抛异常，这里只是兜底：绝不让一次异常把状态卡在 PENDING
            log.warn("媒体抽取异常（{}）：{}", row.fileName(), MediaFiles.reason(e));
            result = MediaExtractResult.failed(
                    "内容抽取异常：" + MediaFiles.abbreviate(MediaFiles.reason(e), 160), extractor.name());
        }

        if (!result.hasContent()) {
            vectorStore.deleteAsset(assetId);
            markFailed(assetId,
                    result.message().isBlank() ? "未抽取到任何可用内容" : result.message(), result.extractor());
            return;
        }

        List<MediaChunk> chunks = chunker.chunk(source, result.segments());
        if (chunks.isEmpty()) {
            vectorStore.deleteAsset(assetId);
            markFailed(assetId, "抽取内容切分后为空，无法入库", result.extractor());
            return;
        }

        MediaVectorStore.IndexReport report;
        try {
            report = vectorStore.indexAsset(assetId, chunks);
        } catch (Exception e) {
            log.warn("媒体切片入库失败（{}）：{}", row.fileName(), MediaFiles.reason(e));
            markFailed(assetId, "切片入库失败：" + MediaFiles.abbreviate(MediaFiles.reason(e), 160),
                    result.extractor());
            return;
        }

        String status = result.degraded() ? STATUS_DEGRADED : STATUS_DONE;
        String message = result.degraded() ? result.message() : "";
        if (!report.vectorReady()) {
            // 切片已落库但没有向量：能看、能重新处理，只是暂时检索不到，必须如实说明
            status = STATUS_DEGRADED;
            message = appendReason(message, "未配置向量模型，媒体内容已保存但无法参与语义检索");
        }
        updateAsset(assetId, status, result.extractor(), truncate(result.text(), MAX_EXTRACTED_TEXT),
                message, result.durationSeconds(), result.segments().size());
        log.info("媒体资产 {} 处理完成：status={}，切片 {} 条", assetId, status, report.chunks());
    }

    /** 重新处理：清掉旧切片后重跑抽取，用于补齐凭证或安装 ffmpeg 之后 */
    public boolean reprocess(Long assetId) {
        AssetRow row = findById(assetId);
        if (row == null) {
            return false;
        }
        jdbc.update("UPDATE knowledge_media_asset SET status = ?, error_message = '' WHERE id = ?",
                STATUS_PENDING, assetId);
        vectorStore.deleteAsset(assetId);
        processAsync(assetId);
        return true;
    }

    /** 删除资产：磁盘文件 + 切片 + 记录一起清，避免留下检索得到的「幽灵内容」 */
    public boolean delete(Long assetId) {
        AssetRow row = findById(assetId);
        if (row == null) {
            return false;
        }
        vectorStore.deleteAsset(assetId);
        jdbc.update("DELETE FROM knowledge_media_asset WHERE id = ?", assetId);
        deleteQuietly(Paths.get(row.storedPath()));
        return true;
    }

    /* ------------------------------------------------------------------ */
    /* 查询                                                                */
    /* ------------------------------------------------------------------ */

    /** 分页列表；status 与 kind 为空表示不过滤 */
    public Map<String, Object> list(String status, String kind, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            args.add(status.trim().toUpperCase(Locale.ROOT));
        }
        if (kind != null && !kind.isBlank()) {
            where.append(" AND media_kind = ?");
            args.add(kind.trim().toUpperCase(Locale.ROOT));
        }
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM knowledge_media_asset" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((safePage - 1) * safeSize);
        pageArgs.add(safeSize);
        List<AssetRow> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM knowledge_media_asset" + where
                        + " ORDER BY id DESC LIMIT ?, ?",
                ROW_MAPPER, pageArgs.toArray());
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (AssetRow row : rows) {
            items.add(summaryOf(row));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", total == null ? 0L : total);
        data.put("page", safePage);
        data.put("size", safeSize);
        data.put("items", items);
        return data;
    }

    /** 详情：资产字段 + 切片概况；不存在返回 {@code null} */
    public Map<String, Object> detail(Long assetId) {
        AssetRow row = findById(assetId);
        if (row == null) {
            return null;
        }
        Map<String, Object> data = summaryOf(row);
        data.put("extractedText", row.extractedText());
        List<Map<String, Object>> chunks = jdbc.queryForList(
                "SELECT chunk_key, locator, content, dim FROM knowledge_media_chunk "
                        + "WHERE asset_id = ? ORDER BY id", assetId);
        List<Map<String, Object>> chunkItems = new ArrayList<>(chunks.size());
        for (Map<String, Object> chunk : chunks) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", chunk.get("chunk_key"));
            item.put("locator", chunk.get("locator"));
            item.put("chars", chunk.get("content") == null ? 0 : String.valueOf(chunk.get("content")).length());
            item.put("vectorReady", toInt(chunk.get("dim")) > 0);
            chunkItems.add(item);
        }
        data.put("chunkCount", chunkItems.size());
        data.put("chunks", chunkItems);
        return data;
    }

    /** 统计：各类型 / 各状态数量与能力可用性，供管理端判断环境是否齐备 */
    public Map<String, Object> stats() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", count("SELECT COUNT(*) FROM knowledge_media_asset"));
        data.put("byKind", groupCount("SELECT media_kind, COUNT(*) AS total "
                + "FROM knowledge_media_asset GROUP BY media_kind", "media_kind"));
        data.put("byStatus", groupCount("SELECT status, COUNT(*) AS total "
                + "FROM knowledge_media_asset GROUP BY status", "status"));
        data.put("ffmpegAvailable", ffmpegTool.available());
        data.put("ffprobeAvailable", ffmpegTool.probeAvailable());
        data.put("vectorStore", vectorStore.stats());
        return data;
    }

    /* ------------------------------------------------------------------ */
    /* 内部实现                                                            */
    /* ------------------------------------------------------------------ */

    private MediaExtractor extractorFor(MediaKind kind) {
        if (kind == null) {
            return null;
        }
        for (MediaExtractor extractor : extractors) {
            if (extractor.kind() == kind) {
                return extractor;
            }
        }
        return null;
    }

    private Long insertAsset(MediaKind kind, String fileName, Path target, String sha256,
                             MultipartFile file, String title, String note,
                             Long uploadedBy, String uploadedName) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO knowledge_media_asset (title, note, file_name, stored_path, mime_type, "
                            + "media_kind, file_size, content_sha256, status, uploaded_by, uploaded_name) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, resolveTitle(title, fileName));
            ps.setString(2, truncate(note, MAX_NOTE_CHARS));
            ps.setString(3, fileName);
            ps.setString(4, target.toAbsolutePath().toString());
            ps.setString(5, file.getContentType());
            ps.setString(6, kind.name());
            ps.setLong(7, file.getSize());
            ps.setString(8, sha256);
            ps.setString(9, STATUS_PENDING);
            ps.setObject(10, uploadedBy);
            ps.setString(11, uploadedName);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("媒体资产登记失败：未取得自增主键");
        }
        return key.longValue();
    }

    /** 磁盘文件丢失时复用已有记录：重新落盘并把状态复位成待处理 */
    private void rebindAsset(long assetId, MediaKind kind, String fileName, Path target, MultipartFile file,
                             String title, String note, Long uploadedBy, String uploadedName) {
        jdbc.update("UPDATE knowledge_media_asset SET title = ?, note = ?, file_name = ?, stored_path = ?, "
                        + "mime_type = ?, media_kind = ?, file_size = ?, status = ?, extractor = '', "
                        + "extracted_text = '', error_message = '', duration_seconds = NULL, segment_count = 0, "
                        + "uploaded_by = ?, uploaded_name = ? WHERE id = ?",
                resolveTitle(title, fileName), truncate(note, MAX_NOTE_CHARS), fileName,
                target.toAbsolutePath().toString(), file.getContentType(), kind.name(), file.getSize(),
                STATUS_PENDING, uploadedBy, uploadedName, assetId);
    }

    private void updateAsset(Long assetId, String status, String extractor, String extractedText,
                             String errorMessage, Integer durationSeconds, int segmentCount) {
        jdbc.update("UPDATE knowledge_media_asset SET status = ?, extractor = ?, extracted_text = ?, "
                        + "error_message = ?, duration_seconds = ?, segment_count = ? WHERE id = ?",
                status, extractor, extractedText, truncate(errorMessage, MAX_NOTE_CHARS),
                durationSeconds, segmentCount, assetId);
    }

    private void markFailed(Long assetId, String message, String extractor) {
        jdbc.update("UPDATE knowledge_media_asset SET status = ?, extractor = ?, extracted_text = '', "
                        + "error_message = ?, segment_count = 0 WHERE id = ?",
                STATUS_FAILED, extractor, truncate(message, MAX_NOTE_CHARS), assetId);
    }

    private AssetRow findById(Long assetId) {
        List<AssetRow> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM knowledge_media_asset WHERE id = ?",
                ROW_MAPPER, assetId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private AssetRow findBySha256(String sha256) {
        List<AssetRow> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM knowledge_media_asset WHERE content_sha256 = ?",
                ROW_MAPPER, sha256);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Path store(MediaKind kind, String extension, MultipartFile file) throws IOException {
        Path dir = uploadRoot().resolve("knowledge-media").resolve(kind.name().toLowerCase(Locale.ROOT));
        Files.createDirectories(dir);
        Path target = dir.resolve(UUID.randomUUID() + "." + extension).toAbsolutePath();
        file.transferTo(target.toFile());
        return target;
    }

    private Path uploadRoot() {
        return (uploadDir == null || uploadDir.isBlank())
                ? Paths.get(System.getProperty("java.io.tmpdir"), "media")
                : Paths.get(uploadDir);
    }

    private static String sha256(MultipartFile file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("无法初始化内容指纹算法", e);
        }
        byte[] buffer = new byte[8192];
        try (InputStream input = file.getInputStream()) {
            int read;
            while ((read = input.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private Map<String, Object> summaryOf(AssetRow row) {
        if (row == null) {
            return Map.of();
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", row.id());
        item.put("title", row.title());
        item.put("note", row.note());
        item.put("fileName", row.fileName());
        item.put("mimeType", row.mimeType());
        item.put("mediaKind", row.mediaKind());
        item.put("fileSize", row.fileSize());
        item.put("status", row.status());
        item.put("extractor", row.extractor());
        item.put("errorMessage", row.errorMessage());
        item.put("durationSeconds", row.durationSeconds());
        item.put("segmentCount", row.segmentCount());
        item.put("uploadedName", row.uploadedName());
        item.put("createdAt", row.createdAt());
        item.put("updatedAt", row.updatedAt());
        return item;
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private Map<String, Long> groupCount(String sql, String keyColumn) {
        Map<String, Long> result = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(sql)) {
            Object total = row.get("total");
            result.put(String.valueOf(row.get(keyColumn)),
                    total instanceof Number number ? number.longValue() : 0L);
        }
        return result;
    }

    private static int toInt(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static String resolveTitle(String title, String fileName) {
        String candidate = title == null || title.isBlank() ? fileName : title.trim();
        return truncate(candidate, MAX_TITLE_CHARS);
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static String appendReason(String existing, String extra) {
        if (existing == null || existing.isBlank()) {
            return extra;
        }
        return existing + "；" + extra;
    }

    /** 只保留文件名本身，去掉客户端可能带上的目录片段，防止路径穿越 */
    private static String originalName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "未命名媒体";
        }
        String name = Paths.get(fileName.replace('\\', '/')).getFileName().toString();
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) {
            return "未命名媒体";
        }
        return name.length() > 200 ? name.substring(name.length() - 200) : name;
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("媒体文件删除失败（{}）：{}", file, e.getMessage());
        }
    }

    private static final RowMapper<AssetRow> ROW_MAPPER = (rs, rowNum) -> new AssetRow(
            rs.getLong("id"),
            text(rs, "title"),
            text(rs, "note"),
            text(rs, "file_name"),
            text(rs, "stored_path"),
            text(rs, "mime_type"),
            text(rs, "media_kind"),
            rs.getLong("file_size"),
            text(rs, "content_sha256"),
            text(rs, "status"),
            text(rs, "extractor"),
            text(rs, "extracted_text"),
            text(rs, "error_message"),
            intOrNull(rs, "duration_seconds"),
            rs.getInt("segment_count"),
            longOrNull(rs, "uploaded_by"),
            text(rs, "uploaded_name"),
            text(rs, "created_at"),
            text(rs, "updated_at"));

    private static String text(ResultSet rs, String column) throws SQLException {
        String value = rs.getString(column);
        return value == null ? "" : value;
    }

    private static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    /** 资产行 */
    private record AssetRow(long id, String title, String note, String fileName, String storedPath,
                            String mimeType, String mediaKind, long fileSize, String contentSha256,
                            String status, String extractor, String extractedText, String errorMessage,
                            Integer durationSeconds, int segmentCount, Long uploadedBy, String uploadedName,
                            String createdAt, String updatedAt) {
    }

    /**
     * 上传入库结果。
     *
     * @param accepted   是否已登记（校验通过）；校验失败时为 {@code false}
     * @param duplicated 是否命中同内容去重
     * @param message    校验失败或去重提示
     * @param asset      资产概要
     */
    public record UploadOutcome(boolean accepted, boolean duplicated, String message, Map<String, Object> asset) {

        static UploadOutcome rejected(String message) {
            return new UploadOutcome(false, false, message, Map.of());
        }

        static UploadOutcome accepted(Map<String, Object> asset) {
            return new UploadOutcome(true, false, "", asset);
        }

        static UploadOutcome duplicated(Map<String, Object> asset, String message) {
            return new UploadOutcome(true, true, message, asset);
        }
    }
}
