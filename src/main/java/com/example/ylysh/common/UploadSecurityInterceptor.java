package com.example.ylysh.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
 */
@Component
public class UploadSecurityInterceptor implements HandlerInterceptor {

    private static final long MAX_SIZE_BYTES = 20L * 1024 * 1024;
    private static final int MAGIC_BYTES = 16;

    private static final Set<String> IMAGE_EXT = Set.of("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif");
    private static final Set<String> PDF_EXT = Set.of("pdf");
    private static final Set<String> DOC_EXT = Set.of("pdf", "doc", "docx", "xls", "xlsx", "txt");
    private static final Set<String> AUDIO_EXT = Set.of("mp3", "wav", "m4a", "ogg", "oga", "aac", "flac", "opus", "amr", "pcm");

    /** 路径关键字 → 允许类型 */
    private static final Map<String, Set<String>> POLICY = Map.of(
            "audio", AUDIO_EXT,
            "image", IMAGE_EXT,
            "doc", DOC_EXT);

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!(request instanceof MultipartHttpServletRequest multipartRequest)) {
            return true;
        }
        Set<String> allowed = allowedExtensions(request.getRequestURI());
        for (String name : multipartRequest.getFileMap().keySet()) {
            MultipartFile file = multipartRequest.getFile(name);
            if (file == null) {
                continue;
            }
            String error = validate(file, allowed);
            if (error != null) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":400,\"message\":\"" + error + "\",\"data\":null}");
                return false;
            }
        }
        return true;
    }

    private Set<String> allowedExtensions(String uri) {
        String lower = uri.toLowerCase(Locale.ROOT);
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

    private String validate(MultipartFile file, Set<String> allowed) {
        if (file.isEmpty()) {
            return "上传文件不能为空";
        }
        if (file.getSize() > MAX_SIZE_BYTES) {
            return "上传文件不能超过 20MB";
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
        if (magic != null && !magic.equalsIgnoreCase(ext)) {
            return "文件内容与扩展名不符，可能经过伪装";
        }
        return null;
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
            return null;
        }
        if (startsWith(header, new int[]{0x4F, 0x67, 0x67, 0x53})) {
            return "ogg";
        }
        if (startsWith(header, new int[]{0x23, 0x21, 0x41, 0x4D, 0x52})) {
            return "amr";
        }
        if (containsFtyp(header)) {
            String brand = new String(header, 8, Math.min(4, header.length - 8));
            if (brand != null && brand.toLowerCase(Locale.ROOT).startsWith("m4a")) {
                return "m4a";
            }
            if (brand != null && brand.toLowerCase(Locale.ROOT).startsWith("heic")) {
                return "heic";
            }
            return null;
        }
        return null;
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
