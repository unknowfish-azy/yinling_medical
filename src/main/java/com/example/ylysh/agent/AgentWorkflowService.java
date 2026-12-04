package com.example.ylysh.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.ElderReminder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.mapper.DoseTaskMapper;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.ElderReminderService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 有依赖的多步编排。
 * <p>
 * 只开放白名单模板，模板内的步骤由后端固定，不接受模型自由串联工具：
 * {@code medicationSetup} = 建用药计划 → 按新计划生成应服剂次 → 发一次提醒。
 * 任一步失败就停止，按反向顺序补偿已经完成的写操作，
 * 并把「哪一步成功、哪一步失败、补偿了什么」作为回执返回，避免一半生效。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentWorkflowService {

    public static final String TEMPLATE_MEDICATION_SETUP = "medicationSetup";


    private final MedicationPlanService medicationPlanService;
    private final DoseTaskService doseTaskService;
    private final DoseTaskMapper doseTaskMapper;
    private final ElderReminderService reminderService;
    private final EventStreamService eventStreamService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;

    /**
     * 执行用药计划编排。
     *
     * @param elderId 当前老人
     * @param args    drug / dosage / time 或 times / days
     */
    public Map<String, Object> medicationSetup(Long elderId, Map<String, Object> args) {
        String drug = text(args.get("drug"));
        if (drug.isBlank()) {
            throw new IllegalArgumentException("请提供药品名称");
        }
        String dosage = text(args.get("dosage"));
        if (dosage.isBlank()) {
            dosage = "1片";
        }
        int days = clampNumber(args.get("days"), 1, 30, 7);
        List<LocalTime> times = parseTimes(args);

        List<Map<String, Object>> steps = new ArrayList<>();
        List<Long> planIds = new ArrayList<>();
        List<String> compensation = new ArrayList<>();
        int generated = 0;
        Long reminderId = null;

        try {
            long start = System.currentTimeMillis();
            List<String> created = createPlans(elderId, drug, dosage, times, planIds);
            steps.add(step("plan.create", "新增用药计划", "success",
                    created.isEmpty() ? "该药在这些时间已有计划，跳过重复创建"
                            : "已新增 " + created.size() + " 条计划：" + String.join("、", created),
                    System.currentTimeMillis() - start,
                    Map.of("planIds", planIds, "remindTimes", created)));

            start = System.currentTimeMillis();
            generated = materialize(elderId, planIds, days);
            steps.add(step("dose.materialize", "生成应服剂次", "success",
                    planIds.isEmpty() ? "该药在这些时间已有计划，未重复生成剂次"
                            : "已补齐未来 " + days + " 天应服剂次 " + generated + " 条",
                    System.currentTimeMillis() - start,
                    Map.of("days", days, "generated", generated)));

            start = System.currentTimeMillis();
            reminderId = sendReminder(elderId, drug, dosage, times, planIds);
            steps.add(step("reminder.send", "发送服药提醒", "success",
                    "已向老人端发送一次服药提醒", System.currentTimeMillis() - start,
                    Map.of("reminderId", reminderId)));

            auditLogService.record("agent.workflow.medicationSetup", "elder", elderId,
                    "多步编排完成：" + drug + " " + dosage + "，时间 "
                            + String.join("、", formatTimes(times)) + "，生成剂次 " + generated, elderId);
            return result("success", drug, dosage, days, times, planIds, generated, reminderId,
                    steps, compensation, planIds.isEmpty()
                            ? "该药在这些时间已有计划，未重复创建；本次已发送一次提醒。"
                            : "已建立用药计划、补齐应服剂次并发出提醒。");
        } catch (Exception e) {
            String failedTool = steps.size() == 0 ? "plan.create"
                    : steps.size() == 1 ? "dose.materialize" : "reminder.send";
            steps.add(step(failedTool, "执行失败", "failed",
                    e.getMessage() == null ? "未知错误" : e.getMessage(), 0, Map.of()));
            // 反向补偿：提醒 → 剂次 → 计划，保证不会留下半套数据
            if (reminderId != null) {
                try {
                    reminderService.removeById(reminderId);
                    compensation.add("删除提醒 " + reminderId);
                } catch (Exception ex) {
                    log.warn("补偿删除提醒失败 {}：{}", reminderId, ex.getMessage());
                }
            }
            if (!planIds.isEmpty()) {
                try {
                    int doses = doseTaskMapper.delete(Wrappers.<DoseTask>lambdaQuery()
                            .in(DoseTask::getPlanId, planIds)
                            .eq(DoseTask::getStatus, DoseTask.STATUS_PENDING)
                            .ge(DoseTask::getDueDate, LocalDate.now()));
                    if (doses > 0) {
                        compensation.add("清理未结算剂次 " + doses + " 条");
                    }
                } catch (Exception ex) {
                    log.warn("补偿清理剂次失败：{}", ex.getMessage());
                }
                try {
                    medicationPlanService.removeByIds(planIds);
                    compensation.add("删除新建计划 " + planIds);
                } catch (Exception ex) {
                    log.warn("补偿删除计划失败：{}", ex.getMessage());
                }
            }
            auditLogService.record("agent.workflow.medicationSetup.failed", "elder", elderId,
                    "多步编排失败于 " + failedTool + "：" + e.getMessage()
                            + "；补偿：" + String.join("；", compensation), elderId);
            return result("failed", drug, dosage, days, times, planIds, generated, reminderId,
                    steps, compensation, "编排在「" + failedTool + "」失败，已回滚已完成的步骤。");
        }
    }

    /** 创建计划；已存在的同药同时间跳过，返回实际创建的时间点 */
    private List<String> createPlans(Long elderId, String drug, String dosage,
                                     List<LocalTime> times, List<Long> planIds) {
        List<String> created = new ArrayList<>();
        for (LocalTime time : times) {
            MedicationPlan plan = new MedicationPlan();
            plan.setElderId(elderId);
            plan.setMedicineName(drug);
            plan.setDosage(dosage);
            plan.setRemindTime(time);
            plan.setStatus(MedicationPlan.STATUS_ENABLED);
            plan.setUnitsPerDose(1);
            plan.setRemark("智能体多步编排新增");
            MedicationPlanService.CreateResult createResult = medicationPlanService.createIfAbsent(plan);
            if (!createResult.created()) {
                continue;
            }
            planIds.add(createResult.plan().getId());
            created.add(time.toString());
        }
        return created;
    }

    /**
     * 只按本次新建的计划补齐剂次。
     * 不碰老人已有的其他计划：这样失败补偿能精确删除本次写入的剂次，
     * 不会把无关计划的历史剂次一并清掉。
     */
    private int materialize(Long elderId, List<Long> planIds, int days) {
        if (planIds.isEmpty()) {
            return 0;
        }
        List<MedicationPlan> plans = medicationPlanService.listByIds(planIds);
        return doseTaskService.materializeForElder(elderId, plans, days);
    }

    /** 发一次提醒，并同步给同一老人的其他家属 */
    private Long sendReminder(Long elderId, String drug, String dosage,
                              List<LocalTime> times, List<Long> planIds) {
        ElderReminder reminder = new ElderReminder();
        reminder.setElderId(elderId);
        reminder.setFamilyUserId(UserContext.getUserId());
        reminder.setPlanId(planIds.isEmpty() ? null : planIds.get(0));
        reminder.setMedicineName(drug);
        reminder.setDosage(dosage);
        reminder.setContent("该吃药了：" + drug + " " + dosage + "，每天 "
                + String.join("、", formatTimes(times)));
        reminder.setStatus(ElderReminder.STATUS_PENDING);
        reminder.setCreatedAt(LocalDateTime.now());
        reminderService.save(reminder);
        try {
            eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "reminder",
                    Map.of("action", "created", "reminderId", reminder.getId(),
                            "medicineName", drug, "content", reminder.getContent()));
        } catch (Exception e) {
            // 推送失败不回滚已经落库的提醒，下一次轮询仍能看到
            log.warn("多步编排提醒推送失败 {}：{}", reminder.getId(), e.getMessage());
        }
        return reminder.getId();
    }

    private Map<String, Object> result(String status, String drug, String dosage, int days,
                                       List<LocalTime> times, List<Long> planIds, int generated,
                                       Long reminderId, List<Map<String, Object>> steps,
                                       List<String> compensation, String message) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("template", TEMPLATE_MEDICATION_SETUP);
        data.put("status", status);
        data.put("drug", drug);
        data.put("dosage", dosage);
        data.put("days", days);
        data.put("remindTimes", formatTimes(times));
        data.put("planIds", planIds);
        data.put("generatedDoses", generated);
        data.put("reminderId", reminderId);
        data.put("steps", steps);
        data.put("compensated", compensation);
        data.put("message", message);
        return data;
    }

    private Map<String, Object> step(String tool, String title, String status, String summary,
                                     long durationMs, Map<String, Object> output) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("tool", tool);
        step.put("title", title);
        step.put("status", status);
        step.put("summary", summary);
        step.put("durationMs", durationMs);
        step.put("output", output);
        return step;
    }

    /**
     * 解析提醒时间：优先 time（HH:mm，可多个），其次 times（数字表示每日次数）。
     * 没有时间时给一个默认早 8 点，避免生成空计划。
     */
    private List<LocalTime> parseTimes(Map<String, Object> args) {
        String raw = text(args.get("time"));
        if (raw.isBlank()) {
            raw = text(args.get("times"));
        }
        LinkedHashSet<LocalTime> times = new LinkedHashSet<>();
        if (!raw.isBlank()) {
            for (String part : raw.split("[,，、;；\\s]+")) {
                LocalTime time = parseClock(part);
                if (time != null) {
                    times.add(time);
                }
            }
        }
        if (times.isEmpty()) {
            int count = clampNumber(args.get("times"), 1, 6, 1);
            List<LocalTime> defaults = switch (count) {
                case 2 -> List.of(LocalTime.of(8, 0), LocalTime.of(20, 0));
                case 3 -> List.of(LocalTime.of(8, 0), LocalTime.of(12, 0), LocalTime.of(18, 0));
                default -> {
                    List<LocalTime> generated = new ArrayList<>();
                    LocalTime start = LocalTime.of(8, 0);
                    for (int i = 0; i < count; i++) {
                        generated.add(start.plusHours(4L * i));
                    }
                    yield generated;
                }
            };
            times.addAll(defaults);
        }
        return new ArrayList<>(times);
    }

    private LocalTime parseClock(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("^(\\d{1,2})(?:[:：点时](\\d{1,2})?)?分?$").matcher(raw.trim());
        if (!matcher.find()) {
            return null;
        }
        int hour = Integer.parseInt(matcher.group(1));
        int minute = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
        if (hour > 23 || minute > 59) {
            return null;
        }
        return LocalTime.of(hour, minute);
    }

    private List<String> formatTimes(List<LocalTime> times) {
        return times.stream().map(time -> String.format("%02d:%02d", time.getHour(), time.getMinute())).toList();
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private int clampNumber(Object value, int min, int max, int fallback) {
        Integer parsed = null;
        if (value instanceof Number number) {
            parsed = number.intValue();
        } else if (value != null && !String.valueOf(value).isBlank()) {
            try {
                parsed = Integer.parseInt(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                parsed = null;
            }
        }
        if (parsed == null) {
            return fallback;
        }
        return Math.max(min, Math.min(max, parsed));
    }
}
