package com.example.ylysh.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.InputStream;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 统一上传安全校验：扩展名白名单 + 文件头 Magic 一致性 + 体积上限。
 * <p>
 * 覆盖所有 multipart 接口，补齐此前仅 {@code AgentController.image} 做 contentType 判断的缺口，
 * 阻止可执行/脚本文件伪装上传，以及扩展名与真实内容不符的绕过。
 * <p>
 * 多模态知识素材（{@code /knowledge/media}）走<b>独立策略</b>：允许视频扩展名，体积上限放宽到
 * {@code MAX_MEDIA_SIZE_BYTES}。其余路径的行为完全不变（仍 20MB、仍走原白名单），
 * 病例上传、OCR、语音接口不受影响。
 */
@Component
public class UploadSecurityInterceptor implements HandlerInterceptor {

    private static final long MAX_SIZE_BYTES = 20L * 1024 * 1024;
    private static final int MAGIC_BYTES = 16;

    /** 媒体上传路径关键字：只有它才放行视频与 200MB 上限 */
    private static final String MEDIA_PATH = "/knowledge/media";

    private static final Set<String> IMAGE_EXT = Set.of("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif");
    private static final Set<String> PDF_EXT = Set.of("pdf");
    private static final Set<String> DOC_EXT = Set.of("pdf", "doc", "docx", "xls", "xlsx", "txt");
    private static final Set<String> AUDIO_EXT = Set.of("mp3", "wav", "m4a", "ogg", "oga", "aac", "flac", "opus", "amr", "pcm");
    private static final Set<String> VIDEO_EXT = Set.of("mp4", "mov", "m4v", "webm", "mkv", "avi", "flv");

    /** 媒体策略：图片 + 音频 + 视频全集 */
    private static final Set<String> MEDIA_EXT = union(IMAGE_EXT, AUDIO_EXT, VIDEO_EXT);

    /**
     * 文件头与扩展名的兼容表：同一容器家族允许互相声明。
     * 例如 ftyp brand 为 isom 的文件既可能是 .mp4 也可能是 .mov/m4v，
     * 强行要求完全相等会把合法文件误判为伪装。
     */
    private static final Map<String, Set<String>> MAGIC_COMPATIBLE = Map.of(
            "jpg", Set.of("jpg"),
            "jpeg", Set.of("jpg", "jpeg"),
            "heic", Set.of("heic", "heif"),
            "heif", Set.of("heic", "heif"),
            "mp4", Set.of("mp4", "m4v", "mov"),
            "m4v", Set.of("mp4", "m4v", "mov"),
            "mov", Set.of("mp4", "m4v", "mov"),
            "m4a", Set.of("m4a", "mp4"),
            "webm", Set.of("webm", "mkv"),
            "mkv", Set.of("webm", "mkv"));

    /** 路径关键字 → 允许类型 */
    private static final Map<String, Set<String>> POLICY = Map.of(
            "audio", AUDIO_EXT,
            "image", IMAGE_EXT,
            "doc", DOC_EXT,
            "media", MEDIA_EXT);

    /** 媒体素材体积上限：视频天然比图片大得多，单独放宽 */
    @Value("${care.multimodal.max-video-bytes:209715200}")
    private long maxMediaSizeBytes = 200L * 1024 * 1024;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!(request instanceof MultipartHttpServletRequest multipartRequest)) {
            return true;
        }
        String uri = request.getRequestURI();
        Set<String> allowed = allowedExtensions(uri);
        long maxBytes = maxBytesOf(uri);
        for (String name : multipartRequest.getFileMap().keySet()) {
            MultipartFile file = multipartRequest.getFile(name);
            if (file == null) {
                continue;
            }
            String error = validate(file, allowed, maxBytes);
            if (error != null) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":400,\"message\":\"" + error + "\",\"data\":null}");
                return false;
            }
        }
        return true;
    }

    private boolean isMediaPath(String uri) {
        return uri != null && uri.toLowerCase(Locale.ROOT).contains(MEDIA_PATH);
    }

    private long maxBytesOf(String uri) {
        if (!isMediaPath(uri)) {
            return MAX_SIZE_BYTES;
        }
        return maxMediaSizeBytes > 0 ? maxMediaSizeBytes : 200L * 1024 * 1024;
    }

    private Set<String> allowedExtensions(String uri) {
        String lower = uri == null ? "" : uri.toLowerCase(Locale.ROOT);
        if (lower.contains(MEDIA_PATH)) {
            return POLICY.get("media");
        }
        if (lower.contains("/voice") || lower.contains("/asr")) {
            return POLICY.get("audio");
        }
        if (lower.contains("/family/cases") || lower.contains("/evidence")) {
            return POLICY.get("doc");
        }
        if (lower.contains("/ocr") || lower.contains("/agent/image")) {
            return POLICY.get("image");
        }
        Set<String> merged = new LinkedHashSet<>();
        merged.addAll(IMAGE_EXT);
        merged.addAll(PDF_EXT);
        merged.addAll(AUDIO_EXT);
        return merged;
    }

    private String validate(MultipartFile file, Set<String> allowed, long maxBytes) {
        if (file.isEmpty()) {
            return "上传文件不能为空";
        }
        if (file.getSize() > maxBytes) {
            return "上传文件不能超过 " + (maxBytes / (1024 * 1024)) + "MB";
        }
        String original = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        int dot = original.lastIndexOf('.');
        if (dot < 0) {
            return "上传文件必须带有合法扩展名";
        }
        String ext = original.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!allowed.contains(ext)) {
            return "不支持的文件类型：" + ext;
        }
        String magic = detectMagic(file);
        if (magic != null && !compatible(magic, ext)) {
            return "文件内容与扩展名不符，可能经过伪装";
        }
        return null;
    }

    /** 文件头与扩展名是否兼容；未登记的组合按「完全相等」判定，保持升级前行为 */
    private boolean compatible(String magic, String ext) {
        if (magic.equalsIgnoreCase(ext)) {
            return true;
        }
        Set<String> accepted = MAGIC_COMPATIBLE.get(ext);
        return accepted != null && accepted.contains(magic.toLowerCase(Locale.ROOT));
    }

    /** 识别常见文件头；无法识别时返回 null（按扩展名白名单放行） */
    private String detectMagic(MultipartFile file) {
        byte[] header = new byte[MAGIC_BYTES];
        try (InputStream in = file.getInputStream()) {
            int read = in.read(header);
            if (read < 4) {
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        if (matches(header, 0xFF, 0xD8)) {
            return "jpg";
        }
        if (startsWith(header, new int[]{0x89, 0x50, 0x4E, 0x47})) {
            return "png";
        }
        if (startsWith(header, new int[]{0x47, 0x49, 0x46, 0x38})) {
            return "gif";
        }
        if (startsWith(header, new int[]{0x42, 0x4D})) {
            return "bmp";
        }
        if (startsWith(header, new int[]{0x25, 0x50, 0x44, 0x46})) {
            return "pdf";
        }
        if (startsWith(header, new int[]{0x49, 0x44, 0x33})
                || (header[0] == (byte) 0xFF && (header[1] & 0xE0) == 0xE0)) {
            return "mp3";
        }
        if (startsWith(header, new int[]{0x52, 0x49, 0x46, 0x46})) {
            String tag = new String(header, 8, Math.min(4, header.length - 8));
            if ("WAVE".equals(tag)) {
                return "wav";
            }
            if ("WEBP".equals(tag)) {
                return "webp";
            }
            if ("MVPN".equals(tag)) {
                return "webm";
            }
            if ("AVI ".equals(tag)) {
                return "avi";
            }
            return null;
        }
        if (startsWith(header, new int[]{0x4F, 0x67, 0x67, 0x53})) {
            return "ogg";
        }
        if (startsWith(header, new int[]{0x23, 0x21, 0x41, 0x4D, 0x52})) {
            return "amr";
        }
        // EBML 容器：webm 与 mkv 共用同一个文件头
        if (startsWith(header, new int[]{0x1A, 0x45, 0xDF, 0xA3})) {
            return "webm";
        }
        if (containsFtyp(header)) {
            String brand = new String(header, 8, Math.min(4, header.length - 8));
            String normalized = brand == null ? "" : brand.toLowerCase(Locale.ROOT);
            if (normalized.startsWith("m4a") || normalized.startsWith("mp4a")) {
                return "m4a";
            }
            if (normalized.startsWith("heic") || normalized.startsWith("heix")
                    || normalized.startsWith("mif1")) {
                return "heic";
            }
            if (normalized.startsWith("m4v")) {
                return "m4v";
            }
            if (normalized.startsWith("qt")) {
                return "mov";
            }
            // isom / iso2 / mp41 / mp42 / avc1 / dash 等均为标准 MP4 brand
            return "mp4";
        }
        return null;
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        Set<String> merged = new LinkedHashSet<>();
        for (Set<String> set : sets) {
            merged.addAll(set);
        }
        return Set.copyOf(merged);
    }

    private boolean matches(byte[] header, int first, int second) {
        return (header[0] & 0xFF) == first && (header[1] & 0xFF) == second;
    }

    private boolean startsWith(byte[] header, int[] prefix) {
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

    private boolean containsFtyp(byte[] header) {
        if (header.length < 12) {
            return false;
        }
        return header[4] == 0x66 && header[5] == 0x74 && header[6] == 0x79 && header[7] == 0x70;
    }
}
