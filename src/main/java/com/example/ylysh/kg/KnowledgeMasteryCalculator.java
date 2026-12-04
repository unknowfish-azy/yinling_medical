package com.example.ylysh.kg;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 掌握度更新：指数遗忘 + 学习率修正。
 * <p>
 * 和「答对 +0.1、答错 −0.05」的区别在于会不会「一直答对就一直满分」：
 * 那种算法下一个人三周没复习，分数还是 1.0，图谱全是绿的，看着舒服但不真实。
 * 这里先按半衰期把分数衰减到今天（{@link #HALF_LIFE_DAYS} 天减半），
 * 再按本次答对/答错向 1 或 0 靠拢：
 * <pre>
 *   decayed = score × 2^(−days / halfLife)
 *   答对：decayed + (1 − decayed) × 0.45
 *   答错：decayed × (1 − 0.35)
 * </pre>
 * 参数是工程默认值（21 天半衰期，常见间隔重复系统的量级），不是教育测量学结论；
 * 结论只用于「该提醒复习哪几个药」，不用来评价人。
 */
public final class KnowledgeMasteryCalculator {

    /** 半衰期：多少天不复习，分数衰减一半 */
    public static final double HALF_LIFE_DAYS = 21.0;
    /** 答对时向满分靠拢的比例 */
    public static final double GAIN = 0.45;
    /** 答错时向下衰减的比例 */
    public static final double LOSS = 0.35;

    private KnowledgeMasteryCalculator() {
    }

    /** 按天数衰减后的分数 */
    public static double decay(double score, long daysSince) {
        double clamped = clamp(score);
        if (daysSince <= 0) {
            return round(clamped);
        }
        return round(clamped * Math.pow(0.5, daysSince / HALF_LIFE_DAYS));
    }

    /**
     * 一次答题后的新分数。
     *
     * @param score      上次记录时的分数（未衰减）
     * @param correct    本次是否答对
     * @param daysSince  距上次答题的天数，首次作答传 0
     */
    public static double next(double score, boolean correct, long daysSince) {
        double decayed = decay(score, daysSince);
        double updated = correct ? decayed + (1 - decayed) * GAIN : decayed * (1 - LOSS);
        return round(clamp(updated));
    }

    /** 展示用分数：把「上次答题时的分数」衰减到今天 */
    public static double displayed(double score, LocalDateTime lastAnswerAt, LocalDateTime now) {
        if (lastAnswerAt == null || now == null) {
            return round(clamp(score));
        }
        long days = Duration.between(lastAnswerAt, now).toDays();
        return decay(score, Math.max(0, days));
    }

    private static double clamp(double value) {
        if (Double.isNaN(value)) {
            return 0;
        }
        return Math.max(0, Math.min(1, value));
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(3, RoundingMode.HALF_UP).doubleValue();
    }
}
