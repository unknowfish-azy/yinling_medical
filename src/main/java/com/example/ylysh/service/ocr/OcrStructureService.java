package com.example.ylysh.service.ocr;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * OCR 结构化入口：清洗 → 版式还原 → 文档分类 → 按 documentType 动态路由 → 统一 JSON。
 * <p>
 * 华为通用 OCR 响应本身不携带 documentType，因此这里以一次通用识别结果为输入，
 * 先做统一分类得到 documentType，再分发到对应专用分支；全流程只调用一次 OCR，
 * 不在分类器内部重复取图或重复识别。
 */
@Slf4j
@Service
public class OcrStructureService {

    public static final String VERSION = "1.0";

    /** 允许进入专用分类器的 documentType 白名单 */
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            OcrDocumentClassifier.DRUG_BOX,
            OcrDocumentClassifier.ID_CARD,
            OcrDocumentClassifier.RECEIPT,
            OcrDocumentClassifier.DOCUMENT);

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

        RouteResult route = route(classification.type(), layout);
        log.debug("OCR 路由处理完成：documentType={}，fields={}",
                route.type(), route.fields().size());

        Set<String> tags = new LinkedHashSet<>();
        Set<String> warnings = new LinkedHashSet<>();
        tags.add(route.type());
        tags.addAll(route.tags());
        if (layout.paragraphs().size() > 1) {
            tags.add("MULTI_PARAGRAPH");
        }
        if (blocks.stream().anyMatch(block -> block.confidence() < 0.75)) {
            tags.add("LOW_CONFIDENCE");
            warnings.add("LOW_CONFIDENCE_BLOCK");
        }
        if (OcrDocumentClassifier.UNKNOWN.equals(route.type())) {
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
                route.type(), normalizedBlocks.size(), layout.lines().size(),
                layout.paragraphs().size(), route.fields().size(), warnings,
                elapsedMs(structureStart));
        return new OcrStructuredDocument(VERSION, route.type(),
                classification.confidence(), width, height,
                normalizedBlocks, layout.lines(), layout.paragraphs(), route.fields(),
                List.copyOf(tags), List.copyOf(warnings));
    }

    /**
     * 路由规则与扩展点：
     * <ol>
     *   <li>仅 {@link #SUPPORTED_TYPES} 中的 documentType 进入专用分类器；</li>
     *   <li>新增类型时，把枚举值加入 SUPPORTED_TYPES，并在 {@link #dispatch} 增加 case 与专用方法；</li>
     *   <li>未匹配类型统一走 default → UNKNOWN，保留原文与版式，不丢弃识别结果；</li>
     *   <li>每个专用分支由 {@link #branch} 统一包裹异常捕获、耗时统计与失败降级。</li>
     * </ol>
     */
    private RouteResult route(String documentType, OcrLayoutAnalyzer.Result layout) {
        String type = validateDocumentType(documentType);
        long start = System.nanoTime();
        RouteResult result = dispatch(type, layout);
        log.debug("OCR 路由完成：documentType={}，fields={}，耗时={}ms",
                type, result.fields().size(), elapsedMs(start));
        return result;
    }

    /** documentType 合法性校验：空值或未登记类型统一降级为 UNKNOWN */
    private String validateDocumentType(String documentType) {
        if (documentType == null || documentType.isBlank()) {
            log.warn("OCR documentType 为空，按 UNKNOWN 降级");
            return OcrDocumentClassifier.UNKNOWN;
        }
        String type = documentType.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_TYPES.contains(type)) {
            log.warn("OCR documentType 非法：{}，按 UNKNOWN 降级", documentType);
            return OcrDocumentClassifier.UNKNOWN;
        }
        return type;
    }

    private RouteResult dispatch(String type, OcrLayoutAnalyzer.Result layout) {
        log.debug("OCR 路由分发：documentType={}", type);
        return switch (type) {
            case OcrDocumentClassifier.DRUG_BOX ->
                    branch(OcrDocumentClassifier.DRUG_BOX, layout, () -> drugBox(layout));
            case OcrDocumentClassifier.ID_CARD ->
                    branch(OcrDocumentClassifier.ID_CARD, layout, () -> idCard(layout));
            case OcrDocumentClassifier.RECEIPT ->
                    branch(OcrDocumentClassifier.RECEIPT, layout, () -> receipt(layout));
            case OcrDocumentClassifier.DOCUMENT ->
                    branch(OcrDocumentClassifier.DOCUMENT, layout, () -> document(layout));
            default -> {
                log.debug("OCR 未匹配专用分类器：documentType={}，进入默认降级分支", type);
                yield unknown(layout, OcrDocumentClassifier.UNKNOWN);
            }
        };
    }

    /** 专用分支统一包装：计时、异常捕获、错误日志与失败降级 */
    private RouteResult branch(String type, OcrLayoutAnalyzer.Result layout,
                               Supplier<RouteResult> action) {
        long start = System.nanoTime();
        try {
            RouteResult result = action.get();
            log.debug("OCR 专用分支完成：documentType={}，fields={}，耗时={}ms",
                    type, result.fields().size(), elapsedMs(start));
            return result;
        } catch (RuntimeException e) {
            log.error("OCR 专用分支异常：documentType={}，耗时={}ms，降级为 UNKNOWN",
                    type, elapsedMs(start), e);
            return unknown(layout, OcrDocumentClassifier.UNKNOWN);
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private RouteResult drugBox(OcrLayoutAnalyzer.Result layout) {
        log.debug("OCR 专用分支：DRUG_BOX 药盒字段抽取");
        return new RouteResult(OcrDocumentClassifier.DRUG_BOX,
                OcrFieldExtractor.extract(OcrDocumentClassifier.DRUG_BOX, layout.lines()),
                List.of("MEDICATION"), "drug_name");
    }

    private RouteResult idCard(OcrLayoutAnalyzer.Result layout) {
        log.debug("OCR 专用分支：ID_CARD 证件字段抽取");
        return new RouteResult(OcrDocumentClassifier.ID_CARD,
                OcrFieldExtractor.extract(OcrDocumentClassifier.ID_CARD, layout.lines()),
                List.of("IDENTITY"), "id_number");
    }

    private RouteResult receipt(OcrLayoutAnalyzer.Result layout) {
        log.debug("OCR 专用分支：RECEIPT 票据要素抽取");
        return new RouteResult(OcrDocumentClassifier.RECEIPT,
                OcrFieldExtractor.extract(OcrDocumentClassifier.RECEIPT, layout.lines()),
                List.of("FINANCE"), "invoice_number");
    }

    private RouteResult document(OcrLayoutAnalyzer.Result layout) {
        log.debug("OCR 专用分支：DOCUMENT 文档段落与要素抽取");
        return new RouteResult(OcrDocumentClassifier.DOCUMENT,
                OcrFieldExtractor.extract(OcrDocumentClassifier.DOCUMENT, layout.lines()),
                List.of("TEXT"), null);
    }

    private RouteResult unknown(OcrLayoutAnalyzer.Result layout, String type) {
        log.debug("OCR 默认降级分支：保留原文与版式，不输出业务字段，type={}", type);
        return new RouteResult(type, List.of(), List.of("UNKNOWN"), null);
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

    private record RouteResult(String type, List<OcrStructuredDocument.Field> fields,
                               List<String> tags, String requiredField) {
    }
}