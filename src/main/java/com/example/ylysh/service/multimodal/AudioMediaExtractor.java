package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.HuaweiCloudService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 音频内容抽取：走已有的华为云 SIS 一句话识别。
 * <p>
 * SIS 的硬约束是「单次请求不超过 60 秒」，所以这里有两条路径：
 * <ul>
 *   <li><b>直送</b>：扩展名受支持且时长不超过 60 秒时，整个文件一次识别；</li>
 *   <li><b>转码 + 切段</b>：其余情况用 ffmpeg 转成 16kHz 单声道 WAV（{@code CHINESE_16K_COMMON} 的要求），
 *       再按 55 秒切段逐段识别，拼接时每段带上 {@code mm:ss-mm:ss} 定位。</li>
 * </ul>
 * 切段间隔取 55 秒而不是 60 秒，是为了给边界时间戳留余量，避免一段语音被截成两次请求各丢一半。
 * <p>
 * 超过 {@code care.multimodal.max-audio-minutes} 的部分不再识别，结果标记 {@code truncated}
 * 并降级——宁可明确告诉管理端「只抽了前 30 分钟」，也不要让一次入库跑上几个小时。
 * <p>
 * 降级与失败严格区分：识别能力未配置、ffmpeg 缺失属于<b>降级</b>（文件还在，补齐环境后可重新处理）；
 * 文件本身解析不了属于<b>失败</b>。
 */
@Slf4j
@Component
public class AudioMediaExtractor implements MediaExtractor {

    private static final String EXTRACTOR = "huawei-sis";

    /** SIS 一句话识别硬上限（秒） */
    private static final int DIRECT_MAX_SECONDS = 60;

    /** 切段间隔（秒）：比硬上限保守，避免边界截断 */
    private static final int SEGMENT_SECONDS = 55;

    /** 可直送 SIS 的格式：服务端 AUTO 能识别；其余一律先转 16k 单声道 WAV */
    private static final Set<String> SIS_DIRECT_EXTENSIONS = Set.of("mp3", "wav", "m4a", "aac");

    /** 单段识别文本上限，防止异常返回把切片撑爆 */
    private static final int MAX_SEGMENT_CHARS = 4000;

    /** 拼接进定位描述的后缀，单段超长时的截断提示 */
    private static final int REASON_MAX_CHARS = 160;

    private final HuaweiCloudService huaweiCloudService;
    private final FfmpegTool ffmpegTool;
    private final MultimodalProperties properties;

    public AudioMediaExtractor(HuaweiCloudService huaweiCloudService,
                               FfmpegTool ffmpegTool,
                               MultimodalProperties properties) {
        this.huaweiCloudService = huaweiCloudService;
        this.ffmpegTool = ffmpegTool;
        this.properties = properties;
    }

    /** 测试用：直接给定分钟上限，等价于对应配置 */
    AudioMediaExtractor(HuaweiCloudService huaweiCloudService, FfmpegTool ffmpegTool,
                        int maxAudioMinutes) {
        this(huaweiCloudService, ffmpegTool, propertiesOf(maxAudioMinutes));
    }

    private static MultimodalProperties propertiesOf(int maxAudioMinutes) {
        MultimodalProperties properties = new MultimodalProperties();
        properties.getAudio().setMaxAudioMinutes(maxAudioMinutes);
        return properties;
    }

    private int maxAudioMinutes() {
        int value = properties.getAudio().getMaxAudioMinutes();
        return value > 0 ? value : 30;
    }

    @Override
    public MediaKind kind() {
        return MediaKind.AUDIO;
    }

    @Override
    public String name() {
        return EXTRACTOR;
    }

    @Override
    public MediaExtractResult extract(MediaSource source) {
        if (source == null || source.file() == null || !Files.isReadable(source.file())) {
            return MediaExtractResult.failed("音频文件不存在或不可读，请重新上传", EXTRACTOR);
        }
        return extractTrack(source.file(), source.fileName(), "");
    }

    /**
     * 抽取一段音频或视频音轨的语音文字，供 {@link VideoMediaExtractor} 复用。
     * <p>
     * 视频抽取器会先把音轨转成 WAV 再调这里，所以本方法对「音频文件」与「已抽出的音轨」一视同仁。
     *
     * @param file          音频或音轨文件
     * @param fileName      原始文件名，仅用于日志
     * @param locatorSuffix 追加到时间码后的定位说明（如 {@code " 语音"}），纯音频传空串
     */
    public MediaExtractResult extractTrack(Path file, String fileName, String locatorSuffix) {
        if (file == null || !Files.isReadable(file)) {
            return MediaExtractResult.failed("音频文件不存在或不可读，请重新上传", EXTRACTOR);
        }
        try {
            if (Files.size(file) == 0) {
                return MediaExtractResult.empty("音频文件内容为空", EXTRACTOR);
            }
        } catch (IOException e) {
            return MediaExtractResult.failed("音频文件读取失败：" + MediaFiles.reason(e), EXTRACTOR);
        }

        double duration = probeSeconds(file);
        Integer durationSeconds = duration > 0 ? (int) Math.round(duration) : null;
        double maxSeconds = maxAudioMinutes() * 60.0;
        boolean truncated = duration > maxSeconds;

        if (!huaweiCloudService.isConfigured()) {
            return MediaExtractResult.degraded(List.of(),
                    "未配置云端语音识别（huawei.cloud.ak / sk），音频内容未能抽取；配置后可重新处理",
                    EXTRACTOR, durationSeconds, false);
        }

        String extension = MediaKind.extensionOf(file.getFileName().toString());
        boolean direct = SIS_DIRECT_EXTENSIONS.contains(extension)
                && !truncated
                && (duration < 0 || duration <= DIRECT_MAX_SECONDS);
        if (direct) {
            try {
                return recognizeDirect(file, duration, durationSeconds, locatorSuffix);
            } catch (Exception e) {
                // 直送失败不直接判死：文件可能是格式识别不了或超长，转码切段还有一次机会
                log.warn("音频直送识别失败（{}），尝试转码切段：{}", fileName, MediaFiles.reason(e));
                if (!ffmpegTool.available()) {
                    return MediaExtractResult.degraded(List.of(),
                            "语音识别失败：" + MediaFiles.abbreviate(MediaFiles.reason(e), REASON_MAX_CHARS)
                                    + "；且未检测到 ffmpeg，无法转码后重试",
                            EXTRACTOR, durationSeconds, false);
                }
            }
        }

        if (!ffmpegTool.available()) {
            return MediaExtractResult.degraded(List.of(),
                    "未检测到 ffmpeg，长音频无法转码与切段；请在服务器安装 ffmpeg 后重试",
                    EXTRACTOR, durationSeconds, false);
        }
        return recognizeBySegments(file, fileName, duration, durationSeconds, locatorSuffix, truncated, maxSeconds);
    }

    /** 整个文件一次识别：只用于短音频，locator 覆盖全片 */
    private MediaExtractResult recognizeDirect(Path file, double duration, Integer durationSeconds,
                                               String locatorSuffix) {
        String text = clean(huaweiCloudService.speechToText(file.toFile()));
        if (text.isEmpty()) {
            return MediaExtractResult.empty("音频中未识别到任何语音内容", EXTRACTOR);
        }
        String locator = (duration > 0 ? MediaTime.range(0, duration) : "全程") + locatorSuffix;
        return MediaExtractResult.success(List.of(new MediaSegment(0, locator, text)),
                EXTRACTOR, durationSeconds, false);
    }

    /** 转 16k 单声道 WAV 后按固定间隔切段，逐段识别并带上时间区间定位 */
    private MediaExtractResult recognizeBySegments(Path file, String fileName, double duration,
                                                   Integer durationSeconds, String locatorSuffix,
                                                   boolean truncated, double maxSeconds) {
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("media-audio-");
            List<Path> segments;
            try {
                Path wav = workDir.resolve("track.wav");
                ffmpegTool.extractAudioTrack(file, wav);
                segments = ffmpegTool.splitAudio(wav, workDir.resolve("segments"), SEGMENT_SECONDS);
            } catch (MediaProcessException e) {
                // 走到这里说明 ffmpeg 也解析不了，按文件损坏处理
                return MediaExtractResult.failed(
                        "音频解析失败：" + MediaFiles.abbreviate(MediaFiles.reason(e), REASON_MAX_CHARS), EXTRACTOR);
            }
            if (segments.isEmpty()) {
                return MediaExtractResult.failed("音频切段失败：未生成任何片段", EXTRACTOR);
            }

            List<MediaSegment> results = new ArrayList<>();
            List<String> failures = new ArrayList<>();
            int index = 0;
            for (int i = 0; i < segments.size(); i++) {
                double from = (double) i * SEGMENT_SECONDS;
                if (truncated && from >= maxSeconds) {
                    break;
                }
                double to = from + SEGMENT_SECONDS;
                if (duration > 0) {
                    to = Math.min(to, duration);
                }
                if (truncated) {
                    to = Math.min(to, maxSeconds);
                }
                Path segment = segments.get(i);
                try {
                    String text = clean(huaweiCloudService.speechToText(segment.toFile()));
                    if (!text.isEmpty()) {
                        results.add(new MediaSegment(index++, MediaTime.range(from, to) + locatorSuffix, text));
                    }
                } catch (Exception e) {
                    failures.add(MediaTime.at(from) + "：" + MediaFiles.abbreviate(MediaFiles.reason(e), 80));
                    log.warn("音频片段识别失败（{} @ {}）：{}", fileName, MediaTime.at(from), MediaFiles.reason(e));
                }
            }

            if (results.isEmpty()) {
                if (!failures.isEmpty()) {
                    return MediaExtractResult.failed(
                            "语音识别失败：" + MediaFiles.abbreviate(String.join("；", failures), 200), EXTRACTOR);
                }
                return MediaExtractResult.empty("音频中未识别到任何语音内容", EXTRACTOR);
            }
            if (!failures.isEmpty()) {
                return MediaExtractResult.degraded(results,
                        "部分音频片段识别失败（" + failures.size() + " 段）："
                                + MediaFiles.abbreviate(String.join("；", failures), 200),
                        EXTRACTOR, durationSeconds, truncated);
            }
            if (truncated) {
                return MediaExtractResult.degraded(results,
                        "音频超过 " + maxAudioMinutes() + " 分钟，仅抽取前 " + maxAudioMinutes() + " 分钟内容",
                        EXTRACTOR, durationSeconds, true);
            }
            return MediaExtractResult.success(results, EXTRACTOR, durationSeconds, false);
        } catch (IOException e) {
            return MediaExtractResult.failed("音频处理目录创建失败：" + MediaFiles.reason(e), EXTRACTOR);
        } finally {
            MediaFiles.deleteRecursively(workDir);
        }
    }

    /** 时长探测失败按「未知时长」处理：探测只影响切段策略，不该让整份素材失败 */
    private double probeSeconds(Path file) {
        try {
            return ffmpegTool.probeSeconds(file);
        } catch (Exception e) {
            log.debug("音频时长探测失败（{}）：{}", file.getFileName(), MediaFiles.reason(e));
            return -1;
        }
    }

    private static String clean(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= MAX_SEGMENT_CHARS ? trimmed : trimmed.substring(0, MAX_SEGMENT_CHARS);
    }
}
