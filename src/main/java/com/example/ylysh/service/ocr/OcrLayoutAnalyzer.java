package com.example.ylysh.service.ocr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 版式还原：按纵坐标聚行、按行间距分段，并回填每个文字块所属的行/段。
 * 只使用坐标，不依赖具体 OCR 厂商；坐标缺失时退化为按原始顺序逐块成行。
 */
public final class OcrLayoutAnalyzer {

    public record Result(
            List<OcrStructuredDocument.Line> lines,
            List<OcrStructuredDocument.Paragraph> paragraphs,
            int[] lineIndexByBlock,
            int[] paragraphIndexByBlock) {
    }

    private OcrLayoutAnalyzer() {
    }

    public static Result analyze(List<OcrTextBlock> blocks) {
        int size = blocks == null ? 0 : blocks.size();
        int[] lineOf = new int[size];
        int[] paragraphOf = new int[size];
        java.util.Arrays.fill(lineOf, -1);
        java.util.Arrays.fill(paragraphOf, -1);
        if (size == 0) {
            return new Result(List.of(), List.of(), lineOf, paragraphOf);
        }

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            order.add(i);
        }
        order.sort(Comparator
                .comparingInt((Integer i) -> blocks.get(i).minY())
                .thenComparingInt(i -> blocks.get(i).minX()));

        List<List<Integer>> groups = new ArrayList<>();
        for (int index : order) {
            List<Integer> current = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            if (current != null && sameLine(blocks, current, blocks.get(index))) {
                current.add(index);
            } else {
                List<Integer> group = new ArrayList<>();
                group.add(index);
                groups.add(group);
            }
        }

        List<OcrStructuredDocument.Line> lines = new ArrayList<>();
        for (int lineIndex = 0; lineIndex < groups.size(); lineIndex++) {
            List<Integer> group = groups.get(lineIndex);
            group.sort(Comparator.comparingInt(i -> blocks.get(i).minX()));
            lines.add(buildLine(lineIndex, group, blocks));
            for (int blockId : group) {
                lineOf[blockId] = lineIndex;
            }
        }

        List<OcrStructuredDocument.Paragraph> paragraphs = new ArrayList<>();
        List<Integer> currentLines = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!currentLines.isEmpty() && newParagraph(lines.get(i - 1), lines.get(i))) {
                paragraphs.add(buildParagraph(paragraphs.size(), currentLines, lines, paragraphOf));
                currentLines = new ArrayList<>();
            }
            currentLines.add(i);
        }
        if (!currentLines.isEmpty()) {
            paragraphs.add(buildParagraph(paragraphs.size(), currentLines, lines, paragraphOf));
        }
        return new Result(lines, paragraphs, lineOf, paragraphOf);
    }

    private static boolean sameLine(List<OcrTextBlock> blocks, List<Integer> group, OcrTextBlock block) {
        if (!block.hasGeometry()
                || group.stream().noneMatch(index -> blocks.get(index).hasGeometry())) {
            return false;
        }
        int top = group.stream().mapToInt(i -> blocks.get(i).minY()).min().orElse(block.minY());
        int bottom = group.stream().mapToInt(i -> blocks.get(i).maxY()).max().orElse(block.maxY());
        int height = Math.max(1, bottom - top);
        int blockHeight = Math.max(1, block.maxY() - block.minY());
        int overlap = Math.max(0, Math.min(bottom, block.maxY()) - Math.max(top, block.minY()));
        double ratio = (double) overlap / Math.max(1, Math.min(height, blockHeight));
        double centerDiff = Math.abs((top + bottom) / 2.0 - (block.minY() + block.maxY()) / 2.0);
        return ratio >= 0.5 || centerDiff <= Math.max(6, 0.5 * Math.min(height, blockHeight));
    }

    private static OcrStructuredDocument.Line buildLine(int index, List<Integer> ids,
                                                        List<OcrTextBlock> blocks) {
        int x = ids.stream().mapToInt(i -> blocks.get(i).minX()).min().orElse(0);
        int y = ids.stream().mapToInt(i -> blocks.get(i).minY()).min().orElse(0);
        int right = ids.stream().mapToInt(i -> blocks.get(i).maxX()).max().orElse(x);
        int bottom = ids.stream().mapToInt(i -> blocks.get(i).maxY()).max().orElse(y);
        String text = OcrTextCleaner.normalize(ids.stream()
                .map(i -> blocks.get(i).text())
                .reduce("", (left, rightText) -> left.isBlank() ? rightText : left + " " + rightText));
        double confidence = ids.stream()
                .map(blocks::get)
                .mapToDouble(OcrTextBlock::confidence)
                .average().orElse(0);
        return new OcrStructuredDocument.Line(index, text, confidence, x, y,
                Math.max(0, right - x), Math.max(0, bottom - y), List.copyOf(ids));
    }

    private static boolean newParagraph(OcrStructuredDocument.Line previous, OcrStructuredDocument.Line next) {
        int gap = next.y() - (previous.y() + previous.height());
        int threshold = Math.max(12, (int) (1.2 * Math.max(previous.height(), next.height())));
        return gap > threshold;
    }

    private static OcrStructuredDocument.Paragraph buildParagraph(
            int index, List<Integer> lineIndexes,
            List<OcrStructuredDocument.Line> lines, int[] paragraphOf) {
        List<OcrStructuredDocument.Line> selected = lineIndexes.stream().map(lines::get).toList();
        int x = selected.stream().mapToInt(OcrStructuredDocument.Line::x).min().orElse(0);
        int y = selected.stream().mapToInt(OcrStructuredDocument.Line::y).min().orElse(0);
        int right = selected.stream().mapToInt(line -> line.x() + line.width()).max().orElse(x);
        int bottom = selected.stream().mapToInt(line -> line.y() + line.height()).max().orElse(y);
        String text = selected.stream().map(OcrStructuredDocument.Line::text)
                .reduce((left, rightText) -> left + "\n" + rightText).orElse("");
        for (int lineIndex : lineIndexes) {
            for (int blockId : lines.get(lineIndex).blockIds()) {
                paragraphOf[blockId] = index;
            }
        }
        return new OcrStructuredDocument.Paragraph(index, text, x, y,
                Math.max(0, right - x), Math.max(0, bottom - y), List.copyOf(lineIndexes));
    }
}