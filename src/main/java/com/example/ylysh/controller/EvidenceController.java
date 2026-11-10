package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.EvidenceVerificationService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 服药照片核验接口：识别照片中的药名并与用药计划比对，结果落到 voice_report。
 * <p>
 * 仅允许当前登录老人核验自己的提醒，防止越权读取他人用药计划。
 */
@Slf4j
@RestController
@RequestMapping("/api/evidence")
@RequiredArgsConstructor
public class EvidenceController {

    private final EvidenceVerificationService evidenceVerificationService;
    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final AuditLogService auditLogService;

    /**
     * @param voiceRecordId 当前老人的待确认提醒
     * @param photo         服药现场照片（jpg/png/webp）
     */
    @PostMapping("/verify")
    public Result<Map<String, Object>> verify(@RequestParam("voiceRecordId") Long voiceRecordId,
                                              @RequestParam("photo") MultipartFile photo) {
        if (photo == null || photo.isEmpty()) {
            return Result.fail("请上传服药照片");
        }
        VoiceRecord record = voiceRecordService.getById(voiceRecordId);
        if (record == null) {
            return Result.fail("用药记录不存在: " + voiceRecordId);
        }
        if (!Objects.equals(record.getElderId(), UserContext.getUserId())) {
            auditLogService.record("evidence.verify.denied", "voice_record", voiceRecordId,
                    "越权核验他人服药照片，记录所属老人 " + record.getElderId(), record.getElderId());
            return Result.fail("这条提醒不属于当前登录老人，无法核验");
        }

        String expectedMedicine = null;
        String expectedDosage = null;
        if (record.getPlanId() != null) {
            MedicationPlan plan = medicationPlanService.getById(record.getPlanId());
            if (plan != null) {
                expectedMedicine = plan.getMedicineName();
                expectedDosage = plan.getDosage();
            }
        }

        byte[] bytes;
        try {
            bytes = photo.getBytes();
        } catch (IOException e) {
            return Result.fail("读取照片失败，请重试");
        }

        Map<String, Object> result = evidenceVerificationService.verify(bytes, expectedMedicine, expectedDosage);
        result.put("voiceRecordId", voiceRecordId);
        result.put("planId", record.getPlanId());
        persist(record.getId(), result);

        String status = String.valueOf(result.get("status"));
        if ("mismatch".equals(status) || "uncertain".equals(status)) {
            auditLogService.record("evidence.verify." + status, "voice_record", voiceRecordId,
                    String.valueOf(result.get("detail")), record.getElderId());
        }
        return Result.ok(result);
    }

    /**
     * 核验结果落库，供家属端在用药记录中复核；字段未升级时只记录日志，不影响返回。
     */
    private void persist(Long recordId, Map<String, Object> result) {
        try {
            VoiceRecord update = new VoiceRecord();
            update.setId(recordId);
            update.setPhotoVerifyStatus(String.valueOf(result.get("status")));
            update.setPhotoVerifyConfidence(((Number) result.getOrDefault("confidence", 0)).intValue());
            update.setPhotoVerifyDetail(truncate(String.valueOf(result.get("detail")), 480));
            update.setPhotoVerifyTime(LocalDateTime.now());
            voiceRecordService.updateById(update);
        } catch (Exception e) {
            log.warn("照片核验结果落库失败（请确认已执行 sql/upgrade_evidence_verify.sql）：{}", e.getMessage());
            result.put("persisted", false);
            return;
        }
        result.put("persisted", true);
    }

    private String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max);
    }
}
