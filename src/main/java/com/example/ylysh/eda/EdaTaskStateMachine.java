package com.example.ylysh.eda;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 任务状态机（纯函数，无框架依赖，便于单测）。
 * <p>
 * 收敛规则：<b>任何状态变化都必须先问这里</b>，业务层不自己拼 SQL 改状态。
 * 允许的边见 {@link #TRANSITIONS}；未列出的边一律拒绝，包括任何终态回退。
 */
public final class EdaTaskStateMachine {

    private static final Map<EdaTaskStatus, Set<EdaTaskStatus>> TRANSITIONS = new EnumMap<>(EdaTaskStatus.class);

    static {
        TRANSITIONS.put(EdaTaskStatus.CREATED,
                EnumSet.of(EdaTaskStatus.QUEUED, EdaTaskStatus.CANCELLED));
        TRANSITIONS.put(EdaTaskStatus.QUEUED,
                EnumSet.of(EdaTaskStatus.RUNNING, EdaTaskStatus.CANCELLED));
        TRANSITIONS.put(EdaTaskStatus.RUNNING,
                EnumSet.of(EdaTaskStatus.SUCCEEDED, EdaTaskStatus.FAILED, EdaTaskStatus.CANCELLED,
                        EdaTaskStatus.TIMEOUT, EdaTaskStatus.WAITING_CONFIRMATION, EdaTaskStatus.QUEUED));
        TRANSITIONS.put(EdaTaskStatus.WAITING_CONFIRMATION,
                EnumSet.of(EdaTaskStatus.RUNNING, EdaTaskStatus.QUEUED, EdaTaskStatus.CANCELLED,
                        EdaTaskStatus.FAILED, EdaTaskStatus.TIMEOUT));
        // 显式重试：把已结束的失败放回队列，但不覆盖原 attempt
        TRANSITIONS.put(EdaTaskStatus.FAILED, EnumSet.of(EdaTaskStatus.QUEUED));
        TRANSITIONS.put(EdaTaskStatus.TIMEOUT, EnumSet.of(EdaTaskStatus.QUEUED));
        TRANSITIONS.put(EdaTaskStatus.SUCCEEDED, EnumSet.noneOf(EdaTaskStatus.class));
        TRANSITIONS.put(EdaTaskStatus.CANCELLED, EnumSet.noneOf(EdaTaskStatus.class));
    }

    private EdaTaskStateMachine() {
    }

    public static Set<EdaTaskStatus> next(EdaTaskStatus from) {
        return TRANSITIONS.getOrDefault(from, EnumSet.noneOf(EdaTaskStatus.class));
    }

    public static boolean canTransit(EdaTaskStatus from, EdaTaskStatus to) {
        return from != null && to != null && next(from).contains(to);
    }

    /**
     * 校验状态变化，非法变化直接抛错，避免"静默改成别的状态"。
     */
    public static void assertCanTransit(EdaTaskStatus from, EdaTaskStatus to) {
        if (!canTransit(from, to)) {
            throw new IllegalStateException("非法状态变化：" + from + " -> " + to);
        }
    }

    /** 是否可以从当前状态取消 */
    public static boolean cancellable(EdaTaskStatus from) {
        return canTransit(from, EdaTaskStatus.CANCELLED);
    }
}
