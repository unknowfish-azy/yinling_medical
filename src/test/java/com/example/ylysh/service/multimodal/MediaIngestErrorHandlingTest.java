package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.HuaweiCloudService;
import com.example.ylysh.service.HuaweiOcrService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 入库错误处理与降级矩阵：把四类失败放在一起对照验收。
 * <p>
 * 需求里点名的四类——不支持的格式、解析失败、文件损坏、内容为空——
 * 每类都要有<b>独立且可执行</b>的提示；「能补齐环境救回来」与「重试也没用」必须分成降级与失败。
 */
class MediaIngestErrorHandlingTest {

    private static final long MIB = 1024L * 1024L;

    private static MediaAssetValidator validator(FfmpegTool ffmpeg) {
        return new MediaAssetValidator(ffmpeg, 20 * MIB, 50 * MIB, 200 * MIB);
    }

    private static MockMultipartFile file(String name, byte[] bytes) {
        return new MockMultipartFile("file", name, "application/octet-stream", bytes);
    }

    // ------------------------------------------------------------------ //
    // 一、不支持的格式                                                     //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("不支持的格式：上传入口直接拒绝，文案带出实际扩展名")
    void unsupportedFormatIsRejectedAtUpload() {
        MediaAssetValidator validator = validator(new FfmpegTool("none", "none", 5));

        String message = validator.validate(file("病历.pdf", new byte[]{0x25, 0x50, 0x44, 0x46}));

        assertNotNull(message);
        assertTrue(message.contains("不支持的文件类型：pdf"), message);
        assertTrue(message.contains("仅支持图片、音频与视频"), message);
        assertNotNull(validator.validate(file("表格.xlsx", new byte[]{0x50, 0x4B, 0x03, 0x04})),
                "办公文档同样不在白名单内");
    }

    // ------------------------------------------------------------------ //
    // 二、文件损坏                                                         //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("文件损坏：图片试解码失败即拒绝，与「没有文字」区分")
    void damagedFileIsRejected() {
        byte[] truncatedJpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
                0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01};

        String message = validator(new FfmpegTool("none", "none", 5))
                .validate(file("损坏.jpg", truncatedJpeg));

        assertEquals("图片文件已损坏，无法解析", message);
    }

    @Test
    @DisplayName("文件伪装：扩展名与文件头不符一律拒绝，不给绕过留口子")
    void disguisedFileIsRejected() {
        byte[] pngHeader = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

        String message = validator(new FfmpegTool("none", "none", 5))
                .validate(file("实际是图片.mp4", pngHeader));

        assertEquals("文件内容与扩展名不符，可能经过伪装", message);
    }

    // ------------------------------------------------------------------ //
    // 三、解析失败                                                         //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("解析失败：抽取器读不到文件时判为失败，重试无意义")
    void unreadableFileFailsExtraction(@TempDir Path dir) {
        ImageMediaExtractor extractor = new ImageMediaExtractor(mock(HuaweiOcrService.class));
        MediaSource source = new MediaSource(1L, "标题", "丢失.png", dir.resolve("丢失.png"),
                MediaKind.IMAGE);

        MediaExtractResult result = extractor.extract(source);

        assertFalse(result.ok());
        assertFalse(result.degraded(), "文件丢了不是环境问题，不该标降级");
        assertTrue(result.message().contains("不存在或不可读"), result.message());
    }

    @Test
    @DisplayName("解析失败：ffmpeg 也读不动的音视频判为损坏")
    void unparsableMediaFailsExtraction(@TempDir Path dir) throws IOException {
        FfmpegTool ffmpeg = mock(FfmpegTool.class);
        when(ffmpeg.probeSeconds(any())).thenReturn(120.0);
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.extractAudioTrack(any(), any()))
                .thenThrow(new MediaProcessException("Invalid data found when processing input"));

        HuaweiCloudService cloud = mock(HuaweiCloudService.class);
        when(cloud.isConfigured()).thenReturn(true);

        Path file = dir.resolve("损坏.mp3");
        Files.write(file, new byte[]{1, 2, 3});

        MediaExtractResult result = new AudioMediaExtractor(cloud, ffmpeg, 30)
                .extract(new MediaSource(1L, "标题", "损坏.mp3", file, MediaKind.AUDIO));

        assertFalse(result.ok());
        assertTrue(result.message().contains("音频解析失败"), result.message());
    }

    // ------------------------------------------------------------------ //
    // 四、内容为空                                                         //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("内容为空：文件没问题但没文字，判为「内容为空」而非失败或降级")
    void blankContentIsReportedAsEmpty(@TempDir Path dir) throws IOException {
        HuaweiOcrService ocr = mock(HuaweiOcrService.class);
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of());

        Path file = dir.resolve("空白.png");
        Files.write(file, new byte[]{1, 2, 3});

        MediaExtractResult result = new ImageMediaExtractor(ocr)
                .extract(new MediaSource(1L, "标题", "空白.png", file, MediaKind.IMAGE));

        assertFalse(result.ok());
        assertFalse(result.degraded());
        assertEquals("图片中未识别到任何文字", result.message());
        assertFalse(result.hasContent(), "没有内容就不写切片、不进索引");
    }

    @Test
    @DisplayName("内容为空：零字节文件在抽取入口也要拦住")
    void zeroByteFileIsReportedAsEmpty(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("空.png");
        Files.write(file, new byte[0]);

        MediaExtractResult result = new ImageMediaExtractor(mock(HuaweiOcrService.class))
                .extract(new MediaSource(1L, "标题", "空.png", file, MediaKind.IMAGE));

        assertFalse(result.ok());
        assertEquals("图片文件内容为空", result.message());
    }

    // ------------------------------------------------------------------ //
    // 五、降级：能补齐环境救回来的场景                                       //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("降级：OCR / ASR / ffmpeg 缺失都标降级，文件保留可重新处理")
    void missingCapabilitiesDegradeInsteadOfFailing(@TempDir Path dir) throws IOException {
        Path image = dir.resolve("宣教.png");
        Files.write(image, new byte[]{1, 2, 3});

        HuaweiOcrService ocr = mock(HuaweiOcrService.class);
        when(ocr.recognizeLines(any(byte[].class))).thenThrow(new IllegalStateException("未配置 AK/SK"));
        MediaExtractResult imageResult = new ImageMediaExtractor(ocr)
                .extract(new MediaSource(1L, "标题", "宣教.png", image, MediaKind.IMAGE));

        assertTrue(imageResult.degraded());
        assertTrue(imageResult.message().contains("未配置云端 OCR"), imageResult.message());

        Path audio = dir.resolve("讲解.mp3");
        Files.write(audio, new byte[]{1, 2, 3});
        FfmpegTool ffmpeg = mock(FfmpegTool.class);
        when(ffmpeg.probeSeconds(any())).thenReturn(30.0);
        HuaweiCloudService cloud = mock(HuaweiCloudService.class);
        when(cloud.isConfigured()).thenReturn(false);
        MediaExtractResult audioResult = new AudioMediaExtractor(cloud, ffmpeg, 30)
                .extract(new MediaSource(1L, "标题", "讲解.mp3", audio, MediaKind.AUDIO));

        assertTrue(audioResult.degraded());
        assertTrue(audioResult.message().contains("未配置云端语音识别"), audioResult.message());

        Path video = dir.resolve("宣教.mp4");
        Files.write(video, new byte[]{1, 2, 3});
        FfmpegTool noFfmpeg = mock(FfmpegTool.class);
        when(noFfmpeg.available()).thenReturn(false);
        MediaExtractResult videoResult = new VideoMediaExtractor(noFfmpeg, ocr,
                mock(AudioMediaExtractor.class), 5, 24)
                .extract(new MediaSource(1L, "标题", "宣教.mp4", video, MediaKind.VIDEO));

        assertTrue(videoResult.degraded());
        assertTrue(videoResult.message().contains("未检测到 ffmpeg"), videoResult.message());
    }

    @Test
    @DisplayName("降级与失败的标记可区分：管理端据此决定是否开放「重新处理」")
    void degradedAndFailedFlagsAreDistinct(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("宣教.png");
        Files.write(file, new byte[]{1, 2, 3});
        MediaSource source = new MediaSource(1L, "标题", "宣教.png", file, MediaKind.IMAGE);

        HuaweiOcrService ocr = mock(HuaweiOcrService.class);
        when(ocr.recognizeLines(any(byte[].class)))
                .thenThrow(new IllegalStateException("未配置 AK/SK"))
                .thenReturn(List.of());
        ImageMediaExtractor extractor = new ImageMediaExtractor(ocr);

        MediaExtractResult degraded = extractor.extract(source);
        MediaExtractResult empty = extractor.extract(source);

        assertTrue(degraded.degraded(), "凭证缺失：补齐后可重新处理");
        assertFalse(empty.degraded(), "没有文字：重新处理也不会有内容");
        assertFalse(empty.ok());
    }

    @Test
    @DisplayName("体积超限：文案带出媒体类型与上限，管理端知道该压缩还是该拆分")
    void oversizeIsRejectedWithActionableMessage() {
        MediaAssetValidator strict = validator(new FfmpegTool("none", "none", 5));
        MediaAssetValidator tiny = new MediaAssetValidator(new FfmpegTool("none", "none", 5),
                MIB, MIB, MIB);

        assertEquals("视频文件不能超过 1MB",
                tiny.validate(file("宣教.mp4", new byte[2 * 1024 * 1024])));
        assertNull(strict.validate(file("宣教.mp4", new byte[1024])),
                "小文件在上限内应放行到后续关卡");
    }

    @Test
    @DisplayName("视频抽帧上限：超长视频截断并如实标记，不假装抽全了")
    void truncatedVideoIsFlagged(@TempDir Path dir) throws IOException {
        FfmpegTool ffmpeg = mock(FfmpegTool.class);
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(3600.0);
        when(ffmpeg.extractFrames(any(), any(), anyInt(), anyInt())).thenAnswer(invocation -> {
            Path out = invocation.getArgument(1);
            Files.createDirectories(out);
            Path frame = out.resolve("frame_0000.jpg");
            Files.write(frame, new byte[]{1, 2, 3});
            return List.of(frame);
        });
        when(ffmpeg.extractAudioTrack(any(), any())).thenThrow(new MediaProcessException("没有音频流"));

        HuaweiOcrService ocr = mock(HuaweiOcrService.class);
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of("字幕"));

        Path video = dir.resolve("长视频.mp4");
        Files.write(video, new byte[]{1, 2, 3});

        MediaExtractResult result = new VideoMediaExtractor(ffmpeg, ocr,
                mock(AudioMediaExtractor.class), 5, 1)
                .extract(new MediaSource(1L, "标题", "长视频.mp4", video, MediaKind.VIDEO));

        assertTrue(result.ok());
        assertTrue(result.truncated(), "帧数触顶且视频更长，必须标记截断");
        assertTrue(result.degraded());
    }
}
