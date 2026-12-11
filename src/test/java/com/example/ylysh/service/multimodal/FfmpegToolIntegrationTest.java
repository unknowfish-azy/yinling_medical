package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.HuaweiCloudService;
import com.example.ylysh.service.HuaweiOcrService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 真实 ffmpeg / ffprobe 端到端：命令行参数只有跑真二进制才能验出来。
 * <p>
 * 其余多模态测试都把 {@link FfmpegTool} 打成桩，能验「参数传对了」，验不了
 * 「参数真的能让 ffmpeg 干成这件事」——{@code -f segment -c copy} 在 WAV 上是否成立、
 * 抽出的 WAV 是否真的是 16k 单声道、抽帧数量是否与 {@code fps=1/N} 对得上，
 * 这几件事只有真跑一遍才知道。
 * <p>
 * 未安装 ffmpeg 时整类跳过，与 {@code FlywayMigrationTest} 的 {@code disabledWithoutDocker} 同一思路：
 * 缺环境不该让日常构建变红，但有环境时必须真的跑。
 * <p>
 * 素材由 ffmpeg 自己用 {@code lavfi} 合成，编码器只选内置的 {@code mpeg4} 与 {@code pcm_s16le}，
 * 不依赖 {@code libx264} 这类可能没编进去的外部编码器。
 */
@EnabledIf("ffmpegInstalled")
class FfmpegToolIntegrationTest {

    /** 真实二进制；超时给足，避免慢机器上把「慢」误报成「坏」 */
    private static final FfmpegTool FFMPEG = new FfmpegTool("ffmpeg", "ffprobe", 120);

    private static final long MIB = 1024L * 1024L;

    @TempDir
    static Path fixtures;

    /** 12 秒、同时有画面与音轨的视频 */
    private static Path video;

    /** 6 秒、只有画面没有音轨的视频 */
    private static Path silentVideo;

    /** 12 秒短音频：够直送 SIS，不触发切段 */
    private static Path shortWav;

    /** 130 秒长音频：按 55 秒切段应得 3 段 */
    private static Path longWav;

    static boolean ffmpegInstalled() {
        return FFMPEG.available() && FFMPEG.probeAvailable();
    }

    @BeforeAll
    static void generateFixtures() throws Exception {
        video = fixtures.resolve("宣教.avi");
        silentVideo = fixtures.resolve("无声.avi");
        shortWav = fixtures.resolve("讲解.wav");
        longWav = fixtures.resolve("长音频.wav");

        generate(List.of("ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=size=160x120:rate=5:duration=12",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=12",
                "-c:v", "mpeg4", "-pix_fmt", "yuv420p", "-c:a", "pcm_s16le",
                "-shortest", video.toString()));
        generate(List.of("ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=size=160x120:rate=5:duration=6",
                "-c:v", "mpeg4", "-pix_fmt", "yuv420p", silentVideo.toString()));
        generate(List.of("ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=12",
                "-ac", "1", "-ar", "16000", shortWav.toString()));
        generate(List.of("ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=130",
                "-ac", "1", "-ar", "16000", longWav.toString()));
    }

    // ------------------------------------------------------------------ //
    // FfmpegTool：能力探测与时长                                          //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("能力探测：ffmpeg 与 ffprobe 都真的在 PATH 上")
    void bothBinariesAreDetected() {
        assertTrue(FFMPEG.available(), "ffmpeg 应可用");
        assertTrue(FFMPEG.probeAvailable(), "ffprobe 应可用");
    }

    @Test
    @DisplayName("时长探测：读出真实时长，与合成参数一致")
    void probeSecondsReadsRealDuration() {
        assertEquals(12.0, FFMPEG.probeSeconds(video), 0.5);
        assertEquals(6.0, FFMPEG.probeSeconds(silentVideo), 0.5);
        assertEquals(130.0, FFMPEG.probeSeconds(longWav), 0.5);
    }

    @Test
    @DisplayName("时长探测：文件不存在时抛可读异常，而不是返回 0 冒充未知时长")
    void probeSecondsOnMissingFileThrows(@TempDir Path dir) {
        MediaProcessException error = assertThrows(MediaProcessException.class,
                () -> FFMPEG.probeSeconds(dir.resolve("不存在.mp4")));
        assertTrue(error.getMessage().contains("不存在或不可读"), error.getMessage());
    }

    @Test
    @DisplayName("时长探测：随机字节冒充不了视频，ffprobe 报错即判损坏")
    void probeSecondsOnGarbageThrows(@TempDir Path dir) throws IOException {
        Path garbage = dir.resolve("损坏.mp4");
        Files.write(garbage, new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10});

        MediaProcessException error = assertThrows(MediaProcessException.class,
                () -> FFMPEG.probeSeconds(garbage));
        assertTrue(error.getMessage().contains("时长探测失败"), error.getMessage());
    }

    // ------------------------------------------------------------------ //
    // FfmpegTool：抽帧                                                    //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("抽帧：fps=1/N 真的按间隔出帧，且每帧都是可读的 JPEG")
    void extractFramesWritesReadableJpegs(@TempDir Path dir) throws IOException {
        List<Path> frames = FFMPEG.extractFrames(video, dir.resolve("frames"), 4, 10);

        assertEquals(3, frames.size(), "12 秒视频每 4 秒一帧应得 3 帧：" + frames);
        for (Path frame : frames) {
            assertTrue(Files.size(frame) > 0, "帧文件不应为空：" + frame);
            byte[] head = Files.readAllBytes(frame);
            assertEquals((byte) 0xFF, head[0], "JPEG 应以 FFD8 开头：" + frame);
            assertEquals((byte) 0xD8, head[1], "JPEG 应以 FFD8 开头：" + frame);
        }
    }

    @Test
    @DisplayName("抽帧：-frames:v 真的封顶，长视频不会把磁盘和 OCR 调用量打爆")
    void extractFramesStopsAtMaxFrames(@TempDir Path dir) {
        List<Path> frames = FFMPEG.extractFrames(video, dir.resolve("frames"), 1, 3);

        assertEquals(3, frames.size(), "每秒一帧但只允许 3 帧，必须封顶在 3");
    }

    @Test
    @DisplayName("抽帧：源文件不存在时抛异常，由调用方转成降级原因")
    void extractFramesOnMissingFileThrows(@TempDir Path dir) {
        MediaProcessException error = assertThrows(MediaProcessException.class,
                () -> FFMPEG.extractFrames(dir.resolve("不存在.mp4"), dir.resolve("frames"), 5, 3));
        assertTrue(error.getMessage().contains("不存在或不可读"), error.getMessage());
    }

    // ------------------------------------------------------------------ //
    // FfmpegTool：音轨抽取与切段                                          //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("音轨抽取：真的转成 16kHz 单声道 16bit WAV，这是 SIS 的硬要求")
    void extractAudioTrackProduces16kMonoWav(@TempDir Path dir) throws IOException {
        Path wav = FFMPEG.extractAudioTrack(video, dir.resolve("audio.wav"));

        byte[] header = Files.readAllBytes(wav);
        assertEquals("RIFF", new String(header, 0, 4, StandardCharsets.US_ASCII));
        assertEquals("WAVE", new String(header, 8, 4, StandardCharsets.US_ASCII));

        ByteBuffer buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(1, buffer.getShort(22), "必须是单声道");
        assertEquals(16000, buffer.getInt(24), "采样率必须是 16000");
        assertEquals(16, buffer.getShort(34), "位深必须是 16");
    }

    @Test
    @DisplayName("音轨抽取：无声视频必须报错，不能把空文件当成有效音轨")
    void extractAudioTrackOnSilentVideoFails(@TempDir Path dir) {
        MediaProcessException error = assertThrows(MediaProcessException.class,
                () -> FFMPEG.extractAudioTrack(silentVideo, dir.resolve("audio.wav")));
        assertTrue(error.getMessage().contains("音轨抽取失败")
                || error.getMessage().contains("未抽取到音轨"), error.getMessage());
    }

    @Test
    @DisplayName("切段：-f segment -c copy 在 WAV 上真的成立，130 秒按 55 秒得 3 段且总时长不丢")
    void splitAudioCutsWavIntoSegments(@TempDir Path dir) {
        List<Path> segments = FFMPEG.splitAudio(longWav, dir.resolve("segments"), 55);

        assertEquals(3, segments.size(), "130 秒按 55 秒切段应得 3 段：" + segments);
        double total = 0;
        for (Path segment : segments) {
            double seconds = FFMPEG.probeSeconds(segment);
            assertTrue(seconds > 0, "每个片段都必须能被 ffprobe 读出时长：" + segment);
            total += seconds;
        }
        assertEquals(130.0, total, 3.0, "切段不能丢时长");
    }

    // ------------------------------------------------------------------ //
    // 抽取器：真实 ffmpeg + 打桩的云端识别                                //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("视频抽取：真实抽帧与音轨，时间码与素材时长对得上")
    void videoExtractorProducesRealTimecodedSegments() {
        HuaweiOcrService ocr = mock(HuaweiOcrService.class);
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of("术后饮食指导"));
        HuaweiCloudService cloud = mock(HuaweiCloudService.class);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenReturn("术后饮食要清淡易消化");

        MediaExtractResult result = new VideoMediaExtractor(FFMPEG, ocr,
                new AudioMediaExtractor(cloud, FFMPEG, 30), 4, 3)
                .extract(new MediaSource(1L, "标题", "宣教.avi", video, MediaKind.VIDEO));

        assertTrue(result.ok(), result.message());
        assertEquals(Integer.valueOf(12), result.durationSeconds());
        List<String> locators = result.segments().stream().map(MediaSegment::locator).toList();
        assertTrue(locators.contains("00:00 画面"), locators.toString());
        assertTrue(locators.contains("00:04 画面"), locators.toString());
        assertTrue(locators.contains("00:08 画面"), locators.toString());
        assertTrue(locators.contains("00:00-00:12 语音"), locators.toString());
    }

    @Test
    @DisplayName("无声视频：真实抽不到音轨，画面照样入库并如实记降级原因")
    void silentVideoKeepsFramesAndReportsMissingAudioTrack() {
        HuaweiOcrService ocr = mock(HuaweiOcrService.class);
        when(ocr.recognizeLines(any(byte[].class))).thenReturn(List.of("字幕"));
        HuaweiCloudService cloud = mock(HuaweiCloudService.class);
        when(cloud.isConfigured()).thenReturn(true);

        MediaExtractResult result = new VideoMediaExtractor(FFMPEG, ocr,
                new AudioMediaExtractor(cloud, FFMPEG, 30), 3, 2)
                .extract(new MediaSource(2L, "标题", "无声.avi", silentVideo, MediaKind.VIDEO));

        assertTrue(result.ok(), result.message());
        assertTrue(result.degraded(), "抽不到音轨属于能力受限，应如实降级而不是假装完整");
        assertTrue(result.message().contains("音轨抽取失败"), result.message());
        assertTrue(result.segments().stream().allMatch(segment -> segment.locator().endsWith(" 画面")),
                result.segments().toString());
    }

    @Test
    @DisplayName("长音频抽取：真实转码切段后逐段识别，时间区间与真实时长一致")
    void audioExtractorSplitsRealLongAudio() {
        HuaweiCloudService cloud = mock(HuaweiCloudService.class);
        when(cloud.isConfigured()).thenReturn(true);
        when(cloud.speechToText(any(File.class))).thenReturn("第一段", "第二段", "第三段");

        MediaExtractResult result = new AudioMediaExtractor(cloud, FFMPEG, 30)
                .extract(new MediaSource(3L, "标题", "长音频.wav", longWav, MediaKind.AUDIO));

        assertTrue(result.ok(), result.message());
        assertEquals(Integer.valueOf(130), result.durationSeconds());
        assertEquals(List.of("00:00-00:55", "00:55-01:50", "01:50-02:10"),
                result.segments().stream().map(MediaSegment::locator).toList());
    }

    // ------------------------------------------------------------------ //
    // 落盘后复核：真实 ffprobe                                            //
    // ------------------------------------------------------------------ //

    @Test
    @DisplayName("落盘后复核：真实音视频放行，随机字节判损坏")
    void validatorAcceptsRealMediaAndRejectsGarbage(@TempDir Path dir) throws IOException {
        MediaAssetValidator validator = new MediaAssetValidator(FFMPEG, 20 * MIB, 50 * MIB, 200 * MIB);

        assertNull(validator.validateStored(video, MediaKind.VIDEO), "真实视频应放行");
        assertNull(validator.validateStored(longWav, MediaKind.AUDIO), "真实音频应放行");

        Path garbage = dir.resolve("损坏.mp4");
        Files.write(garbage, new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        assertEquals("视频文件已损坏，无法解析", validator.validateStored(garbage, MediaKind.VIDEO));
    }

    /** 合成测试素材；输出重定向到临时文件后再等待，避免管道写满导致的死锁 */
    private static void generate(List<String> command) throws IOException, InterruptedException {
        Path log = Files.createTempFile("media-fixture-", ".log");
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        try {
            if (!process.waitFor(120, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("合成测试素材超时：" + command);
            }
            String output = Files.readString(log, StandardCharsets.UTF_8);
            if (process.exitValue() != 0) {
                throw new IllegalStateException("合成测试素材失败：" + output);
            }
        } finally {
            Files.deleteIfExists(log);
        }
    }
}
