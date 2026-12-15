package com.example.ylysh.service.multimodal;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 多模态接入配置：体积上限、ffmpeg 路径、切片窗口与抽帧/抽音参数。
 * <p>
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 在
 * {@code EnvironmentChangeEvent} 时自动 rebind，是构造器注入 {@code @Value} 的
 * 规范化替代路径：使用方在运行时读取，配置中心推送后无需重启即可生效。
 */
@Data
@ConfigurationProperties(prefix = "care.multimodal")
public class MultimodalProperties {

    /** 各类媒体的体积上限（字节） */
    private Limits limits = new Limits();

    /** ffmpeg / ffprobe 可执行文件与进程超时 */
    private Ffmpeg ffmpeg = new Ffmpeg();

    /** 媒体文本切片窗口 */
    private Chunk chunk = new Chunk();

    /** 视频抽帧参数 */
    private Video video = new Video();

    /** 音频抽音参数 */
    private Audio audio = new Audio();

    @Data
    public static class Limits {
        /** 图片体积上限 */
        private long maxImageBytes = 20971520;
        /** 音频体积上限 */
        private long maxAudioBytes = 52428800;
        /** 视频体积上限 */
        private long maxVideoBytes = 209715200;
    }

    @Data
    public static class Ffmpeg {
        /** ffmpeg 可执行文件路径 */
        private String ffmpegPath = "ffmpeg";
        /** ffprobe 可执行文件路径 */
        private String ffprobePath = "ffprobe";
        /** 外部进程超时秒数 */
        private int processTimeoutSeconds = 60;
    }

    @Data
    public static class Chunk {
        /** 单个切片窗口字符数 */
        private int chunkChars = 400;
        /** 相邻切片重叠字符数 */
        private int chunkOverlapChars = 60;
    }

    @Data
    public static class Video {
        /** 抽帧间隔秒数 */
        private int videoFrameIntervalSeconds = 5;
        /** 单视频最大抽帧数 */
        private int videoMaxFrames = 24;
    }

    @Data
    public static class Audio {
        /** 单份音频最大识别分钟数，超出部分截断 */
        private int maxAudioMinutes = 30;
    }
}
