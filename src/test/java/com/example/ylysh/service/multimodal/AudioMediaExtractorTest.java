package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.HuaweiCloudService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 音频抽取：SIS 的 60 秒硬上限决定了「直送」与「转码切段」两条路径。
 * <p>
 * 这里重点验证三件事：短音频不该白白付一次转码开销、长音频切段后时间码必须对得上、
 * 环境缺失（无凭证 / 无 ffmpeg）时降级而不是失败——降级后文件还在，补齐环境重新处理即可。
 */
class AudioMediaExtractorTest {

    @TempDir
    Path tempDir;

    private HuaweiCloudService cloud;
    private FfmpegTool ffmpeg;
    private AudioMediaExtractor extractor;

    @BeforeEach
    void setUp() {
        cloud = mock(HuaweiCloudService.class);
        ffmpeg = mock(FfmpegTool.class);
        extractor = new AudioMediaExtractor(cloud, ffmpeg, 30);
    }

    private MediaSource source(String fileName, byte[] bytes) throws IOException {
        Path file = tempDir.resolve(fileName);
        Files.write(file, bytes);
        return new MediaSource(1L, "标题", fileName, file, MediaKind.AUDIO);
    }

    /** 让转码与切段产出真实文件：抽取器会校验可读性与大小，桩必须落在真文件上 */
    private void stubTranscode(int segmentCount) throws IOException {
        when(ffmpeg.extractAudioTrack(any(), any())).thenAnswer(invocation -> {
            Path out = invocation.getArgument(1);
            Files.createDirectories(out.getParent());
            Files.write(out, new byte[]{1, 2, 3});
            return out;
        });
        when(ffmpeg.splitAudio(any(), any(), anyInt())).thenAnswer(invocation -> {
            Path dir = invocation.getArgument(1);
            Files.createDirectories(dir);
            List<Path> segments = new ArrayList<>();
            for (int i = 0; i < segmentCount; i++) {
                Path segment = dir.resolve(String.format("segment_%04d.wav", i));
                Files.write(segment, new byte[]{1, 2, 3});
                segments.add(segment);
            }
            return segments;
        });
    }

    @Test
    @DisplayName("短音频直送：格式受支持且不超过 60 秒时一次识别，不付转码开销")
    void shortAudioGoesDirectlyToSis() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(30.0);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenReturn("今天讲术后饮食");

        MediaExtractResult result = extractor.extract(source("讲解.mp3", new byte[]{1, 2, 3}));

        assertTrue(result.ok());
        assertFalse(result.degraded());
        assertEquals(1, result.segments().size());
        assertEquals("00:00-00:30", result.segments().get(0).locator());
        assertEquals(Integer.valueOf(30), result.durationSeconds());
        verify(cloud, times(1)).speechToText(any(File.class));
        verify(ffmpeg, never()).splitAudio(any(), any(), anyInt());
    }

    @Test
    @DisplayName("长音频切段：逐段识别并带上时间区间，拼接后时间码连续")
    void longAudioIsSplitIntoSegments() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(120.0);
        when(ffmpeg.available()).thenReturn(true);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenReturn("第一段内容", "第二段内容", "第三段内容");
        stubTranscode(3);

        MediaExtractResult result = extractor.extract(source("宣教.mp3", new byte[]{1, 2, 3}));

        assertTrue(result.ok());
        assertFalse(result.degraded());
        assertEquals(3, result.segments().size());
        assertEquals(List.of("00:00-00:55", "00:55-01:50", "01:50-02:00"),
                result.segments().stream().map(MediaSegment::locator).toList());
        assertTrue(result.text().contains("[00:55-01:50] 第二段内容"), result.text());
        verify(cloud, times(3)).speechToText(any(File.class));
    }

    @Test
    @DisplayName("语音识别未配置：降级并提示补凭证，文件保留可重新处理")
    void missingCredentialsDegrade() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(30.0);
        when(cloud.isConfigured()).thenReturn(false);

        MediaExtractResult result = extractor.extract(source("讲解.mp3", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.message().contains("未配置云端语音识别"), result.message());
        verify(cloud, never()).speechToText(any(File.class));
    }

    @Test
    @DisplayName("长音频且没有 ffmpeg：降级并明确指出要装什么")
    void longAudioWithoutFfmpegDegrades() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(120.0);
        when(ffmpeg.available()).thenReturn(false);
        when(cloud.isConfigured()).thenReturn(true);

        MediaExtractResult result = extractor.extract(source("宣教.mp3", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.message().contains("未检测到 ffmpeg"), result.message());
        assertTrue(result.message().contains("长音频无法转码与切段"), result.message());
    }

    @Test
    @DisplayName("直送失败且无 ffmpeg 兜底：降级并同时说明两个原因")
    void directFailureWithoutFfmpegDegrades() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(30.0);
        when(ffmpeg.available()).thenReturn(false);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenThrow(new RuntimeException("格式无法识别"));

        MediaExtractResult result = extractor.extract(source("讲解.mp3", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.message().contains("语音识别失败"), result.message());
        assertTrue(result.message().contains("未检测到 ffmpeg"), result.message());
    }

    @Test
    @DisplayName("超过时长上限：只抽前 N 分钟并如实标记截断，不让一次入库跑上几小时")
    void overlongAudioIsTruncated() throws IOException {
        AudioMediaExtractor strict = new AudioMediaExtractor(cloud, ffmpeg, 1);
        when(ffmpeg.probeSeconds(any())).thenReturn(300.0);
        when(ffmpeg.available()).thenReturn(true);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenReturn("段一", "段二", "段三", "段四", "段五", "段六");
        stubTranscode(6);

        MediaExtractResult result = strict.extract(source("长音频.mp3", new byte[]{1, 2, 3}));

        assertTrue(result.ok());
        assertTrue(result.degraded());
        assertTrue(result.truncated());
        assertEquals(2, result.segments().size(), "超过 1 分钟的片段不再识别");
        assertEquals("00:55-01:00", result.segments().get(1).locator(), "最后一段的时间码夹到上限");
        assertTrue(result.message().contains("仅抽取前 1 分钟内容"), result.message());
        verify(cloud, times(2)).speechToText(any(File.class));
    }

    @Test
    @DisplayName("部分片段识别失败：有内容照样入库，同时报告失败段数")
    void partialFailureKeepsContentAndReports() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(120.0);
        when(ffmpeg.available()).thenReturn(true);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class)))
                .thenReturn("第一段内容")
                .thenThrow(new RuntimeException("接口限流"))
                .thenReturn("第三段内容");
        stubTranscode(3);

        MediaExtractResult result = extractor.extract(source("宣教.mp3", new byte[]{1, 2, 3}));

        assertTrue(result.ok());
        assertTrue(result.degraded());
        assertEquals(2, result.segments().size());
        assertTrue(result.message().contains("部分音频片段识别失败（1 段）"), result.message());
        assertTrue(result.message().contains("接口限流"), result.message());
    }

    @Test
    @DisplayName("所有片段都失败：判为失败并汇总原因，不写入空索引")
    void allSegmentsFailingFails() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(120.0);
        when(ffmpeg.available()).thenReturn(true);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenThrow(new RuntimeException("凭证失效"));
        stubTranscode(2);

        MediaExtractResult result = extractor.extract(source("宣教.mp3", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertFalse(result.degraded());
        assertTrue(result.message().contains("语音识别失败"), result.message());
        assertTrue(result.segments().isEmpty());
    }

    @Test
    @DisplayName("ffmpeg 也解析不了：按文件损坏处理，重试无意义")
    void unparsableAudioFails() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(120.0);
        when(ffmpeg.available()).thenReturn(true);
        when(cloud.isConfigured()).thenReturn(true);
        when(ffmpeg.extractAudioTrack(any(), any()))
                .thenThrow(new MediaProcessException("Invalid data found when processing input"));

        MediaExtractResult result = extractor.extract(source("损坏.mp3", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertTrue(result.message().contains("音频解析失败"), result.message());
    }

    @Test
    @DisplayName("识别成功但没有语音：判为内容为空，与识别能力缺失区分")
    void silentAudioIsReportedAsEmpty() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenReturn(30.0);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenReturn("   ");

        MediaExtractResult result = extractor.extract(source("静音.mp3", new byte[]{1, 2, 3}));

        assertFalse(result.ok());
        assertFalse(result.degraded());
        assertEquals("音频中未识别到任何语音内容", result.message());
    }

    @Test
    @DisplayName("时长探测失败：按未知时长处理，探测不该让整份素材失败")
    void probeFailureIsTreatedAsUnknownDuration() throws IOException {
        when(ffmpeg.probeSeconds(any())).thenThrow(new MediaProcessException("探测失败"));
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenReturn("今天讲术后饮食");

        MediaExtractResult result = extractor.extract(source("讲解.mp3", new byte[]{1, 2, 3}));

        assertTrue(result.ok(), "未知时长时短音频仍可直送");
        assertEquals("全程", result.segments().get(0).locator());
    }

    @Test
    @DisplayName("文件不存在与零字节：各自给出明确文案")
    void missingAndEmptyFilesAreReported() throws IOException {
        MediaSource missing = new MediaSource(1L, "标题", "丢失.mp3", tempDir.resolve("丢失.mp3"),
                MediaKind.AUDIO);
        assertTrue(extractor.extract(missing).message().contains("不存在或不可读"));

        MediaExtractResult empty = extractor.extract(source("空.mp3", new byte[0]));
        assertFalse(empty.ok());
        assertEquals("音频文件内容为空", empty.message());
    }

    @Test
    @DisplayName("抽取器标识：类型与名称用于排查是哪条链路出的问题")
    void extractorIdentity() {
        assertEquals(MediaKind.AUDIO, extractor.kind());
        assertEquals("huawei-sis", extractor.name());
    }
}
