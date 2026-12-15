package com.example.ylysh.service.multimodal;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;

/**
 * 媒体素材接入校验：格式支持性、体积上限、文件头一致性、文件是否损坏。
 * <p>
 * 校验放在落盘之前，避免先写文件再报错留下孤儿文件（与 {@code MedicalCaseService.validate}
 * 同一原则）。五道关卡各自返回独立文案，让管理端能区分「换个格式」「压缩后重传」
 * 「重新导出文件」这几种完全不同的处理动作：
 * <ol>
 *   <li>空文件 —— 什么都没选或前端上传失败；</li>
 *   <li>扩展名不在白名单 —— 格式不支持，不会被任何抽取器处理；</li>
 *   <li>超过体积上限 —— 按媒体类型分别限制，视频天然比图片大；</li>
 *   <li>文件头与扩展名不符 —— 疑似伪装，直接拒绝；</li>
 *   <li>文件已损坏 —— 图片试解码、音视频用 ffprobe 探测，都失败说明文件本身不可用。</li>
 * </ol>
 * 第五关是「尽力而为」：ImageIO 不支持的格式（HEIC/WEBP）与未安装 ffprobe 时跳过，
 * 宁可放过也不误杀合法文件——真正的解析失败由抽取阶段收敛成明确的失败状态。
 */
@Slf4j
@Component
public class MediaAssetValidator {

    private static final long MIB = 1024L * 1024L;

    private final FfmpegTool ffmpegTool;
    private final MultimodalProperties properties;

    public MediaAssetValidator(FfmpegTool ffmpegTool, MultimodalProperties properties) {
        this.ffmpegTool = ffmpegTool;
        this.properties = properties;
    }

    /** 测试用：直接给定体积上限，等价于对应配置 */
    MediaAssetValidator(FfmpegTool ffmpegTool, long maxImageBytes, long maxAudioBytes,
                        long maxVideoBytes) {
        this(ffmpegTool, propertiesOf(maxImageBytes, maxAudioBytes, maxVideoBytes));
    }

    private static MultimodalProperties propertiesOf(long maxImageBytes, long maxAudioBytes,
                                                     long maxVideoBytes) {
        MultimodalProperties properties = new MultimodalProperties();
        properties.getLimits().setMaxImageBytes(maxImageBytes);
        properties.getLimits().setMaxAudioBytes(maxAudioBytes);
        properties.getLimits().setMaxVideoBytes(maxVideoBytes);
        return properties;
    }

    private long maxImageBytes() {
        long value = properties.getLimits().getMaxImageBytes();
        return value > 0 ? value : 20 * MIB;
    }

    private long maxAudioBytes() {
        long value = properties.getLimits().getMaxAudioBytes();
        return value > 0 ? value : 50 * MIB;
    }

    private long maxVideoBytes() {
        long value = properties.getLimits().getMaxVideoBytes();
        return value > 0 ? value : 200 * MIB;
    }

    /** 按媒体类型取体积上限（字节） */
    public long maxBytesOf(MediaKind kind) {
        if (kind == null) {
            return maxImageBytes();
        }
        return switch (kind) {
            case IMAGE -> maxImageBytes();
            case AUDIO -> maxAudioBytes();
            case VIDEO -> maxVideoBytes();
        };
    }

    /**
     * 校验上传文件。
     *
     * @return 错误文案；通过校验返回 {@code null}
     */
    public String validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return "上传文件不能为空";
        }
        String fileName = file.getOriginalFilename();
        String extension = MediaKind.extensionOf(fileName);
        if (extension.isEmpty()) {
            return "上传文件必须带有合法扩展名";
        }
        MediaKind kind = MediaKind.ofExtension(extension);
        if (kind == null) {
            return "不支持的文件类型：" + extension + "（仅支持图片、音频与视频）";
        }
        long limit = maxBytesOf(kind);
        if (file.getSize() > limit) {
            return kind.label() + "文件不能超过 " + (limit / MIB) + "MB";
        }
        byte[] header = readHeader(file);
        if (!MediaMagic.consistent(extension, header)) {
            return "文件内容与扩展名不符，可能经过伪装";
        }
        String damaged = detectDamage(file, kind, extension);
        if (damaged != null) {
            return damaged;
        }
        return null;
    }

    /** 取上传文件的媒体类型；扩展名不受支持时返回 {@code null} */
    public MediaKind kindOf(MultipartFile file) {
        return file == null ? null : MediaKind.ofFileName(file.getOriginalFilename());
    }

    /**
     * 落盘后的完整性复核：抽取阶段真正读文件之前再确认一次，
     * 避免上传到落盘之间文件被截断却仍进入耗时很长的抽取流程。
     *
     * @return 错误文案；可继续处理返回 {@code null}
     */
    public String validateStored(Path file, MediaKind kind) {
        if (file == null || !Files.isReadable(file)) {
            return "媒体文件不存在或不可读，请重新上传";
        }
        try {
            if (Files.size(file) == 0) {
                return "媒体文件内容为空，请重新上传";
            }
        } catch (IOException e) {
            return "媒体文件无法读取，请重新上传";
        }
        if (kind == MediaKind.AUDIO || kind == MediaKind.VIDEO) {
            return probeDamage(file, kind);
        }
        return null;
    }

    private String detectDamage(MultipartFile file, MediaKind kind, String extension) {
        if (kind == MediaKind.IMAGE) {
            return detectImageDamage(file, extension);
        }
        // 音视频的上传态只有 MultipartFile，尚未落盘；这里不做探测，
        // 交给落盘后的 validateStored 用 ffprobe 判定，避免对临时流做无意义的探测
        return null;
    }

    /**
     * 图片试解码。ImageIO 没有对应 reader 的格式（HEIC、WEBP 等）直接跳过：
     * 没有 reader 不等于文件损坏，误判为损坏比不校验更糟。
     */
    private String detectImageDamage(MultipartFile file, String extension) {
        if (!hasImageReader(extension)) {
            return null;
        }
        byte[] bytes;
        try (InputStream input = file.getInputStream()) {
            bytes = input.readAllBytes();
        } catch (IOException e) {
            return "图片文件无法读取，请重新上传";
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                return "图片文件已损坏，无法解析";
            }
        } catch (Exception e) {
            log.debug("图片解码失败（{}）：{}", extension, e.getMessage());
            return "图片文件已损坏，无法解析";
        }
        return null;
    }

    private String probeDamage(Path file, MediaKind kind) {
        if (ffmpegTool == null || !ffmpegTool.probeAvailable()) {
            // 没有 ffprobe 就无法判断损坏与否，放行给抽取器，抽取失败会收敛成明确状态
            return null;
        }
        try {
            ffmpegTool.probeSeconds(file);
            return null;
        } catch (MediaProcessException e) {
            log.debug("{} 探测失败：{}", kind.label(), e.getMessage());
            return kind.label() + "文件已损坏，无法解析";
        } catch (Exception e) {
            log.debug("{} 探测异常：{}", kind.label(), e.getMessage());
            return kind.label() + "文件已损坏，无法解析";
        }
    }

    private boolean hasImageReader(String extension) {
        Iterator<javax.imageio.ImageReader> readers = ImageIO.getImageReadersBySuffix(extension);
        return readers != null && readers.hasNext();
    }

    private byte[] readHeader(MultipartFile file) {
        byte[] header = new byte[MediaMagic.headerBytes()];
        try (InputStream input = file.getInputStream()) {
            int read = input.readNBytes(header, 0, header.length);
            if (read < header.length) {
                byte[] shorter = new byte[Math.max(read, 0)];
                System.arraycopy(header, 0, shorter, 0, shorter.length);
                return shorter;
            }
        } catch (IOException e) {
            log.debug("读取文件头失败：{}", e.getMessage());
            return new byte[0];
        }
        return header;
    }
}
