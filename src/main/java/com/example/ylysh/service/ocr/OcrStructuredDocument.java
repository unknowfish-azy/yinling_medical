package com.example.ylysh.service.ocr;

import java.util.List;

/**
 * 统一 OCR 结构化输出。坐标统一为像素，字段值保留原文与归一化值两份，
 * 便于前端定位、人工核对与下游规则复用。
 */
public record OcrStructuredDocument(
        String version,
        String documentType,
        double documentTypeConfidence,
        int imageWidth,
        int imageHeight,
        List<Block> blocks,
        List<Line> lines,
        List<Paragraph> paragraphs,
        List<Field> fields,
        List<String> tags,
        List<String> warnings) {

    public OcrStructuredDocument {
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        lines = lines == null ? List.of() : List.copyOf(lines);
        paragraphs = paragraphs == null ? List.of() : List.copyOf(paragraphs);
        fields = fields == null ? List.of() : List.copyOf(fields);
        tags = tags == null ? List.of() : List.copyOf(tags);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    /** 标准化文字块：保留原始四点坐标，并补充轴对齐外接框与所属行列 */
    public record Block(
            int id,
            String text,
            double confidence,
            int x,
            int y,
            int width,
            int height,
            List<List<Integer>> polygon,
            int lineIndex,
            int paragraphIndex) {
    }

    public record Line(
            int index,
            String text,
            double confidence,
            int x,
            int y,
            int width,
            int height,
            List<Integer> blockIds) {
    }

    public record Paragraph(
            int index,
            String text,
            int x,
            int y,
            int width,
            int height,
            List<Integer> lineIndexes) {
    }

    /** 抽取字段：sourceBlockIds 指回 blocks[].id，x/y/width/height 为字段所在行外接框 */
    public record Field(
            String key,
            String label,
            String value,
            String normalizedValue,
            double confidence,
            List<Integer> sourceBlockIds,
            int x,
            int y,
            int width,
            int height) {
    }
}