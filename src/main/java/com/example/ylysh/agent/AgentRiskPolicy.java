package com.example.ylysh.agent;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 写操作风险分级。
 * <p>
 * 智能体能代办的事情越多，一次误确认的代价就越大：解绑、移除成员、转让主联系人、
 * 删除档案这类动作一旦执行，家属往往无法自行恢复。因此把高风险动作单独标出来，
 * 在用户第一次点确认时只提示、不执行，必须再确认一次才真正落库。
 */
public final class AgentRiskPolicy {

    public enum Level {
        LOW, MEDIUM, HIGH
    }

    private static final Set<String> HIGH = Set.of(
            "family.unbind.request", "family.member.remove", "family.transferPrimary",
            "case.delete", "family.reject", "notify.route.delete", "workflow.medicationSetup",
            "community.workorder.escalate", "community.category.delete");

    private static final Set<String> MEDIUM = Set.of(
            "plan.update", "plan.create", "plan.updateRemind", "dose.mark", "dose.cancel",
            "followup.cancel", "workorder.create", "stock.refill", "alert.confirm",
            "geofence.delete", "notify.preference.update", "family.bind",
            "notify.test", "dose.materialize", "automation.create", "automation.delete",
            "automation.toggle", "elder.profile.update", "device.bind", "device.unbind",
            "device.restart", "device.calibrate",
            "community.workorder.create", "community.workorder.finish",
            "community.category.create", "community.category.update");

    private AgentRiskPolicy() {
    }

    public static Level of(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return Level.LOW;
        }
        if (HIGH.contains(toolName)) {
            return Level.HIGH;
        }
        return MEDIUM.contains(toolName) ? Level.MEDIUM : Level.LOW;
    }

    /** 批量操作按最高风险的一步定级 */
    public static Level ofBatch(List<Map<String, Object>> steps) {
        Level level = Level.LOW;
        if (steps == null) {
            return level;
        }
        for (Map<String, Object> step : steps) {
            Level stepLevel = of(step.get("tool") == null ? null : String.valueOf(step.get("tool")));
            if (stepLevel == Level.HIGH) {
                return Level.HIGH;
            }
            if (stepLevel == Level.MEDIUM) {
                level = Level.MEDIUM;
            }
        }
        return level;
    }

    public static String label(Level level) {
        return switch (level) {
            case HIGH -> "高风险";
            case MEDIUM -> "需确认";
            case LOW -> "低风险";
        };
    }
}
