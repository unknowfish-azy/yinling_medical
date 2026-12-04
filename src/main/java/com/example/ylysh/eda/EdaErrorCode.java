package com.example.ylysh.eda;

/**
 * 失败原因编码。对外只暴露编码 + 一句中文，明细留在日志里，避免把异常栈丢给家属端。
 */
public enum EdaErrorCode {

    /** 入参不合法 */
    INVALID_INPUT("输入不完整或格式不正确"),
    /** 超出模型/工具权限 */
    PERMISSION_DENIED("无权执行该动作"),
    /** 超出单任务预算（步数/模型调用/费用） */
    BUDGET_EXCEEDED("本次任务超出预算上限，已中止"),
    /** 超出单任务时长 */
    TIMEOUT("任务执行超时"),
    /** 规划失败且规则回退也不可用 */
    PLAN_FAILED("无法生成本次执行计划"),
    /** 工具连续失败 */
    TOOL_FAILED("依赖的数据服务暂时不可用"),
    /** 消息重复投递但已被其他 Worker 执行 */
    DUPLICATE_DELIVERY("任务已被其他执行者处理"),
    /** 服务重启导致租约丢失 */
    LEASE_LOST("执行中断，已重新排队"),
    /** 内部未知错误 */
    INTERNAL("服务内部错误，请稍后重试");

    private final String message;

    EdaErrorCode(String message) {
        this.message = message;
    }

    public String message() {
        return message;
    }

    /**
     * 错误码转对外文案。
     * <p>
     * {@code null} 表示「没出错」（成功任务与进行中的任务 errorCode 都为空），
     * 必须返回 null 而不是兜底成 INTERNAL——否则列表里每条成功任务都会挂一句
     * 「服务内部错误」，把真正的失败淹没掉。只有「有码但不认识」才兜底。
     */
    public static String messageOf(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        try {
            return valueOf(code.trim().toUpperCase(java.util.Locale.ROOT)).message;
        } catch (IllegalArgumentException e) {
            return INTERNAL.message;
        }
    }
}
