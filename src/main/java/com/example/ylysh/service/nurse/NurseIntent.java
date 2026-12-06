package com.example.ylysh.service.nurse;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 老人端数字护士可识别的意图。
 * <p>
 * 全部使用本地关键词规则，不依赖大模型：断网、未配置 API Key 时仍能稳定工作；
 * 后续接入大模型时，只把它作为"同义表达扩展"，最终仍落到这些意图上。
 */
public enum NurseIntent {

    /** 摔倒 / 起不来，按紧急事件处理 */
    FALL("跌倒求助", List.of("摔倒", "摔了", "跌倒", "起不来", "摔在地")),
    /** 身体不适 */
    DISCOMFORT("身体不适", List.of("不舒服", "难受", "头晕", "胸闷", "胸痛", "心慌", "恶心",
            "头疼", "发烧", "喘不上", "呼吸困难", "疼得厉害", "没力气")),
    /** 联系家人 */
    CALL_FAMILY("联系家人", List.of("打电话", "叫家人", "找家人", "叫女儿", "找女儿", "叫儿子",
            "找儿子", "叫老伴", "找我女儿", "联系家人", "叫一下")),
    /** 延后提醒 */
    SNOOZE("稍后提醒", List.of("等一会", "等会儿", "等会", "晚点", "过会", "过一会", "稍后",
            "待会", "十分钟后", "半小时后", "晚一点")),
    /** 主动跳过本次用药 */
    SKIP("这顿不吃", List.of("不吃了", "不想吃", "不吃", "跳过", "这顿算了", "不用提醒")),
    /**
     * 用药负面反馈：明确说没吃 / 漏服 / 忘记吃。
     * <p>
     * 与 {@link #TAKEN_TODAY}（查询今天吃没吃）和 {@link #SKIP}（主动决定不吃）都不同：
     * 老人是在陈述一个事实，需要落成预警并通知家属，而不是查询或跳过。
     * 具体词形由 {@link MedicationNegation} 统一识别，覆盖「还没吃 / 忘了吃药 / 漏了一顿 / 药没吃」等变体。
     */
    NOT_TAKEN("未服药反馈", List.of()),
    /** 查询下一顿 */
    NEXT_DOSE("下一顿时间", List.of("下一顿", "下一次", "下次", "什么时候吃", "几点吃",
            "还要吃几次", "还剩几次", "下个药")),
    /** 药品用法咨询 */
    MED_INFO("药品用法", List.of("怎么吃", "吃几片", "吃多少", "剂量", "注意事项", "忌口",
            "副作用", "饭前", "饭后", "能不能一起", "什么用")),
    /** 查询今天吃没吃 */
    TAKEN_TODAY("今日服药情况", List.of("吃药了吗", "吃过了吗", "吃了没", "吃过没", "今天吃了吗",
            "我吃药了", "打卡了吗", "吃过药", "吃没吃药")),
    /** 打招呼 */
    GREETING("问候", List.of("你好", "您好", "在吗", "在不在", "早上好", "中午好", "晚上好",
            "嗨", "早啊")),
    /** 询问能做什么 */
    HELP("能力咨询", List.of("你能做什么", "会什么", "能帮我", "怎么用", "帮助")),
    /** 未识别 */
    UNKNOWN("未识别", List.of());

    private final String label;
    private final List<String> keywords;

    NurseIntent(String label, List<String> keywords) {
        this.label = label;
        this.keywords = keywords;
    }

    public String getLabel() {
        return label;
    }

    /** 疑问语气：同样的否定词在问句里是查询（"我没吃药吗"），不是反馈 */
    private static final Pattern QUESTION = Pattern.compile("[吗么？?]");

    /**
     * 按枚举声明顺序优先匹配，紧急意图排在前面，避免"我摔倒了不舒服"被识别成普通不适。
     */
    public static NurseIntent match(String message) {
        if (message == null || message.isBlank()) {
            return UNKNOWN;
        }
        String text = message.toLowerCase(Locale.ROOT).replace(" ", "");
        String negation = MedicationNegation.find(text);
        // 问句优先按「今日服药情况」查询处理，避免把"我没吃药吗"当成负面反馈
        if (QUESTION.matcher(text).find() && negation != null) {
            return TAKEN_TODAY;
        }
        for (NurseIntent intent : values()) {
            // 未服药反馈不是固定词表，而是多种口语变体，单独交给识别器判断
            if (intent == NOT_TAKEN) {
                if (negation != null) {
                    return NOT_TAKEN;
                }
                continue;
            }
            for (String keyword : intent.keywords) {
                if (text.contains(keyword)) {
                    return intent;
                }
            }
        }
        return UNKNOWN;
    }

    /** 是否属于需要通知家属的紧急/不适类意图 */
    public boolean urgent() {
        return this == FALL || this == DISCOMFORT;
    }
}
