package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrDocumentClassifier;
import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;
import com.example.ylysh.service.ocr.OcrStructureService;
import com.example.ylysh.service.ocr.OcrStructuredDocument;
import com.example.ylysh.service.ocr.OcrTextBlock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LAB_REPORT 接入骨架测试：正常、边界、异常三类维度 + 编排层集成。
 * 所有输入由内存文字块构造，不依赖 OCR 引擎或 Spring 容器。
 */
class LabReportTypeClassifierTest {

    private final LabReportTypeClassifier classifier = new LabReportTypeClassifier();

    /**
     * 场景：完整检验报告
     * 前置：包含姓名、报告编号、日期、标本、科室
     * 输入：检验报告版式
     * 预期：五个字段全部命中，日期归一化，必填字段为 report_date
     */
    @Test
    @DisplayName("正常：完整检验报告字段全部命中")
    void shouldExtractAllFieldsFromCompleteReport() {
        OcrTypeResult result = classifier.classify(layout(
                "检验报告单",
                "患者姓名 张伟",
                "报告编号 LAB20261205001",
                "报告日期 2026年12月05日",
                "标本类型 血清",
                "申请科室 老年科",
                "检验项目 空腹血糖",
                "参考范围 3.9-6.1"));

        assertEquals(OcrDocumentClassifier.LAB_REPORT, result.documentType());
        assertEquals("report_date", result.requiredField());
        assertTrue(result.tags().contains("LAB"));
        assertEquals("张伟", valueOf(result, "patient_name"));
        assertEquals("LAB20261205001", valueOf(result, "report_number"));
        assertEquals("2026-12-05", valueOf(result, "report_date"));
        assertEquals("血清", valueOf(result, "specimen_type"));
        assertEquals("老年科", valueOf(result, "department"));
    }

    /**
     * 场景：空版式
     * 前置：没有任何文字行
     * 输入：空 lines
     * 预期：字段为空，不抛异常，仍返回必填字段声明
     */
    @Test
    @DisplayName("边界：空版式返回空字段")
    void shouldReturnEmptyFieldsForEmptyLayout() {
        OcrTypeResult result = classifier.classify(layout());

        assertTrue(result.fields().isEmpty());
        assertEquals("report_date", result.requiredField());
        assertEquals(OcrDocumentClassifier.LAB_REPORT, result.documentType());
    }

    /**
     * 场景：缺少报告日期
     * 前置：有姓名和编号，但没有可识别日期
     * 输入：无日期的检验报告
     * 预期：不抛异常，report_date 缺失，供编排层产生必填警告
     */
    @Test
    @DisplayName("边界：缺少报告日期时字段缺失而非异常")
    void shouldAllowMissingReportDate() {
        OcrTypeResult result = classifier.classify(layout(
                "检验报告单",
                "患者姓名 张伟",
                "报告编号 LAB20261205001"));

        assertEquals("张伟", valueOf(result, "patient_name"));
        assertEquals("", valueOf(result, "report_date"));
        assertFalse(result.fields().stream().anyMatch(field -> field.key().equals("report_date")));
    }

    /**
     * 场景：文字行为 null
     * 前置：版式记录中存在 null text
     * 输入：null 文本行
     * 预期：安全跳过，不抛 NPE
     */
    @Test
    @DisplayName("边界：null 文本行安全跳过")
    void shouldSkipNullTextLine() {
        OcrLayoutAnalyzer.Result layout = new OcrLayoutAnalyzer.Result(
                List.of(new OcrStructuredDocument.Line(0, null, 0.9,
                        0, 0, 100, 16, List.of(0))),
                List.of(), new int[0], new int[0]);

        assertTrue(classifier.classify(layout).fields().isEmpty());
    }

    /**
     * 场景：分类器输入为 null
     * 前置：无
     * 输入：layout = null
     * 预期：IllegalArgumentException，由编排层捕获并降级
     */
    @Test
    @DisplayName("异常：null 版式抛出 IllegalArgumentException")
    void shouldRejectNullLayout() {
        assertThrows(IllegalArgumentException.class, () -> classifier.classify(null));
    }

    /**
     * 场景：版式 lines 为 null
     * 前置：Result 构造参数异常
     * 输入：lines = null
     * 预期：IllegalArgumentException
     */
    @Test
    @DisplayName("异常：lines 为 null 抛出 IllegalArgumentException")
    void shouldRejectNullLines() {
        OcrLayoutAnalyzer.Result layout = new OcrLayoutAnalyzer.Result(
                null, List.of(), new int[0], new int[0]);

        assertThrows(IllegalArgumentException.class, () -> classifier.classify(layout));
    }

    /**
     * 场景：经编排层路由
     * 前置：已注册 LAB_REPORT 分类器
     * 输入：检验报告文本
     * 预期：documentType=LAB_REPORT，字段与标签正确
     */
    @Test
    @DisplayName("集成：编排层正确路由到 LAB_REPORT")
    void shouldRouteThroughStructureService() {
        OcrStructuredDocument document = OcrStructureService.standalone().structureText("""
                检验报告单
                患者姓名 张伟
                报告编号 LAB20261205001
                报告日期 2026年12月05日
                标本类型 血清
                申请科室 老年科
                检验项目 空腹血糖
                参考范围 3.9-6.1
                """);

        assertEquals(OcrDocumentClassifier.LAB_REPORT, document.documentType());
        assertTrue(document.tags().contains("LAB"));
        assertEquals("2026-12-05", valueOf(document.fields(), "report_date"));
        assertFalse(document.warnings().contains("MISSING_REQUIRED_FIELD:report_date"));
    }

    /**
     * 场景：经编排层路由但缺少必填日期
     * 前置：LAB_REPORT 分类器已注册
     * 输入：无日期的检验报告
     * 预期：仍返回 LAB_REPORT，产生 MISSING_REQUIRED_FIELD:report_date
     */
    @Test
    @DisplayName("集成：缺必填日期产生 MISSING_REQUIRED_FIELD 警告")
    void shouldWarnMissingRequiredDate() {
        OcrStructuredDocument document = OcrStructureService.standalone().structureText("""
                检验报告单
                患者姓名 张伟
                报告编号 LAB20261205001
                """);

        assertEquals(OcrDocumentClassifier.LAB_REPORT, document.documentType());
        assertTrue(document.warnings().contains("MISSING_REQUIRED_FIELD:report_date"));
    }

    private static String valueOf(OcrTypeResult result, String key) {
        return valueOf(result.fields(), key);
    }

    private static String valueOf(List<OcrStructuredDocument.Field> fields, String key) {
        return fields.stream().filter(field -> field.key().equals(key))
                .map(OcrStructuredDocument.Field::normalizedValue)
                .findFirst().orElse("");
    }

    private static OcrLayoutAnalyzer.Result layout(String... lines) {
        List<OcrTextBlock> blocks = new ArrayList<>();
        int y = 0;
        for (String line : lines) {
            blocks.add(new OcrTextBlock(line, 1.0, List.of(
                    new OcrTextBlock.Point(0, y),
                    new OcrTextBlock.Point(400, y),
                    new OcrTextBlock.Point(400, y + 16),
                    new OcrTextBlock.Point(0, y + 16))));
            y += 24;
        }
        return OcrLayoutAnalyzer.analyze(blocks);
    }
}