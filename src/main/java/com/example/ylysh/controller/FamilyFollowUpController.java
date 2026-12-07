package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.FamilyFollowUpCreateRequest;
import com.example.ylysh.dto.request.FamilyFollowUpUpdateRequest;
import com.example.ylysh.entity.ElderFollowUp;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderFollowUpService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 复诊与随访日程。
 * <p>
 * 建单时把当时的在服用药写成快照，复诊完成后家属能对照「去之前吃什么、现在吃什么」，
 * 避免调整用药后没人记得原方案。
 */
@RestController
@RequestMapping("/api/family/follow-ups")
@RequiredArgsConstructor
public class FamilyFollowUpController {

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ElderFollowUpService followUpService;
    private final MedicationPlanService medicationPlanService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;

    /** 新建复诊日程 */
    @PostMapping
    public Result<Map<String, Object>> create(@Valid @RequestBody FamilyFollowUpCreateRequest body) {
        Long elderId = body.elderId();
        if (elderId == null) {
            return Result.fail("请选择老人");
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("未绑定该老人，无法创建复诊日程");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), elderId)) {
            return Result.fail("只读成员不能创建复诊日程");
        }
        LocalDate visitDate = parseDate(text(body.visitDate()));
        if (visitDate == null) {
            return Result.fail("请选择复诊日期");
        }

        ElderFollowUp followUp = new ElderFollowUp();
        followUp.setElderId(elderId);
        applyFields(followUp, body.hospital(), body.department(), body.doctor(), body.visitTime(),
                body.purpose(), body.checkItems(), body.preparations(), body.postNote());
        followUp.setVisitDate(visitDate);
        followUp.setMedicationSnapshot(snapshotOf(elderId));
        followUp.setStatus(ElderFollowUp.STATUS_PLANNED);
        followUp.setCreatedBy(UserContext.getUserId());
        followUp.setCreatedAt(LocalDateTime.now());
        followUp.setUpdatedAt(LocalDateTime.now());
        followUpService.save(followUp);

        auditLogService.record("family.followup.create", "elder_follow_up", followUp.getId(),
                "新建复诊日程：" + visitDate, elderId);
        return Result.ok(toView(followUp));
    }

    /** 列表：待复诊按日期升序在前，已完成按日期倒序在后 */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam Long elderId) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能查看已绑定老人的复诊日程");
        }
        List<ElderFollowUp> list = followUpService.list(Wrappers.<ElderFollowUp>lambdaQuery()
                .eq(ElderFollowUp::getElderId, elderId)
                .orderByDesc(ElderFollowUp::getVisitDate)
                .last("LIMIT 100"));

        List<ElderFollowUp> sorted = new ArrayList<>(list);
        sorted.sort((left, right) -> {
            boolean leftPlanned = ElderFollowUp.STATUS_PLANNED.equals(left.getStatus());
            boolean rightPlanned = ElderFollowUp.STATUS_PLANNED.equals(right.getStatus());
            if (leftPlanned != rightPlanned) {
                return leftPlanned ? -1 : 1;
            }
            if (leftPlanned) {
                return left.getVisitDate().compareTo(right.getVisitDate());
            }
            return right.getVisitDate().compareTo(left.getVisitDate());
        });
        return Result.ok(sorted.stream().map(this::toView).collect(Collectors.toList()));
    }

    /** 更新：改期、标记完成、填写复诊结论与用药调整 */
    @PutMapping("/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id,
                                              @Valid @RequestBody FamilyFollowUpUpdateRequest body) {
        ElderFollowUp followUp = followUpService.getById(id);
        if (followUp == null) {
            return Result.fail("复诊日程不存在或已删除");
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(followUp.getElderId())) {
            return Result.fail("只能修改已绑定老人的复诊日程");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), followUp.getElderId())) {
            return Result.fail("只读成员不能修改复诊日程");
        }

        if (body.visitDate() != null) {
            LocalDate visitDate = parseDate(text(body.visitDate()));
            if (visitDate == null) {
                return Result.fail("复诊日期格式不正确");
            }
            followUp.setVisitDate(visitDate);
        }
        applyFields(followUp, body.hospital(), body.department(), body.doctor(), body.visitTime(),
                body.purpose(), body.checkItems(), body.preparations(), body.postNote());
        if (body.status() != null) {
            String status = text(body.status());
            if (!List.of(ElderFollowUp.STATUS_PLANNED, ElderFollowUp.STATUS_DONE,
                    ElderFollowUp.STATUS_CANCELLED).contains(status)) {
                return Result.fail("复诊状态不正确");
            }
            followUp.setStatus(status);
        }
        followUp.setUpdatedAt(LocalDateTime.now());
        followUpService.updateById(followUp);

        auditLogService.record("family.followup.update", "elder_follow_up", id,
                "更新复诊日程：" + followUp.getVisitDate() + " / " + followUp.getStatus(),
                followUp.getElderId());
        return Result.ok(toView(followUp));
    }

    /** 删除 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        ElderFollowUp followUp = followUpService.getById(id);
        if (followUp == null) {
            return Result.ok();
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(followUp.getElderId())) {
            return Result.fail("只能删除已绑定老人的复诊日程");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), followUp.getElderId())) {
            return Result.fail("只读成员不能删除复诊日程");
        }
        followUpService.removeById(id);
        auditLogService.record("family.followup.delete", "elder_follow_up", id,
                "删除复诊日程：" + followUp.getVisitDate(), followUp.getElderId());
        return Result.ok();
    }

    private void applyFields(ElderFollowUp followUp, String hospital, String department, String doctor,
                             String visitTime, String purpose, String checkItems, String preparations,
                             String postNote) {
        if (hospital != null) {
            followUp.setHospital(limit(text(hospital), 120));
        }
        if (department != null) {
            followUp.setDepartment(limit(text(department), 64));
        }
        if (doctor != null) {
            followUp.setDoctor(limit(text(doctor), 64));
        }
        if (visitTime != null) {
            followUp.setVisitTime(limit(text(visitTime), 10));
        }
        if (purpose != null) {
            followUp.setPurpose(limit(text(purpose), 200));
        }
        if (checkItems != null) {
            followUp.setCheckItems(limit(text(checkItems), 500));
        }
        if (preparations != null) {
            followUp.setPreparations(limit(text(preparations), 500));
        }
        if (postNote != null) {
            followUp.setPostNote(limit(text(postNote), 1000));
        }
    }

    /** 在服用药快照：药名 + 剂量 + 提醒时间，一行一条 */
    private String snapshotOf(Long elderId) {
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> Integer.valueOf(1).equals(plan.getStatus()))
                .sorted(Comparator.comparing(MedicationPlan::getRemindTime,
                        Comparator.nullsLast(Comparator.<java.time.LocalTime>naturalOrder())))
                .toList();
        if (plans.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (MedicationPlan plan : plans) {
            String time = plan.getRemindTime() == null ? ""
                    : plan.getRemindTime().format(DateTimeFormatter.ofPattern("HH:mm"));
            String line = plan.getMedicineName()
                    + (plan.getDosage() == null ? "" : " " + plan.getDosage())
                    + (time.isEmpty() ? "" : "（" + time + "）");
            if (builder.length() + line.length() + 1 > 1000) {
                break;
            }
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(line);
        }
        return builder.length() == 0 ? null : builder.toString();
    }

    private Map<String, Object> toView(ElderFollowUp followUp) {
        long daysLeft = ChronoUnit.DAYS.between(LocalDate.now(), followUp.getVisitDate());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", followUp.getId());
        item.put("elderId", followUp.getElderId());
        item.put("hospital", followUp.getHospital());
        item.put("department", followUp.getDepartment());
        item.put("doctor", followUp.getDoctor());
        item.put("visitDate", followUp.getVisitDate() == null ? null : followUp.getVisitDate().toString());
        item.put("visitTime", followUp.getVisitTime());
        item.put("purpose", followUp.getPurpose());
        item.put("checkItems", followUp.getCheckItems());
        item.put("preparations", followUp.getPreparations());
        item.put("medicationSnapshot", followUp.getMedicationSnapshot());
        item.put("snapshotList", splitLines(followUp.getMedicationSnapshot()));
        item.put("status", followUp.getStatus());
        item.put("statusText", statusText(followUp.getStatus()));
        item.put("postNote", followUp.getPostNote());
        item.put("daysLeft", daysLeft);
        item.put("countdownText", countdownText(daysLeft, followUp.getStatus()));
        item.put("createdAt", followUp.getCreatedAt() == null ? null
                : followUp.getCreatedAt().format(TIME_FORMATTER));
        return item;
    }

    private List<String> splitLines(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.split("\\n"));
    }

    private String countdownText(long daysLeft, String status) {
        if (!ElderFollowUp.STATUS_PLANNED.equals(status)) {
            return statusText(status);
        }
        if (daysLeft < 0) {
            return "已过复诊日期 " + Math.abs(daysLeft) + " 天";
        }
        if (daysLeft == 0) {
            return "今天复诊";
        }
        if (daysLeft == 1) {
            return "明天复诊";
        }
        return "还有 " + daysLeft + " 天";
    }

    private String statusText(String status) {
        if (ElderFollowUp.STATUS_DONE.equals(status)) {
            return "已完成";
        }
        if (ElderFollowUp.STATUS_CANCELLED.equals(status)) {
            return "已取消";
        }
        return "待复诊";
    }

    private String limit(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    private LocalDate parseDate(String value) {
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

}
