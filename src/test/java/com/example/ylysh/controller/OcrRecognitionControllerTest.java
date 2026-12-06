package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.OcrFieldConfirmation;
import com.example.ylysh.entity.OcrRecognition;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.HuaweiOcrService;
import com.example.ylysh.service.ocr.OcrFieldDecision;
import com.example.ylysh.service.ocr.OcrRecognitionService;
import com.example.ylysh.service.ocr.OcrRecognitionView;
import com.example.ylysh.service.ocr.OcrStructureService;
import com.example.ylysh.service.ocr.OcrStructuredDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 识别确认接口：老人归属鉴权、老人本人访问与识别落库。
 */
@ExtendWith(MockitoExtension.class)
class OcrRecognitionControllerTest {

    @Mock
    private HuaweiOcrService huaweiOcrService;

    @Mock
    private OcrStructureService ocrStructureService;

    @Mock
    private OcrRecognitionService recognitionService;

    @Mock
    private FamilyElderService familyElderService;

    private OcrRecognitionController controller;

    @BeforeEach
    void setUp() {
        controller = new OcrRecognitionController(
                huaweiOcrService, ocrStructureService, recognitionService, familyElderService);
        UserContext.setUserId(1L);
        UserContext.setRole(UserContext.ROLE_FAMILY);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("已绑定家属可上传图片并落库识别任务")
    void boundFamilyCanRecognize() {
        when(familyElderService.elderIdsOf(1L)).thenReturn(List.of(2L));
        when(huaweiOcrService.recognizeBlocks(any(byte[].class))).thenReturn(List.of());
        when(ocrStructureService.structure(any())).thenReturn(emptyDocument());
        when(recognitionService.recognize(eq(2L), any(), eq(1L), eq("family")))
                .thenReturn(new OcrRecognitionView(recognition(2L), List.of()));
        MockMultipartFile file = new MockMultipartFile(
                "file", "box.jpg", "image/jpeg", new byte[]{1, 2, 3});

        ResponseEntity<Result<OcrRecognitionView>> response = controller.recognize(file, 2L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().getCode());
    }

    @Test
    @DisplayName("未绑定老人拒绝识别，不调用 OCR")
    void unboundElderRejected() {
        when(familyElderService.elderIdsOf(1L)).thenReturn(List.of(3L));
        MockMultipartFile file = new MockMultipartFile(
                "file", "box.jpg", "image/jpeg", new byte[]{1});

        ResponseEntity<Result<OcrRecognitionView>> response = controller.recognize(file, 2L);

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        verify(huaweiOcrService, never()).recognizeBlocks(any());
    }

    @Test
    @DisplayName("空图片返回参数错误")
    void emptyFileRejected() {
        when(familyElderService.elderIdsOf(1L)).thenReturn(List.of(2L));
        MockMultipartFile file = new MockMultipartFile("file", "box.jpg", "image/jpeg", new byte[0]);

        ResponseEntity<Result<OcrRecognitionView>> response = controller.recognize(file, 2L);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }

    @Test
    @DisplayName("已绑定家属可查看识别详情")
    void boundFamilyCanReadDetail() {
        when(recognitionService.get("OCR-1")).thenReturn(
                new OcrRecognitionView(recognition(2L), List.of(field())));
        when(familyElderService.elderIdsOf(1L)).thenReturn(List.of(2L));

        Result<OcrRecognitionView> result = controller.detail("OCR-1");

        assertEquals(0, result.getCode());
        assertEquals(1, result.getData().fields().size());
    }

    @Test
    @DisplayName("未绑定老人拒绝查看详情")
    void unboundElderCannotReadDetail() {
        when(recognitionService.get("OCR-1")).thenReturn(
                new OcrRecognitionView(recognition(2L), List.of()));
        when(familyElderService.elderIdsOf(1L)).thenReturn(List.of(3L));

        Result<OcrRecognitionView> result = controller.detail("OCR-1");

        assertEquals(1, result.getCode());
    }

    @Test
    @DisplayName("老人只能查看自己的识别结果")
    void elderCanReadOwnRecognition() {
        UserContext.setUserId(2L);
        UserContext.setRole(UserContext.ROLE_ELDER);
        when(recognitionService.get("OCR-1")).thenReturn(
                new OcrRecognitionView(recognition(2L), List.of()));

        Result<OcrRecognitionView> result = controller.detail("OCR-1");

        assertEquals(0, result.getCode());
    }

    @Test
    @DisplayName("老人不能查看他人识别结果")
    void elderCannotReadOthersRecognition() {
        UserContext.setUserId(1L);
        UserContext.setRole(UserContext.ROLE_ELDER);
        when(recognitionService.get("OCR-1")).thenReturn(
                new OcrRecognitionView(recognition(2L), List.of()));

        Result<OcrRecognitionView> result = controller.detail("OCR-1");

        assertEquals(1, result.getCode());
    }

    @Test
    @DisplayName("未绑定老人不能拉取待确认队列")
    void unboundElderCannotListPending() {
        when(familyElderService.elderIdsOf(1L)).thenReturn(List.of(3L));

        Result<List<OcrRecognition>> result = controller.pending(2L);

        assertEquals(1, result.getCode());
    }

    @Test
    @DisplayName("未绑定老人不能提交确认")
    void unboundElderCannotConfirm() {
        when(recognitionService.get("OCR-1")).thenReturn(
                new OcrRecognitionView(recognition(2L), List.of()));
        when(familyElderService.elderIdsOf(1L)).thenReturn(List.of(3L));

        Result<OcrRecognitionView> result = controller.confirm("OCR-1",
                List.of(new OcrFieldDecision("drug_name", "络活喜", false, null)));

        assertEquals(1, result.getCode());
        verify(recognitionService, never()).confirm(anyString(), any(), any(), any());
    }

    private OcrStructuredDocument emptyDocument() {
        return new OcrStructuredDocument("1.0", "DRUG_BOX", 0.9, 0, 0,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of("EMPTY_OCR"));
    }

    private OcrRecognition recognition(Long elderId) {
        OcrRecognition recognition = new OcrRecognition();
        recognition.setRecognitionId("OCR-1");
        recognition.setElderId(elderId);
        recognition.setReviewStatus(OcrRecognition.STATUS_PENDING_REVIEW);
        return recognition;
    }

    private OcrFieldConfirmation field() {
        OcrFieldConfirmation field = new OcrFieldConfirmation();
        field.setFieldKey("drug_name");
        field.setFieldLabel("药品名称");
        field.setStatus(OcrFieldConfirmation.STATUS_PENDING);
        return field;
    }
}