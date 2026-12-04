package com.example.ylysh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图像质量前置校验。
 * <p>
 * 用合成图验证判定边界：这不是伪造评测样本，而是给"拍糊/太暗/太远"三条拒绝路径
 * 各造一个可控输入，确保阈值不会因为改动而悄悄失效。真实照片集的评测走
 * {@code scripts/ocr-benchmark/}，两条通道不混用。
 */
class ImageQualityTest {

    @Test
    @DisplayName("清晰的棋盘图应判定可用")
    void shouldPassSharpImage() {
        ImageQuality.Report report = ImageQuality.of(checkerboard(600, 600, 8, 0, 255));
        assertTrue(report.ok(), "清晰图应通过，实际 " + report.verdict() + " / " + report.sharpness());
        assertEquals(ImageQuality.OK, report.verdict());
        assertEquals(600, report.width());
        assertTrue(report.sharpness() > ImageQuality.MIN_SHARPNESS);
    }

    @Test
    @DisplayName("纯色图判为模糊：没有边缘就没有可识别的文字")
    void shouldRejectUniformImage() {
        ImageQuality.Report report = ImageQuality.of(checkerboard(600, 600, 8, 128, 128));
        assertEquals(ImageQuality.BLURRY, report.verdict());
        assertFalse(report.ok());
        assertTrue(report.suggestion().contains("拿稳"), "应给出可执行的重拍建议");
    }

    @Test
    @DisplayName("过暗与过曝分别给出不同结论，不能混成一句「看不清」")
    void shouldSeparateDarkAndBright() {
        ImageQuality.Report dark = ImageQuality.of(checkerboard(600, 600, 8, 5, 12));
        assertEquals(ImageQuality.TOO_DARK, dark.verdict());
        assertTrue(dark.text().contains("太暗"));

        ImageQuality.Report bright = ImageQuality.of(checkerboard(600, 600, 8, 248, 255));
        assertEquals(ImageQuality.TOO_BRIGHT, bright.verdict());
        assertTrue(bright.text().contains("过曝"));
    }

    @Test
    @DisplayName("分辨率不足优先判「太远」，而不是让模糊背锅")
    void shouldPreferTooSmallOverBlurry() {
        ImageQuality.Report report = ImageQuality.of(checkerboard(200, 200, 4, 0, 255));
        assertEquals(ImageQuality.TOO_SMALL, report.verdict());
        assertTrue(report.text().contains("200"));
    }

    @Test
    @DisplayName("没有照片内容要拦；无法解码的格式放行交给云端")
    void shouldFailOpenOnUnknownFormat() {
        ImageQuality.Report empty = ImageQuality.analyze(new byte[0]);
        assertFalse(empty.ok(), "空内容应拦下");
        assertEquals(ImageQuality.UNKNOWN, empty.verdict());

        ImageQuality.Report garbage = ImageQuality.analyze("not-an-image".getBytes());
        assertTrue(garbage.ok(), "解析不了不等于照片不合格，应放行");
        assertEquals(ImageQuality.UNKNOWN, garbage.verdict());
    }

    @Test
    @DisplayName("真实 JPG 字节流可以被解码并给出指标")
    void shouldAnalyzeEncodedJpeg() throws Exception {
        BufferedImage image = checkerboard(640, 480, 8, 0, 255);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);

        ImageQuality.Report report = ImageQuality.analyze(out.toByteArray());
        assertTrue(report.ok(), "编码后的清晰图应通过，实际 " + report.verdict());
        assertEquals(640, report.width());
        assertEquals(480, report.height());
    }

    /** 生成棋盘图：size 为格子边长，low/high 为两种灰度 */
    private BufferedImage checkerboard(int width, int height, int size, int low, int high) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                boolean even = ((x / size) + (y / size)) % 2 == 0;
                int value = even ? low : high;
                int rgb = (value << 16) | (value << 8) | value;
                image.setRGB(x, y, rgb);
            }
        }
        return image;
    }
}
