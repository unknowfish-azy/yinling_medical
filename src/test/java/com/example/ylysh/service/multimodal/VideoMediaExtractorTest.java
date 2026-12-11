package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.HuaweiOcrService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 视频抽取：抽帧 OCR 与音轨 ASR 两条链路互相独立。
 * <p>
 * 核心验收点是「一条失败不拖死另一条」——视频素材常常画面有字幕、语音也有内容，
 * 因为抽不出音轨就把整份丢掉太浪费；反过来也不能因为画面没字就丢掉讲解语音。
 */
class VideoMediaExtractorTest {

    @TempDir
    Path tempDir;

    private FfmpegTool ffmpeg;
    private HuaweiOcrService ocr;
    private AudioMediaExtractor audioExtractor;
    private VideoMediaExtractor extractor;

    @BeforeEach
    void setUp() {
        ffmpeg = mock(FfmpegTool.class);
        ocr = mock(HuaweiOcrService.class);
        audioExtractor = mock(AudioMediaExtractor.class);
        extractor = new VideoMediaExtractor(ffmpeg, ocr, audioExtractor, 5, 24);
    }

    private MediaSource source(String fileName) throws IOException {
        Path file = tempDir.resolve(fileName);
        Files.write(file, new byte[]{1, 2, 3, 4});
        return new MediaSource(1L, "标题", fileName, file, MediaKind.VIDEO);
    }

    private void stubFrames(int frameCount) throws IOException {
        when(ffmpeg.extractFrames(any(), any(), anyInt(), anyInt())).thenAnswer(invocation -> {
            Path dir = invocation.getArgument(1);
            Files.createDirectories(dir);
            List<Path> frames = new ArrayList<>();
            for (int i = 0; i < frameCount; i++) {
                Path frame = dir.resolve(String.format("frame_%04d.jpg", i));
                Files.write(frame, new byte[]{1, 2, 3});
                frames.add(frame);
            }
            return frames;
        });
    }

    private void stubAudioTrack() throws IOException {
        when(ffmpeg.extractAudioTrack(any(), any())).thenAnswer(invocation -> {
            Path out = invocation.getArgument(1);
            Files.createDirectories(out.getParent());
            Files.write(out, new byte[]{1, 2, 3});
            return out;
        });
    }

    private static MediaExtractResult speech(String locator, String text) {
        return MediaExtractResult.success(List.of(new MediaSegment(0, locator, text)),
                "huawei-sis", 20, false);
    }

    @Test
    @DisplayName("两条链路都成功：画面与语音合并成一份带时间码的文本")
    void framesAndAudioAreMerged() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(20.0);
        stubFrames(2);
        stubAudioTrack();
        when(ocr.recognizeLines(any(byte[].class)))
                .thenReturn(List.of("术后饮食指导"))
                .thenReturn(List.of("清淡易消化"));
        when(audioExtractor.extractTrack(any(), anyString(), anyString()))
                .thenReturn(speech("00:00-00:20 语音", "今天讲一下术后饮食"));

        MediaExtractResult result = extractor.extract(source("宣教.mp4"));

        assertTrue(result.ok());
        assertFalse(result.degraded());
        assertEquals(3, result.segments().size());
        assertEquals(List.of("00:00 画面", "00:05 画面", "00:00-00:20 语音"),
                result.segments().stream().map(MediaSegment::locator).toList());
        assertTrue(result.text().contains("[00:05 画面] 清淡易消化"), result.text());
        assertTrue(result.text().contains("[00:00-00:20 语音] 今天讲一下术后饮食"), result.text());
    }

    @Test
    @DisplayName("没有 ffmpeg：直接降级并说明要装什么，不去硬跑一堆失败进程")
    void missingFfmpegDegrades() throws IOException {
        when(ffmpeg.available()).thenReturn(false);

        MediaExtractResult result = extractor.extract(source("宣教.mp4"));

        assertFalse(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.message().contains("未检测到 ffmpeg"), result.message());
        assertTrue(result.message().contains("视频无法抽帧与抽取音轨"), result.message());
        verify(ffmpeg, never()).extractFrames(any(), any(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("无声视频：画面有字照样入库，音轨失败只记降级原因")
    void silentVideoKeepsFrameText() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(20.0);
        stubFrames(1);
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of("术后饮食指导"));
        when(ffmpeg.extractAudioTrack(any(), any()))
                .thenThrow(new MediaProcessException("源文件可能没有音频流"));

        MediaExtractResult result = extractor.extract(source("屏幕录制.mp4"));

        assertTrue(result.ok());
        assertTrue(result.degraded());
        assertEquals(1, result.segments().size());
        assertTrue(result.message().contains("音轨抽取失败"), result.message());
    }

    @Test
    @DisplayName("画面无字但有语音：语音内容入库，画面链路只记原因")
    void speechOnlyVideoKeepsAudio() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(20.0);
        stubFrames(2);
        stubAudioTrack();
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of());
        when(audioExtractor.extractTrack(any(), anyString(), anyString()))
                .thenReturn(speech("00:00-00:20 语音", "今天讲一下术后饮食"));

        MediaExtractResult result = extractor.extract(source("讲解.mp4"));

        assertTrue(result.ok());
        assertEquals(1, result.segments().size());
        assertEquals("00:00-00:20 语音", result.segments().get(0).locator());
    }

    @Test
    @DisplayName("OCR 凭证缺失：首帧失败后立即停止，不白刷 24 次云端调用")
    void missingOcrCredentialsStopsEarly() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(120.0);
        stubFrames(24);
        stubAudioTrack();
        when(ocr.recognizeLines(any(byte[].class)))
                .thenThrow(new IllegalStateException("华为云 OCR 未配置 AK/SK"));
        when(audioExtractor.extractTrack(any(), anyString(), anyString()))
                .thenReturn(speech("00:00-00:20 语音", "今天讲一下术后饮食"));

        MediaExtractResult result = extractor.extract(source("宣教.mp4"));

        assertTrue(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.message().contains("未配置云端 OCR"), result.message());
        verify(ocr, times(1)).recognizeLines(any(byte[].class));
    }

    @Test
    @DisplayName("部分帧 OCR 失败：统计失败帧数并保留成功帧")
    void partialFrameFailureIsReported() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(20.0);
        stubFrames(3);
        stubAudioTrack();
        when(ocr.recognizeLines(any(byte[].class)))
                .thenReturn(List.of("术后饮食指导"))
                .thenThrow(new RuntimeException("网关超时"))
                .thenReturn(List.of("清淡易消化"));
        when(audioExtractor.extractTrack(any(), anyString(), anyString()))
                .thenReturn(MediaExtractResult.empty("音频中未识别到任何语音内容", "huawei-sis"));

        MediaExtractResult result = extractor.extract(source("宣教.mp4"));

        assertTrue(result.ok());
        assertTrue(result.degraded());
        assertEquals(2, result.segments().size());
        assertTrue(result.message().contains("画面文字识别失败 1 帧"), result.message());
        assertFalse(result.message().contains("音轨："),
                "音轨里没识别到语音是无声视频的常态，不该算降级理由");
    }

    @Test
    @DisplayName("抽帧失败但音轨可用：降级保留语音，不整份丢弃")
    void frameExtractionFailureKeepsAudio() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(20.0);
        when(ffmpeg.extractFrames(any(), any(), anyInt(), anyInt()))
                .thenThrow(new MediaProcessException("抽帧超时"));
        stubAudioTrack();
        when(audioExtractor.extractTrack(any(), anyString(), anyString()))
                .thenReturn(speech("00:00-00:20 语音", "今天讲一下术后饮食"));

        MediaExtractResult result = extractor.extract(source("宣教.mp4"));

        assertTrue(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.message().contains("视频抽帧失败"), result.message());
    }

    @Test
    @DisplayName("画面与语音都没有内容：判为内容为空，与解析失败区分")
    void noContentAtAllIsReportedAsEmpty() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(20.0);
        stubFrames(1);
        stubAudioTrack();
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of());
        when(audioExtractor.extractTrack(any(), anyString(), anyString()))
                .thenReturn(MediaExtractResult.empty("音频中未识别到任何语音内容", "huawei-sis"));

        MediaExtractResult result = extractor.extract(source("空白.mp4"));

        assertFalse(result.ok());
        assertFalse(result.degraded());
        assertEquals("视频中未识别到任何画面文字或语音内容", result.message());
    }

    @Test
    @DisplayName("两条链路都报错且没有内容：判为失败并汇总原因")
    void bothChainsFailingFails() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(20.0);
        when(ffmpeg.extractFrames(any(), any(), anyInt(), anyInt()))
                .thenThrow(new MediaProcessException("抽帧失败"));
        when(ffmpeg.extractAudioTrack(any(), any()))
                .thenThrow(new MediaProcessException("音轨抽取失败"));

        MediaExtractResult result = extractor.extract(source("损坏.mp4"));

        assertFalse(result.ok());
        assertTrue(result.message().contains("视频内容抽取失败"), result.message());
        assertTrue(result.message().contains("抽帧失败"), result.message());
        assertTrue(result.message().contains("音轨抽取失败"), result.message());
    }

    @Test
    @DisplayName("帧数触顶且视频更长：如实标记截断，不假装抽全了")
    void frameLimitIsReportedAsTruncated() throws IOException {
        when(ffmpeg.available()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenReturn(600.0);
        stubFrames(24);
        stubAudioTrack();
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of("字幕"));
        when(audioExtractor.extractTrack(any(), anyString(), anyString()))
                .thenReturn(speech("00:00-00:20 语音", "今天讲一下术后饮食"));

        MediaExtractResult result = extractor.extract(source("长视频.mp4"));

        assertTrue(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.truncated());
        assertTrue(result.message().contains("仅抽取前 24 帧画面"), result.message());
    }

    @Test
    @DisplayName("文件不存在：判为失败")
    void missingFileFails() {
        MediaSource source = new MediaSource(1L, "标题", "丢失.mp4", tempDir.resolve("丢失.mp4"),
                MediaKind.VIDEO);

        MediaExtractResult result = extractor.extract(source);

        assertFalse(result.ok());
        assertTrue(result.message().contains("不存在或不可读"), result.message());
    }

    @Test
    @DisplayName("抽取器标识：类型与名称用于排查是哪条链路出的问题")
    void extractorIdentity() {
        assertEquals(MediaKind.VIDEO, extractor.kind());
        assertEquals("ffmpeg-ocr-asr", extractor.name());
    }
}
