package com.example.ylysh.service.multimodal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 媒体类型判定：扩展名白名单是「接不接入」的第一道闸门，
 * 判定错了会导致两种都很难排查的故障——合法文件被拒，或者非媒体文件混进抽取链路。
 */
class MediaKindTest {

    @Test
    @DisplayName("扩展名映射：三种类型各自覆盖约定的格式，大小写与点号不影响判定")
    void extensionsMapToKinds() {
        assertEquals(MediaKind.IMAGE, MediaKind.ofExtension("jpg"));
        assertEquals(MediaKind.IMAGE, MediaKind.ofExtension("JPEG"));
        assertEquals(MediaKind.IMAGE, MediaKind.ofExtension(".png"));
        assertEquals(MediaKind.IMAGE, MediaKind.ofExtension("heic"));
        assertEquals(MediaKind.AUDIO, MediaKind.ofExtension("mp3"));
        assertEquals(MediaKind.AUDIO, MediaKind.ofExtension("wav"));
        assertEquals(MediaKind.AUDIO, MediaKind.ofExtension("amr"));
        assertEquals(MediaKind.AUDIO, MediaKind.ofExtension("pcm"));
        assertEquals(MediaKind.VIDEO, MediaKind.ofExtension("mp4"));
        assertEquals(MediaKind.VIDEO, MediaKind.ofExtension("mov"));
        assertEquals(MediaKind.VIDEO, MediaKind.ofExtension("webm"));
        assertEquals(MediaKind.VIDEO, MediaKind.ofExtension("flv"));
    }

    @Test
    @DisplayName("未知格式明确拒绝：返回 null，而不是猜成某一种类型")
    void unknownExtensionsAreRejected() {
        assertNull(MediaKind.ofExtension("txt"));
        assertNull(MediaKind.ofExtension("pdf"));
        assertNull(MediaKind.ofExtension("docx"));
        assertNull(MediaKind.ofExtension(""));
        assertNull(MediaKind.ofExtension(null));
        assertNull(MediaKind.ofFileName("护理记录"));
        assertNull(MediaKind.ofFileName("archive."));
    }

    @Test
    @DisplayName("扩展名提取：带目录片段时只认最后一段，堵住路径穿越式判定")
    void extensionOfIgnoresDirectorySegments() {
        assertEquals("mp4", MediaKind.extensionOf("../../evil.mp4"));
        assertEquals("mp4", MediaKind.extensionOf("C:\\tmp\\术后宣教.mp4"));
        assertEquals("", MediaKind.extensionOf("no-extension"));
        assertEquals("", MediaKind.extensionOf(null));
        assertEquals("", MediaKind.extensionOf("bad.name.with.超长扩展名"),
                "含非 ASCII 或超长的扩展名不可信，按无扩展名处理");
    }

    @Test
    @DisplayName("按枚举名读回：库里存的是 IMAGE/AUDIO/VIDEO，与扩展名不是一回事")
    void ofNameReadsPersistedEnumNames() {
        assertEquals(MediaKind.IMAGE, MediaKind.ofName("IMAGE"));
        assertEquals(MediaKind.AUDIO, MediaKind.ofName("audio"));
        assertEquals(MediaKind.VIDEO, MediaKind.ofName(" Video "));
        assertNull(MediaKind.ofName("jpg"), "扩展名不是枚举名，读回来必须为 null");
        assertNull(MediaKind.ofName(null));
        assertNull(MediaKind.ofName("  "));
    }

    @Test
    @DisplayName("白名单全集：三种类型的扩展名互不重叠，避免类型判定出现二义")
    void allExtensionsAreDisjoint() {
        Set<String> all = MediaKind.allExtensions();
        assertEquals(MediaKind.IMAGE.extensions().size() + MediaKind.AUDIO.extensions().size()
                + MediaKind.VIDEO.extensions().size(), all.size());
        assertTrue(all.contains("mp4"));
        assertFalse(all.contains("txt"));
    }

    @Test
    @DisplayName("中文类型名：直接用于错误文案与溯源标注")
    void labelsAreChinese() {
        assertEquals("图片", MediaKind.IMAGE.label());
        assertEquals("音频", MediaKind.AUDIO.label());
        assertEquals("视频", MediaKind.VIDEO.label());
    }
}
