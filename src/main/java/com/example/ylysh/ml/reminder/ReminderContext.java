package com.example.ylysh.ml.reminder;

/**
 * 提醒响应规则基线的输入上下文。
 * <p>
 * 预测目标：某个时间窗口内是否可能<b>未响应提醒</b>，
 * <b>不是</b>预测用户是否真实服药。所有字段只使用该时间点之前已产生的信息。
 * <p>
 * 字段分组对应路线图 5.1 的候选特征组：时间上下文、提醒属性、历史行为、
 * 设备状态、用户偏好、行为变化。设备状态缺失时用 {@link #deviceDataAvailable()}
 * 显式表达，不得把"没有数据"当成"表现良好"。
 *
 * @param planHour            计划提醒时段（0-23）
 * @param dayOfWeek           星期（1-7）
 * @param holiday             是否节假日
 * @param channel             提醒渠道，如 app/sms/call
 * @param delivered           提醒是否已送达；未送达不能判定为未响应
 * @param responseDelayMean   近窗口响应延迟均值（分钟）
 * @param responseDelayMedian 近窗口响应延迟中位数（分钟）
 * @param responseDelayStd    近窗口响应延迟标准差（分钟）
 * @param recentResponseRate  近窗口响应率（0-1）
 * @param historyWindowDays   历史行为窗口天数；不足时规则不得强行判定
 * @param consecutiveMissed   连续未响应次数
 * @param deviceOnlineRate    设备在线率（0-1）
 * @param lastOfflineMinutes  设备最近离线时长（分钟）
 * @param deviceOffline       设备是否处于离线状态
 * @param deviceDataAvailable 设备数据是否可用；不可用时设备维度不参与评分
 * @param preferredChannel    用户主动选择的提醒渠道
 * @param channelMatched      本次渠道是否与用户偏好一致
 * @param interactionDelta    近期交互频率变化（-1~1，负值表示下降）
 */
public record ReminderContext(
        int planHour,
        int dayOfWeek,
        boolean holiday,
        String channel,
        boolean delivered,
        double responseDelayMean,
        double responseDelayMedian,
        double responseDelayStd,
        double recentResponseRate,
        int historyWindowDays,
        int consecutiveMissed,
        double deviceOnlineRate,
        long lastOfflineMinutes,
        boolean deviceOffline,
        boolean deviceDataAvailable,
        String preferredChannel,
        boolean channelMatched,
        double interactionDelta) {

    /** 历史行为最低有效窗口（天）：低于该值不得输出"未响应"预测 */
    public static final int MIN_HISTORY_DAYS = 7;

    public ReminderContext {
        if (planHour < 0 || planHour > 23) {
            throw new IllegalArgumentException("planHour 必须在 0-23 之间：" + planHour);
        }
        if (dayOfWeek < 1 || dayOfWeek > 7) {
            throw new IllegalArgumentException("dayOfWeek 必须在 1-7 之间：" + dayOfWeek);
        }
        if (historyWindowDays < 0) {
            throw new IllegalArgumentException("historyWindowDays 不能为负：" + historyWindowDays);
        }
        if (consecutiveMissed < 0) {
            throw new IllegalArgumentException("consecutiveMissed 不能为负：" + consecutiveMissed);
        }
        if (lastOfflineMinutes < 0) {
            throw new IllegalArgumentException("lastOfflineMinutes 不能为负：" + lastOfflineMinutes);
        }
        checkRatio(recentResponseRate, "recentResponseRate");
        checkRatio(deviceOnlineRate, "deviceOnlineRate");
        if (interactionDelta < -1 || interactionDelta > 1) {
            throw new IllegalArgumentException("interactionDelta 必须在 -1~1 之间：" + interactionDelta);
        }
        if (responseDelayMean < 0 || responseDelayMedian < 0 || responseDelayStd < 0) {
            throw new IllegalArgumentException("响应延迟统计不能为负");
        }
    }

    private static void checkRatio(double value, String name) {
        if (value < 0 || value > 1) {
            throw new IllegalArgumentException(name + " 必须在 0-1 之间：" + value);
        }
    }

    /** 历史行为数据是否足够支撑规则判定 */
    public boolean hasEnoughHistory() {
        return historyWindowDays >= MIN_HISTORY_DAYS;
    }

    /** 设备维度是否可用（用于把"数据不可用"与"低风险"区分开） */
    public boolean deviceDataAvailable() {
        return deviceDataAvailable;
    }
}
