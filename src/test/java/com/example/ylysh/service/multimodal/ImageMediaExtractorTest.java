package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.HuaweiOcrService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 图片抽取：复用已有 OCR，重点验证三种结果严格区分。
 * <p>
 * 「没识别到文字」与「OCR 不可用」必须分开：前者说明文件没问题、换个素材即可，
 * 后者说明环境缺凭证、补齐配置后重新处理就能救回来——混为一谈会让管理端做错动作。
 */
class ImageMediaExtractorTest {

    @TempDir
    Path tempDir;

    private HuaweiOcrService ocr;
    private ImageMediaExtractor extractor;

    @BeforeEach
    void setUp() {
        ocr = mock(HuaweiOcrService.class);
        extractor = new ImageMediaExtractor(ocr);
    }

    private MediaSource source(String fileName, byte[] bytes) throws IOException {
        Path file = tempDir.resolve(fileName);
        Files.write(file, bytes);
        return new MediaSource(1L, "标题", fileName, file, MediaKind.IMAGE);
    }

    @Test
    @DisplayName("识别成功：整图作为单个片段，locator 记为「整图」")
    void recognizedTextBecomesSingleSegment() throws IOException {
        when(ocr.recognizeLines(any(byte[].class)))
                .thenReturn(List.of("术后饮食指导", "  ", "清淡易消化，少油腻"));

        MediaExtractResult result = extractor.extract(source("宣教.png", new byte[]{1, 2, 3}));

        assertTrue(result.ok());
        assertFalse(result.degraded());
        assertEquals("huawei-ocr", result.extractor());
        assertEquals(1, result.segments().size());
        assertEquals("整图", result.segments().get(0).locator());
        assertEquals("术后饮食指导\n清淡易消化，少油腻", result.segments().get(0).text(),
                "空白行必须被清掉，否则会生成只有换行的空切片");
        assertEquals("[整图] 术后饮食指导\n清淡易消化，少油腻", result.text(),
                "正文由片段拼出并带定位前缀，保证入库内容与溯源位置是同一份数据");
        assertTrue(result.hasContent());
    }

    @Test
    @DisplayName("OCR 可用但没有文字：判为「内容为空」，与解析失败区分")
    void noTextIsReportedAsEmpty() throws IOException {
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of());

        MediaExtractResult result = extractor.extract(source("空白.png", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertFalse(result.degraded(), "文件没问题只是没内容，不应标降级");
        assertEquals("图片中未识别到任何文字", result.message());
        assertTrue(result.segments().isEmpty());
    }

    @Test
    @DisplayName("OCR 未配置：降级并给出可执行的修复提示，不让上传接口失败")
    void missingCredentialsDegradeWithActionableHint() throws IOException {
        when(ocr.recognizeLines(any(byte[].class)))
                .thenThrow(new IllegalStateException("华为云 OCR 未配置 AK/SK"));

        MediaExtractResult result = extractor.extract(source("宣教.png", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.message().contains("未配置云端 OCR"), result.message());
        assertTrue(result.message().contains("重新处理"), result.message());
    }

    @Test
    @DisplayName("OCR 调用失败：降级并带上原因摘要，便于定位")
    void ocrFailureDegradesWithReason() throws IOException {
        when(ocr.recognizeLines(any(byte[].class)))
                .thenThrow(new RuntimeException("网关超时"));

        MediaExtractResult result = extractor.extract(source("宣教.png", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.message().contains("图片文字识别失败"), result.message());
        assertTrue(result.message().contains("网关超时"), result.message());
    }

    @Test
    @DisplayName("文件不存在：判为失败而不是降级，重试也救不回来")
    void missingFileFails() {
        MediaSource source = new MediaSource(1L, "标题", "丢失.png", tempDir.resolve("丢失.png"),
                MediaKind.IMAGE);

        MediaExtractResult result = extractor.extract(source);

        assertFalse(result.ok());
        assertFalse(result.degraded());
        assertTrue(result.message().contains("不存在或不可读"), result.message());
    }

    @Test
    @DisplayName("零字节文件：判为内容为空")
    void emptyFileIsReportedAsEmpty() throws IOException {
        MediaExtractResult result = extractor.extract(source("空.png", new byte[0]));

        assertFalse(result.ok());
        assertEquals("图片文件内容为空", result.message());
    }

    @Test
    @DisplayName("超长截图：截断并如实标记，避免一条切片把索引撑爆")
    void oversizedTextIsTruncated() throws IOException {
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of("字".repeat(9000)));

        MediaExtractResult result = extractor.extract(source("长截图.png", new byte[]{1, 2, 3}));

        assertTrue(result.ok());
        assertTrue(result.truncated());
        assertEquals(8000, result.segments().get(0).text().length(),
                "截断的是片段正文，定位前缀不计入字数上限");
    }

    @Test
    @DisplayName("抽取器标识：类型与名称用于排查是哪条链路出的问题")
    void extractorIdentity() {
        assertEquals(MediaKind.IMAGE, extractor.kind());
        assertEquals("huawei-ocr", extractor.name());
    }
}
