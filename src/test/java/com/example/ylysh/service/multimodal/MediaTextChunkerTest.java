package com.example.ylysh.service.multimodal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 媒体切片：固定窗口 + 重叠。
 * <p>
 * 验收重点是「溯源不丢」与「不会死循环」：每片必须带着自己的 locator，
 * 窗口推进必须单调向前——重叠配置写错时最典型的故障就是无限循环把 CPU 打满。
 */
class MediaTextChunkerTest {

    private static MediaSource source(Long assetId, String fileName) {
        return new MediaSource(assetId, "标题", fileName, Path.of(fileName), MediaKind.VIDEO);
    }

    private static MediaSegment segment(int index, String locator, String text) {
        return new MediaSegment(index, locator, text);
    }

    @Test
    @DisplayName("locator 逐片保留：切片可跨窗口，但不能丢掉自己来自哪一段")
    void locatorIsKeptPerChunk() {
        MediaTextChunker chunker = new MediaTextChunker(400, 60);
        List<MediaChunk> chunks = chunker.chunk(source(7L, "术后宣教.mp4"), List.of(
                segment(0, "00:05 画面", "术后饮食指导"),
                segment(1, "00:10 画面", "清淡易消化，少油腻")));

        assertEquals(2, chunks.size());
        assertEquals("00:05 画面", chunks.get(0).locator());
        assertEquals("00:10 画面", chunks.get(1).locator());
        assertEquals("术后饮食指导", chunks.get(0).content());
        assertEquals("术后宣教.mp4", chunks.get(0).fileName());
        assertEquals(MediaKind.VIDEO, chunks.get(0).kind());
        assertEquals(Long.valueOf(7L), chunks.get(0).assetId());
    }

    @Test
    @DisplayName("窗口边界：按窗口切分并按重叠回退，窗口不越界、不重复覆盖全量")
    void windowAndOverlapAreRespected() {
        MediaTextChunker chunker = new MediaTextChunker(10, 3);
        List<MediaChunk> chunks = chunker.chunk(source(1L, "a.mp4"),
                List.of(segment(0, "00:00 语音", "0123456789ABCDEFGHIJ")));

        assertEquals(List.of("0123456789", "789ABCDEFG", "EFGHIJ"),
                chunks.stream().map(MediaChunk::content).toList());
    }

    @Test
    @DisplayName("重叠配置过大时夹到窗口一半以内，保证窗口单调前进不死循环")
    void oversizedOverlapIsClamped() {
        MediaTextChunker chunker = new MediaTextChunker(10, 100);
        List<MediaChunk> chunks = chunker.chunk(source(1L, "a.mp4"),
                List.of(segment(0, "00:00 语音", "0123456789ABCDEFGHIJ")));

        assertEquals(3, chunks.size());
        assertEquals("0123456789", chunks.get(0).content());
    }

    @Test
    @DisplayName("零重叠：窗口首尾相接，不产生冗余切片")
    void zeroOverlapProducesContiguousWindows() {
        MediaTextChunker chunker = new MediaTextChunker(5, 0);
        List<MediaChunk> chunks = chunker.chunk(source(1L, "a.mp4"),
                List.of(segment(0, "整图", "0123456789")));

        assertEquals(List.of("01234", "56789"), chunks.stream().map(MediaChunk::content).toList());
    }

    @Test
    @DisplayName("空文本与空片段：返回空列表，不生成只有时间码的空条目")
    void blankContentProducesNoChunks() {
        MediaTextChunker chunker = new MediaTextChunker(400, 60);
        assertTrue(chunker.chunk(source(1L, "a.mp4"), List.of()).isEmpty());
        assertTrue(chunker.chunk(source(1L, "a.mp4"), null).isEmpty());
        assertTrue(chunker.chunk(null, List.of(segment(0, "整图", "有内容"))).isEmpty());
        assertTrue(chunker.chunk(source(1L, "a.mp4"),
                List.of(segment(0, "00:00 语音", "   "))).isEmpty(), "纯空白片段不入切片");
    }

    @Test
    @DisplayName("切片键唯一：有资产 ID 时带 ID 前缀，跨资产天然不冲突")
    void keysAreUniquePerAsset() {
        MediaTextChunker chunker = new MediaTextChunker(5, 0);
        List<MediaChunk> chunks = chunker.chunk(source(42L, "术后宣教.mp4"),
                List.of(segment(0, "整图", "0123456789")));

        assertEquals(List.of("media-42#0", "media-42#1"),
                chunks.stream().map(MediaChunk::key).toList());
        assertNotEquals(chunks.get(0).key(), chunks.get(1).key());
    }

    @Test
    @DisplayName("切片键兜底：没有资产 ID 时退回文件名哈希，仍然稳定且唯一")
    void keysFallBackToFileNameHash() {
        MediaTextChunker chunker = new MediaTextChunker(5, 0);
        List<MediaChunk> first = chunker.chunk(source(null, "术后宣教.mp4"),
                List.of(segment(0, "整图", "0123456789")));
        List<MediaChunk> second = chunker.chunk(source(null, "术后宣教.mp4"),
                List.of(segment(0, "整图", "0123456789")));

        assertEquals(first.get(0).key(), second.get(0).key(), "同一文件重复处理应产出相同键");
        assertTrue(first.get(0).key().startsWith("media-"), first.get(0).key());
        assertNotEquals(first.get(0).key(), first.get(1).key());
    }

    @Test
    @DisplayName("内容哈希基于文件名+正文：文件名不同则哈希不同，向量复用不会串台")
    void contentHashCoversFileNameAndContent() {
        MediaTextChunker chunker = new MediaTextChunker(400, 60);
        List<MediaChunk> a = chunker.chunk(source(1L, "甲.mp4"), List.of(segment(0, "整图", "同样的正文")));
        List<MediaChunk> b = chunker.chunk(source(2L, "乙.mp4"), List.of(segment(0, "整图", "同样的正文")));

        assertNotEquals(a.get(0).contentHash(), b.get(0).contentHash());
        assertEquals(a.get(0).text(), "甲.mp4。同样的正文");
        assertTrue(a.get(0).contentHash().length() > 8, "哈希应为完整的 MD5");
    }

    @Test
    @DisplayName("配置非法时回落到默认值，不因配置写错而抛异常")
    void invalidConfigurationFallsBack() {
        MediaTextChunker chunker = new MediaTextChunker(0, -5);
        List<MediaChunk> chunks = chunker.chunk(source(1L, "a.mp4"),
                List.of(segment(0, "整图", "0123456789")));

        assertEquals(1, chunks.size(), "窗口回落到 400 字，10 字正文只切一片");
        assertEquals("0123456789", chunks.get(0).content());
    }
}
