package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 家属端用药/健康记录接口。
 */
@RestController
@RequestMapping("/api/record")
@RequiredArgsConstructor
public class RecordController {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;
    private final AuthorizationService authorizationService;

    /**
     * 老人端：查询当前登录老人最近一条"待确认"的语音记录，用于老人端发起语音确认。
     * 老人身份取自登录令牌，无需传 elderId。没有待确认记录时 data 为 null。
     */
    @GetMapping("/pending")
    public Result<Map<String, Object>> pending() {
        Long elderId = UserContext.getUserId();
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_PENDING)
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT 1"));
        if (records.isEmpty()) {
            return Result.ok(null);
        }

        VoiceRecord record = records.get(0);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", record.getId());
        data.put("elderId", record.getElderId());
        data.put("planId", record.getPlanId());
        data.put("time", record.getCreatedAt() == null ? null : record.getCreatedAt().format(TIME_FORMATTER));
        data.put("status", record.getStatus());

        if (record.getPlanId() != null) {
            MedicationPlan plan = medicationPlanService.getById(record.getPlanId());
            if (plan != null) {
                data.put("medicineName", plan.getMedicineName());
                data.put("dosage", plan.getDosage());
                data.put("remindTime", plan.getRemindTime() == null ? null : plan.getRemindTime().toString());
            }
        }
        return Result.ok(data);
    }

    /**
     * 家属端预警列表：仅返回当前家属绑定老人的"需关注"记录，按时间倒序分页。
     * 返回 records / total / elderCount，供前端分页与统计卡片使用。
     */
    @GetMapping("/alerts")
    public Result<Map<String, Object>> alerts(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(50, Math.max(1, size));
        List<Long> elderIds = authorizedElderIds();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("page", safePage);
        data.put("size", safeSize);
        if (elderIds.isEmpty()) {
            data.put("records", List.of());
            data.put("total", 0);
            data.put("elderCount", 0);
            return Result.ok(data);
        }

        LambdaQueryWrapper<VoiceRecord> scope = Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .in(VoiceRecord::getStatus, VoiceRecord.STATUS_ALERT, VoiceRecord.STATUS_SEVERE);
        long total = voiceRecordService.count(scope);
        // 涉及老人数：按 elder_id 去重统计，避免只统计当前页
        long elderCount = voiceRecordService.listMaps(Wrappers.<VoiceRecord>query()
                .select("DISTINCT elder_id")
                .in("elder_id", elderIds)
                .in("status", VoiceRecord.STATUS_ALERT, VoiceRecord.STATUS_SEVERE)).size();

        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .in(VoiceRecord::getStatus, VoiceRecord.STATUS_ALERT, VoiceRecord.STATUS_SEVERE)
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT " + safeSize + " OFFSET " + (long) (safePage - 1) * safeSize));

        Map<Long, String> elderNames = elderService.listByIds(elderIds).stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));

        List<Map<String, Object>> items = records.stream().map(r -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", r.getId());
            item.put("elderId", r.getElderId());
            item.put("elderName", elderNames.getOrDefault(r.getElderId(), "老人" + r.getElderId()));
            item.put("time", r.getCreatedAt() == null ? null : r.getCreatedAt().format(TIME_FORMATTER));
            item.put("asrText", r.getAsrText());
            item.put("status", r.getStatus());
            item.put("statusDesc", r.getStatus() != null && r.getStatus() == VoiceRecord.STATUS_SEVERE
                    ? "严重漏服" : "需关注");
            return item;
        }).collect(Collectors.toList());

        data.put("records", items);
        data.put("total", total);
        data.put("elderCount", elderCount);
        return Result.ok(data);
    }

    /**
     * 家属端用药记录列表：当前家属绑定老人的语音记录，按生成时间倒序分页。
     * 支持按状态与识别内容关键字筛选，返回 records / total 供前端分页。
     */
    @GetMapping("/list")
    public Result<Map<String, Object>> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long elderId) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(50, Math.max(1, size));
        boolean hasKeyword = keyword != null && !keyword.isBlank();

        List<Long> elderIds = authorizedElderIds();
        // 大屏排行下钻时按单个老人筛选，必须校验该老人属于当前家属
        List<Long> scopeIds = elderId == null
                ? elderIds
                : elderIds.stream().filter(elderId::equals).collect(Collectors.toList());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("page", safePage);
        data.put("size", safeSize);
        if (scopeIds.isEmpty()) {
            data.put("records", List.of());
            data.put("total", 0);
            data.put("stats", Map.of("severe", 0, "suspected", 0));
            return Result.ok(data);
        }

        LambdaQueryWrapper<VoiceRecord> query = Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, scopeIds)
                .eq(status != null, VoiceRecord::getStatus, status)
                .like(hasKeyword, VoiceRecord::getAsrText, hasKeyword ? keyword.trim() : "")
                .orderByDesc(VoiceRecord::getCreatedAt);

        long total = voiceRecordService.count(query);
        List<VoiceRecord> records = voiceRecordService.list(
                query.last("LIMIT " + safeSize + " OFFSET " + (long) (safePage - 1) * safeSize));

        List<Elder> elders = elderService.listByIds(elderIds);
        Map<Long, String> elderNames = elders.stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        Map<Long, String> elderPhones = elders.stream()
                .collect(Collectors.toMap(Elder::getId, elder -> elder.getPhone() == null ? "" : elder.getPhone(),
                        (a, b) -> a));

        List<Long> planIds = records.stream()
                .map(VoiceRecord::getPlanId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        Map<Long, String> medicineNames = planIds.isEmpty()
                ? Map.of()
                : medicationPlanService.listByIds(planIds).stream()
                        .collect(Collectors.toMap(MedicationPlan::getId, MedicationPlan::getMedicineName));

        List<Map<String, Object>> list = records.stream().map(record -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", record.getId());
            item.put("elderId", record.getElderId());
            item.put("elderName", elderNames.getOrDefault(record.getElderId(), "老人" + record.getElderId()));
            item.put("elderPhone", elderPhones.getOrDefault(record.getElderId(), ""));
            item.put("planId", record.getPlanId());
            item.put("medicineName", record.getPlanId() == null ? null : medicineNames.get(record.getPlanId()));
            item.put("time", record.getCreatedAt() == null ? null : record.getCreatedAt().format(TIME_FORMATTER));
            item.put("asrText", record.getAsrText());
            item.put("status", record.getStatus());
            item.put("evidenceType", record.getEvidenceType());
            item.put("hasPhoto", record.getPhotoPath() != null && !record.getPhotoPath().isBlank());
            item.put("photoVerifyStatus", record.getPhotoVerifyStatus());
            item.put("photoVerifyConfidence", record.getPhotoVerifyConfidence());
            item.put("photoVerifyDetail", record.getPhotoVerifyDetail());
            return item;
        }).collect(Collectors.toList());

        // 顶部风险提示使用全量统计，不受分页与筛选影响
        long severe = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, scopeIds)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_SEVERE));
        long suspected = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, scopeIds)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_SUSPECTED));

        data.put("records", list);
        data.put("total", total);
        data.put("stats", Map.of("severe", severe, "suspected", suspected));
        return Result.ok(data);
    }

    /**
     * 家属端查看服药现场照片（证据链）。
     * 仅允许查看当前账号绑定老人的记录，照片以二进制流返回。
     */
    @GetMapping("/{id}/photo")
    public ResponseEntity<Resource> photo(@PathVariable Long id) {
        VoiceRecord record = voiceRecordService.getById(id);
        if (record == null || record.getPhotoPath() == null || record.getPhotoPath().isBlank()) {
            return ResponseEntity.notFound().build();
        }
        if (!authorizationService.canAccessAndAudit(UserContext.getUserId(), UserContext.getRole(),
                record.getElderId(), CaregiverAuthorization.DOMAIN_PHOTO,
                CaregiverAuthorization.ACTION_READ, "voice_record", String.valueOf(id))) {
            auditLogService.record("record.photo.denied", "voice_record", id,
                    "越权访问服药照片，记录所属老人 " + record.getElderId(), record.getElderId());
            return ResponseEntity.status(403).build();
        }
        Path path = Paths.get(record.getPhotoPath());
        if (!Files.isRegularFile(path)) {
            return ResponseEntity.notFound().build();
        }
        auditLogService.record("record.photo.view", "voice_record", id,
                "查看服药照片，老人ID " + record.getElderId() + "，证据类型 " + record.getEvidenceType(),
                record.getElderId());
        String lower = record.getPhotoPath().toLowerCase();
        MediaType type = lower.endsWith(".png") ? MediaType.IMAGE_PNG
                : lower.endsWith(".webp") ? MediaType.parseMediaType("image/webp")
                : MediaType.IMAGE_JPEG;
        return ResponseEntity.ok().contentType(type).body(new FileSystemResource(path));
    }

    /**
     * 当前账号在 RECORD 数据域内被授权的老人。
     * <p>
     * 优化点 OPT-04：原实现逐位老人调用 canAccess（家属分支每人 2 次 DB），
     * 改为 {@link AuthorizationService#filterAllowedElders} 一次取齐绑定与授权后在内存判定，
     * 候选集仍为当前账号的绑定老人，判定语义完全一致。
     */
    private List<Long> authorizedElderIds() {
        return authorizationService.filterAllowedElders(
                UserContext.getUserId(), UserContext.getRole(),
                familyElderService.elderIdsOf(UserContext.getUserId()),
                CaregiverAuthorization.DOMAIN_RECORD, CaregiverAuthorization.ACTION_READ);
    }
}
