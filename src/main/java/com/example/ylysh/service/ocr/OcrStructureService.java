package com.example.ylysh.service.ocr;

import com.example.ylysh.service.ocr.classifier.OcrClassifierRegistry;
import com.example.ylysh.service.ocr.classifier.OcrTypeResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * OCR 结构化编排层：清洗 → 版式还原 → 文档类型判定 → 分类器注册表路由 → 统一 JSON。
 * <p>
 * 本类属于通用识别与编排层，不包含任何具体业务的字段规则。业务差异全部下沉到
 * {@link com.example.ylysh.service.ocr.classifier.OcrTypeClassifier} 实现，
 * 新增 documentType 只需注册新分类器，无需修改本类。
 * <p>
 * 华为通用 OCR 响应本身不携带 documentType，因此这里以一次通用识别结果为输入，
 * 先做类型判定，再交给注册表路由；全流程只调用一次 OCR。
 */
@Slf4j
@Service
public class OcrStructureService {

    public static final String VERSION = "1.0";

    private final OcrClassifierRegistry classifierRegistry;

    public OcrStructureService(OcrClassifierRegistry classifierRegistry) {
        this.classifierRegistry = classifierRegistry;
    }

    /** 不启动 Spring 时使用的独立实例，供单测与离线工具调用 */
    public static OcrStructureService standalone() {
        return new OcrStructureService(OcrClassifierRegistry.defaultRegistry());
    }

    public OcrStructuredDocument structure(List<OcrTextBlock> rawBlocks) {
        long structureStart = System.nanoTime();
        List<OcrTextBlock> blocks = clean(rawBlocks);
        log.debug("OCR 结构化开始：原始块={}，有效块={}",
                rawBlocks == null ? 0 : rawBlocks.size(), blocks.size());
        if (blocks.isEmpty()) {
            log.debug("OCR 结构化降级：没有可识别文字，返回 EMPTY_OCR，耗时={}ms",
                    elapsedMs(structureStart));
            return new OcrStructuredDocument(VERSION, OcrDocumentClassifier.UNKNOWN, 0.30,
                    0, 0, List.of(), List.of(), List.of(), List.of(),
                    List.of("EMPTY"), List.of("EMPTY_OCR"));
        }

        // 通用识别结果只解析一次，后续分类与字段抽取共享同一份版式数据。
        OcrLayoutAnalyzer.Result layout = OcrLayoutAnalyzer.analyze(blocks);
        List<String> lineTexts = layout.lines().stream()
                .map(OcrStructuredDocument.Line::text).toList();
        OcrDocumentClassifier.Result classification = OcrDocumentClassifier.classify(lineTexts);
        log.debug("OCR 文档分类：documentType={}，confidence={}，scores={}",
                classification.type(), classification.confidence(), classification.scores());

        OcrTypeResult route = route(classification.type(), layout);
        log.debug("OCR 路由处理完成：documentType={}，fields={}",
                route.documentType(), route.fields().size());

        Set<String> tags = new LinkedHashSet<>();
        Set<String> warnings = new LinkedHashSet<>();
        tags.add(route.documentType());
        tags.addAll(route.tags());
        if (layout.paragraphs().size() > 1) {
            tags.add("MULTI_PARAGRAPH");
        }
        if (blocks.stream().anyMatch(block -> block.confidence() < 0.75)) {
            tags.add("LOW_CONFIDENCE");
            warnings.add("LOW_CONFIDENCE_BLOCK");
        }
        if (OcrDocumentClassifier.UNKNOWN.equals(route.documentType())) {
            warnings.add("UNKNOWN_DOCUMENT");
        }
        if (route.requiredField() != null
                && route.fields().stream().noneMatch(field -> field.key().equals(route.requiredField()))) {
            tags.add("FIELD_INCOMPLETE");
            warnings.add("MISSING_REQUIRED_FIELD:" + route.requiredField());
        }

        List<OcrStructuredDocument.Block> normalizedBlocks = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            OcrTextBlock block = blocks.get(i);
            OcrTextBlock.Box box = block.box();
            normalizedBlocks.add(new OcrStructuredDocument.Block(
                    i, block.text(), block.confidence(), box.x(), box.y(), box.width(), box.height(),
                    polygonOf(block), layout.lineIndexByBlock()[i], layout.paragraphIndexByBlock()[i]));
        }

        int width = blocks.stream().mapToInt(OcrTextBlock::maxX).max().orElse(0);
        int height = blocks.stream().mapToInt(OcrTextBlock::maxY).max().orElse(0);
        log.debug("OCR 结构化结束：documentType={}，blocks={}，lines={}，paragraphs={}，fields={}，warnings={}，耗时={}ms",
                route.documentType(), normalizedBlocks.size(), layout.lines().size(),
                layout.paragraphs().size(), route.fields().size(), warnings,
                elapsedMs(structureStart));
        return new OcrStructuredDocument(VERSION, route.documentType(),
                classification.confidence(), width, height,
                normalizedBlocks, layout.lines(), layout.paragraphs(), route.fields(),
                List.copyOf(tags), List.copyOf(warnings));
    }

    /**
     * 路由规则：
     * <ol>
     *   <li>documentType 为空、空白或 UNKNOWN 时直接使用默认降级；</li>
     *   <li>注册表中没有对应分类器时记录 WARN 并降级为 UNKNOWN；</li>
     *   <li>分类器执行异常时记录 ERROR、耗时并降级，不影响通用识别结果返回；</li>
     *   <li>新增类型只需注册新的 {@code OcrTypeClassifier}，本方法无需修改。</li>
     * </ol>
     */
    private OcrTypeResult route(String documentType, OcrLayoutAnalyzer.Result layout) {
        String type = validateDocumentType(documentType);
        long start = System.nanoTime();
        try {
            OcrTypeResult result = classifierRegistry.classify(type, layout);
            log.debug("OCR 分类器完成：documentType={}，fields={}，耗时={}ms",
                    type, result.fields().size(), elapsedMs(start));
            return result;
        } catch (RuntimeException e) {
            log.error("OCR 分类器异常：documentType={}，耗时={}ms，降级为 UNKNOWN",
                    type, elapsedMs(start), e);
            return OcrTypeResult.unknown();
        }
    }

    /** documentType 合法性校验：空值或未注册类型统一降级为 UNKNOWN */
    private String validateDocumentType(String documentType) {
        if (documentType == null || documentType.isBlank()) {
            log.warn("OCR documentType 为空，按 UNKNOWN 降级");
            return OcrDocumentClassifier.UNKNOWN;
        }
        String type = documentType.trim().toUpperCase(Locale.ROOT);
        if (OcrDocumentClassifier.UNKNOWN.equals(type)) {
            log.debug("OCR documentType=UNKNOWN，进入默认降级分支");
            return OcrDocumentClassifier.UNKNOWN;
        }
        if (!classifierRegistry.supports(type)) {
            log.warn("OCR documentType 未注册：{}，按 UNKNOWN 降级", documentType);
            return OcrDocumentClassifier.UNKNOWN;
        }
        return type;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /** 供无坐标的纯文本调试与离线测试使用；每行合成一个等宽文字块 */
    public OcrStructuredDocument structureText(String text) {
        if (text == null || text.isBlank()) {
            return structure(List.of());
        }
        List<OcrTextBlock> blocks = new ArrayList<>();
        String[] lines = text.split("\\R");
        int y = 0;
        for (String line : lines) {
            String normalized = OcrTextCleaner.normalize(line);
            if (normalized.isBlank()) {
                continue;
            }
            blocks.add(new OcrTextBlock(normalized, 1.0, List.of(
                    new OcrTextBlock.Point(0, y),
                    new OcrTextBlock.Point(400, y),
                    new OcrTextBlock.Point(400, y + 16),
                    new OcrTextBlock.Point(0, y + 16))));
            y += 24;
        }
        return structure(blocks);
    }

    private static List<OcrTextBlock> clean(List<OcrTextBlock> rawBlocks) {
        if (rawBlocks == null) {
            return List.of();
        }
        List<OcrTextBlock> blocks = new ArrayList<>();
        for (OcrTextBlock block : rawBlocks) {
            if (block == null || block.blank()) {
                continue;
            }
            blocks.add(new OcrTextBlock(OcrTextCleaner.normalize(block.text()),
                    block.confidence(), block.polygon()));
        }
        return blocks;
    }

    private static List<List<Integer>> polygonOf(OcrTextBlock block) {
        List<List<Integer>> polygon = new ArrayList<>();
        for (OcrTextBlock.Point point : block.polygon()) {
            polygon.add(List.of(point.x(), point.y()));
        }
        return polygon;
    }
}