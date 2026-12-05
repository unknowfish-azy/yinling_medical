package com.example.ylysh.service.ocr;

import com.example.ylysh.service.ocr.classifier.OcrClassifierRegistry;
import com.example.ylysh.service.ocr.classifier.OcrTypeClassifier;
import com.example.ylysh.service.ocr.classifier.OcrTypeResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OcrStructureService 的 documentType 路由分支：四类专用分支 + 默认降级。
 * 所有输入在内存中构造，不依赖 OCR 引擎、存储或缓存。
 */
class OcrStructureServiceRoutingTest {

    private final OcrStructureService service = OcrStructureService.standalone();

    /**
     * 场景：药盒文档
     * 前置：文字包含药品名称与批准文号
     * 输入：药盒文本
     * 预期：documentType=DRUG_BOX，命中 drug_name，标签含 MEDICATION
     */
    @Test
    @DisplayName("路由：DRUG_BOX 进入药盒分支")
    void shouldRouteToDrugBox() {
        OcrStructuredDocument document = service.structureText("""
                药品名称：阿司匹林肠溶片
                国药准字H12345678
                规格：100mg×30片
                """);

        assertEquals(OcrDocumentClassifier.DRUG_BOX, document.documentType());
        assertTrue(document.tags().contains("MEDICATION"));
        assertEquals("阿司匹林肠溶片", valueOf(document, "drug_name"));
    }

    /**
     * 场景：证件文档
     * 前置：文字包含身份证号与签发机关
     * 输入：证件文本
     * 预期：documentType=ID_CARD，命中 id_number，标签含 IDENTITY
     */
    @Test
    @DisplayName("路由：ID_CARD 进入证件分支")
    void shouldRouteToIdCard() {
        OcrStructuredDocument document = service.structureText("""
                姓名 张伟
                公民身份号码 110105195003121234
                签发机关 北京市公安局朝阳分局
                """);

        assertEquals(OcrDocumentClassifier.ID_CARD, document.documentType());
        assertTrue(document.tags().contains("IDENTITY"));
        assertEquals("110105195003121234", valueOf(document, "id_number"));
    }

    /**
     * 场景：票据文档
     * 前置：文字包含发票号码与价税合计
     * 输入：票据文本
     * 预期：documentType=RECEIPT，命中 invoice_number，标签含 FINANCE
     */
    @Test
    @DisplayName("路由：RECEIPT 进入票据分支")
    void shouldRouteToReceipt() {
        OcrStructuredDocument document = service.structureText("""
                发票代码 011002100311
                发票号码 12345678
                价税合计 ￥128.50
                """);

        assertEquals(OcrDocumentClassifier.RECEIPT, document.documentType());
        assertTrue(document.tags().contains("FINANCE"));
        assertEquals("12345678", valueOf(document, "invoice_number"));
    }

    /**
     * 场景：普通文档
     * 前置：无发票、证件、药盒强特征，但存在“通知”等文档词
     * 输入：四行文档文本
     * 预期：documentType=DOCUMENT，标签含 TEXT
     */
    @Test
    @DisplayName("路由：DOCUMENT 进入文档分支")
    void shouldRouteToDocument() {
        OcrStructuredDocument document = service.structureText("""
                通知
                第一段内容
                第二段内容
                第三段内容
                """);

        assertEquals(OcrDocumentClassifier.DOCUMENT, document.documentType());
        assertTrue(document.tags().contains("TEXT"));
    }

    /**
     * 场景：未知类型降级
     * 前置：短文本且无任何类型关键词
     * 输入：“今天天气不错”
     * 预期：documentType=UNKNOWN，保留 blocks，无业务字段，warning 含 UNKNOWN_DOCUMENT
     */
    @Test
    @DisplayName("路由：未知类型走默认降级分支")
    void shouldFallbackToUnknown() {
        OcrStructuredDocument document = service.structureText("今天天气不错");

        assertEquals(OcrDocumentClassifier.UNKNOWN, document.documentType());
        assertTrue(document.tags().contains("UNKNOWN"));
        assertTrue(document.warnings().contains("UNKNOWN_DOCUMENT"));
        assertEquals(1, document.blocks().size());
        assertTrue(document.fields().isEmpty());
    }

    /**
     * 场景：documentType 为 null 的防御分支
     * 前置：公共入口的分类器不会返回 null，直接调用私有 route
     * 输入：null
     * 预期：按 UNKNOWN 降级处理
     */
    @Test
    @DisplayName("路由：documentType 为 null 时按 UNKNOWN 降级")
    void shouldFallbackWhenDocumentTypeIsNull() throws Exception {
        assertEquals(OcrDocumentClassifier.UNKNOWN, invokeRoute(null));
    }

    /**
     * 场景：documentType 为空白或未登记值
     * 前置：白名单只包含四类文档
     * 输入：""、"  "、"FOO"
     * 预期：均按 UNKNOWN 降级
     */
    @Test
    @DisplayName("路由：空白或非法 documentType 按 UNKNOWN 降级")
    void shouldRejectBlankOrIllegalDocumentType() throws Exception {
        assertEquals(OcrDocumentClassifier.UNKNOWN, invokeRoute(""));
        assertEquals(OcrDocumentClassifier.UNKNOWN, invokeRoute("  "));
        assertEquals(OcrDocumentClassifier.UNKNOWN, invokeRoute("FOO"));
    }

    /**
     * 场景：专用分类器内部抛异常
     * 前置：注册表返回一个执行时抛 RuntimeException 的药盒分类器
     * 输入：药盒文本
     * 预期：异常被编排层捕获，降级为 UNKNOWN，通用识别结果仍返回
     */
    @Test
    @DisplayName("降级：分类器异常被捕获并降级")
    void shouldFallbackWhenClassifierThrows() {
        OcrClassifierRegistry registry = new OcrClassifierRegistry(List.of(new OcrTypeClassifier() {
            @Override
            public String documentType() {
                return OcrDocumentClassifier.DRUG_BOX;
            }

            @Override
            public OcrTypeResult classify(OcrLayoutAnalyzer.Result layout) {
                throw new IllegalStateException("classifier failed");
            }
        }));
        OcrStructureService throwingService = new OcrStructureService(registry);

        OcrStructuredDocument document = throwingService.structureText("药品名称:阿司匹林肠溶片");

        assertEquals(OcrDocumentClassifier.UNKNOWN, document.documentType());
        assertTrue(document.warnings().contains("UNKNOWN_DOCUMENT"));
        assertFalse(document.blocks().isEmpty());
    }

    private String invokeRoute(String documentType) throws Exception {
        OcrLayoutAnalyzer.Result layout = OcrLayoutAnalyzer.analyze(List.of(
                new OcrTextBlock("甲", 0.9, List.of())));
        Method route = OcrStructureService.class.getDeclaredMethod(
                "route", String.class, OcrLayoutAnalyzer.Result.class);
        route.setAccessible(true);
        return typeOf(route.invoke(service, documentType, layout));
    }

    private String typeOf(Object routeResult) throws Exception {
        Method accessor = routeResult.getClass().getMethod("documentType");
        return (String) accessor.invoke(routeResult);
    }

    /**
     * 场景：空输入
     * 前置：无
     * 输入：null / 空列表 / 仅空白块 / 含 null 元素的列表
     * 预期：均返回 EMPTY_OCR，且不抛异常
     */
    @Test
    @DisplayName("降级：空输入返回 EMPTY_OCR")
    void shouldReturnEmptyForBlankInputs() {
        List<List<OcrTextBlock>> inputs = Arrays.asList(
                null,
                List.of(),
                List.of(new OcrTextBlock("   ", 0.9, List.of())),
                Arrays.asList(null, new OcrTextBlock("", 0.9, List.of())));

        for (List<OcrTextBlock> input : inputs) {
            OcrStructuredDocument document = service.structure(input);
            assertEquals(OcrDocumentClassifier.UNKNOWN, document.documentType());
            assertTrue(document.warnings().contains("EMPTY_OCR"));
            assertTrue(document.blocks().isEmpty());
        }
    }

    /**
     * 场景：低置信度识别
     * 前置：文字块置信度 0.5，低于 0.75 阈值
     * 输入：低置信度药盒文字块
     * 预期：打 LOW_CONFIDENCE 标签并输出 LOW_CONFIDENCE_BLOCK 警告
     */
    @Test
    @DisplayName("降级：低置信度打标签并告警")
    void shouldFlagLowConfidenceBlocks() {
        OcrStructuredDocument document = service.structure(List.of(
                new OcrTextBlock("药品名称:阿司匹林肠溶片", 0.5, List.of())));

        assertTrue(document.tags().contains("LOW_CONFIDENCE"));
        assertTrue(document.warnings().contains("LOW_CONFIDENCE_BLOCK"));
    }

    /**
     * 场景：多段落版式
     * 前置：两行文字块纵向间距大于行高阈值
     * 输入：两个相距 80 像素的文字块
     * 预期：段落数为 2，标签含 MULTI_PARAGRAPH
     */
    @Test
    @DisplayName("版式：多段落打 MULTI_PARAGRAPH 标签")
    void shouldTagMultiParagraph() {
        OcrStructuredDocument document = service.structure(List.of(
                block("第一段", 0, 0),
                block("第二段", 0, 80)));

        assertEquals(2, document.paragraphs().size());
        assertTrue(document.tags().contains("MULTI_PARAGRAPH"));
    }

    /**
     * 场景：药盒缺少药品名称
     * 前置：分类为 DRUG_BOX，但没有可抽取的药名行
     * 输入：仅批准文号与规格
     * 预期：标签含 FIELD_INCOMPLETE，警告含 MISSING_REQUIRED_FIELD:drug_name
     */
    @Test
    @DisplayName("降级：必填字段缺失时告警")
    void shouldWarnMissingRequiredField() {
        OcrStructuredDocument document = service.structureText("""
                国药准字H20051234
                规格：5mg×28片
                """);

        assertEquals(OcrDocumentClassifier.DRUG_BOX, document.documentType());
        assertTrue(document.tags().contains("FIELD_INCOMPLETE"));
        assertTrue(document.warnings().contains("MISSING_REQUIRED_FIELD:drug_name"));
    }

    /**
     * 场景：文字块缺少坐标
     * 前置：polygon 为空
     * 输入：无坐标的药盒文字块
     * 预期：仍能分类并抽取字段，外接框为 0，不抛异常
     */
    @Test
    @DisplayName("边界：无坐标文字块仍可结构化")
    void shouldHandleBlocksWithoutGeometry() {
        OcrStructuredDocument document = service.structure(List.of(
                new OcrTextBlock("药品名称:阿司匹林肠溶片", 0.95, List.of())));

        assertEquals(OcrDocumentClassifier.DRUG_BOX, document.documentType());
        assertEquals("阿司匹林肠溶片", valueOf(document, "drug_name"));
        assertEquals(0, document.blocks().get(0).x());
        assertEquals(0, document.blocks().get(0).width());
        assertFalse(document.blocks().get(0).polygon().iterator().hasNext());
    }

    /**
     * 场景：纯文本调试入口空值
     * 前置：无
     * 输入：null / 空串 / 空白串
     * 预期：均返回 EMPTY_OCR
     */
    @Test
    @DisplayName("边界：structureText 空值返回 EMPTY_OCR")
    void shouldHandleBlankStructureText() {
        assertTrue(service.structureText(null).warnings().contains("EMPTY_OCR"));
        assertTrue(service.structureText("").warnings().contains("EMPTY_OCR"));
        assertTrue(service.structureText("   ").warnings().contains("EMPTY_OCR"));
    }

    /**
     * 场景：纯文本含中间空行
     * 前置：文本非空，但存在空白行
     * 输入："甲\n\n乙"
     * 预期：空行被跳过，只保留两个文字块
     */
    @Test
    @DisplayName("边界：structureText 跳过中间空行")
    void shouldSkipBlankLinesInStructureText() {
        OcrStructuredDocument document = service.structureText("甲\n\n乙");

        assertEquals(2, document.blocks().size());
    }

    private static String valueOf(OcrStructuredDocument document, String key) {
        return document.fields().stream()
                .filter(field -> field.key().equals(key))
                .map(OcrStructuredDocument.Field::normalizedValue)
                .findFirst().orElse("");
    }

    private static OcrTextBlock block(String text, int x, int y) {
        return new OcrTextBlock(text, 0.95, List.of(
                new OcrTextBlock.Point(x, y),
                new OcrTextBlock.Point(x + 100, y),
                new OcrTextBlock.Point(x + 100, y + 16),
                new OcrTextBlock.Point(x, y + 16)));
    }
}