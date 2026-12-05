package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrDocumentClassifier;
import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;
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
 * 分类器注册表：注册、查找、未知降级与重复注册保护。
 * 每个分类器可单独构造，验证其独立测试能力。
 */
class OcrClassifierRegistryTest {

    /**
     * 场景：默认注册表
     * 前置：无 Spring 容器
     * 输入：无
     * 预期：包含四类文档，且不包含 UNKNOWN
     */
    @Test
    @DisplayName("注册表：默认包含五类文档")
    void shouldRegisterFiveDefaultClassifiers() {
        OcrClassifierRegistry registry = OcrClassifierRegistry.defaultRegistry();

        assertTrue(registry.supports(OcrDocumentClassifier.DRUG_BOX));
        assertTrue(registry.supports(OcrDocumentClassifier.ID_CARD));
        assertTrue(registry.supports(OcrDocumentClassifier.RECEIPT));
        assertTrue(registry.supports(OcrDocumentClassifier.LAB_REPORT));
        assertTrue(registry.supports(OcrDocumentClassifier.DOCUMENT));
        assertFalse(registry.supports(OcrDocumentClassifier.UNKNOWN));
        assertEquals(5, registry.supportedTypes().size());
    }

    /**
     * 场景：药盒分类器独立执行
     * 前置：直接构造默认注册表
     * 输入：药盒版式
     * 预期：返回药盒字段与 MEDICATION 标签，不依赖 OcrStructureService
     */
    @Test
    @DisplayName("分类器：药盒字段可独立抽取")
    void shouldClassifyDrugBoxIndependently() {
        OcrTypeResult result = OcrClassifierRegistry.defaultRegistry().classify(
                OcrDocumentClassifier.DRUG_BOX,
                layout("药品名称:阿司匹林肠溶片", "国药准字H12345678"));

        assertEquals(OcrDocumentClassifier.DRUG_BOX, result.documentType());
        assertTrue(result.tags().contains("MEDICATION"));
        assertEquals("drug_name", result.requiredField());
        assertFalse(result.fields().isEmpty());
    }

    /**
     * 场景：未注册类型
     * 前置：默认注册表
     * 输入：UNKNOWN 或 FOO
     * 预期：返回统一降级结果，不抛异常
     */
    @Test
    @DisplayName("注册表：未注册类型返回 UNKNOWN")
    void shouldReturnUnknownForUnregisteredType() {
        OcrClassifierRegistry registry = OcrClassifierRegistry.defaultRegistry();

        assertEquals(OcrDocumentClassifier.UNKNOWN,
                registry.classify(OcrDocumentClassifier.UNKNOWN, layout("任意文本")).documentType());
        assertEquals(OcrDocumentClassifier.UNKNOWN,
                registry.classify("FOO", layout("任意文本")).documentType());
    }

    /**
     * 场景：重复注册同一 documentType
     * 前置：两个分类器声明相同类型
     * 输入：重复分类器列表
     * 预期：构造时抛 IllegalStateException，阻止歧义路由
     */
    /**
     * 场景：注册表收到 null 分类器列表
     * 前置：无 Spring 容器，手工构造
     * 输入：null
     * 预期：按空注册表处理，null 类型安全降级为 UNKNOWN
     */
    @Test
    @DisplayName("注册表：null 列表按空注册表处理")
    void shouldHandleNullClassifierList() {
        OcrClassifierRegistry registry = new OcrClassifierRegistry(null);

        assertFalse(registry.supports(OcrDocumentClassifier.DRUG_BOX));
        assertFalse(registry.supports(null));
        assertEquals(OcrDocumentClassifier.UNKNOWN,
                registry.classify(null, layout("任意文本")).documentType());
    }

    @Test
    @DisplayName("注册表：重复 documentType 拒绝注册")
    void shouldRejectDuplicateDocumentType() {
        OcrTypeClassifier first = classifierOf(OcrDocumentClassifier.DRUG_BOX);
        OcrTypeClassifier second = classifierOf(OcrDocumentClassifier.DRUG_BOX);

        assertThrows(IllegalStateException.class,
                () -> new OcrClassifierRegistry(List.of(first, second)));
    }

    /**
     * 场景：只注册一个自定义分类器
     * 前置：不加载默认分类器
     * 输入：仅药盒分类器
     * 预期：药盒可用，其他类型降级；证明分类器可独立部署与测试
     */
    @Test
    @DisplayName("注册表：分类器可独立组合部署")
    void shouldSupportIndependentComposition() {
        OcrClassifierRegistry registry = new OcrClassifierRegistry(
                List.of(new DrugBoxTypeClassifier()));

        assertTrue(registry.supports(OcrDocumentClassifier.DRUG_BOX));
        assertFalse(registry.supports(OcrDocumentClassifier.ID_CARD));
        assertEquals(OcrDocumentClassifier.UNKNOWN,
                registry.classify(OcrDocumentClassifier.ID_CARD, layout("任意文本")).documentType());
    }

    private OcrTypeClassifier classifierOf(String type) {
        return new OcrTypeClassifier() {
            @Override
            public String documentType() {
                return type;
            }

            @Override
            public OcrTypeResult classify(OcrLayoutAnalyzer.Result layout) {
                return new OcrTypeResult(type, List.of(), List.of(), null);
            }
        };
    }

    private OcrLayoutAnalyzer.Result layout(String... lines) {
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