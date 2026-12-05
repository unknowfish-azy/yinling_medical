package com.example.ylysh.service.ocr;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OcrLayoutAnalyzerTest {

    @Test
    @DisplayName("同一行文字块按坐标合并并按 x 排序")
    void shouldGroupSameLineBlocks() {
        OcrLayoutAnalyzer.Result result = OcrLayoutAnalyzer.analyze(List.of(
                block("第二段", 110, 0),
                block("第一段", 0, 1)));

        assertEquals(1, result.lines().size());
        assertEquals("第一段第二段", result.lines().get(0).text());
        assertEquals(List.of(1, 0), result.lines().get(0).blockIds());
    }

    @Test
    @DisplayName("行间距过大时分成不同段落")
    void shouldSplitParagraphsByVerticalGap() {
        OcrLayoutAnalyzer.Result result = OcrLayoutAnalyzer.analyze(List.of(
                block("第一行", 0, 0),
                block("第二行", 0, 60)));

        assertEquals(2, result.lines().size());
        assertEquals(2, result.paragraphs().size());
        assertEquals(0, result.paragraphIndexByBlock()[0]);
        assertEquals(1, result.paragraphIndexByBlock()[1]);
    }

    @Test
    @DisplayName("缺少坐标时按原始顺序逐块成行")
    void shouldFallbackWhenGeometryMissing() {
        OcrLayoutAnalyzer.Result result = OcrLayoutAnalyzer.analyze(List.of(
                new OcrTextBlock("甲", 0.9, List.of()),
                new OcrTextBlock("乙", 0.9, List.of())));

        assertEquals(2, result.lines().size());
        assertEquals("甲", result.lines().get(0).text());
        assertEquals("乙", result.lines().get(1).text());
    }

    private OcrTextBlock block(String text, int x, int y) {
        return new OcrTextBlock(text, 0.95, List.of(
                new OcrTextBlock.Point(x, y),
                new OcrTextBlock.Point(x + 90, y),
                new OcrTextBlock.Point(x + 90, y + 16),
                new OcrTextBlock.Point(x, y + 16)));
    }
}