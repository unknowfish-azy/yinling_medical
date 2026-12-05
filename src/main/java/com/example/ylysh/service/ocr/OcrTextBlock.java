package com.example.ylysh.service.ocr;

import java.util.List;

/**
 * OCR 原始文字块：保留文字、置信度与四点坐标，供版式分析与坐标回填。
 * 坐标来自华为云 OCR 的 location，顺序为左上、右上、右下、左下。
 */
public record OcrTextBlock(String text, double confidence, List<Point> polygon) {

    public record Point(int x, int y) {
    }

    public record Box(int x, int y, int width, int height) {
    }

    public OcrTextBlock {
        text = text == null ? "" : text;
        confidence = Double.isFinite(confidence) ? Math.max(0, Math.min(1, confidence)) : 0;
        polygon = polygon == null ? List.of() : List.copyOf(polygon);
    }

    public boolean blank() {
        return text.isBlank();
    }

    public boolean hasGeometry() {
        return !polygon.isEmpty();
    }

    public int minX() {
        return polygon.stream().mapToInt(Point::x).min().orElse(0);
    }

    public int minY() {
        return polygon.stream().mapToInt(Point::y).min().orElse(0);
    }

    public int maxX() {
        return polygon.stream().mapToInt(Point::x).max().orElse(0);
    }

    public int maxY() {
        return polygon.stream().mapToInt(Point::y).max().orElse(0);
    }

    public Box box() {
        if (!hasGeometry()) {
            return new Box(0, 0, 0, 0);
        }
        int x = minX();
        int y = minY();
        return new Box(x, y, Math.max(0, maxX() - x), Math.max(0, maxY() - y));
    }
}