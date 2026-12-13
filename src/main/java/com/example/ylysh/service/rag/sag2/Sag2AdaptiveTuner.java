package com.example.ylysh.service.rag.sag2;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * SAG2 自适应参数调优（P1-1）。
 * <p>
 * 按当前索引段落规模分档选择「本轮粗召回条数 topN」与「最大跳数 maxRounds」：
 * </p>
 * <ul>
 *   <li>small：库小，少召回少跳即可覆盖，省算力；</li>
 *   <li>medium：默认档；</li>
 *   <li>large：库大，放宽召回与跳数，避免多跳还没走到目标段落。</li>
 * </ul>
 * 关闭自适应时退回 {@code care.sag2.top-n / max-rounds} 的固定配置，行为与升级前一致。
 */
@Component
@RequiredArgsConstructor
public class Sag2AdaptiveTuner {

    private final Sag2Properties properties;

    /** 按索引段落数给出本轮检索参数 */
    public Sag2Tuning tune(int chunkCount) {
        Sag2Properties.Adaptive adaptive = properties.getAdaptive();
        if (!adaptive.isEnabled()) {
            return new Sag2Tuning(properties.getTopN(), properties.getMaxRounds(), "default");
        }
        if (chunkCount <= adaptive.getSmallMaxChunks()) {
            return new Sag2Tuning(adaptive.getSmallTopN(), adaptive.getSmallMaxRounds(), "small");
        }
        if (chunkCount <= adaptive.getMediumMaxChunks()) {
            return new Sag2Tuning(adaptive.getMediumTopN(), adaptive.getMediumMaxRounds(), "medium");
        }
        return new Sag2Tuning(adaptive.getLargeTopN(), adaptive.getLargeMaxRounds(), "large");
    }

    /**
     * 本轮检索参数。
     *
     * @param topN      第 0 轮粗召回条数
     * @param maxRounds 最大跳数
     * @param scale     命中规模档：default / small / medium / large
     */
    public record Sag2Tuning(int topN, int maxRounds, String scale) {
    }
}
