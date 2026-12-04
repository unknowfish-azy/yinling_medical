package com.example.ylysh.eda;

/**
 * 单任务预算：步数、模型调用次数、费用单元与截止时间。
 * <p>
 * 纯对象，无依赖。任何一步执行前调用 {@link #beforeStep} / {@link #beforeModelCall}，
 * 越界直接抛 {@link Exceeded}，由运行时转成 {@link EdaErrorCode#BUDGET_EXCEEDED} 或 {@link EdaErrorCode#TIMEOUT}。
 */
public final class EdaBudget {

    private final int maxSteps;
    private final int maxModelCalls;
    private final int maxCostUnits;
    private final long deadlineMillis;

    private int steps;
    private int modelCalls;
    private int costUnits;

    public EdaBudget(int maxSteps, int maxModelCalls, int maxCostUnits, long deadlineMillis) {
        this.maxSteps = Math.max(1, maxSteps);
        this.maxModelCalls = Math.max(0, maxModelCalls);
        this.maxCostUnits = Math.max(0, maxCostUnits);
        this.deadlineMillis = deadlineMillis;
    }

    /** 工具执行前占位：超过最大步数直接中止 */
    public void beforeStep() {
        checkDeadline();
        if (steps >= maxSteps) {
            throw new Exceeded(EdaErrorCode.BUDGET_EXCEEDED, "已执行 " + steps + " 步，达到上限 " + maxSteps);
        }
        steps++;
    }

    /** 模型调用前占位：未配置大模型时调用方不应走到这里 */
    public void beforeModelCall() {
        checkDeadline();
        if (modelCalls >= maxModelCalls) {
            throw new Exceeded(EdaErrorCode.BUDGET_EXCEEDED,
                    "模型调用已达上限 " + maxModelCalls + " 次");
        }
        modelCalls++;
        costUnits += 1;
    }

    /** 工具自身计费（无计费的工具传 0） */
    public void charge(int units) {
        if (units <= 0) {
            return;
        }
        costUnits += units;
        if (costUnits > maxCostUnits) {
            throw new Exceeded(EdaErrorCode.BUDGET_EXCEEDED,
                    "费用单元已达上限 " + maxCostUnits);
        }
    }

    public void checkDeadline() {
        if (deadlineMillis > 0 && System.currentTimeMillis() > deadlineMillis) {
            throw new Exceeded(EdaErrorCode.TIMEOUT, "任务超过设定时长");
        }
    }

    public int steps() {
        return steps;
    }

    public int modelCalls() {
        return modelCalls;
    }

    public int costUnits() {
        return costUnits;
    }

    public int remainingSteps() {
        return Math.max(0, maxSteps - steps);
    }

    /** 预算越界，携带对外错误码 */
    public static final class Exceeded extends RuntimeException {

        private final EdaErrorCode code;

        public Exceeded(EdaErrorCode code, String message) {
            super(message);
            this.code = code;
        }

        public EdaErrorCode code() {
            return code;
        }
    }
}
