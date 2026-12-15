package com.example.ylysh.service;

import com.example.ylysh.config.HuaweiCloudProperties;
import com.example.ylysh.service.ModerationService.ModerationResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 华为云能力中心：汇总 SIS 语音合成/识别、OCR、内容审核的配置状态，
 * 并提供真实调用自检，返回每次调用的耗时、结果与失败原因。
 * <p>
 * 自检只做最小成本调用（一段短文本、一张本地生成的药盒图），
 * 结果会缓存在内存中，供家属端页面随时查看；任一能力不可用时业务自动降级。
 */
@Slf4j
@Service
public class CloudCapabilityService {

    public static final String TTS = "tts";
    public static final String ASR = "asr";
    public static final String OCR = "ocr";
    public static final String MODERATION = "moderation";

    /** 自检用的短文本，同时作为 ASR 的输入音频 */
    private static final String SAMPLE_TEXT = "灵犀守护提醒您，早上八点记得按时服药。";
    /** 自检用的药盒名称，绘制成图片后交给 OCR */
    private static final String SAMPLE_MEDICINE = "阿莫西林胶囊";

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final List<CapabilityMeta> CAPABILITIES = List.of(
            new CapabilityMeta(TTS, "语音合成 TTS", "华为云 SIS",
                    "把用药提醒文本合成适老化语音，老人端直接播放", "失败时老人端改用浏览器本地朗读"),
            new CapabilityMeta(ASR, "语音识别 ASR", "华为云 SIS",
                    "识别老人「我吃药了」等语音确认，自动核销提醒", "失败时引导老人改用大字按钮或文字确认"),
            new CapabilityMeta(OCR, "药盒文字识别", "华为云 OCR",
                    "拍摄药盒识别药品名称，减少手工录入", "失败时家属手动选择或输入药名"),
            new CapabilityMeta(MODERATION, "内容审核", "华为云 Moderation",
                    "审核语音转写文本，识别不适表达与风险内容", "失败时使用本地负面词表兜底")
    );

    private final HuaweiCloudService huaweiCloudService;
    private final HuaweiOcrService huaweiOcrService;
    private final ModerationService moderationService;

    private final String ak;
    private final String projectId;
    private final String region;
    private final String securityToken;
    private final boolean configured;

    private final Map<String, ProbeResult> lastProbes = new ConcurrentHashMap<>();
    private volatile String lastProbeAt;

    public CloudCapabilityService(HuaweiCloudService huaweiCloudService,
                                  HuaweiOcrService huaweiOcrService,
                                  ModerationService moderationService,
                                  HuaweiCloudProperties properties) {
        String ak = properties.getAk();
        String sk = properties.getSk();
        this.huaweiCloudService = huaweiCloudService;
        this.huaweiOcrService = huaweiOcrService;
        this.moderationService = moderationService;
        this.ak = ak;
        this.projectId = properties.getProjectId();
        this.region = properties.getRegion();
        this.securityToken = properties.getSecurityToken();
        this.configured = notBlank(ak) && notBlank(sk) && notBlank(projectId);
    }

    /** 测试用：直接给定凭据，等价于对应配置（仅收敛，不热更） */
    CloudCapabilityService(HuaweiCloudService huaweiCloudService,
                           HuaweiOcrService huaweiOcrService,
                           ModerationService moderationService,
                           String ak, String sk, String projectId, String region,
                           String securityToken) {
        this(huaweiCloudService, huaweiOcrService, moderationService,
                propertiesOf(ak, sk, projectId, region, securityToken));
    }

    private static HuaweiCloudProperties propertiesOf(String ak, String sk, String projectId,
                                                      String region, String securityToken) {
        HuaweiCloudProperties properties = new HuaweiCloudProperties();
        properties.setAk(ak);
        properties.setSk(sk);
        properties.setProjectId(projectId);
        properties.setRegion(region);
        properties.setSecurityToken(securityToken);
        return properties;
    }

    /**
     * 能力总览：配置状态 + 每项能力最近一次自检结果。
     */
    public Map<String, Object> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("provider", "华为云");
        data.put("region", region);
        data.put("akMasked", mask(ak));
        data.put("projectIdMasked", mask(projectId));
        data.put("securityTokenEnabled", notBlank(securityToken));
        data.put("configured", configured);
        data.put("lastProbeAt", lastProbeAt);
        data.put("capabilities", capabilitiesView());
        return data;
    }

    /**
     * 依次真实调用四类云服务并记录结果，供演示现场一键验证。
     */
    public synchronized Map<String, Object> probeAll() {
        if (!configured) {
            Map<String, Object> data = status();
            data.put("probeSkipped", true);
            return data;
        }
        probeTtsAndAsr();
        probeOcr();
        probeModeration();
        lastProbeAt = LocalDateTime.now().format(TIME_FORMATTER);
        Map<String, Object> data = status();
        data.put("probeSkipped", false);
        data.put("probedAt", lastProbeAt);
        return data;
    }

    private void probeTtsAndAsr() {
        long start = System.currentTimeMillis();
        byte[] audio = null;
        try {
            audio = huaweiCloudService.synthesize(SAMPLE_TEXT);
            record(TTS, new ProbeResult(true, elapsed(start),
                    "已合成 MP3，" + audio.length + " 字节", null, now()));
        } catch (Exception e) {
            log.warn("华为云 TTS 自检失败：{}", e.getMessage());
            record(TTS, new ProbeResult(false, elapsed(start), null, rootMessage(e), now()));
        }

        if (audio == null) {
            record(ASR, new ProbeResult(false, 0, null, "未生成测试音频，ASR 自检已跳过", now()));
            return;
        }

        long asrStart = System.currentTimeMillis();
        Path temp = null;
        try {
            temp = Files.createTempFile("cloud-probe-", ".mp3");
            Files.write(temp, audio);
            String text = huaweiCloudService.speechToText(temp.toFile());
            record(ASR, new ProbeResult(true, elapsed(asrStart), "识别结果：" + text, null, now()));
        } catch (Exception e) {
            log.warn("华为云 ASR 自检失败：{}", e.getMessage());
            record(ASR, new ProbeResult(false, elapsed(asrStart), null, rootMessage(e), now()));
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception e) {
                    log.debug("删除自检临时音频失败：{}", e.getMessage());
                }
            }
        }
    }

    private void probeOcr() {
        long start = System.currentTimeMillis();
        try {
            String text = huaweiOcrService.recognizeRawText(sampleMedicineImage());
            if (text == null || text.isBlank()) {
                throw new IllegalStateException("OCR 未返回文字");
            }
            record(OCR, new ProbeResult(true, elapsed(start), "识别文字：" + text, null, now()));
        } catch (Exception e) {
            log.warn("华为云 OCR 自检失败：{}", e.getMessage());
            record(OCR, new ProbeResult(false, elapsed(start), null, rootMessage(e), now()));
        }
    }

    private void probeModeration() {
        long start = System.currentTimeMillis();
        try {
            ModerationResult result = moderationService.checkText("灵犀守护提醒您按时服药");
            if (result == null) {
                record(MODERATION, new ProbeResult(false, elapsed(start), null, "内容审核未返回结果", now()));
                return;
            }
            if (result.code() == ModerationService.FAILED) {
                record(MODERATION, new ProbeResult(false, elapsed(start), null,
                        result.detail() == null ? "内容审核调用失败" : result.detail(), now()));
                return;
            }
            String output = "审核结论：" + result.suggestion()
                    + (result.label() == null ? "" : "，标签：" + result.label());
            record(MODERATION, new ProbeResult(true, elapsed(start), output, null, now()));
        } catch (Exception e) {
            log.warn("华为云内容审核自检失败：{}", e.getMessage());
            record(MODERATION, new ProbeResult(false, elapsed(start), null, rootMessage(e), now()));
        }
    }

    private List<Map<String, Object>> capabilitiesView() {
        List<Map<String, Object>> list = new ArrayList<>(CAPABILITIES.size());
        for (CapabilityMeta meta : CAPABILITIES) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", meta.key());
            item.put("name", meta.name());
            item.put("provider", meta.provider());
            item.put("purpose", meta.purpose());
            item.put("fallback", meta.fallback());

            ProbeResult probe = lastProbes.get(meta.key());
            if (!configured) {
                item.put("status", "unconfigured");
                item.put("statusText", "未配置凭据");
                item.put("detail", "缺少 AK/SK 或项目 ID，业务自动走降级方案");
            } else if (probe == null) {
                item.put("status", "untested");
                item.put("statusText", "待测试");
            } else if (probe.ok()) {
                item.put("status", "ready");
                item.put("statusText", "调用正常");
            } else if (notSubscribed(probe.error())) {
                item.put("status", "unavailable");
                item.put("statusText", "服务未开通（已降级）");
            } else {
                item.put("status", "failed");
                item.put("statusText", "调用失败");
            }
            if (probe != null) {
                item.put("latencyMs", probe.latencyMs());
                item.put("output", probe.output());
                item.put("error", probe.error());
                item.put("checkedAt", probe.checkedAt());
            }
            list.add(item);
        }
        return list;
    }

    private void record(String key, ProbeResult result) {
        lastProbes.put(key, result);
    }

    /**
     * 本地生成一张白底黑字药盒示意图，避免自检依赖外部图片资源。
     */
    private byte[] sampleMedicineImage() throws Exception {
        int width = 720;
        int height = 240;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(new Color(17, 24, 39));
            graphics.setFont(new Font("Microsoft YaHei", Font.BOLD, 56));
            graphics.drawString(SAMPLE_MEDICINE, 40, 100);
            graphics.setFont(new Font("Microsoft YaHei", Font.PLAIN, 40));
            graphics.drawString("0.25g  每日三次", 40, 180);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private long elapsed(long start) {
        return System.currentTimeMillis() - start;
    }

    private String now() {
        return LocalDateTime.now().format(TIME_FORMATTER);
    }

    private String rootMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /** 华为云未订阅该服务时返回 not subscribed，属于配置问题而非代码故障 */
    private boolean notSubscribed(String error) {
        return error != null && error.toLowerCase().contains("not subscribed");
    }

    private String mask(String value) {
        if (!notBlank(value)) {
            return "未配置";
        }
        if (value.length() <= 8) {
            return value.charAt(0) + "****";
        }
        return value.substring(0, 4) + "****" + value.substring(value.length() - 4);
    }

    private record CapabilityMeta(String key, String name, String provider, String purpose, String fallback) {
    }

    private record ProbeResult(boolean ok, long latencyMs, String output, String error, String checkedAt) {
    }
}
