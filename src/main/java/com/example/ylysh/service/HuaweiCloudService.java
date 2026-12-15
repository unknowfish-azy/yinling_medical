package com.example.ylysh.service;

import com.huaweicloud.sdk.core.auth.BasicCredentials;
import com.huaweicloud.sdk.sis.v1.SisClient;
import com.huaweicloud.sdk.sis.v1.model.Config;
import com.huaweicloud.sdk.sis.v1.model.PostCustomTTSReq;
import com.huaweicloud.sdk.sis.v1.model.PostShortAudioReq;
import com.huaweicloud.sdk.sis.v1.model.RecognizeShortAudioRequest;
import com.huaweicloud.sdk.sis.v1.model.RecognizeShortAudioResponse;
import com.huaweicloud.sdk.sis.v1.model.RunTtsRequest;
import com.huaweicloud.sdk.sis.v1.model.RunTtsResponse;
import com.huaweicloud.sdk.sis.v1.model.TtsConfig;
import com.huaweicloud.sdk.sis.v1.region.SisRegion;
import com.example.ylysh.config.HuaweiCloudProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 华为云 SIS 能力封装：语音合成（TTS）与语音识别（ASR）。
 * <p>
 * 注意：SIS 官方 Java SDK 只提供 SisClient 一个客户端，
 * TTS 用 runTts()，ASR 用 recognizeShortAudio()（一句话/短语音，本地音频文件）。
 */
@Slf4j
@Service
public class HuaweiCloudService {

    /** TTS 单次请求的文本上限（字符） */
    private static final int TTS_TEXT_MAX_LENGTH = 500;

    /**
     * 本地敏感词表（Mock 内容安全检测用）。
     * 个人账户暂未开通华为云内容审核（Moderation）服务，先采用本地负面词拦截策略；
     * 企业级环境可无缝切换为华为云 API（见 {@link ModerationService#checkText(String)}）。
     */
    private static final List<String> NEGATIVE_WORDS = List.of(
            "难受", "不想吃", "不舒服", "头晕", "头疼", "恶心", "心慌", "胸闷",
            "痛", "疼", "发烧", "摔倒", "没吃", "忘记吃", "漏吃");

    private final String ak;
    private final String sk;
    private final String projectId;
    private final String region;
    private final String securityToken;
    private final Path ttsOutputDir;

    /** 懒加载：AK/SK 未配置或错误时不阻断应用启动 */
    private volatile SisClient sisClient;

    /**
     * 数字人音色：华为云 SIS 的音色枚举名（如 CHINESE_XIAOQI_COMMON）。
     * 写成配置而不是常量，换音色不必改代码；枚举名无效时回退小琪并打日志。
     */
    @Value("${care.agent.persona.voice-code:CHINESE_XIAOQI_COMMON}")
    private String ttsVoiceCode;

    /** 语速 0~100：适老化场景可调低到 40 左右 */
    @Value("${care.agent.persona.tts-speed:50}")
    private int ttsSpeed;

    /** 音调 0~100 */
    @Value("${care.agent.persona.tts-pitch:50}")
    private int ttsPitch;

    /** 音量 0~100 */
    @Value("${care.agent.persona.tts-volume:50}")
    private int ttsVolume;

    public HuaweiCloudService(HuaweiCloudProperties properties) {
        String ak = properties.getAk();
        String sk = properties.getSk();
        String projectId = properties.getProjectId();
        String region = properties.getRegion();
        String securityToken = properties.getSecurityToken();
        String outputDir = properties.getTtsOutputDir();
        if (ak == null || ak.isBlank() || sk == null || sk.isBlank()) {
            log.warn("未配置 huawei.cloud.ak / huawei.cloud.sk，SIS 接口调用将失败");
        }
        if (projectId == null || projectId.isBlank()) {
            log.warn("未配置 huawei.cloud.project-id，SDK 会尝试通过 IAM 自动获取，容易触发 401");
        }
        this.ak = ak;
        this.sk = sk;
        this.projectId = projectId;
        this.region = region;
        this.securityToken = securityToken;
        this.ttsOutputDir = outputDir == null || outputDir.isBlank()
                ? Paths.get(System.getProperty("java.io.tmpdir"), "tts")
                : Paths.get(outputDir);
        log.info("HuaweiCloudService 配置就绪，region={}，TTS 输出目录={}", region, ttsOutputDir);
    }

    /** 测试用：直接给定凭据与输出目录，等价于对应配置（仅收敛，不热更） */
    HuaweiCloudService(String ak, String sk, String projectId, String region,
                       String securityToken, String outputDir) {
        this(propertiesOf(ak, sk, projectId, region, securityToken, outputDir));
    }

    private static HuaweiCloudProperties propertiesOf(String ak, String sk, String projectId,
                                                      String region, String securityToken,
                                                      String outputDir) {
        HuaweiCloudProperties properties = new HuaweiCloudProperties();
        properties.setAk(ak);
        properties.setSk(sk);
        properties.setProjectId(projectId);
        properties.setRegion(region);
        properties.setSecurityToken(securityToken);
        properties.setTtsOutputDir(outputDir);
        return properties;
    }

    /** 是否配置了 AK/SK：未配置时云端调用必然失败，调用方应直接走本地降级 */
    public boolean isConfigured() {
        return ak != null && !ak.isBlank() && sk != null && !sk.isBlank();
    }

    private SisClient client() {
        if (sisClient == null) {
            synchronized (this) {
                if (sisClient == null) {
                    BasicCredentials credentials = new BasicCredentials()
                            .withAk(ak)
                            .withSk(sk)
                            .withProjectId(projectId);
                    // 临时访问密钥必须带 security-token，否则 IAM 返回 401
                    if (securityToken != null && !securityToken.isBlank()) {
                        credentials.withSecurityToken(securityToken);
                    }
                    sisClient = SisClient.newBuilder()
                            .withCredential(credentials)
                            .withRegion(SisRegion.valueOf(region))
                            .build();
                }
            }
        }
        return sisClient;
    }

    /**
     * 文本转语音：合成 MP3 并保存到本地，返回文件绝对路径。
     */
    public String textToSpeech(String text) {
        byte[] audio = synthesize(text);
        try {
            Files.createDirectories(ttsOutputDir);
            Path file = ttsOutputDir.resolve("tts-" + UUID.randomUUID() + ".mp3");
            Files.write(file, audio);
            return file.toAbsolutePath().toString();
        } catch (IOException e) {
            throw new IllegalStateException("保存 TTS 音频失败: " + ttsOutputDir, e);
        }
    }

    /**
     * 文本转语音：直接返回 MP3 字节，供数字人播报接口以 Base64 下发给前端播放，
     * 避免额外暴露静态音频目录与鉴权规则。
     */
    public byte[] synthesize(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("待合成文本不能为空");
        }
        if (text.length() > TTS_TEXT_MAX_LENGTH) {
            throw new IllegalArgumentException("单次合成文本不能超过 " + TTS_TEXT_MAX_LENGTH + " 个字符");
        }

        TtsConfig config = new TtsConfig()
                .withAudioFormat(TtsConfig.AudioFormatEnum.MP3)
                .withSampleRate(TtsConfig.SampleRateEnum._16000)
                // 音色与语速均由 care.agent.persona.* 配置，默认通用女声「小琪」、标准语速
                .withProperty(ttsProperty())
                .withSpeed(clamp(ttsSpeed))
                .withPitch(clamp(ttsPitch))
                .withVolume(clamp(ttsVolume));
        RunTtsRequest request = new RunTtsRequest()
                .withBody(new PostCustomTTSReq().withText(text).withConfig(config));

        RunTtsResponse response = client().runTts(request);
        if (response.getResult() == null || response.getResult().getData() == null) {
            throw new IllegalStateException("TTS 返回结果为空，traceId=" + response.getTraceId());
        }
        return Base64.getDecoder().decode(response.getResult().getData());
    }

    /**
     * 语音转文本：对本地音频文件做一句话/短语音识别（≤60 秒），返回识别文本。
     */
    public String speechToText(File audioFile) {
        if (audioFile == null || !audioFile.isFile()) {
            throw new IllegalArgumentException("音频文件不存在: " + (audioFile == null ? "null" : audioFile.getPath()));
        }

        String audioBase64;
        try {
            audioBase64 = Base64.getEncoder().encodeToString(Files.readAllBytes(audioFile.toPath()));
        } catch (IOException e) {
            throw new IllegalStateException("读取音频文件失败: " + audioFile.getPath(), e);
        }

        Config config = new Config()
                // AUTO：由服务端根据文件头自动识别格式（mp3/wav/aac 等）
                .withAudioFormat(Config.AudioFormatEnum.AUTO)
                .withProperty(Config.PropertyEnum.CHINESE_16K_COMMON)
                .withAddPunc(Config.AddPuncEnum.YES)
                .withDigitNorm(Config.DigitNormEnum.YES)
                .withNeedWordInfo(Config.NeedWordInfoEnum.NO);
        RecognizeShortAudioRequest request = new RecognizeShortAudioRequest()
                .withBody(new PostShortAudioReq().withData(audioBase64).withConfig(config));

        RecognizeShortAudioResponse response = client().recognizeShortAudio(request);
        if (response.getResult() == null) {
            throw new IllegalStateException("ASR 返回结果为空，traceId=" + response.getTraceId());
        }
        return response.getResult().getText();
    }

    /**
     * 内容安全检测（当前为本地 Mock 降级实现）。
     * <p>
     * 个人账户暂未开通华为云内容审核 Moderation 服务，这里用本地负面词表做拦截：
     * 命中"难受 / 不想吃 / 痛"等词返回 false（需关注），否则返回 true（安全）。
     * <p>
     * 企业级环境切换方式：把方法体替换为
     * {@code return moderationService.checkText(text).code() != ModerationService.BLOCK;}
     * 即可无缝切换到华为云官方内容审核 API，调用方无需改动。
     */
    public boolean checkContentSafe(String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        String normalized = text.replaceAll("\\s+", "");
        for (String word : NEGATIVE_WORDS) {
            if (normalized.contains(word)) {
                log.warn("内容安全检测命中负面词，word={}，text={}", word, text);
                return false;
            }
        }
        return true;
    }

    /** 解析配置的音色枚举；名称无效不影响播报，回退小琪 */
    private TtsConfig.PropertyEnum ttsProperty() {
        String code = ttsVoiceCode == null ? "" : ttsVoiceCode.trim().toUpperCase(Locale.ROOT);
        try {
            return TtsConfig.PropertyEnum.valueOf(code);
        } catch (IllegalArgumentException e) {
            log.warn("未知的 TTS 音色配置 voice-code={}，回退 CHINESE_XIAOQI_COMMON", ttsVoiceCode);
            return TtsConfig.PropertyEnum.CHINESE_XIAOQI_COMMON;
        }
    }

    /** 语速/音调/音量限制在华为云允许的 0~100 区间，配置写错也不至于报错 */
    private static int clamp(int value) {
        return Math.max(0, Math.min(100, value));
    }
}
