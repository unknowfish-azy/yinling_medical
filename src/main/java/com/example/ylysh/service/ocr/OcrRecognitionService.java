package com.example.ylysh.service.ocr;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.OcrFieldConfirmation;
import com.example.ylysh.entity.OcrRecognition;
import com.example.ylysh.mapper.OcrFieldConfirmationMapper;
import com.example.ylysh.mapper.OcrRecognitionMapper;
import com.example.ylysh.service.AuditLogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * OCR 识别任务与字段确认。
 * <p>
 * 关键约束：
 * <ul>
 *   <li>识别结果一律落库，低置信度字段 100% 进入待确认状态，不因"看起来认识"而跳过；</li>
 *   <li>人工确认保留原值、归一值、修正值、操作人与时间，已确认字段不允许就地改写；</li>
 *   <li>OCR 与确认结果都不会自动写入或启用用药计划，创建计划仍需用户显式操作；</li>
 *   <li>药品标准化只返回可解释的命中结果，未命中标记 {@code UNSTANDARDIZED}。</li>
 * </ul>
 */
@Slf4j
@Service
public class OcrRecognitionService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private static final Set<String> DECIDED_STATUSES = Set.of(
            OcrFieldConfirmation.STATUS_CONFIRMED,
            OcrFieldConfirmation.STATUS_CORRECTED,
            OcrFieldConfirmation.STATUS_REJECTED
    );

    private static final int MAX_VALUE_LENGTH = 128;
    private static final int MAX_REMARK_LENGTH = 255;
    private static final int MAX_WARNING_LENGTH = 500;

    private final OcrRecognitionMapper recognitionMapper;
    private final OcrFieldConfirmationMapper fieldMapper;
    private final DrugStandardizationService standardizationService;
    private final AuditLogService auditLogService;

    private final OcrProperties properties;

    public OcrRecognitionService(OcrRecognitionMapper recognitionMapper,
                                 OcrFieldConfirmationMapper fieldMapper,
                                 DrugStandardizationService standardizationService,
                                 AuditLogService auditLogService,
                                 OcrProperties properties) {
        this.recognitionMapper = recognitionMapper;
        this.fieldMapper = fieldMapper;
        this.standardizationService = standardizationService;
        this.auditLogService = auditLogService;
        this.properties = properties;
    }

    /** 测试用：直接给定阈值，等价于对应配置 */
    OcrRecognitionService(OcrRecognitionMapper recognitionMapper,
                          OcrFieldConfirmationMapper fieldMapper,
                          DrugStandardizationService standardizationService,
                          AuditLogService auditLogService,
                          double autoAcceptConfidence, double reviewConfidence) {
        this(recognitionMapper, fieldMapper, standardizationService, auditLogService,
                propertiesOf(autoAcceptConfidence, reviewConfidence));
    }

    private static OcrProperties propertiesOf(double autoAcceptConfidence, double reviewConfidence) {
        OcrProperties properties = new OcrProperties();
        properties.getConfidence().setAutoAccept(autoAcceptConfidence);
        properties.getConfidence().setReview(reviewConfidence);
        return properties;
    }

    private double reviewConfidence() {
        return clamp(properties.getConfidence().getReview(), 0D, 1D, 0.75D);
    }

    private double autoAcceptConfidence() {
        return clamp(properties.getConfidence().getAutoAccept(), reviewConfidence(), 1D, 0.90D);
    }

    /** 落库一次识别任务及字段确认明细 */
    @Transactional
    public OcrRecognitionView recognize(Long elderId, OcrStructuredDocument document,
                                        Long operatorId, String operatorRole) {
        if (elderId == null) {
            throw new IllegalArgumentException("老人ID不能为空");
        }
        if (document == null) {
            throw new IllegalArgumentException("OCR 识别结果不能为空");
        }

        LocalDateTime now = LocalDateTime.now();
        String recognitionId = "OCR-" + LocalDate.now().format(DAY) + "-"
                + UUID.randomUUID().toString().substring(0, 8);

        OcrRecognition recognition = new OcrRecognition();
        recognition.setRecognitionId(recognitionId);
        recognition.setElderId(elderId);
        recognition.setDocumentType(document.documentType());
        recognition.setDocumentTypeConfidence(document.documentTypeConfidence());
        recognition.setImageWidth(document.imageWidth());
        recognition.setImageHeight(document.imageHeight());
        recognition.setBlockCount(document.blocks().size());
        recognition.setWarningText(truncate(String.join("|", document.warnings()), MAX_WARNING_LENGTH));
        recognition.setCreatedBy(operatorId);
        recognition.setCreatedRole(operatorRole);
        recognition.setCreatedAt(now);

        List<OcrFieldConfirmation> fields = new ArrayList<>();
        for (OcrStructuredDocument.Field field : document.fields()) {
            if (field == null || field.key() == null || field.key().isBlank()) {
                continue;
            }
            fields.add(toField(recognitionId, elderId, field, now));
        }
        recognition.setReviewStatus(resolveRecognitionStatus(fields));

        recognitionMapper.insert(recognition);
        for (OcrFieldConfirmation field : fields) {
            fieldMapper.insert(field);
        }
        log.debug("OCR 识别任务已落库：recognitionId={}，elderId={}，fields={}，status={}",
                recognitionId, elderId, fields.size(), recognition.getReviewStatus());
        return new OcrRecognitionView(recognition, fields);
    }

    /** 识别任务详情 */
    public OcrRecognitionView get(String recognitionId) {
        OcrRecognition recognition = requireRecognition(recognitionId);
        return new OcrRecognitionView(recognition, fieldsOf(recognitionId));
    }

    /** 待人工确认队列，按创建时间倒序 */
    public List<OcrRecognition> pending(Long elderId) {
        if (elderId == null) {
            throw new IllegalArgumentException("老人ID不能为空");
        }
        return recognitionMapper.selectList(Wrappers.<OcrRecognition>lambdaQuery()
                .eq(OcrRecognition::getElderId, elderId)
                .eq(OcrRecognition::getReviewStatus, OcrRecognition.STATUS_PENDING_REVIEW)
                .orderByDesc(OcrRecognition::getCreatedAt)
                .orderByDesc(OcrRecognition::getId));
    }

    /**
     * 人工确认字段。
     * <p>
     * 重复提交相同结论视为幂等，不重复写库；已确认字段被改成不同结论时拒绝，
     * 需要纠正应新建识别任务，避免历史结论被静默覆盖。
     */
    @Transactional
    public OcrRecognitionView confirm(String recognitionId, List<OcrFieldDecision> decisions,
                                      Long operatorId, String operatorRole) {
        OcrRecognition recognition = requireRecognition(recognitionId);
        if (OcrRecognition.STATUS_EMPTY.equals(recognition.getReviewStatus())) {
            throw new IllegalStateException("该识别任务没有可确认字段");
        }
        if (decisions == null || decisions.isEmpty()) {
            throw new IllegalArgumentException("请至少提交一个字段的确认结果");
        }

        List<OcrFieldConfirmation> fields = fieldsOf(recognitionId);
        Map<String, OcrFieldConfirmation> index = new LinkedHashMap<>();
        for (OcrFieldConfirmation field : fields) {
            index.put(field.getFieldKey(), field);
        }

        LocalDateTime now = LocalDateTime.now();
        int confirmed = 0;
        int corrected = 0;
        int rejected = 0;
        for (OcrFieldDecision decision : decisions) {
            if (decision == null || decision.fieldKey() == null || decision.fieldKey().isBlank()) {
                throw new IllegalArgumentException("确认字段不能为空");
            }
            OcrFieldConfirmation field = index.get(decision.fieldKey());
            if (field == null) {
                throw new IllegalArgumentException("识别结果中不存在字段：" + decision.fieldKey());
            }
            if (alreadyDecidedWithSameResult(field, decision)) {
                continue;
            }
            applyDecision(field, decision, operatorId, operatorRole, now);
            if (OcrFieldConfirmation.STATUS_REJECTED.equals(field.getStatus())) {
                rejected++;
            } else if (OcrFieldConfirmation.STATUS_CORRECTED.equals(field.getStatus())) {
                corrected++;
            } else {
                confirmed++;
            }
        }

        recognition.setReviewStatus(resolveRecognitionStatus(index.values()));
        recognition.setUpdatedAt(now);
        recognitionMapper.updateById(recognition);

        auditLogService.record("ocr.field.confirm", "ocr_recognition", recognitionId,
                "confirmed=" + confirmed + ",corrected=" + corrected + ",rejected=" + rejected,
                recognition.getElderId());
        return new OcrRecognitionView(recognition, new ArrayList<>(index.values()));
    }

    private OcrFieldConfirmation toField(String recognitionId, Long elderId,
                                         OcrStructuredDocument.Field field, LocalDateTime now) {
        OcrFieldConfirmation row = new OcrFieldConfirmation();
        row.setRecognitionId(recognitionId);
        row.setElderId(elderId);
        row.setFieldKey(field.key());
        row.setFieldLabel(field.label() == null ? field.key() : field.label());
        row.setRawValue(truncate(field.value(), MAX_VALUE_LENGTH * 2));
        row.setNormalizedValue(truncate(field.normalizedValue(), MAX_VALUE_LENGTH));
        row.setConfidence(field.confidence());
        row.setSourceBlockIds(joinIds(field.sourceBlockIds()));
        row.setRegionX(field.x());
        row.setRegionY(field.y());
        row.setRegionWidth(field.width());
        row.setRegionHeight(field.height());

        boolean highConfidence = field.confidence() >= autoAcceptConfidence();
        row.setStatus(highConfidence
                ? OcrFieldConfirmation.STATUS_AUTO_ACCEPTED
                : OcrFieldConfirmation.STATUS_PENDING);
        row.setRequiresReview(!highConfidence);
        row.setCreatedAt(now);

        if (OcrFieldConfirmation.FIELD_DRUG_NAME.equals(field.key())) {
            applyStandardization(row, field.normalizedValue());
        }
        return row;
    }

    private void applyDecision(OcrFieldConfirmation field, OcrFieldDecision decision,
                               Long operatorId, String operatorRole, LocalDateTime now) {
        String status = field.getStatus();
        if (!OcrFieldConfirmation.STATUS_PENDING.equals(status)
                && !OcrFieldConfirmation.STATUS_AUTO_ACCEPTED.equals(status)) {
            throw new IllegalStateException("字段「" + field.getFieldLabel()
                    + "」已确认，不能修改；如需纠正请新建识别任务");
        }

        if (decision.rejected()) {
            field.setStatus(OcrFieldConfirmation.STATUS_REJECTED);
            field.setConfirmedValue(null);
            field.setStandardizedName(null);
            field.setIngredient(null);
            field.setStandardizationStatus(null);
        } else {
            String target = resolveTargetValue(field, decision);
            if (target.isBlank()) {
                throw new IllegalArgumentException("字段「" + field.getFieldLabel() + "」的确认值不能为空");
            }
            if (target.length() > MAX_VALUE_LENGTH) {
                throw new IllegalArgumentException("字段「" + field.getFieldLabel() + "」的确认值不能超过 "
                        + MAX_VALUE_LENGTH + " 个字符");
            }
            boolean changed = !normalize(target).equals(normalize(defaultValueOf(field)));
            field.setStatus(changed
                    ? OcrFieldConfirmation.STATUS_CORRECTED
                    : OcrFieldConfirmation.STATUS_CONFIRMED);
            field.setConfirmedValue(target);
            if (OcrFieldConfirmation.FIELD_DRUG_NAME.equals(field.getFieldKey())) {
                applyStandardization(field, target);
            }
        }

        field.setRequiresReview(false);
        field.setConfirmedBy(operatorId);
        field.setConfirmedRole(operatorRole);
        field.setConfirmedAt(now);
        field.setRemark(truncate(decision.remark(), MAX_REMARK_LENGTH));
        field.setUpdatedAt(now);
        fieldMapper.updateById(field);
    }

    /** 重复提交相同结论视为幂等；结论不同则由调用方按"已确认不可覆盖"拒绝 */
    private boolean alreadyDecidedWithSameResult(OcrFieldConfirmation field, OcrFieldDecision decision) {
        if (!DECIDED_STATUSES.contains(field.getStatus())) {
            return false;
        }
        if (decision.rejected()) {
            return OcrFieldConfirmation.STATUS_REJECTED.equals(field.getStatus());
        }
        if (OcrFieldConfirmation.STATUS_REJECTED.equals(field.getStatus())) {
            return false;
        }
        return normalize(resolveTargetValue(field, decision))
                .equals(normalize(field.getConfirmedValue()));
    }

    private String resolveTargetValue(OcrFieldConfirmation field, OcrFieldDecision decision) {
        String corrected = decision.correctedValue() == null ? "" : decision.correctedValue().trim();
        if (!corrected.isEmpty()) {
            return corrected;
        }
        // 已确认字段收到空值时按"维持当前结论"处理，保证重复提交幂等
        if (field.getConfirmedValue() != null && !field.getConfirmedValue().isBlank()) {
            return field.getConfirmedValue();
        }
        return defaultValueOf(field);
    }

    private String defaultValueOf(OcrFieldConfirmation field) {
        if (field.getNormalizedValue() != null && !field.getNormalizedValue().isBlank()) {
            return field.getNormalizedValue();
        }
        return field.getRawValue() == null ? "" : field.getRawValue();
    }

    private void applyStandardization(OcrFieldConfirmation row, String value) {
        try {
            DrugStandardizationResult result = standardizationService.standardize(value);
            row.setStandardizationStatus(result.status());
            row.setStandardizedName(result.standardized() ? result.genericName() : null);
            row.setIngredient(result.standardized() ? result.ingredient() : null);
        } catch (RuntimeException e) {
            // 标准化失败不应该让 OCR 识别结果丢失，标记未标准化并保留原文
            log.warn("药品标准化失败：recognitionId={}，value={}", row.getRecognitionId(), value, e);
            row.setStandardizationStatus(DrugStandardizationResult.STATUS_UNSTANDARDIZED);
            row.setStandardizedName(null);
            row.setIngredient(null);
        }
    }

    private String resolveRecognitionStatus(Collection<OcrFieldConfirmation> fields) {
        if (fields.isEmpty()) {
            return OcrRecognition.STATUS_EMPTY;
        }
        boolean hasPending = fields.stream()
                .anyMatch(field -> OcrFieldConfirmation.STATUS_PENDING.equals(field.getStatus()));
        if (hasPending) {
            return OcrRecognition.STATUS_PENDING_REVIEW;
        }
        boolean allDecided = fields.stream().allMatch(field -> DECIDED_STATUSES.contains(field.getStatus()));
        return allDecided ? OcrRecognition.STATUS_CONFIRMED : OcrRecognition.STATUS_AUTO_ACCEPTED;
    }

    private List<OcrFieldConfirmation> fieldsOf(String recognitionId) {
        return fieldMapper.selectList(Wrappers.<OcrFieldConfirmation>lambdaQuery()
                .eq(OcrFieldConfirmation::getRecognitionId, recognitionId)
                .orderByAsc(OcrFieldConfirmation::getId));
    }

    private OcrRecognition requireRecognition(String recognitionId) {
        if (recognitionId == null || recognitionId.isBlank()) {
            throw new IllegalArgumentException("识别任务号不能为空");
        }
        OcrRecognition recognition = recognitionMapper.selectOne(Wrappers.<OcrRecognition>lambdaQuery()
                .eq(OcrRecognition::getRecognitionId, recognitionId.trim()));
        if (recognition == null) {
            throw new IllegalArgumentException("识别任务不存在");
        }
        return recognition;
    }

    private static String joinIds(List<Integer> blockIds) {
        if (blockIds == null || blockIds.isEmpty()) {
            return "";
        }
        List<String> values = new ArrayList<>();
        for (Integer id : blockIds) {
            if (id != null) {
                values.add(String.valueOf(id));
            }
        }
        return String.join(",", values);
    }

    private static String normalize(String value) {
        return OcrTextCleaner.normalize(value).replace(" ", "");
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /** 阈值非法时回退默认值，避免配置错误把全部字段放进复核队列或全部跳过复核 */
    private static double clamp(double value, double min, double max, double fallback) {
        if (Double.isNaN(value) || value < 0D || value > 1D) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }
}