package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.agent.AgentPersona;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.dto.request.AvatarBroadcastRequest;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.HuaweiCloudService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数字人播报接口（老人端）。
 * <p>
 * 播报文案由后端按当前用药场景生成，语音由华为云 SIS TTS 实时合成，
 * 前端以数字人形象 + 口型动画 + 音频播放呈现。TTS 不可用时返回 fallback 标记，
 * 由前端降级为浏览器本地语音，保证断网/未配置 AK 时仍可演示。
 */
@Slf4j
@RestController
@RequestMapping("/api/avatar")
@RequiredArgsConstructor
public class AvatarController {

    /** 自定义播报文案长度上限：对话回复可能较长，放宽到 200 字 */
    private static final int CUSTOM_TEXT_MAX_LENGTH = 200;

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final ElderService elderService;
    private final HuaweiCloudService huaweiCloudService;
    /** 形象名与音色统一走配置，避免播报接口写死一套、前端标题写死另一套 */
    private final AgentPersona persona;

    /**
     * 数字人播报。
     * type=remind 用药提醒（默认），comfort 紧急安抚，custom 自定义文案。
     */
    @PostMapping("/broadcast")
    public Result<Map<String, Object>> broadcast(@RequestBody(required = false) @Valid AvatarBroadcastRequest body) {
        String type = body == null || body.type() == null ? "remind" : body.type();
        String text = switch (type) {
            case "comfort" -> "别着急，家属已经收到消息了。您先慢慢坐下，深呼吸，有不舒服就再按一次呼救。";
            case "custom" -> customText(body.text());
            default -> remindText();
        };

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", text);
        data.put("type", type);
        data.put("voice", persona.voice());
        data.put("avatar", persona.avatar());

        try {
            byte[] audio = huaweiCloudService.synthesize(text);
            data.put("audioBase64", Base64.getEncoder().encodeToString(audio));
            data.put("mime", "audio/mpeg");
            data.put("provider", "HuaweiCloud SIS TTS");
            log.info("数字人播报合成成功，elderId={}，type={}，chars={}，bytes={}",
                    UserContext.getUserId(), type, text.length(), audio.length);
        } catch (Exception e) {
            // 外部语音服务不可用时降级为浏览器本地播报，不阻断老人端交互
            data.put("fallback", true);
            data.put("message", "云端语音暂不可用，已切换本地播报");
            log.warn("数字人播报合成失败，前端降级浏览器 TTS，type={}，原因={}", type, e.getMessage());
        }
        return Result.ok(data);
    }

    /**
     * 用药提醒文案：优先使用当前老人最新一条待确认记录对应的药品信息。
     */
    private String remindText() {
        Long elderId = UserContext.getUserId();
        Elder elder = elderService.getById(elderId);
        String name = elder == null || elder.getName() == null || elder.getName().isBlank()
                ? "您"
                : elder.getName();

        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_PENDING)
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT 1"));
        if (!records.isEmpty() && records.get(0).getPlanId() != null) {
            MedicationPlan plan = medicationPlanService.getById(records.get(0).getPlanId());
            if (plan != null) {
                StringBuilder text = new StringBuilder(name)
                        .append("，现在是").append(LocalTime.now().format(TIME_FORMATTER))
                        .append("，该吃").append(plan.getMedicineName()).append("了");
                if (plan.getDosage() != null && !plan.getDosage().isBlank()) {
                    text.append("，一次").append(plan.getDosage());
                }
                return text.append("。吃完药，按住按钮跟我说一声。").toString();
            }
        }
        return name + "，记得按时吃药，吃完药跟我说一声。";
    }

    private String customText(String text) {
        if (text == null || text.isBlank()) {
            return "记得按时吃药，有不舒服随时叫家里人。";
        }
        String trimmed = text.trim();
        return trimmed.length() > CUSTOM_TEXT_MAX_LENGTH
                ? trimmed.substring(0, CUSTOM_TEXT_MAX_LENGTH)
                : trimmed;
    }
}
