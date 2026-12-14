package com.example.ylysh.agent;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 智能体可调用的工具定义。
 * <p>
 * 每个工具都只做一件事，入参统一是包含 elderId / elderName 的上下文，
 * 出参统一是 {@code summary + data}，便于前端展示调用轨迹与后续审计。
 *
 * @param name            工具名，用于前端展示与审计
 * @param title           中文名称
 * @param description     能力说明
 * @param mutating        是否写操作；写操作必须由用户二次确认后才执行
 * @param parameters      该工具自身的入参 JSON Schema（不含 elderId），为空时只接受默认参数
 * @param handler         执行逻辑
 * @param cacheTtlSeconds 只读结果的缓存秒数：{@code -1} 表示沿用全局配置，
 *                        {@code 0} 表示不缓存。设备电量十几秒就会变、档案几分钟不会变，
 *                        一刀切的 TTL 要么让电量显示过期，要么让档案被反复查库
 */
public record AgentTool(String name,
                        String title,
                        String description,
                        boolean mutating,
                        Map<String, Object> parameters,
                        Function<Map<String, Object>, Map<String, Object>> handler,
                        int cacheTtlSeconds) {

    /**
     * 需要用户二次确认的写操作。
     * <p>
     * 单独立成常量，是因为有三处要判断「这算不算写操作」：工具注册（是否要求确认）、
     * 多轮承接（写操作不能被「再来一次」自动复用）、轨迹评分（写操作不参与「该查没查」）。
     * 三处各写一份清单，新加写工具时必有一处漏掉。
     */
    public static final Set<String> MUTATING_TOOLS = Set.of(
            "workorder.create", "plan.updateRemind", "family.notify",
            "task.create", "task.complete", "vital.record", "plan.create",
            "plan.update", "dose.mark", "dose.cancel", "reminder.send", "followup.create",
            "stock.refill", "sos.ack", "notify.ack",
            "case.delete", "caregiver.submit", "geofence.save", "geofence.delete",
            "notify.preference.update", "family.approve", "family.reject",
            "family.member.remove", "family.transferPrimary", "care.visitPrep",
            "followup.reschedule", "followup.complete", "followup.cancel", "followup.restore",
            "case.createTask",
            "family.bind", "family.unbind.request", "family.unbind.cancel",
            "family.member.update", "care.note.add", "family.message.leave",
            "notify.test", "notify.route.save", "notify.route.delete", "dose.materialize",
            "automation.create", "automation.delete", "automation.toggle",
            "alert.confirm", "alert.dismiss",
            "elder.profile.update", "device.bind", "device.unbind",
            "device.restart", "device.calibrate", "workflow.medicationSetup",
            "community.workorder.create", "community.workorder.accept", "community.workorder.finish",
            "community.workorder.escalate", "community.category.create", "community.category.update",
            "community.category.delete");
    /**
     * 不需要额外参数的工具（大多数查询工具属于这一类）。
     */
    public AgentTool(String name, String title, String description, boolean mutating,
                     Function<Map<String, Object>, Map<String, Object>> handler) {
        this(name, title, description, mutating, Map.of(), handler, -1);
    }

    /**
     * 带显式参数的只读工具，缓存时效沿用全局配置。
     */
    public AgentTool(String name, String title, String description, boolean mutating,
                     Map<String, Object> parameters,
                     Function<Map<String, Object>, Map<String, Object>> handler) {
        this(name, title, description, mutating, parameters, handler, -1);
    }

    /** 指定缓存时效；只对只读工具有意义，写操作永远不缓存 */
    public AgentTool withCacheTtl(int seconds) {
        return new AgentTool(name, title, description, mutating, parameters, handler, seconds);
    }
}
