package com.example.ylysh.service.multimodal;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 多模态知识素材的媒体类型。
 * <p>
 * 类型是「扩展名 + 文件头」双重判定的结果：扩展名决定走哪条抽取链路，
 * 文件头决定这个扩展名是否可信（见 {@link MediaAssetValidator}）。
 * 未登记的扩展名一律不接入，交给上层返回明确的不支持提示，而不是当成未知文件静默入库。
 */
public enum MediaKind {

    IMAGE("图片", Set.of("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic")),

    AUDIO("音频", Set.of("mp3", "wav", "m4a", "aac", "ogg", "oga", "flac", "opus", "amr", "pcm")),

    VIDEO("视频", Set.of("mp4", "mov", "m4v", "webm", "mkv", "avi", "flv"));

    private final String label;
    private final Set<String> extensions;

    MediaKind(String label, Set<String> extensions) {
        this.label = label;
        this.extensions = Set.copyOf(extensions);
    }

    /** 面向用户的中文类型名，用于错误文案与溯源标注 */
    public String label() {
        return label;
    }

    public Set<String> extensions() {
        return extensions;
    }

    /** 全部受支持的扩展名（不含点号） */
    public static Set<String> allExtensions() {
        Set<String> all = new LinkedHashSet<>();
        for (MediaKind kind : values()) {
            all.addAll(kind.extensions);
        }
        return all;
    }

    /**
     * 按扩展名判定媒体类型。
     *
     * @param extension 扩展名，带不带点号、大小写均可；为空或未登记时返回 {@code null}
     */
    public static MediaKind ofExtension(String extension) {
        if (extension == null) {
            return null;
        }
        String trimmed = extension.trim().toLowerCase(Locale.ROOT);
        String normalized = trimmed.startsWith(".") ? trimmed.substring(1) : trimmed;
        if (normalized.isEmpty()) {
            return null;
        }
        return Arrays.stream(values())
                .filter(kind -> kind.extensions.contains(normalized))
                .findFirst()
                .orElse(null);
    }

    /** 从文件名取扩展名并判定类型；文件名无扩展名时返回 {@code null} */
    public static MediaKind ofFileName(String fileName) {
        return ofExtension(extensionOf(fileName));
    }

    /**
     * 按枚举名判定类型（大小写不敏感）。库里持久化的是 {@link #name()}，
     * 与扩展名不是一回事，读回来时必须走这个方法而不是 {@link #ofExtension(String)}。
     *
     * @param name 枚举名；为空或未登记时返回 {@code null}
     */
    public static MediaKind ofName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String normalized = name.trim().toUpperCase(Locale.ROOT);
        for (MediaKind kind : values()) {
            if (kind.name().equals(normalized)) {
                return kind;
            }
        }
        return null;
    }

    /**
     * 取扩展名（不含点号）。文件名里带目录片段时只认最后一段，
     * 避免 {@code ../../evil.mp4} 这类路径把扩展名判定带偏。
     */
    public static String extensionOf(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "";
        }
        String name = fileName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return extension.matches("[a-z0-9]{1,5}") ? extension : "";
    }
}
