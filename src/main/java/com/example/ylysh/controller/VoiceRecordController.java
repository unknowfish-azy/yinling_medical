package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.HuaweiCloudService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 老人端语音操作接口。
 */
@Slf4j
@RestController
@RequestMapping("/api/voice")
@RequiredArgsConstructor
public class VoiceRecordController {

    /**
     * 确认用药的句式：吃/服 + 可选“药/用” + 了/过/完/啦。
     * 覆盖“吃了”“吃药了”“吃过了”“我吃过药了”“服用了”“药吃了”等常见口语说法。
     */
    private static final Pattern CONFIRM_PATTERN = Pattern.compile("(吃|服)(药|用)?(了|过|完|啦)");

    /** 否定/未服药说法：命中即不打卡，并生成家属预警 */
    private static final List<String> NEGATION_KEYWORDS = List.of(
            "没吃", "还没吃", "没有吃", "不想吃", "不愿意吃", "吃不下", "忘记吃", "忘吃", "没服药", "未服药");

    private final VoiceRecordService voiceRecordService;
    private final HuaweiCloudService huaweiCloudService;
    private final FamilyElderService familyElderService;
    private final EventStreamService eventStreamService;
    private final AuditLogService auditLogService;
    private final DoseTaskService doseTaskService;

    @Value("${voice.upload-dir:}")
    private String uploadDir;

    /**
     * 通用一句话识别：把前端「按住说话」录的音频转成文本。
     * 供不支持 Web Speech API 的浏览器（如 Firefox）降级使用，不写入用药记录。
     */
    @PostMapping("/asr")
    public Result<Map<String, Object>> asr(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return Result.fail("没有收到音频，请按住说话后重试");
        }
        if (!huaweiCloudService.isConfigured()) {
            // 降级而不是报错：前端据此提示改用浏览器识别，设备端也能看出是「未配置」而不是「识别坏了」
            Map<String, Object> data = new HashMap<>();
            data.put("text", "");
            data.put("degraded", true);
            data.put("cloudConfigured", false);
            data.put("message", "云端语音识别未配置，请使用 Chrome / Edge 的浏览器语音输入");
            return Result.ok(data);
        }
        Path savedFile = null;
        try {
            savedFile = saveAudio(file);
            String text = huaweiCloudService.speechToText(savedFile.toFile());
            Map<String, Object> data = new HashMap<>();
            data.put("text", text == null ? "" : text.trim());
            data.put("degraded", false);
            data.put("cloudConfigured", true);
            return Result.ok(data);
        } catch (Exception e) {
            log.warn("通用语音识别失败：{}", e.getMessage());
            return Result.fail("语音识别失败，请稍后重试");
        } finally {
            if (savedFile != null) {
                try {
                    Files.deleteIfExists(savedFile);
                } catch (IOException ignored) {
                    // 临时文件删除失败不影响识别结果
                }
            }
        }
    }

    /**
     * 接收老人端确认录音：保存音频 → ASR 识别 → 命中确认关键词则把语音记录标记为已确认。
     * <p>
     * 同时支持上传服药现场照片：照片 + 语音同时具备时记为双因子证据（evidence_type=both），
     * 家属端可回看照片，避免"只点按钮没吃药"。
     *
     * @param voiceRecordId 待确认的语音记录ID（定时任务生成的那条）
     * @param file          老人端录制的音频文件（wav/mp3 等）
     * @param photo         服药现场照片（可选，jpg/png/webp）
     */
    @PostMapping("/confirm")
    public Result<Map<String, Object>> confirm(@RequestParam("voiceRecordId") Long voiceRecordId,
                                               @RequestParam("file") MultipartFile file,
                                               @RequestParam(value = "photo", required = false) MultipartFile photo) {
        if (file == null || file.isEmpty()) {
            return Result.fail("请上传确认录音文件");
        }
        VoiceRecord record = voiceRecordService.getById(voiceRecordId);
        if (record == null) {
            return Result.fail("语音记录不存在: " + voiceRecordId);
        }
        // 只能确认自己（当前登录老人）的提醒，防止越权
        if (!Objects.equals(record.getElderId(), UserContext.getUserId())) {
            auditLogService.record("voice.confirm.denied", "voice_record", voiceRecordId,
                    "越权确认他人用药提醒，记录所属老人 " + record.getElderId(), record.getElderId());
            return Result.fail("这条提醒不属于当前登录老人，无法确认");
        }

        Path savedFile;
        try {
            savedFile = saveAudio(file);
            log.info("确认录音已保存，voiceRecordId={}，path={}", voiceRecordId, savedFile);
        } catch (IOException e) {
            log.error("保存确认录音失败，voiceRecordId={}", voiceRecordId, e);
            return Result.fail("保存音频失败，请稍后重试");
        }

        String asrText;
        try {
            asrText = huaweiCloudService.speechToText(savedFile.toFile());
        } catch (Exception e) {
            log.error("语音识别失败，voiceRecordId={}，audioPath={}", voiceRecordId, savedFile, e);
            return Result.fail("语音识别失败，请稍后重试");
        }
        log.info("确认录音识别完成，voiceRecordId={}，text={}", voiceRecordId, asrText);

        // 可选照片：先保存，照片缺失时退化为纯语音证据
        String photoPath = null;
        if (photo != null && !photo.isEmpty()) {
            try {
                photoPath = savePhoto(photo);
                log.info("服药照片已保存，voiceRecordId={}，path={}", voiceRecordId, photoPath);
            } catch (IOException e) {
                log.warn("保存服药照片失败，将按纯语音证据记录，voiceRecordId={}", voiceRecordId, e);
            }
        }
        return applyConfirm(record, asrText, savedFile.toString(), photoPath);
    }

    /**
     * 语音指令确认：老人端浏览器持续监听，命中「吃了 / 吃药了 / 服了」后直接提交文本，
     * 无需录音上传，复用与录音确认完全一致的判定与预警逻辑。
     */
    @PostMapping("/confirm-text")
    public Result<Map<String, Object>> confirmText(@RequestBody Map<String, Object> body) {
        Object rawId = body == null ? null : body.get("voiceRecordId");
        Object rawText = body == null ? null : body.get("text");
        if (!(rawId instanceof Number) || rawText == null || String.valueOf(rawText).isBlank()) {
            return Result.fail("缺少语音识别内容，请再说一次「我吃药了」");
        }
        Long voiceRecordId = ((Number) rawId).longValue();
        VoiceRecord record = voiceRecordService.getById(voiceRecordId);
        if (record == null) {
            return Result.fail("语音记录不存在: " + voiceRecordId);
        }
        if (!Objects.equals(record.getElderId(), UserContext.getUserId())) {
            auditLogService.record("voice.confirm.denied", "voice_record", voiceRecordId,
                    "越权语音确认他人用药提醒，记录所属老人 " + record.getElderId(), record.getElderId());
            return Result.fail("这条提醒不属于当前登录老人，无法确认");
        }
        String text = String.valueOf(rawText).trim();
        if (text.length() > 200) {
            text = text.substring(0, 200);
        }
        return applyConfirm(record, text, null, null);
    }

    /**
     * 确认用药的统一处理：否定词 → 内容审核 → 确认关键词，结果写回记录并生成家属预警。
     *
     * @param audioPath 本次录音路径，纯文本确认时为 null（保留原有音频路径）
     */
    private Result<Map<String, Object>> applyConfirm(VoiceRecord record, String asrText,
                                                     String audioPath, String photoPath) {
        Long voiceRecordId = record.getId();
        if (Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(record.getStatus())) {
            return Result.fail("这条提醒已经确认过了");
        }

        VoiceRecord update = new VoiceRecord();
        update.setId(voiceRecordId);
        update.setAsrText(asrText);
        if (audioPath != null) {
            update.setAudioPath(audioPath);
        }
        if (photoPath != null) {
            update.setPhotoPath(photoPath);
            update.setEvidenceType("both");
        } else if (record.getEvidenceType() == null || record.getEvidenceType().isBlank()) {
            // 纯文本确认不该把已有的照片证据抹成 voice
            update.setEvidenceType("voice");
        }

        // 否定词优先：如"还没吃药""不想吃药"，不能当作确认，直接生成家属预警
        String negation = matchNegation(asrText);
        if (negation != null) {
            VoiceRecord.assertCanTransit(record.getStatus(), VoiceRecord.STATUS_ALERT);
            update.setStatus(VoiceRecord.STATUS_ALERT);
            update.setModerationResult(1);
            update.setModerationLabel("negation:" + negation);
            update.setErrorMsg("老人表示尚未服药：" + negation);
            if (!updateIfPending(update)) {
                return Result.fail("这条提醒已经被处理过了");
            }
            doseTaskService.settle(update);
            notifyFamily(record, VoiceRecord.STATUS_ALERT);
            log.warn("识别到否定/未服药表达，已生成家属预警，voiceRecordId={}，text={}", voiceRecordId, asrText);
            return Result.fail("听到「" + negation + "」，已通知家属，请尽快按时服药");
        }

        // 内容安全检测（当前为本地敏感词 Mock，未开通 Moderation 服务）
        boolean safe = huaweiCloudService.checkContentSafe(asrText);

        // 命中负面词：标记"需关注"，家属端通过 /api/record/alerts 看到预警
        if (!safe) {
            VoiceRecord.assertCanTransit(record.getStatus(), VoiceRecord.STATUS_ALERT);
            update.setStatus(VoiceRecord.STATUS_ALERT);
            update.setModerationResult(2);
            update.setModerationLabel("negative_word");
            update.setErrorMsg("语音内容命中负面词，已生成家属预警");
            if (!updateIfPending(update)) {
                return Result.fail("这条提醒已经被处理过了");
            }
            doseTaskService.settle(update);
            notifyFamily(record, VoiceRecord.STATUS_ALERT);
            log.warn("语音内容需关注，已通知家属，voiceRecordId={}，text={}", voiceRecordId, asrText);
            return Result.fail("已通知家属，请注意身体");
        }

        boolean confirmed = matchConfirmKeyword(asrText);
        if (confirmed) {
            VoiceRecord.assertCanTransit(record.getStatus(), VoiceRecord.STATUS_CONFIRMED);
            update.setStatus(VoiceRecord.STATUS_CONFIRMED);
            update.setModerationResult(0);
            update.setModerationLabel("normal");
        }
        if (!updateIfPending(update)) {
            return Result.fail("这条提醒已经被处理过了");
        }
        doseTaskService.settle(update);

        if (!confirmed) {
            log.info("未匹配到确认用语，voiceRecordId={}，text={}", voiceRecordId, asrText);
            return Result.fail("没有听清确认内容，请再说一次「我已经吃过药了」");
        }

        notifyFamily(record, VoiceRecord.STATUS_CONFIRMED);
        log.info("老人已确认服药，voiceRecordId={}，text={}", voiceRecordId, asrText);
        Map<String, Object> data = new HashMap<>();
        data.put("voiceRecordId", voiceRecordId);
        data.put("asrText", asrText);
        data.put("status", VoiceRecord.STATUS_CONFIRMED);
        data.put("moderationResult", 0);
        data.put("evidenceType", update.getEvidenceType());
        return Result.ok(data);
    }

    /** 记录状态变化后实时通知绑定家属，触发看板刷新 */
    private void notifyFamily(VoiceRecord record, int status) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("type", "record-update");
        payload.put("elderId", record.getElderId());
        payload.put("recordId", record.getId());
        payload.put("status", status);
        eventStreamService.publishToUsers(familyElderService.userIdsOfElder(record.getElderId()), "record", payload);
    }

    /**
     * 保存上传的音频到本地目录，返回绝对路径。
     */
    private Path saveAudio(MultipartFile file) throws IOException {
        Path dir = uploadRoot();
        Files.createDirectories(dir);

        String ext = ".wav";
        String original = file.getOriginalFilename();
        if (original != null && original.lastIndexOf('.') >= 0) {
            String suffix = original.substring(original.lastIndexOf('.'));
            if (suffix.matches("\\.[A-Za-z0-9]{1,5}")) {
                ext = suffix.toLowerCase();
            }
        }

        Path target = dir.resolve("confirm-" + UUID.randomUUID() + ext).toAbsolutePath();
        file.transferTo(target.toFile());
        return target;
    }

    /**
     * 保存服药现场照片到 uploadDir/evidence 下，仅允许常见图片后缀。
     */
    private String savePhoto(MultipartFile photo) throws IOException {
        Path dir = uploadRoot().resolve("evidence");
        Files.createDirectories(dir);

        String ext = ".jpg";
        String original = photo.getOriginalFilename();
        if (original != null && original.lastIndexOf('.') >= 0) {
            String suffix = original.substring(original.lastIndexOf('.')).toLowerCase();
            if (List.of(".jpg", ".jpeg", ".png", ".webp").contains(suffix)) {
                ext = suffix;
            }
        }
        Path target = dir.resolve("photo-" + UUID.randomUUID() + ext).toAbsolutePath();
        photo.transferTo(target.toFile());
        return target.toString();
    }

    private Path uploadRoot() {
        return (uploadDir == null || uploadDir.isBlank())
                ? Paths.get(System.getProperty("java.io.tmpdir"), "voice")
                : Paths.get(uploadDir);
    }

    /**
     * 只在记录仍是「待确认」时落库：语音确认与漏服巡检、双端连点会同时到达，
     * 先查后改会让确认把已经判定的漏服改回去。返回 false 表示已被别的操作处理。
     */
    private boolean updateIfPending(VoiceRecord update) {
        return voiceRecordService.update(update, Wrappers.<VoiceRecord>lambdaUpdate()
                .eq(VoiceRecord::getId, update.getId())
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_PENDING));
    }

    private boolean matchConfirmKeyword(String asrText) {
        if (asrText == null || asrText.isBlank()) {
            return false;
        }
        String normalized = asrText.replaceAll("\\s+", "");
        return CONFIRM_PATTERN.matcher(normalized).find();
    }

    /**
     * 返回命中的否定词，未命中返回 null。
     */
    private String matchNegation(String asrText) {
        if (asrText == null || asrText.isBlank()) {
            return null;
        }
        String normalized = asrText.replaceAll("\\s+", "");
        return NEGATION_KEYWORDS.stream().filter(normalized::contains).findFirst().orElse(null);
    }
}
