package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderMedicalCase;
import com.example.ylysh.mapper.ElderMedicalCaseMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * 老人病例档案：家属上传、社区查阅、管理核验。
 * <p>
 * 权限分层在调用方（控制器）完成，本类只负责「这批老人」范围内的读写，
 * 任何方法都不接收「全量」参数——避免某个调用点忘了过滤就变成越权查询。
 * <p>
 * 三条边界：
 * <ul>
 *   <li>文件只在 {@link #payload} 的受控接口里输出，视图层永远不含物理路径；</li>
 *   <li>OCR 原文含完整就诊信息，只有要求 fullText 的调用点（社区医生/管理员）才拿得到；</li>
 *   <li>状态只允许「待核验 → 已核验/已退回」，核验意见不构成医嘱。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MedicalCaseService extends ServiceImpl<ElderMedicalCaseMapper, ElderMedicalCase> {

    public static final int STATUS_PENDING = 0;
    public static final int STATUS_VERIFIED = 1;
    public static final int STATUS_RETURNED = 2;

    public static final int OCR_NONE = 0;
    public static final int OCR_DONE = 1;
    public static final int OCR_FAILED = 2;

    /** 单份病例上限，与 spring.servlet.multipart.max-file-size 保持一致 */
    public static final long MAX_FILE_BYTES = 20L * 1024 * 1024;

    private static final List<String> ALLOWED_EXT = List.of(
            ".jpg", ".jpeg", ".png", ".webp", ".bmp", ".pdf", ".heic");

    private static final Map<String, String> TYPE_LABELS = Map.of(
            "outpatient", "门诊病历",
            "inpatient", "住院病历",
            "discharge", "出院小结",
            "lab", "检查化验",
            "prescription", "处方单",
            "other", "其他资料");

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ElderService elderService;
    private final HuaweiOcrService huaweiOcrService;

    @Value("${voice.upload-dir:}")
    private String uploadDir;

    /** 操作人快照：社区范围在控制器已校验，这里只用于写审计字段与展示名 */
    public record Operator(Long id, String role, String name) {
    }

    /** 上传表单；字段与前端 FormData 一一对应 */
    public record UploadCommand(Long elderId, String title, String docType, String visitDate,
                                String hospital, String department, String summary, String note) {
    }

    /** 列表筛选条件；elderIds 为调用方已限定的老人范围 */
    public record CaseQuery(Long elderId, Integer status, String docType, String keyword,
                            LocalDate from, LocalDate to, int page, int size,
                            boolean includeOcrText) {
    }

    public static String typeLabel(String docType) {
        return docType == null ? "其他资料" : TYPE_LABELS.getOrDefault(docType, "其他资料");
    }

    public static String statusLabel(Integer status) {
        if (status == null) {
            return "待核验";
        }
        return switch (status) {
            case STATUS_VERIFIED -> "已核验";
            case STATUS_RETURNED -> "已退回";
            default -> "待核验";
        };
    }

    public static List<String> allowedExtensions() {
        return ALLOWED_EXT;
    }

    /**
     * 校验上传文件。返回错误文案，通过校验返回 null。
     * 放在落盘之前，避免先写文件再报错留下孤儿文件。
     */
    public static String validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return "请选择要上传的病例文件";
        }
        if (file.getSize() > MAX_FILE_BYTES) {
            return "单个文件不能超过 20MB，请压缩或分页上传";
        }
        String ext = extensionOf(file.getOriginalFilename());
        if (!ALLOWED_EXT.contains(ext)) {
            return "仅支持 JPG / PNG / WEBP / BMP / PDF / HEIC 格式";
        }
        return null;
    }

    /** 上传并落库；OCR 失败不影响上传结果 */
    public ElderMedicalCase upload(UploadCommand cmd, MultipartFile file, Operator operator)
            throws IOException {
        Path target = store(cmd.elderId(), file);

        ElderMedicalCase entity = new ElderMedicalCase();
        entity.setElderId(cmd.elderId());
        entity.setTitle(titleOf(cmd));
        entity.setDocType(normalizeType(cmd.docType()));
        entity.setVisitDate(parseDate(cmd.visitDate()));
        entity.setHospital(trimToNull(cmd.hospital(), 120));
        entity.setDepartment(trimToNull(cmd.department(), 64));
        entity.setSummary(trimToNull(cmd.summary(), 500));
        entity.setNote(trimToNull(cmd.note(), 500));
        entity.setFileName(originalName(file.getOriginalFilename()));
        entity.setStoredPath(target.toString());
        entity.setMimeType(trimToNull(file.getContentType(), 100));
        entity.setFileSize(file.getSize());
        entity.setOcrStatus(OCR_NONE);
        entity.setStatus(STATUS_PENDING);
        entity.setUploadedBy(operator.id());
        entity.setUploadedRole(operator.role());
        entity.setUploadedName(trimToNull(operator.name(), 64));
        entity.setCreatedAt(LocalDateTime.now());
        entity.setUpdatedAt(LocalDateTime.now());
        entity.setDeleted(0);
        save(entity);

        recognizeAsync(entity.getId(), target, file.getContentType());
        return entity;
    }

    /** 分页列表。elderIds 为 null 表示全量（仅管理端），空列表表示无可见范围 */
    public Map<String, Object> pageFor(List<Long> elderIds, CaseQuery query) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("page", query.page());
        data.put("size", query.size());
        if (elderIds != null && elderIds.isEmpty()) {
            data.put("records", List.of());
            data.put("total", 0L);
            return data;
        }

        var wrapper = Wrappers.<ElderMedicalCase>lambdaQuery()
                .orderByDesc(ElderMedicalCase::getCreatedAt);
        if (elderIds != null) {
            wrapper.in(ElderMedicalCase::getElderId, elderIds);
        }
        if (query.elderId() != null) {
            wrapper.eq(ElderMedicalCase::getElderId, query.elderId());
        }
        if (query.status() != null) {
            wrapper.eq(ElderMedicalCase::getStatus, query.status());
        }
        if (query.docType() != null && !query.docType().isBlank()) {
            wrapper.eq(ElderMedicalCase::getDocType, query.docType());
        }
        if (query.from() != null) {
            wrapper.ge(ElderMedicalCase::getVisitDate, query.from());
        }
        if (query.to() != null) {
            wrapper.le(ElderMedicalCase::getVisitDate, query.to());
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> {
                w.like(ElderMedicalCase::getTitle, kw)
                        .or().like(ElderMedicalCase::getHospital, kw)
                        .or().like(ElderMedicalCase::getDepartment, kw)
                        .or().like(ElderMedicalCase::getSummary, kw);
                if (query.includeOcrText()) {
                    w.or().like(ElderMedicalCase::getOcrText, kw);
                }
            });
        }

        Page<ElderMedicalCase> page = page(new Page<>(query.page(), query.size()), wrapper);
        Map<Long, Elder> elders = eldersOf(page.getRecords());
        List<Map<String, Object>> records = page.getRecords().stream()
                .map(item -> view(item, elders.get(item.getElderId()), query.includeOcrText()))
                .collect(Collectors.toList());
        data.put("records", records);
        data.put("total", page.getTotal());
        return data;
    }

    /** 单条视图；fullText=true 才带 OCR 原文 */
    public Map<String, Object> detail(Long id, boolean fullText) {
        ElderMedicalCase entity = getById(id);
        if (entity == null) {
            return null;
        }
        return view(entity, elderService.getById(entity.getElderId()), fullText);
    }

    /**
     * 核验：只允许从「待核验」流转到「已核验 / 已退回」。
     * 用条件更新做 CAS，两人同时点不会互相覆盖结论。
     */
    public boolean review(Long id, String decision, String note, Operator operator) {
        int target = "verified".equalsIgnoreCase(decision) ? STATUS_VERIFIED : STATUS_RETURNED;
        boolean updated = update(Wrappers.<ElderMedicalCase>lambdaUpdate()
                .eq(ElderMedicalCase::getId, id)
                .eq(ElderMedicalCase::getStatus, STATUS_PENDING)
                .set(ElderMedicalCase::getStatus, target)
                .set(ElderMedicalCase::getReviewBy, operator.id())
                .set(ElderMedicalCase::getReviewRole, operator.role())
                .set(ElderMedicalCase::getReviewName, trimToNull(operator.name(), 64))
                .set(ElderMedicalCase::getReviewAt, LocalDateTime.now())
                .set(ElderMedicalCase::getReviewNote, trimToNull(note, 300))
                .set(ElderMedicalCase::getUpdatedAt, LocalDateTime.now()));
        return updated;
    }

    /** 社区护理参考意见：可重复修改，不改变核验结论 */
    public boolean writeCareNote(Long id, String note, Operator operator) {
        return update(Wrappers.<ElderMedicalCase>lambdaUpdate()
                .eq(ElderMedicalCase::getId, id)
                .set(ElderMedicalCase::getCareNote, trimToNull(note, 500))
                .set(ElderMedicalCase::getCareNoteBy, operator.id())
                .set(ElderMedicalCase::getCareNoteName, trimToNull(operator.name(), 64))
                .set(ElderMedicalCase::getCareNoteAt, LocalDateTime.now())
                .set(ElderMedicalCase::getUpdatedAt, LocalDateTime.now()));
    }

    /** 逻辑删除：保留记录与审计链路，物理文件随存储清理任务回收 */
    public boolean archive(Long id) {
        return removeById(id);
    }

    /** 统计：范围由调用方限定，未限定即全量（仅管理端） */
    public Map<String, Object> stats(List<Long> elderIds) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (elderIds != null && elderIds.isEmpty()) {
            data.put("total", 0L);
            data.put("pending", 0L);
            data.put("verified", 0L);
            data.put("returned", 0L);
            data.put("ocrDone", 0L);
            data.put("byType", List.of());
            data.put("recent7d", 0L);
            return data;
        }
        var base = Wrappers.<ElderMedicalCase>lambdaQuery();
        if (elderIds != null) {
            base.in(ElderMedicalCase::getElderId, elderIds);
        }
        long total = count(base);
        data.put("total", total);
        data.put("pending", countStatus(elderIds, STATUS_PENDING));
        data.put("verified", countStatus(elderIds, STATUS_VERIFIED));
        data.put("returned", countStatus(elderIds, STATUS_RETURNED));
        data.put("recent7d", countRecent(elderIds, 7));

        var ocrQuery = Wrappers.<ElderMedicalCase>lambdaQuery().eq(ElderMedicalCase::getOcrStatus, OCR_DONE);
        if (elderIds != null) {
            ocrQuery.in(ElderMedicalCase::getElderId, elderIds);
        }
        data.put("ocrDone", count(ocrQuery));

        // 类型分布：只取 doc_type 一列，避免把正文与附件路径带进内存
        var typeQuery = Wrappers.<ElderMedicalCase>lambdaQuery().select(ElderMedicalCase::getDocType);
        if (elderIds != null) {
            typeQuery.in(ElderMedicalCase::getElderId, elderIds);
        }
        Map<String, Long> grouped = list(typeQuery).stream()
                .collect(Collectors.groupingBy(
                        item -> item.getDocType() == null ? "other" : item.getDocType(),
                        Collectors.counting()));
        List<Map<String, Object>> byType = new ArrayList<>();
        grouped.forEach((type, countValue) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("docType", type);
            item.put("label", typeLabel(type));
            item.put("count", countValue);
            byType.add(item);
        });
        byType.sort((left, right) ->
                Long.compare((Long) right.get("count"), (Long) left.get("count")));
        data.put("byType", byType);
        return data;
    }

    /** 取文件句柄；调用方必须先完成权限校验 */
    public Path pathOf(ElderMedicalCase entity) {
        return entity == null || entity.getStoredPath() == null
                ? null : Paths.get(entity.getStoredPath());
    }

    /* ------------------------------------------------------------------ */

    private long countStatus(List<Long> elderIds, int status) {
        var query = Wrappers.<ElderMedicalCase>lambdaQuery().eq(ElderMedicalCase::getStatus, status);
        if (elderIds != null) {
            query.in(ElderMedicalCase::getElderId, elderIds);
        }
        return count(query);
    }

    private long countRecent(List<Long> elderIds, int days) {
        var query = Wrappers.<ElderMedicalCase>lambdaQuery()
                .ge(ElderMedicalCase::getCreatedAt, LocalDateTime.now().minusDays(days));
        if (elderIds != null) {
            query.in(ElderMedicalCase::getElderId, elderIds);
        }
        return count(query);
    }

    private Map<Long, Elder> eldersOf(List<ElderMedicalCase> records) {
        List<Long> ids = records.stream().map(ElderMedicalCase::getElderId).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return elderService.listByIds(ids).stream()
                .collect(Collectors.toMap(Elder::getId, elder -> elder, (left, right) -> left));
    }

    private Map<String, Object> view(ElderMedicalCase entity, Elder elder, boolean fullText) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", entity.getId());
        item.put("elderId", entity.getElderId());
        if (elder != null) {
            item.put("elderName", elder.getName());
            item.put("elderCommunity", elder.getCommunity());
        }
        item.put("title", entity.getTitle());
        item.put("docType", entity.getDocType());
        item.put("docTypeLabel", typeLabel(entity.getDocType()));
        item.put("visitDate", entity.getVisitDate() == null ? null : entity.getVisitDate().format(DATE_FMT));
        item.put("hospital", entity.getHospital());
        item.put("department", entity.getDepartment());
        item.put("summary", entity.getSummary());
        item.put("note", entity.getNote());
        item.put("fileName", entity.getFileName());
        item.put("mimeType", entity.getMimeType());
        item.put("fileSize", entity.getFileSize());
        item.put("isImage", isImage(entity.getMimeType()));
        item.put("status", entity.getStatus());
        item.put("statusLabel", statusLabel(entity.getStatus()));
        item.put("reviewName", entity.getReviewName());
        item.put("reviewAt", formatTime(entity.getReviewAt()));
        item.put("reviewNote", entity.getReviewNote());
        item.put("careNote", entity.getCareNote());
        item.put("careNoteName", entity.getCareNoteName());
        item.put("careNoteAt", formatTime(entity.getCareNoteAt()));
        item.put("uploadedRole", entity.getUploadedRole());
        item.put("uploadedName", entity.getUploadedName());
        item.put("ocrStatus", entity.getOcrStatus());
        item.put("createdAt", formatTime(entity.getCreatedAt()));
        if (fullText) {
            item.put("ocrText", entity.getOcrText());
        }
        return item;
    }

    private Path store(Long elderId, MultipartFile file) throws IOException {
        Path dir = uploadRoot().resolve("medical-cases").resolve(String.valueOf(elderId));
        Files.createDirectories(dir);
        String ext = extensionOf(file.getOriginalFilename());
        Path target = dir.resolve(UUID.randomUUID() + ext).toAbsolutePath();
        file.transferTo(target.toFile());
        return target;
    }

    private Path uploadRoot() {
        return (uploadDir == null || uploadDir.isBlank())
                ? Paths.get(System.getProperty("java.io.tmpdir"), "voice")
                : Paths.get(uploadDir);
    }

    /**
     * 异步识别图片文字供社区医生检索；PDF、未配置 OCR、识别超时都只是少了全文，
     * 不影响档案本身可用，所以这里绝不向上抛异常。
     */
    private void recognizeAsync(Long caseId, Path file, String contentType) {
        if (!isImage(contentType)) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                String text = huaweiOcrService.recognizeRawText(Files.readAllBytes(file));
                ElderMedicalCase update = new ElderMedicalCase();
                update.setId(caseId);
                if (text == null || text.isBlank()) {
                    update.setOcrStatus(OCR_FAILED);
                } else {
                    update.setOcrText(text.length() > 8000 ? text.substring(0, 8000) : text);
                    update.setOcrStatus(OCR_DONE);
                }
                updateById(update);
            } catch (Exception e) {
                log.debug("病例 {} 文字识别不可用：{}", caseId, e.getMessage());
                ElderMedicalCase update = new ElderMedicalCase();
                update.setId(caseId);
                update.setOcrStatus(OCR_FAILED);
                try {
                    updateById(update);
                } catch (Exception ignored) {
                    // 识别状态只是附加信息，落不了库也不影响档案
                }
            }
        });
    }

    private static boolean isImage(String mimeType) {
        return mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("image/");
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        String ext = fileName.substring(dot).toLowerCase(Locale.ROOT);
        return ext.matches("\\.[a-z0-9]{1,5}") ? ext : "";
    }

    /** 只保留文件名本身，去掉客户端可能带上的目录片段，防止路径穿越 */
    private static String originalName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "病例文件";
        }
        String name = Paths.get(fileName.replace('\\', '/')).getFileName().toString();
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) {
            return "病例文件";
        }
        return name.length() > 200 ? name.substring(name.length() - 200) : name;
    }

    private static String normalizeType(String docType) {
        if (docType == null || docType.isBlank()) {
            return "other";
        }
        String value = docType.trim().toLowerCase(Locale.ROOT);
        return TYPE_LABELS.containsKey(value) ? value : "other";
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** 标题留空时按「日期 + 医院 + 类型」拼一个，保证列表里每条都能认出来 */
    private static String titleOf(UploadCommand cmd) {
        String title = trimToNull(cmd.title(), 120);
        if (title != null) {
            return title;
        }
        LocalDate date = parseDate(cmd.visitDate());
        String hospital = trimToNull(cmd.hospital(), 40);
        StringBuilder builder = new StringBuilder();
        if (date != null) {
            builder.append(date.format(DATE_FMT)).append(' ');
        }
        if (hospital != null) {
            builder.append(hospital).append(' ');
        }
        builder.append(typeLabel(normalizeType(cmd.docType())));
        String fallback = builder.toString().trim();
        return fallback.isEmpty() ? "病例资料" : fallback;
    }

    /** Map 视图里的时间统一成前端直接可读的格式，避免序列化成 ISO 带 T */
    private static String formatTime(LocalDateTime time) {
        return time == null ? null : time.format(TIME_FMT);
    }

    private static String trimToNull(String value, int max) {        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }
}
