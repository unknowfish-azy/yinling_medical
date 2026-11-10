package com.example.ylysh.ml;

import java.time.LocalDateTime;

/**
 * 一条训练样本：某位老人在某个提醒时间点的历史特征 + 是否漏服标签。
 *
 * @param label 1-漏服（疑似/严重），0-已确认服药
 */
public record RiskSample(Long elderId, LocalDateTime time, RiskFeatures features, int label) {
}
