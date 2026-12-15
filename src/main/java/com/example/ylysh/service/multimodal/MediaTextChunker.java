package com.example.ylysh.service.multimodal;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 媒体抽取文本的切片器：把带定位的片段切成固定窗口的检索单元。
 * <p>
 * 与文本侧按「二级标题」切不同，媒体文本没有标题层级，只能按固定窗口切：
 * 默认 400 字一窗、重叠 60 字。重叠是为了避免一句关键信息正好被窗口边界劈成两半
 * 导致两片都语义不完整——OCR/ASR 文本没有段落结构，边界落在句中是常态。
 * <p>
 * 每个切片都保留 {@code assetId + 媒体类型 + 文件名 + locator}，
 * 切片可以跨片段边界，但绝不跨资产——溯源必须能指回唯一的一个文件。
 */
@Slf4j
@Component
public class MediaTextChunker {

    private final MultimodalProperties properties;

    public MediaTextChunker(MultimodalProperties properties) {
        this.properties = properties;
    }

    /** 测试用：直接给定窗口参数，等价于对应配置 */
    MediaTextChunker(int chunkChars, int overlapChars) {
        this(propertiesOf(chunkChars, overlapChars));
    }

    private static MultimodalProperties propertiesOf(int chunkChars, int overlapChars) {
        MultimodalProperties properties = new MultimodalProperties();
        properties.getChunk().setChunkChars(chunkChars);
        properties.getChunk().setChunkOverlapChars(overlapChars);
        return properties;
    }

    private int chunkChars() {
        int value = properties.getChunk().getChunkChars();
        return value > 0 ? value : 400;
    }

    /** 重叠必须小于窗口，否则窗口会原地打转；这里直接夹到窗口的一半以内 */
    private int overlapChars() {
        return Math.max(0, Math.min(properties.getChunk().getChunkOverlapChars(), chunkChars() / 2));
    }

    /**
     * 把抽取片段切成检索切片。
     *
     * @param source   媒体来源，提供资产 ID、文件名与类型
     * @param segments 抽取片段；空片段会被跳过
     * @return 切片列表；没有可用文本时返回空列表
     */
    public List<MediaChunk> chunk(MediaSource source, List<MediaSegment> segments) {
        if (source == null || segments == null || segments.isEmpty()) {
            return List.of();
        }
        List<MediaChunk> chunks = new ArrayList<>();
        int ordinal = 0;
        for (MediaSegment segment : segments) {
            if (segment == null || !segment.hasText()) {
                continue;
            }
            String text = segment.text();
            int start = 0;
            while (start < text.length()) {
                int end = Math.min(start + chunkChars(), text.length());
                String piece = text.substring(start, end).trim();
                if (!piece.isEmpty()) {
                    chunks.add(MediaChunk.of(keyOf(source, ordinal), source.assetId(), source.fileName(),
                            source.kind(), segment.locator(), piece));
                    ordinal++;
                }
                if (end >= text.length()) {
                    break;
                }
                // 下一窗回退 overlapChars；回退后必须前进，否则会无限循环
                int next = end - overlapChars();
                start = next > start ? next : end;
            }
        }
        return List.copyOf(chunks);
    }

    /** 切片键：资产 ID 保证跨资产唯一；测试场景没有 ID 时退回文件名哈希 */
    private static String keyOf(MediaSource source, int ordinal) {
        if (source.assetId() != null) {
            return "media-" + source.assetId() + "#" + ordinal;
        }
        String hash = MediaFiles.md5(source.fileName());
        String suffix = hash.length() > 8 ? hash.substring(0, 8) : hash;
        return "media-" + suffix + "#" + ordinal;
    }
}
