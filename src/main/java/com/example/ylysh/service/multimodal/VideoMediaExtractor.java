package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.HuaweiOcrService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 视频内容抽取：ffmpeg 抽帧走 OCR + 抽音轨走 ASR。
 * <p>
 * 视频是三种媒体里唯一需要「两条链路并行」的：画面里的字幕、幻灯片标题只有 OCR 能拿到，
 * 讲解语音只有 ASR 能拿到，两者互补后合并成一份带时间码的文本，例如
 * {@code [00:05 画面] 术后饮食指导} 与 {@code [00:00-00:55 语音] 今天讲一下……}。
 * <p>
 * 两条链路<b>互相独立</b>：一条失败不影响另一条的结果。全部失败才算失败，
 * 只有一条失败时降级并说明原因——视频素材往往画面与语音至少有一路可用，
 * 因为抽不出字幕就整份丢弃太浪费。
 * <p>
 * ffmpeg 未安装时直接降级：视频既抽不了帧也抽不了音轨，硬跑只会得到一堆进程启动失败的日志。
 */
@Slf4j
@Component
public class VideoMediaExtractor implements MediaExtractor {

    private static final String EXTRACTOR = "ffmpeg-ocr-asr";

    private static final String FRAME_LOCATOR_SUFFIX = " 画面";

    private static final String AUDIO_LOCATOR_SUFFIX = " 语音";

    /** 单帧 OCR 文本上限：一帧字幕不该有这么多字，超出多半是识别噪声 */
    private static final int MAX_FRAME_CHARS = 2000;

    private final FfmpegTool ffmpegTool;
    private final HuaweiOcrService huaweiOcrService;
    private final AudioMediaExtractor audioMediaExtractor;
    private final MultimodalProperties properties;

    public VideoMediaExtractor(FfmpegTool ffmpegTool,
                               HuaweiOcrService huaweiOcrService,
                               AudioMediaExtractor audioMediaExtractor,
                               MultimodalProperties properties) {
        this.ffmpegTool = ffmpegTool;
        this.huaweiOcrService = huaweiOcrService;
        this.audioMediaExtractor = audioMediaExtractor;
        this.properties = properties;
    }

    /** 测试用：直接给定抽帧参数，等价于对应配置 */
    VideoMediaExtractor(FfmpegTool ffmpegTool, HuaweiOcrService huaweiOcrService,
                        AudioMediaExtractor audioMediaExtractor,
                        int frameIntervalSeconds, int maxFrames) {
        this(ffmpegTool, huaweiOcrService, audioMediaExtractor,
                propertiesOf(frameIntervalSeconds, maxFrames));
    }

    private static MultimodalProperties propertiesOf(int frameIntervalSeconds, int maxFrames) {
        MultimodalProperties properties = new MultimodalProperties();
        properties.getVideo().setVideoFrameIntervalSeconds(frameIntervalSeconds);
        properties.getVideo().setVideoMaxFrames(maxFrames);
        return properties;
    }

    private int frameIntervalSeconds() {
        int value = properties.getVideo().getVideoFrameIntervalSeconds();
        return value > 0 ? value : 5;
    }

    private int maxFrames() {
        int value = properties.getVideo().getVideoMaxFrames();
        return value > 0 ? value : 24;
    }

    @Override
    public MediaKind kind() {
        return MediaKind.VIDEO;
    }

    @Override
    public String name() {
        return EXTRACTOR;
    }

    @Override
    public MediaExtractResult extract(MediaSource source) {
        if (source == null || source.file() == null || !Files.isReadable(source.file())) {
            return MediaExtractResult.failed("视频文件不存在或不可读，请重新上传", EXTRACTOR);
        }
        Path file = source.file();
        String fileName = source.fileName();

        if (!ffmpegTool.available()) {
            return MediaExtractResult.degraded(List.of(),
                    "未检测到 ffmpeg，视频无法抽帧与抽取音轨；请在服务器安装 ffmpeg 后重试",
                    EXTRACTOR, null, false);
        }

        double duration = probeSeconds(file);
        Integer durationSeconds = duration > 0 ? (int) Math.round(duration) : null;

        List<MediaSegment> segments = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        boolean truncated = false;

        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("media-video-");
            truncated |= extractFrameText(file, fileName, duration, workDir, segments, notes);
            extractAudioText(file, fileName, workDir, segments, notes);
        } catch (IOException e) {
            return MediaExtractResult.failed("视频处理目录创建失败：" + MediaFiles.reason(e), EXTRACTOR);
        } finally {
            MediaFiles.deleteRecursively(workDir);
        }

        if (segments.isEmpty()) {
            if (!notes.isEmpty()) {
                return MediaExtractResult.failed(
                        "视频内容抽取失败：" + MediaFiles.abbreviate(String.join("；", notes), 200), EXTRACTOR);
            }
            return MediaExtractResult.empty("视频中未识别到任何画面文字或语音内容", EXTRACTOR);
        }
        if (!notes.isEmpty()) {
            return MediaExtractResult.degraded(segments, String.join("；", notes),
                    EXTRACTOR, durationSeconds, truncated);
        }
        if (truncated) {
            return MediaExtractResult.degraded(segments,
                    "视频较长，仅抽取前 " + maxFrames() + " 帧画面（每 " + frameIntervalSeconds() + " 秒一帧）",
                    EXTRACTOR, durationSeconds, true);
        }
        return MediaExtractResult.success(segments, EXTRACTOR, durationSeconds, false);
    }

    /**
     * 抽帧并逐帧 OCR。
     *
     * @return 是否因帧数触顶而截断
     */
    private boolean extractFrameText(Path file, String fileName, double duration, Path workDir,
                                     List<MediaSegment> segments, List<String> notes) {
        List<Path> frames;
        try {
            frames = ffmpegTool.extractFrames(file, workDir.resolve("frames"),
                    frameIntervalSeconds(), maxFrames());
        } catch (Exception e) {
            notes.add("视频抽帧失败：" + MediaFiles.abbreviate(MediaFiles.reason(e), 120));
            return false;
        }
        if (frames.isEmpty()) {
            notes.add("视频抽帧失败：未生成任何帧");
            return false;
        }
        // 帧数触顶且视频本身更长，说明后面的画面没抽到，必须如实标记截断
        boolean truncated = frames.size() >= maxFrames()
                && duration > (double) maxFrames() * frameIntervalSeconds();

        int index = segments.size();
        int failureCount = 0;
        String firstFailure = "";
        for (int i = 0; i < frames.size(); i++) {
            double at = (double) i * frameIntervalSeconds();
            try {
                String text = recognizeFrame(frames.get(i));
                if (!text.isEmpty()) {
                    segments.add(new MediaSegment(index++, MediaTime.at(at) + FRAME_LOCATOR_SUFFIX, text));
                }
            } catch (Exception e) {
                String message = MediaFiles.reason(e);
                failureCount++;
                if (firstFailure.isEmpty()) {
                    firstFailure = message;
                }
                log.warn("视频帧 OCR 失败（{} @ {}）：{}", fileName, MediaTime.at(at), message);
                if (message.contains("未配置")) {
                    // 凭证缺失时后续每一帧都会失败，继续跑只是白刷 24 次云端调用
                    notes.add("未配置云端 OCR，视频画面文字未能抽取；配置 huawei.cloud.ak / sk 后可重新处理");
                    return truncated;
                }
            }
        }
        if (failureCount > 0) {
            notes.add("画面文字识别失败 " + failureCount + " 帧："
                    + MediaFiles.abbreviate(firstFailure, 120));
        }
        return truncated;
    }

    /**
     * 抽音轨并复用音频抽取器。
     * <p>
     * 只有<b>能力缺失</b>（ASR 未配置、ffmpeg 缺失、部分片段失败、超长截断）才记降级原因；
     * 「音轨里没识别到语音」是屏幕录制、动画这类无声视频的常态，不构成降级理由——
     * 否则一份画面有字、声音为空的素材会被标成降级，而画面也没字时甚至会被误判为「抽取失败」。
     */
    private void extractAudioText(Path file, String fileName, Path workDir,
                                  List<MediaSegment> segments, List<String> notes) {
        Path wav;
        try {
            wav = ffmpegTool.extractAudioTrack(file, workDir.resolve("audio.wav"));
        } catch (Exception e) {
            // 无声视频是常态（屏幕录制、动画），这里只记原因，不影响画面链路的结果
            notes.add("音轨抽取失败：" + MediaFiles.abbreviate(MediaFiles.reason(e), 120));
            return;
        }
        MediaExtractResult audio = audioMediaExtractor.extractTrack(wav, fileName, AUDIO_LOCATOR_SUFFIX);
        if (audio.hasContent()) {
            int index = segments.size();
            for (MediaSegment segment : audio.segments()) {
                segments.add(new MediaSegment(index++, segment.locator(), segment.text()));
            }
        } else if (audio.degraded() && !audio.message().isBlank()) {
            notes.add("音轨：" + audio.message());
        }
    }

    private String recognizeFrame(Path frame) throws IOException {
        byte[] bytes = Files.readAllBytes(frame);
        if (bytes.length == 0) {
            return "";
        }
        List<String> lines = huaweiOcrService.recognizeLines(bytes);
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(line.trim());
            if (builder.length() >= MAX_FRAME_CHARS) {
                break;
            }
        }
        String text = builder.toString();
        return text.length() <= MAX_FRAME_CHARS ? text : text.substring(0, MAX_FRAME_CHARS);
    }

    /** 时长探测失败按未知处理：只影响「是否截断」的判定 */
    private double probeSeconds(Path file) {
        try {
            return ffmpegTool.probeSeconds(file);
        } catch (Exception e) {
            log.debug("视频时长探测失败（{}）：{}", file.getFileName(), MediaFiles.reason(e));
            return -1;
        }
    }
}
