package com.example.ylysh.service.ocr;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OCR 辅助类的空值、非法格式与降级边界。
 * 这些类是纯函数，不依赖外部服务，适合直接构造输入验证。
 */
class OcrHelperEdgeCaseTest {

    @Test
    @DisplayName("文字块：空文本、非法置信度与空坐标安全处理")
    void shouldSanitizeTextBlock() {
        OcrTextBlock block = new OcrTextBlock(null, Double.NaN, null);
        assertEquals("", block.text());
        assertEquals(0, block.confidence());
        assertFalse(block.hasGeometry());
        assertEquals(0, block.box().width());

        assertEquals(1, new OcrTextBlock("x", 2, List.of()).confidence());
        assertEquals(0, new OcrTextBlock("x", -1, List.of()).confidence());
    }

    @Test
    @DisplayName("结构化文档：null 列表归一为空列表")
    void shouldNormalizeNullDocumentLists() {
        OcrStructuredDocument document = new OcrStructuredDocument(
                "1.0", "UNKNOWN", 0.3, 0, 0,
                null, null, null, null, null, null);

        assertTrue(document.blocks().isEmpty());
        assertTrue(document.lines().isEmpty());
        assertTrue(document.paragraphs().isEmpty());
        assertTrue(document.fields().isEmpty());
        assertTrue(document.tags().isEmpty());
        assertTrue(document.warnings().isEmpty());
    }

    @Test
    @DisplayName("清洗：空值、非法日期、无金额与无效编号保持安全")
    void shouldHandleInvalidTextFormats() {
        assertEquals("", OcrTextCleaner.normalize(null));
        assertEquals("2026-13", OcrTextCleaner.date("2026年13月40日"));
        assertEquals("无日期", OcrTextCleaner.date("无日期"));
        assertEquals("", OcrTextCleaner.amount(null));
        assertEquals("无金额", OcrTextCleaner.amount("无金额"));
        assertEquals("123", OcrTextCleaner.idNumber("123"));
        assertEquals("无", OcrTextCleaner.approvalNumber("无"));
        assertEquals("无", OcrTextCleaner.specification("无"));
        assertEquals("【】", OcrTextCleaner.drugName("【】"));
    }

    @Test
    @DisplayName("清洗：紧凑日期与非法日号安全降级")
    void shouldNormalizeCompactDateAndInvalidDay() {
        assertEquals("2026-12-05", OcrTextCleaner.date("20261205"));
        assertEquals("2026-12", OcrTextCleaner.date("2026年12月40日"));
    }

    @Test
    @DisplayName("药盒字段：无标签时按剂型挑选药名并跳过地址行")
    void shouldPickDrugNameWithoutLabel() {
        OcrStructureService service = OcrStructureService.standalone();
        OcrStructuredDocument document = service.structureText("""
                阿司匹林肠溶片
                国药准字H12345678
                地址：某某路1号
                生产企业：某某制药有限公司
                """);

        assertEquals("阿司匹林肠溶片", valueOf(document.fields(), "drug_name"));
        assertEquals("某某制药有限公司", valueOf(document.fields(), "manufacturer"));
    }

    @Test
    @DisplayName("证件字段：无姓名标签时回退到短中文行")
    void shouldFallbackToShortHanName() {
        OcrStructureService service = OcrStructureService.standalone();
        OcrStructuredDocument document = service.structureText("""
                张伟
                公民身份号码 110105195003121234
                """);

        assertEquals("张伟", valueOf(document.fields(), "name"));
    }

    @Test
    @DisplayName("清洗：标签值缺失时取下一行，无值返回空串")
    void shouldReadLabeledValueFromNextLine() {
        assertEquals("张三", OcrTextCleaner.labeled("姓名", List.of("张三"), "姓名"));
        assertEquals("", OcrTextCleaner.labeled("姓名", List.of(), "姓名"));
        assertEquals("", OcrTextCleaner.labeled("无", null, "姓名"));
    }

    @Test
    @DisplayName("版式：null 与空列表返回空结果")
    void shouldHandleEmptyLayoutInput() {
        OcrLayoutAnalyzer.Result nullResult = OcrLayoutAnalyzer.analyze(null);
        assertTrue(nullResult.lines().isEmpty());
        assertTrue(nullResult.paragraphs().isEmpty());
        assertEquals(0, nullResult.lineIndexByBlock().length);

        OcrLayoutAnalyzer.Result emptyResult = OcrLayoutAnalyzer.analyze(List.of());
        assertTrue(emptyResult.lines().isEmpty());
        assertEquals(0, emptyResult.paragraphIndexByBlock().length);
    }

    @Test
    @DisplayName("分类：null/空列表为 UNKNOWN，四行无关键词为 DOCUMENT")
    void shouldClassifyEdgeInputs() {
        assertEquals(OcrDocumentClassifier.UNKNOWN, OcrDocumentClassifier.classify(null).type());
        assertEquals(OcrDocumentClassifier.UNKNOWN, OcrDocumentClassifier.classify(List.of()).type());
        assertEquals(OcrDocumentClassifier.DOCUMENT, OcrDocumentClassifier.classify(
                List.of("第一行", "第二行", "第三行", "第四行")).type());
    }

    @Test
    @DisplayName("字段抽取：空行、未知类型与空列表返回空结果")
    void shouldReturnEmptyFieldsForEdgeInputs() {
        assertTrue(OcrFieldExtractor.extract(null, List.of()).isEmpty());
        assertTrue(OcrFieldExtractor.extract(OcrDocumentClassifier.UNKNOWN,
                List.of(line(0, "任意文本"))).isEmpty());
        assertTrue(OcrFieldExtractor.extract(OcrDocumentClassifier.DRUG_BOX, List.of()).isEmpty());
    }

    @Test
    @DisplayName("证件字段：只有身份证号时也能派生性别与出生日期")
    void shouldDeriveGenderAndBirthFromIdNumber() {
        List<OcrStructuredDocument.Field> fields = OcrFieldExtractor.extract(
                OcrDocumentClassifier.ID_CARD,
                List.of(line(0, "公民身份号码 110105195003121234")));

        assertEquals("110105195003121234", valueOf(fields, "id_number"));
        assertEquals("男", valueOf(fields, "gender"));
        assertEquals("1950-03-12", valueOf(fields, "birth_date"));
    }

    @Test
    @DisplayName("药盒字段：标签独占一行时从下一行取值")
    void shouldReadDrugNameFromNextLine() {
        List<OcrStructuredDocument.Field> fields = OcrFieldExtractor.extract(
                OcrDocumentClassifier.DRUG_BOX,
                List.of(line(0, "药品名称"), line(1, "阿司匹林肠溶片")));

        assertEquals("阿司匹林肠溶片", valueOf(fields, "drug_name"));
    }

    private static OcrStructuredDocument.Line line(int index, String text) {
        return new OcrStructuredDocument.Line(index, text, 1.0,
                0, index * 20, 400, 16, List.of(index));
    }

    private static String valueOf(List<OcrStructuredDocument.Field> fields, String key) {
        return fields.stream().filter(field -> field.key().equals(key))
                .map(OcrStructuredDocument.Field::normalizedValue)
                .findFirst().orElse("");
    }
}