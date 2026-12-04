package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.agent.AgentTool;
import com.example.ylysh.agent.AgentToolRegistry;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AgentAutomation;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.mapper.AgentAutomationMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 智能体自动化：把「每周一提醒我买药」「连续两天漏服就转工单」这类重复动作
 * 变成可执行的规则，由定时任务在后台代为完成。
 * <p>
 * 只允许白名单内的动作（建待办、提醒老人、通知家属），解绑、删除、转让等
 * 高风险写操作永远不能自动化，避免一次配置错误造成不可逆后果。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentAutomationService {

    private static final Set<String> ALLOWED_ACTIONS = Set.of(
            "task.create", "reminder.send", "family.notify");
    private static final Set<String> TRIGGERS = Set.of(
            AgentAutomation.TRIGGER_DAILY, AgentAutomation.TRIGGER_WEEKLY,
            AgentAutomation.TRIGGER_MISSED);

    private final AgentAutomationMapper mapper;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<AgentToolRegistry> toolRegistryProvider;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final MedicationPlanService medicationPlanService;
    private final DoseTaskService doseTaskService;

    public List<AgentAutomation> list(Long userId) {
        if (userId == null) {
            return List.of();
        }
        return mapper.selectList(Wrappers.<AgentAutomation>lambdaQuery()
                .eq(AgentAutomation::getUserId, userId)
                .orderByDesc(AgentAutomation::getCreatedAt));
    }

    public AgentAutomation create(Long userId, Long elderId, String name, String triggerType,
                                  Integer dayOfWeek, String timeOfDay, Integer conditionDays,
                                  String actionTool, Map<String, Object> actionParams) {
        if (userId == null || elderId == null) {
            throw new IllegalArgumentException("缺少创建人或老人信息");
        }
        if (!familyElderService.elderIdsOf(userId).contains(elderId)) {
            throw new IllegalArgumentException("只能为自己绑定的老人创建自动化");
        }
        String trigger = triggerType == null ? AgentAutomation.TRIGGER_DAILY : triggerType.trim();
        if (!TRIGGERS.contains(trigger)) {
            throw new IllegalArgumentException("触发方式只支持 daily / weekly / missed");
        }
        if (actionTool == null || !ALLOWED_ACTIONS.contains(actionTool)) {
            throw new IllegalArgumentException("自动化动作仅支持建待办、提醒老人或通知家属");
        }
        AgentAutomation automation = new AgentAutomation();
        automation.setUserId(userId);
        automation.setElderId(elderId);
        automation.setName(limit(name == null || name.isBlank() ? "智能体自动任务" : name, 64));
        automation.setTriggerType(trigger);
        if (AgentAutomation.TRIGGER_WEEKLY.equals(trigger)) {
            automation.setDayOfWeek(dayOfWeek == null ? 1 : Math.max(1, Math.min(7, dayOfWeek)));
        }
        automation.setTimeOfDay(normalizeTime(timeOfDay,
                AgentAutomation.TRIGGER_MISSED.equals(trigger) ? "09:00" : "08:00"));
        automation.setConditionDays(AgentAutomation.TRIGGER_MISSED.equals(trigger)
                ? Math.max(1, Math.min(14, conditionDays == null ? 2 : conditionDays)) : null);
        automation.setActionTool(actionTool);
        automation.setActionParams(writeJson(actionParams));
        automation.setEnabled(1);
        automation.setCreatedAt(LocalDateTime.now());
        mapper.insert(automation);
        return automation;
    }

    public boolean delete(Long userId, Long id) {
        AgentAutomation automation = findOwned(userId, id);
        if (automation == null) {
            return false;
        }
        mapper.deleteById(id);
        return true;
    }

    public AgentAutomation toggle(Long userId, Long id, boolean enabled) {
        AgentAutomation automation = findOwned(userId, id);
        if (automation == null) {
            return null;
        }
        automation.setEnabled(enabled ? 1 : 0);
        mapper.updateById(automation);
        return automation;
    }

    /** 定时任务调用：执行所有到点的规则 */
    public int runDue(LocalDateTime now) {
        List<AgentAutomation> automations = mapper.selectList(Wrappers.<AgentAutomation>lambdaQuery()
                .eq(AgentAutomation::getEnabled, 1));
        int executed = 0;
        for (AgentAutomation automation : automations) {
            if (!due(automation, now)) {
                continue;
            }
            if (automation.getLastRunAt() != null
                    && automation.getLastRunAt().toLocalDate().equals(now.toLocalDate())) {
                continue;
            }
            if (AgentAutomation.TRIGGER_MISSED.equals(automation.getTriggerType())
                    && !missedReached(automation)) {
                continue;
            }
            try {
                execute(automation, now);
                executed++;
            } catch (Exception e) {
                log.warn("智能体自动化执行失败，id={}，原因：{}", automation.getId(), e.getMessage());
                finish(automation, now, "执行失败：" + e.getMessage());
            }
        }
        return executed;
    }

    private void execute(AgentAutomation automation, LocalDateTime now) {
        Long userId = automation.getUserId();
        AgentTool tool = toolRegistryProvider.getObject().find(automation.getActionTool()).orElse(null);
        if (tool == null) {
            throw new IllegalStateException("自动化动作不存在");
        }
        Elder elder = elderService.getById(automation.getElderId());
        if (elder == null) {
            throw new IllegalStateException("老人档案不存在");
        }
        Map<String, Object> params = readJson(automation.getActionParams());
        params.put("elderId", automation.getElderId());
        params.put("elderName", elder.getName());
        UserContext.setUserId(userId);
        UserContext.setRole(UserContext.ROLE_FAMILY);
        try {
            Map<String, Object> result = tool.handler().apply(params);
            finish(automation, now, String.valueOf(result.get("summary")));
            auditLog(automation, "自动化执行成功：" + result.get("summary"));
        } finally {
            UserContext.clear();
        }
    }

    private void finish(AgentAutomation automation, LocalDateTime now, String result) {
        automation.setLastRunAt(now);
        automation.setLastResult(limit(result, 240));
        mapper.updateById(automation);
    }

    private void auditLog(AgentAutomation automation, String message) {
        log.info("智能体自动化 id={} elderId={} 执行：{}",
                automation.getId(), automation.getElderId(), message);
    }

    private boolean due(AgentAutomation automation, LocalDateTime now) {
        LocalTime target = parseTime(automation.getTimeOfDay());
        if (target == null) {
            return false;
        }
        long minutes = Math.abs(java.time.Duration.between(target, now.toLocalTime()).toMinutes());
        if (minutes > 5) {
            return false;
        }
        if (AgentAutomation.TRIGGER_WEEKLY.equals(automation.getTriggerType())) {
            return automation.getDayOfWeek() != null
                    && automation.getDayOfWeek() == now.getDayOfWeek().getValue();
        }
        return true;
    }

    /** 连续漏服：近 N 天的漏服剂次达到 N 次才触发，避免一次波动就打扰 */
    private boolean missedReached(AgentAutomation automation) {
        List<MedicationPlan> plans = medicationPlanService.listByElderId(automation.getElderId());
        int days = automation.getConditionDays() == null ? 2 : automation.getConditionDays();
        Map<String, Object> board = doseTaskService.board(automation.getElderId(), plans, Math.max(2, days));
        return toInt(board.get("missed")) >= days;
    }

    private AgentAutomation findOwned(Long userId, Long id) {
        if (userId == null || id == null) {
            return null;
        }
        return mapper.selectOne(Wrappers.<AgentAutomation>lambdaQuery()
                .eq(AgentAutomation::getId, id)
                .eq(AgentAutomation::getUserId, userId));
    }

    public AgentAutomation find(Long userId, Long id) {
        return findOwned(userId, id);
    }

    private String normalizeTime(String raw, String fallback) {
        LocalTime time = parseTime(raw);
        return time == null ? fallback : time.toString();
    }

    private LocalTime parseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalTime.parse(raw.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private int toInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? 0 : Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private String limit(String value, int max) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.length() > max ? text.substring(0, max) : text;
    }

    private String writeJson(Map<String, Object> params) {
        try {
            return objectMapper.writeValueAsString(params == null ? Map.of() : params);
        } catch (Exception e) {
            return "{}";
        }
    }

    private Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    /** 供工具层预览规则可读描述 */
    public String describe(AgentAutomation automation) {
        String when = switch (automation.getTriggerType()) {
            case AgentAutomation.TRIGGER_WEEKLY -> "每周" + weekdayText(automation.getDayOfWeek())
                    + " " + automation.getTimeOfDay();
            case AgentAutomation.TRIGGER_MISSED -> "连续 "
                    + automation.getConditionDays() + " 天漏服时 " + automation.getTimeOfDay();
            default -> "每天 " + automation.getTimeOfDay();
        };
        return automation.getName() + "（" + when + " → " + actionText(automation.getActionTool()) + "）";
    }

    public List<String> describeAll(Long userId) {
        List<String> lines = new ArrayList<>();
        for (AgentAutomation automation : list(userId)) {
            lines.add((Integer.valueOf(1).equals(automation.getEnabled()) ? "" : "【已停用】")
                    + describe(automation));
        }
        return lines;
    }

    private String weekdayText(Integer day) {
        if (day == null) {
            return "一";
        }
        return switch (day) {
            case 1 -> "一";
            case 2 -> "二";
            case 3 -> "三";
            case 4 -> "四";
            case 5 -> "五";
            case 6 -> "六";
            default -> "日";
        };
    }

    private String actionText(String tool) {
        return switch (tool == null ? "" : tool) {
            case "reminder.send" -> "提醒老人";
            case "family.notify" -> "通知家属";
            default -> "创建照护待办";
        };
    }

    /** 触发时间窗口用于测试 */
    public boolean isDue(AgentAutomation automation, LocalDateTime now) {
        return due(automation, now);
    }
}
