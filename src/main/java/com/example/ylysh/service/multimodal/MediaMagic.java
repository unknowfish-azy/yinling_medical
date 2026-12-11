package com.example.ylysh.service.multimodal;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 文件头（Magic Number）识别：扩展名可被随意改写，文件头不能。
 * <p>
 * 只做「能否识别」与「是否与声明的扩展名一致」两件事，不解析文件内容——
 * 内容解析交给各抽取器，这里失败只能说明文件可疑或已损坏，不足以判断文件一定不可用。
 * <p>
 * 识别不出文件头时返回 {@code null}，调用方按扩展名白名单放行：
 * {@code pcm} 这类裸流格式本来就没有文件头，强求一致会误杀合法文件。
 */
public final class MediaMagic {

    /** 需要读取的头部字节数：足以覆盖 ftyp brand 与 RIFF 子类型 */
    private static final int HEADER_BYTES = 16;

    /**
     * 扩展名 → 可接受的识别结果。同一族格式共享文件头（如 mp4/m4v、ogg/oga/opus），
     * 反过来一个识别结果也可能被多个扩展名声明，单独一张表放不下，用分组表达。
     */
    private static final Map<String, Set<String>> COMPATIBLE = Map.ofEntries(
            Map.entry("jpg", Set.of("jpg")),
            Map.entry("jpeg", Set.of("jpg")),
            Map.entry("png", Set.of("png")),
            Map.entry("gif", Set.of("gif")),
            Map.entry("bmp", Set.of("bmp")),
            Map.entry("webp", Set.of("webp")),
            Map.entry("heic", Set.of("heic")),
            Map.entry("mp3", Set.of("mp3")),
            Map.entry("wav", Set.of("wav")),
            Map.entry("ogg", Set.of("ogg")),
            Map.entry("oga", Set.of("ogg")),
            Map.entry("opus", Set.of("ogg")),
            Map.entry("flac", Set.of("flac")),
            Map.entry("amr", Set.of("amr")),
            Map.entry("m4a", Set.of("m4a", "mp4")),
            Map.entry("aac", Set.of("aac", "m4a")),
            Map.entry("mp4", Set.of("mp4")),
            Map.entry("m4v", Set.of("mp4", "m4v")),
            Map.entry("mov", Set.of("mov", "mp4")),
            Map.entry("webm", Set.of("webm")),
            Map.entry("mkv", Set.of("webm")),
            Map.entry("avi", Set.of("avi")),
            Map.entry("flv", Set.of("flv")));

    private MediaMagic() {
    }

    /** 读取并判定文件头所需的字节数 */
    public static int headerBytes() {
        return HEADER_BYTES;
    }

    /**
     * 识别文件头。
     *
     * @param header 文件前 {@link #headerBytes()} 个字节，可短于该长度
     * @return 识别出的格式族名（如 {@code mp4}、{@code ogg}）；无法识别时返回 {@code null}
     */
    public static String detect(byte[] header) {
        if (header == null || header.length < 4) {
            return null;
        }
        if (startsWith(header, 0xFF, 0xD8, 0xFF)) {
            return "jpg";
        }
        if (startsWith(header, 0x89, 0x50, 0x4E, 0x47)) {
            return "png";
        }
        if (startsWith(header, 0x47, 0x49, 0x46, 0x38)) {
            return "gif";
        }
        if (startsWith(header, 0x42, 0x4D)) {
            return "bmp";
        }
        if (startsWith(header, 0x25, 0x50, 0x44, 0x46)) {
            return "pdf";
        }
        if (startsWith(header, 0x4F, 0x67, 0x67, 0x53)) {
            return "ogg";
        }
        if (startsWith(header, 0x66, 0x4C, 0x61, 0x43)) {
            return "flac";
        }
        if (startsWith(header, 0x23, 0x21, 0x41, 0x4D, 0x52)) {
            return "amr";
        }
        if (startsWith(header, 0x46, 0x4C, 0x56, 0x01)) {
            return "flv";
        }
        // Matroska / WebM 共用 EBML 容器头，两者内容结构一致，按同族处理
        if (startsWith(header, 0x1A, 0x45, 0xDF, 0xA3)) {
            return "webm";
        }
        if (startsWith(header, 0x52, 0x49, 0x46, 0x46) && header.length >= 12) {
            String tag = new String(header, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if ("WAVE".equals(tag)) {
                return "wav";
            }
            if ("WEBP".equals(tag)) {
                return "webp";
            }
            if ("AVI ".equals(tag)) {
                return "avi";
            }
            return null;
        }
        // ISO BMFF（mp4/mov/m4a/m4v/heic）统一以 ftyp 开头，靠 major brand 细分
        if (hasFtyp(header) && header.length >= 12) {
            String brand = new String(header, 8, 4, java.nio.charset.StandardCharsets.US_ASCII)
                    .toLowerCase(Locale.ROOT);
            if (brand.startsWith("qt")) {
                return "mov";
            }
            if (brand.startsWith("heic") || brand.startsWith("heix") || brand.startsWith("mif1")) {
                return "heic";
            }
            if (brand.startsWith("m4a") || brand.startsWith("mp4a")) {
                return "m4a";
            }
            if (brand.startsWith("m4v")) {
                return "m4v";
            }
            if (brand.startsWith("isom") || brand.startsWith("iso2") || brand.startsWith("mp41")
                    || brand.startsWith("mp42") || brand.startsWith("avc1") || brand.startsWith("dash")) {
                return "mp4";
            }
            return null;
        }
        if (startsWith(header, 0x49, 0x44, 0x33)) {
            return "mp3";
        }
        // MPEG 音频帧同步字：0xFF 后跟高 3 位为 1
        if ((header[0] & 0xFF) == 0xFF && (header[1] & 0xE0) == 0xE0) {
            // ADTS（裸 AAC）与 MP3 帧头同形，靠 layer 位区分：layer=00 为 ADTS
            int layer = (header[1] >> 1) & 0x03;
            return layer == 0 ? "aac" : "mp3";
        }
        return null;
    }

    /**
     * 声明的扩展名与实际文件头是否一致。
     * <p>
     * 文件头识别不出时一律视为一致：裸 PCM 等格式没有头，不能因此误判为伪装。
     *
     * @param extension 声明的扩展名（不含点号）
     * @param header    文件前若干字节
     */
    public static boolean consistent(String extension, byte[] header) {
        String detected = detect(header);
        if (detected == null) {
            return true;
        }
        if (extension == null || extension.isBlank()) {
            return false;
        }
        Set<String> accepted = COMPATIBLE.get(extension.trim().toLowerCase(Locale.ROOT));
        return accepted != null && accepted.contains(detected);
    }

    private static boolean startsWith(byte[] header, int... prefix) {
        if (header.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((header[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasFtyp(byte[] header) {
        return header.length >= 8
                && header[4] == 0x66 && header[5] == 0x74 && header[6] == 0x79 && header[7] == 0x70;
    }
}
