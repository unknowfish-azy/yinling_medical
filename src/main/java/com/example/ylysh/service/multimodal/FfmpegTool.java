package com.example.ylysh.service.multimodal;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * ffmpeg / ffprobe 外部进程封装：视频抽帧、音轨抽取、音频切段与时长探测。
 * <p>
 * 这是项目里第一个进程外依赖，所以三条原则贯穿实现：
 * <ol>
 *   <li><b>能力探测优先于硬失败</b>：{@link #available()} 懒探测一次并缓存结果，
 *       未安装时调用方降级为「视频不可解析」，而不是让上传接口直接报错；</li>
 *   <li><b>必须有超时</b>：畸形文件可能让 ffmpeg 一直不退出，超时后强杀进程，
 *       避免抽取线程被永久占用；</li>
 *   <li><b>输出重定向到临时文件</b>：直接读管道在输出量大时会死锁，
 *       重定向到文件后 {@code waitFor(timeout)} 才是可靠的。</li>
 * </ol>
 * 每次调用都会在临时目录留下一个日志文件，读取后立即删除。
 */
@Slf4j
@Component
public class FfmpegTool {

    /** 探测命令超时：只跑一次版本查询，不该慢 */
    private static final int PROBE_TIMEOUT_SECONDS = 5;

    /** 错误信息里保留的进程输出上限，够定位问题又不至于把日志撑爆 */
    private static final int LOG_TAIL_CHARS = 500;

    private final MultimodalProperties properties;

    /** 探测结果缓存：进程可用性不会在运行期突变，没必要每次调用都 fork 一次 */
    private volatile Boolean ffmpegAvailable;
    private volatile Boolean ffprobeAvailable;

    public FfmpegTool(MultimodalProperties properties) {
        this.properties = properties;
    }

    /** 测试用：直接给定路径与超时，等价于对应配置 */
    FfmpegTool(String ffmpegPath, String ffprobePath, int timeoutSeconds) {
        this(propertiesOf(ffmpegPath, ffprobePath, timeoutSeconds));
    }

    private static MultimodalProperties propertiesOf(String ffmpegPath, String ffprobePath,
                                                     int timeoutSeconds) {
        MultimodalProperties properties = new MultimodalProperties();
        properties.getFfmpeg().setFfmpegPath(ffmpegPath);
        properties.getFfmpeg().setFfprobePath(ffprobePath);
        properties.getFfmpeg().setProcessTimeoutSeconds(timeoutSeconds);
        return properties;
    }

    private String ffmpegPath() {
        return normalize(properties.getFfmpeg().getFfmpegPath(), "ffmpeg");
    }

    private String ffprobePath() {
        return normalize(properties.getFfmpeg().getFfprobePath(), "ffprobe");
    }

    private int timeoutSeconds() {
        return Math.max(5, properties.getFfmpeg().getProcessTimeoutSeconds());
    }

    /** ffmpeg 是否可用；未安装时调用方应把视频降级为不可解析 */
    public boolean available() {
        Boolean cached = ffmpegAvailable;
        if (cached == null) {
            cached = probe(ffmpegPath(), "-version");
            ffmpegAvailable = cached;
            if (!cached) {
                log.warn("未检测到可用的 ffmpeg（{}），视频抽帧与音轨抽取将不可用", ffmpegPath());
            }
        }
        return cached;
    }

    /** ffprobe 是否可用；不可用时无法探测时长与校验音视频完整性 */
    public boolean probeAvailable() {
        Boolean cached = ffprobeAvailable;
        if (cached == null) {
            cached = probe(ffprobePath(), "-version");
            ffprobeAvailable = cached;
        }
        return cached;
    }

    /**
     * 探测媒体时长（秒）。ffprobe 不可用时返回 {@code -1}，由调用方按「未知时长」处理。
     *
     * @throws MediaProcessException 文件已损坏或 ffprobe 无法解析
     */
    public double probeSeconds(Path file) {
        if (file == null || !Files.isReadable(file)) {
            throw new MediaProcessException("待探测的文件不存在或不可读");
        }
        if (!probeAvailable()) {
            return -1;
        }
        List<String> command = List.of(ffprobePath(), "-v", "error",
                "-show_entries", "format=duration", "-of", "csv=p=0",
                file.toAbsolutePath().toString());
        String output = run(command, PROBE_TIMEOUT_SECONDS + timeoutSeconds(), "时长探测");
        String value = output.trim();
        if (value.isEmpty() || "N/A".equalsIgnoreCase(value)) {
            // 实时流或无时长元数据的容器：按未知时长处理，不算损坏
            return -1;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            throw new MediaProcessException("无法解析媒体时长：" + abbreviate(value, 60), e);
        }
    }

    /**
     * 按固定间隔抽帧。
     *
     * @param video           源视频
     * @param outputDir       帧输出目录，不存在时自动创建
     * @param intervalSeconds 抽帧间隔（秒），小于 1 时按 1 处理
     * @param maxFrames       最多抽多少帧，防止长视频把磁盘与 OCR 调用量打爆
     * @return 抽出的帧文件，按时间顺序；没有任何帧时返回空列表
     */
    public List<Path> extractFrames(Path video, Path outputDir, int intervalSeconds, int maxFrames) {
        requireFfmpeg("视频抽帧");
        if (video == null || !Files.isReadable(video)) {
            throw new MediaProcessException("待抽帧的视频不存在或不可读");
        }
        int interval = Math.max(1, intervalSeconds);
        int limit = Math.max(1, maxFrames);
        try {
            Files.createDirectories(outputDir);
        } catch (IOException e) {
            throw new MediaProcessException("创建抽帧目录失败：" + outputDir, e);
        }
        Path pattern = outputDir.resolve("frame_%04d.jpg");
        List<String> command = List.of(ffmpegPath(), "-y", "-v", "error",
                "-i", video.toAbsolutePath().toString(),
                "-vf", "fps=1/" + interval,
                "-frames:v", String.valueOf(limit),
                "-q:v", "3",
                pattern.toAbsolutePath().toString());
        run(command, timeoutSeconds(), "视频抽帧");
        return listSorted(outputDir, "frame_", ".jpg");
    }

    /**
     * 抽取音轨并转成 16kHz 单声道 WAV。
     * <p>
     * 采样率与声道数是华为云 SIS 的硬要求（CHINESE_16K_COMMON），统一在这里收敛，
     * 抽取器不必再关心音频规格。
     *
     * @return 生成的 WAV 路径
     */
    public Path extractAudioTrack(Path source, Path wavOutput) {
        requireFfmpeg("音轨抽取");
        if (source == null || !Files.isReadable(source)) {
            throw new MediaProcessException("待抽取音轨的文件不存在或不可读");
        }
        try {
            Path parent = wavOutput.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            throw new MediaProcessException("创建音轨输出目录失败：" + wavOutput, e);
        }
        List<String> command = List.of(ffmpegPath(), "-y", "-v", "error",
                "-i", source.toAbsolutePath().toString(),
                "-vn", "-ac", "1", "-ar", "16000",
                "-f", "wav",
                wavOutput.toAbsolutePath().toString());
        run(command, timeoutSeconds(), "音轨抽取");
        if (!Files.isReadable(wavOutput) || sizeOf(wavOutput) == 0) {
            throw new MediaProcessException("未抽取到音轨：源文件可能没有音频流");
        }
        return wavOutput;
    }

    /**
     * 把长音频切成不超过 {@code segmentSeconds} 秒的片段。
     * <p>
     * 华为云 SIS 一句话识别只接受 60 秒以内的音频，这里按更保守的间隔切分，
     * 避免边界时间戳落在两个请求上被截断。
     *
     * @return 切出的片段，按时间顺序
     */
    public List<Path> splitAudio(Path wav, Path outputDir, int segmentSeconds) {
        requireFfmpeg("音频切段");
        if (wav == null || !Files.isReadable(wav)) {
            throw new MediaProcessException("待切分的音频不存在或不可读");
        }
        int segment = Math.max(5, segmentSeconds);
        try {
            Files.createDirectories(outputDir);
        } catch (IOException e) {
            throw new MediaProcessException("创建切段目录失败：" + outputDir, e);
        }
        Path pattern = outputDir.resolve("segment_%04d.wav");
        List<String> command = List.of(ffmpegPath(), "-y", "-v", "error",
                "-i", wav.toAbsolutePath().toString(),
                "-f", "segment", "-segment_time", String.valueOf(segment),
                "-c", "copy",
                pattern.toAbsolutePath().toString());
        run(command, timeoutSeconds(), "音频切段");
        return listSorted(outputDir, "segment_", ".wav");
    }

    private void requireFfmpeg(String scene) {
        if (!available()) {
            throw new MediaProcessException("未检测到 ffmpeg，" + scene + "不可用");
        }
    }

    /** 版本探测：退出码为 0 视为可用，进程起不来或超时都算不可用 */
    private boolean probe(String binary, String... args) {
        List<String> command = new ArrayList<>();
        command.add(binary);
        command.addAll(List.of(args));
        try {
            run(command, PROBE_TIMEOUT_SECONDS, "能力探测");
            return true;
        } catch (Exception e) {
            log.debug("{} 不可用：{}", binary, e.getMessage());
            return false;
        }
    }

    /**
     * 执行一次外部进程。输出重定向到临时文件后再等待，避免管道写满导致的死锁。
     *
     * @return 进程标准输出（已截断）
     * @throws MediaProcessException 进程启动失败、超时或退出码非 0
     */
    private String run(List<String> command, int timeout, String scene) {
        Path log = null;
        Process process = null;
        try {
            log = Files.createTempFile("media-ffmpeg-", ".log");
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            builder.redirectOutput(log.toFile());
            process = builder.start();
            boolean finished = process.waitFor(Math.max(1, timeout), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new MediaProcessException(scene + "超时（超过 " + timeout + " 秒）", null, true);
            }
            String output = readLog(log);
            if (process.exitValue() != 0) {
                throw new MediaProcessException(scene + "失败：" + abbreviate(output, LOG_TAIL_CHARS));
            }
            return output;
        } catch (IOException e) {
            throw new MediaProcessException(scene + "无法启动进程：" + e.getMessage(), e, true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            throw new MediaProcessException(scene + "被中断", e, true);
        } finally {
            if (log != null) {
                deleteQuietly(log);
            }
        }
    }

    private String readLog(Path log) {
        try {
            return Files.readString(log, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private List<Path> listSorted(Path dir, String prefix, String suffix) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                        return name.startsWith(prefix) && name.endsWith(suffix);
                    })
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            throw new MediaProcessException("读取输出目录失败：" + dir, e);
        }
    }

    private long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    private void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 临时日志删不掉不影响主流程，下次启动由系统临时目录清理
        }
    }



    private static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "…";
    }

    private static String normalize(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
