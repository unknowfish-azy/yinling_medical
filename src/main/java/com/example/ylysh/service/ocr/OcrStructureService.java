package com.example.ylysh.service.ocr;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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

    public OcrStructuredDocument structure(List<OcrTextBlock> rawBlocks) {
        List<OcrTextBlock> blocks = clean(rawBlocks);
        log.debug("OCR 结构化开始：原始块={}，有效块={}",
                rawBlocks == null ? 0 : rawBlocks.size(), blocks.size());
        if (blocks.isEmpty()) {
            log.debug("OCR 结构化降级：没有可识别文字，返回 EMPTY_OCR");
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
        log.debug("OCR 结构化结束：documentType={}，blocks={}，lines={}，paragraphs={}，fields={}，warnings={}",
                route.type(), normalizedBlocks.size(), layout.lines().size(),
                layout.paragraphs().size(), route.fields().size(), warnings);
        return new OcrStructuredDocument(VERSION, route.type(),
                classification.confidence(), width, height,
                normalizedBlocks, layout.lines(), layout.paragraphs(), route.fields(),
                List.copyOf(tags), List.copyOf(warnings));
    }

    /**
     * 按 documentType 动态路由。所有已定义类型都有独立分支，未知值走默认降级分支，
     * 保留原文、版式与质量提示，不因为类型不认识而丢弃识别结果。
     */
    private RouteResult route(String documentType, OcrLayoutAnalyzer.Result layout) {
        String type = documentType == null ? OcrDocumentClassifier.UNKNOWN : documentType;
        log.debug("OCR 路由分发：documentType={}", type);
        return switch (type) {
            case OcrDocumentClassifier.DRUG_BOX -> drugBox(layout);
            case OcrDocumentClassifier.ID_CARD -> idCard(layout);
            case OcrDocumentClassifier.RECEIPT -> receipt(layout);
            case OcrDocumentClassifier.DOCUMENT -> document(layout);
            default -> {
                log.debug("OCR 未知 documentType={}，进入默认降级分支", type);
                yield unknown(layout, type);
            }
        };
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