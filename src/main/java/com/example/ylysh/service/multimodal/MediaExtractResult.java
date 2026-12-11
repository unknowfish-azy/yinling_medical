package com.example.ylysh.service.multimodal;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次媒体抽取的结果：内容、状态与可展示给管理端的原因。
 * <p>
 * 状态用两个布尔表达而不是一个枚举，因为「有内容但有瑕疵」是常态：
 * <ul>
 *   <li>{@code ok && !degraded} —— 完整抽取，直接入库；</li>
 *   <li>{@code ok && degraded} —— 部分抽取或外部能力缺失，<b>有内容照样入库</b>，
 *       同时把原因带给管理端（例如「未配置 OCR」「音轨为空」），不因为一处失败丢掉整份素材；</li>
 *   <li>{@code !ok} —— 什么都没抽到（内容为空、文件不可解析），不写切片、不进索引。</li>
 * </ul>
 * 正文 {@link #text()} 永远由 {@link #segments()} 拼出，保证「入库的内容」与「溯源标注的位置」
 * 是同一份数据，不会出现答案里引用的文字在切片里找不到的情况。
 *
 * @param ok              是否抽取到了可用内容
 * @param degraded        是否处于降级状态（部分成功或外部能力缺失）
 * @param text            由片段拼出的正文
 * @param message         降级或失败原因，可直接展示给管理端
 * @param extractor       实际生效的抽取器标识，便于排查是哪条链路出的问题
 * @param segments        内容片段，携带位置信息
 * @param durationSeconds 媒体时长（秒）；未知时为 {@code null}
 * @param truncated       是否因超过上限被截断
 */
public record MediaExtractResult(boolean ok, boolean degraded, String text, String message,
                                 String extractor, List<MediaSegment> segments,
                                 Integer durationSeconds, boolean truncated) {

    public MediaExtractResult {
        segments = segments == null ? List.of() : List.copyOf(segments);
        text = text == null ? "" : text;
        message = message == null ? "" : message;
        extractor = extractor == null ? "" : extractor;
    }

    /** 完整抽取成功 */
    public static MediaExtractResult success(List<MediaSegment> segments, String extractor,
                                             Integer durationSeconds, boolean truncated) {
        List<MediaSegment> kept = keepTextful(segments);
        return new MediaExtractResult(!kept.isEmpty(), false, join(kept), "", extractor,
                kept, durationSeconds, truncated);
    }

    /** 部分抽取或外部能力缺失：内容照常保留，原因随结果一起返回 */
    public static MediaExtractResult degraded(List<MediaSegment> segments, String message, String extractor,
                                              Integer durationSeconds, boolean truncated) {
        List<MediaSegment> kept = keepTextful(segments);
        return new MediaExtractResult(!kept.isEmpty(), true, join(kept), message, extractor,
                kept, durationSeconds, truncated);
    }

    /** 抽取失败且没有任何内容 */
    public static MediaExtractResult failed(String message, String extractor) {
        return new MediaExtractResult(false, false, "", message, extractor, List.of(), null, false);
    }

    /** 抽取成功但内容为空：与「解析失败」区分开，前者说明文件没问题只是没内容 */
    public static MediaExtractResult empty(String message, String extractor) {
        return new MediaExtractResult(false, false, "", message, extractor, List.of(), null, false);
    }

    /** 是否有可入库的内容 */
    public boolean hasContent() {
        return !text.isBlank();
    }

    private static List<MediaSegment> keepTextful(List<MediaSegment> segments) {
        if (segments == null || segments.isEmpty()) {
            return List.of();
        }
        List<MediaSegment> kept = new ArrayList<>();
        int index = 0;
        for (MediaSegment segment : segments) {
            if (segment != null && segment.hasText()) {
                // 重新编号：过滤掉空片段后序号必须连续，否则溯源会出现空洞
                kept.add(new MediaSegment(index++, segment.locator(), segment.text()));
            }
        }
        return List.copyOf(kept);
    }

    private static String join(List<MediaSegment> segments) {
        if (segments.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (MediaSegment segment : segments) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            if (segment.locator().isBlank()) {
                builder.append(segment.text());
            } else {
                builder.append('[').append(segment.locator()).append("] ").append(segment.text());
            }
        }
        return builder.toString();
    }
}
