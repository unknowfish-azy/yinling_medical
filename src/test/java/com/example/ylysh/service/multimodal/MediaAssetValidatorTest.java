package com.example.ylysh.service.multimodal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 接入校验：每一类失败都必须给出<b>互不相同</b>的中文文案。
 * <p>
 * 文案区分度是这里的核心验收点——管理端看到「换个格式」「压缩后重传」「重新导出文件」
 * 时要采取的动作完全不同，笼统的「上传失败」等于把排查成本推给运维。
 */
class MediaAssetValidatorTest {

    private static final long MIB = 1024L * 1024L;

    /** 探测能力不可用：音视频的完整性校验应放行，而不是误判为损坏 */
    private static FfmpegTool ffmpegUnavailable() {
        return new FfmpegTool("no-such-ffmpeg-binary", "no-such-ffprobe-binary", 5);
    }

    private static MediaAssetValidator validator() {
        return new MediaAssetValidator(ffmpegUnavailable(), 20 * MIB, 50 * MIB, 200 * MIB);
    }

    private static byte[] pngBytes() throws IOException {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static MockMultipartFile file(String name, byte[] bytes) {
        return new MockMultipartFile("file", name, "application/octet-stream", bytes);
    }

    @Test
    @DisplayName("空文件：明确提示「不能为空」，与其他失败区分")
    void emptyFileIsRejected() {
        assertEquals("上传文件不能为空", validator().validate(file("a.png", new byte[0])));
        assertEquals("上传文件不能为空", validator().validate(null));
    }

    @Test
    @DisplayName("缺少扩展名：单独提示，与「类型不支持」区分")
    void missingExtensionIsRejected() {
        assertEquals("上传文件必须带有合法扩展名", validator().validate(file("护理记录", new byte[]{1, 2, 3})));
    }

    @Test
    @DisplayName("不支持的格式：文案带出实际扩展名，方便管理端判断该转成什么")
    void unsupportedExtensionIsRejected() {
        String message = validator().validate(file("notes.txt", new byte[]{1, 2, 3}));
        assertNotNull(message);
        assertTrue(message.contains("不支持的文件类型：txt"), message);
        assertTrue(message.contains("仅支持图片、音频与视频"), message);
    }

    @Test
    @DisplayName("超过体积上限：文案带出媒体类型与具体上限")
    void oversizeFileIsRejected() {
        MediaAssetValidator strict = new MediaAssetValidator(ffmpegUnavailable(), MIB, MIB, MIB);
        String message = strict.validate(file("big.png", new byte[2 * 1024 * 1024]));
        assertEquals("图片文件不能超过 1MB", message);
    }

    @Test
    @DisplayName("体积上限按媒体类型分别生效：视频上限远大于图片")
    void limitsDifferPerKind() {
        MediaAssetValidator validator = validator();
        assertEquals(20 * MIB, validator.maxBytesOf(MediaKind.IMAGE));
        assertEquals(50 * MIB, validator.maxBytesOf(MediaKind.AUDIO));
        assertEquals(200 * MIB, validator.maxBytesOf(MediaKind.VIDEO));
        assertEquals(20 * MIB, validator.maxBytesOf(null), "类型未知时按最严格的图片上限兜底");
    }

    @Test
    @DisplayName("文件头与扩展名不符：伪装文件直接拒绝")
    void forgedMagicIsRejected() throws IOException {
        // 声明 png，实际是 JPEG 头
        byte[] jpegHeader = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10};
        String message = validator().validate(file("fake.png", jpegHeader));
        assertEquals("文件内容与扩展名不符，可能经过伪装", message);
    }

    @Test
    @DisplayName("截断的 JPEG：能过文件头校验，但解码失败判为损坏")
    void truncatedJpegIsRejectedAsDamaged() {
        byte[] truncated = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
                0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01};
        String message = validator().validate(file("broken.jpg", truncated));
        assertEquals("图片文件已损坏，无法解析", message);
    }

    @Test
    @DisplayName("正常图片：五道关卡全部放行")
    void healthyImagePasses() throws IOException {
        assertNull(validator().validate(file("术后宣教.png", pngBytes())));
    }

    @Test
    @DisplayName("无文件头的裸流格式不误杀：pcm 没有 magic，不能判成伪装")
    void headerlessFormatIsNotTreatedAsForged() {
        byte[] raw = new byte[64];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) i;
        }
        assertNull(validator().validate(file("voice.pcm", raw)));
    }

    @Test
    @DisplayName("落盘后复核：文件丢失、读不到、长度为 0 各有独立文案")
    void storedFileChecks(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        MediaAssetValidator validator = validator();
        assertEquals("媒体文件不存在或不可读，请重新上传",
                validator.validateStored(dir.resolve("missing.mp3"), MediaKind.AUDIO));

        Path empty = dir.resolve("empty.mp3");
        Files.write(empty, new byte[0]);
        assertEquals("媒体文件内容为空，请重新上传",
                validator.validateStored(empty, MediaKind.AUDIO));

        Path ok = dir.resolve("ok.png");
        Files.write(ok, pngBytes());
        assertNull(validator.validateStored(ok, MediaKind.IMAGE), "图片落盘后不再重复解码");
    }

    @Test
    @DisplayName("落盘后复核：ffprobe 能起但解析不了，判为音视频损坏")
    void storedAudioDamageIsDetectedByProbe(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        FfmpegTool ffmpeg = mock(FfmpegTool.class);
        when(ffmpeg.probeAvailable()).thenReturn(true);
        when(ffmpeg.probeSeconds(any())).thenThrow(new MediaProcessException("moov atom not found"));

        Path file = dir.resolve("broken.mp3");
        Files.write(file, new byte[]{1, 2, 3, 4});

        MediaAssetValidator validator = new MediaAssetValidator(ffmpeg, 20 * MIB, 50 * MIB, 200 * MIB);
        assertEquals("音频文件已损坏，无法解析", validator.validateStored(file, MediaKind.AUDIO));
        assertEquals("视频文件已损坏，无法解析", validator.validateStored(file, MediaKind.VIDEO));
    }

    @Test
    @DisplayName("落盘后复核：没有 ffprobe 时放行，抽取阶段的失败会收敛成明确状态")
    void storedCheckSkipsWhenProbeUnavailable(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        Path file = dir.resolve("unknown.mp4");
        Files.write(file, new byte[]{1, 2, 3, 4});
        assertNull(validator().validateStored(file, MediaKind.VIDEO));
    }

    @Test
    @DisplayName("kindOf：按文件名取类型，不支持的类型返回 null")
    void kindOfFollowsFileName() {
        MediaAssetValidator validator = validator();
        assertEquals(MediaKind.VIDEO, validator.kindOf(file("术后宣教.mp4", new byte[]{1})));
        assertNull(validator.kindOf(file("notes.txt", new byte[]{1})));
        assertNull(validator.kindOf(null));
    }
}
