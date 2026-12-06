package com.example.ylysh.service.ocr;

import com.example.ylysh.entity.OcrFieldConfirmation;
import com.example.ylysh.entity.OcrRecognition;
import com.example.ylysh.mapper.OcrFieldConfirmationMapper;
import com.example.ylysh.mapper.OcrRecognitionMapper;
import com.example.ylysh.service.AuditLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OCR 识别确认：阈值入队、标准化、确认状态机与幂等。
 */
@ExtendWith(MockitoExtension.class)
class OcrRecognitionServiceTest {

    @Mock
    private OcrRecognitionMapper recognitionMapper;

    @Mock
    private OcrFieldConfirmationMapper fieldMapper;

    @Mock
    private DrugStandardizationService standardizationService;

    @Mock
    private AuditLogService auditLogService;

    private OcrRecognitionService service;

    @BeforeEach
    void setUp() {
        service = new OcrRecognitionService(
                recognitionMapper, fieldMapper, standardizationService, auditLogService, 0.90, 0.75);
    }

    @Test
    @DisplayName("低置信度字段进入待确认，高置信度进入可快速确认")
    void lowConfidenceFieldsEnterReviewQueue() {
        when(standardizationService.standardize(anyString())).thenReturn(standardized());

        OcrRecognitionView view = service.recognize(1L, document(
                field("drug_name", "苯磺酸氨氯地平片", 0.62),
                field("specification", "5mgx28片", 0.95)), 7L, "family");

        assertEquals(OcrRecognition.STATUS_PENDING_REVIEW, view.recognition().getReviewStatus());
        assertNotNull(view.recognition().getRecognitionId());
        Map<String, OcrFieldConfirmation> fields = byKey(view);
        assertEquals(OcrFieldConfirmation.STATUS_PENDING, fields.get("drug_name").getStatus());
        assertTrue(fields.get("drug_name").getRequiresReview());
        assertEquals(OcrFieldConfirmation.STATUS_AUTO_ACCEPTED,
                fields.get("specification").getStatus());
        assertFalse(fields.get("specification").getRequiresReview());
        assertEquals(DrugStandardizationResult.STATUS_STANDARDIZED,
                fields.get("drug_name").getStandardizationStatus());
        assertEquals("苯磺酸氨氯地平", fields.get("drug_name").getStandardizedName());
        verify(recognitionMapper).insert(any(OcrRecognition.class));
        verify(fieldMapper, times(2)).insert(any(OcrFieldConfirmation.class));
    }

    @Test
    @DisplayName("全部字段高置信度时不进入复核队列")
    void allHighConfidenceIsAutoAccepted() {
        when(standardizationService.standardize(anyString())).thenReturn(standardized());

        OcrRecognitionView view = service.recognize(1L, document(
                field("drug_name", "苯磺酸氨氯地平片", 0.98),
                field("specification", "5mgx28片", 0.92)), 7L, "family");

        assertEquals(OcrRecognition.STATUS_AUTO_ACCEPTED, view.recognition().getReviewStatus());
        assertTrue(view.fields().stream().noneMatch(OcrFieldConfirmation::getRequiresReview));
    }

    @Test
    @DisplayName("未识别出字段时标记 EMPTY，不伪造字段")
    void emptyRecognitionIsMarkedEmpty() {
        OcrRecognitionView view = service.recognize(1L, document(), 7L, "family");

        assertEquals(OcrRecognition.STATUS_EMPTY, view.recognition().getReviewStatus());
        assertTrue(view.fields().isEmpty());
    }

    @Test
    @DisplayName("人工修正：保留修正值、操作人并重新标准化")
    void confirmCorrectedValueKeepsAuditTrail() {
        OcrRecognition recognition = recognition(OcrRecognition.STATUS_PENDING_REVIEW);
        OcrFieldConfirmation drug = storedField("drug_name", OcrFieldConfirmation.STATUS_PENDING,
                "苯磺酸氨氯地平片", null);
        stubRecognition(recognition, drug);
        when(standardizationService.standardize("络活喜")).thenReturn(standardized());

        OcrRecognitionView view = service.confirm("OCR-1", List.of(
                new OcrFieldDecision("drug_name", "络活喜", false, "按药盒实物修正")),
                7L, "family");

        assertEquals(OcrFieldConfirmation.STATUS_CORRECTED, drug.getStatus());
        assertEquals("络活喜", drug.getConfirmedValue());
        assertEquals("苯磺酸氨氯地平片", drug.getNormalizedValue());
        assertEquals(7L, drug.getConfirmedBy());
        assertEquals("family", drug.getConfirmedRole());
        assertFalse(drug.getRequiresReview());
        assertEquals("苯磺酸氨氯地平", drug.getStandardizedName());
        assertEquals("按药盒实物修正", drug.getRemark());
        assertEquals(OcrRecognition.STATUS_CONFIRMED, view.recognition().getReviewStatus());
        verify(auditLogService).record(eq("ocr.field.confirm"), eq("ocr_recognition"),
                eq("OCR-1"), anyString(), eq(1L));
    }

    @Test
    @DisplayName("接受 OCR 值：与归一值一致时标记 CONFIRMED")
    void confirmWithoutCorrectionKeepsOriginalValue() {
        OcrRecognition recognition = recognition(OcrRecognition.STATUS_PENDING_REVIEW);
        OcrFieldConfirmation spec = storedField("specification",
                OcrFieldConfirmation.STATUS_AUTO_ACCEPTED, "5mgx28片", null);
        stubRecognition(recognition, spec);

        OcrRecognitionView view = service.confirm("OCR-1", List.of(
                new OcrFieldDecision("specification", "  ", false, null)), 7L, "family");

        assertEquals(OcrFieldConfirmation.STATUS_CONFIRMED, spec.getStatus());
        assertEquals("5mgx28片", spec.getConfirmedValue());
        assertEquals(OcrRecognition.STATUS_CONFIRMED, view.recognition().getReviewStatus());
    }

    @Test
    @DisplayName("驳回字段：清空标准化结果并结束复核")
    void confirmRejectedFieldClearsStandardization() {
        OcrRecognition recognition = recognition(OcrRecognition.STATUS_PENDING_REVIEW);
        OcrFieldConfirmation drug = storedField("drug_name", OcrFieldConfirmation.STATUS_PENDING,
                "苯磺酸氨氯地平片", null);
        drug.setStandardizedName("苯磺酸氨氯地平");
        drug.setIngredient("氨氯地平");
        drug.setStandardizationStatus(DrugStandardizationResult.STATUS_STANDARDIZED);
        stubRecognition(recognition, drug);

        service.confirm("OCR-1", List.of(
                new OcrFieldDecision("drug_name", null, true, "图片模糊无法确认")), 7L, "family");

        assertEquals(OcrFieldConfirmation.STATUS_REJECTED, drug.getStatus());
        assertNull(drug.getConfirmedValue());
        assertNull(drug.getStandardizedName());
        assertNull(drug.getIngredient());
        assertNull(drug.getStandardizationStatus());
        assertFalse(drug.getRequiresReview());
    }

    @Test
    @DisplayName("重复提交相同结论是幂等操作，不重复写字段")
    void repeatedSameDecisionIsIdempotent() {
        OcrRecognition recognition = recognition(OcrRecognition.STATUS_CONFIRMED);
        OcrFieldConfirmation drug = storedField("drug_name", OcrFieldConfirmation.STATUS_CORRECTED,
                "苯磺酸氨氯地平片", "络活喜");
        stubRecognition(recognition, drug);

        OcrRecognitionView view = service.confirm("OCR-1", List.of(
                new OcrFieldDecision("drug_name", "络活喜", false, null)), 7L, "family");

        verify(fieldMapper, never()).updateById(any(OcrFieldConfirmation.class));
        assertEquals(OcrRecognition.STATUS_CONFIRMED, view.recognition().getReviewStatus());
    }

    @Test
    @DisplayName("已修正字段收到空值视为维持原结论，重复提交幂等")
    void blankDecisionOnCorrectedFieldIsIdempotent() {
        OcrRecognition recognition = recognition(OcrRecognition.STATUS_CONFIRMED);
        OcrFieldConfirmation drug = storedField("drug_name", OcrFieldConfirmation.STATUS_CORRECTED,
                "苯磺酸氨氯地平片", "络活喜");
        stubRecognition(recognition, drug);

        OcrRecognitionView view = service.confirm("OCR-1", List.of(
                new OcrFieldDecision("drug_name", "  ", false, null)), 7L, "family");

        verify(fieldMapper, never()).updateById(any(OcrFieldConfirmation.class));
        assertEquals("络活喜", drug.getConfirmedValue());
        assertEquals(OcrRecognition.STATUS_CONFIRMED, view.recognition().getReviewStatus());
    }

    @Test
    @DisplayName("已确认字段被改成不同结论时拒绝，避免覆盖历史")
    void changingConfirmedFieldIsRejected() {
        OcrRecognition recognition = recognition(OcrRecognition.STATUS_CONFIRMED);
        OcrFieldConfirmation drug = storedField("drug_name", OcrFieldConfirmation.STATUS_CONFIRMED,
                "苯磺酸氨氯地平片", "苯磺酸氨氯地平");
        stubRecognition(recognition, drug);

        assertThrows(IllegalStateException.class, () -> service.confirm("OCR-1", List.of(
                new OcrFieldDecision("drug_name", "络活喜", false, null)), 7L, "family"));
        verify(fieldMapper, never()).updateById(any(OcrFieldConfirmation.class));
    }

    @Test
    @DisplayName("未知字段与空确认列表均拒绝")
    void confirmRejectsUnknownFieldAndEmptyList() {
        OcrRecognition recognition = recognition(OcrRecognition.STATUS_PENDING_REVIEW);
        OcrFieldConfirmation drug = storedField("drug_name", OcrFieldConfirmation.STATUS_PENDING,
                "苯磺酸氨氯地平片", null);
        stubRecognition(recognition, drug);

        assertThrows(IllegalArgumentException.class,
                () -> service.confirm("OCR-1", List.of(), 7L, "family"));
        assertThrows(IllegalArgumentException.class, () -> service.confirm("OCR-1", List.of(
                new OcrFieldDecision("not_exists", "x", false, null)), 7L, "family"));
    }

    private void stubRecognition(OcrRecognition recognition, OcrFieldConfirmation... fields) {
        when(recognitionMapper.selectOne(any())).thenReturn(recognition);
        when(fieldMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(fields)));
    }

    private Map<String, OcrFieldConfirmation> byKey(OcrRecognitionView view) {
        return view.fields().stream()
                .collect(Collectors.toMap(OcrFieldConfirmation::getFieldKey, field -> field));
    }

    private OcrRecognition recognition(String status) {
        OcrRecognition recognition = new OcrRecognition();
        recognition.setId(1L);
        recognition.setRecognitionId("OCR-1");
        recognition.setElderId(1L);
        recognition.setReviewStatus(status);
        return recognition;
    }

    private OcrFieldConfirmation storedField(String key, String status,
                                             String normalized, String confirmed) {
        OcrFieldConfirmation field = new OcrFieldConfirmation();
        field.setId(1L);
        field.setRecognitionId("OCR-1");
        field.setElderId(1L);
        field.setFieldKey(key);
        field.setFieldLabel(key);
        field.setRawValue(normalized);
        field.setNormalizedValue(normalized);
        field.setStatus(status);
        field.setRequiresReview(true);
        field.setConfirmedValue(confirmed);
        return field;
    }

    private OcrStructuredDocument document(OcrStructuredDocument.Field... fields) {
        return new OcrStructuredDocument("1.0", "DRUG_BOX", 0.9, 800, 1200,
                List.of(), List.of(), List.of(), List.of(fields), List.of(), List.of());
    }

    private OcrStructuredDocument.Field field(String key, String value, double confidence) {
        return new OcrStructuredDocument.Field(key, key, value, value, confidence,
                List.of(1), 10, 20, 30, 40);
    }

    private DrugStandardizationResult standardized() {
        return new DrugStandardizationResult(
                DrugStandardizationResult.STATUS_STANDARDIZED,
                "苯磺酸氨氯地平片",
                DrugStandardizationResult.SOURCE_DRUG_MASTER,
                1L, "苯磺酸氨氯地平", "氨氯地平", "L2");
    }
}