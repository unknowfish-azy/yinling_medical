package com.example.ylysh.service.ocr;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OcrDocumentClassifierTest {

    @Test
    @DisplayName("药盒、证件、票据、文档分别归类")
    void shouldClassifyFourDocumentTypes() {
        assertEquals(OcrDocumentClassifier.DRUG_BOX, OcrDocumentClassifier.classify(List.of(
                "药品名称：苯磺酸氨氯地平片", "国药准字H20051234", "规格：5mg×28片")).type());

        assertEquals(OcrDocumentClassifier.ID_CARD, OcrDocumentClassifier.classify(List.of(
                "姓名 张伟", "公民身份号码 110105195003121234", "签发机关 北京市公安局")).type());

        assertEquals(OcrDocumentClassifier.RECEIPT, OcrDocumentClassifier.classify(List.of(
                "发票代码 011002100311", "发票号码 12345678", "价税合计 ￥128.50")).type());

        assertEquals(OcrDocumentClassifier.DOCUMENT, OcrDocumentClassifier.classify(List.of(
                "关于社区老年人用药安全的通知", "请于2026年12月31日前完成自查。", "签字：王主任")).type());
    }

    @Test
    @DisplayName("证据不足时返回 UNKNOWN，不强行归类")
    void shouldReturnUnknownWithoutEnoughEvidence() {
        OcrDocumentClassifier.Result result = OcrDocumentClassifier.classify(List.of("今天天气不错"));
        assertEquals(OcrDocumentClassifier.UNKNOWN, result.type());
        assertTrue(result.confidence() <= 0.5);
    }
}