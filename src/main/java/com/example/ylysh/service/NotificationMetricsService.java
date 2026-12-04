package com.example.ylysh.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

/**
 * 通知业务指标：统一以 notify.* 命名，接入 /actuator/prometheus 后可在 Grafana 直接出图。
 * <p>
 * 关注四个信号：实际触达成功/失败、被规则或节流跳过、免打扰/预算顺延、通道维度分布。
 */
@Service
public class NotificationMetricsService {

    private final MeterRegistry registry;

    public NotificationMetricsService(MeterRegistry registry) {
        this.registry = registry;
    }

    /** 一次真实发送结果（成功 / 失败） */
    public void delivery(String channel, boolean success) {
        counter("notify.delivery", "result", success ? "sent" : "failed", "channel", channel).increment();
    }

    /** 消息在发送前被拦截：source = rule / route */
    public void skipped(String source) {
        counter("notify.skipped", "source", source == null ? "unknown" : source).increment();
    }

    /** 消息被顺延：reason = quiet / budget */
    public void deferred(String reason) {
        counter("notify.deferred", "reason", reason == null ? "unknown" : reason).increment();
    }

    private Counter counter(String name, String tagKey, String tagValue, String... extraTags) {
        Counter.Builder builder = Counter.builder(name).tag(tagKey, tagValue == null ? "unknown" : tagValue);
        for (int i = 0; i + 1 < extraTags.length; i += 2) {
            builder.tag(extraTags[i], extraTags[i + 1] == null ? "unknown" : extraTags[i + 1]);
        }
        return builder.register(registry);
    }
}
