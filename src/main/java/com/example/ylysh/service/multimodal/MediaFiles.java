package com.example.ylysh.service.multimodal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.stream.Stream;

/**
 * 多模态链路共用的小工具：临时目录清理、异常原因提取、文案截断与内容哈希。
 * <p>
 * 抽出来是为了让三个抽取器与切片器保持同一套行为——尤其是「失败原因怎么写给管理端看」，
 * 各写各的很容易出现一处给原始堆栈、一处给中文提示的不一致。
 */
final class MediaFiles {

    private MediaFiles() {
    }

    /**
     * 递归删除临时目录。删除失败只记日志：临时文件残留由系统临时目录清理，
     * 不能因为清理失败把已经成功的抽取结果判成失败。
     */
    static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(MediaFiles::deleteQuietly);
        } catch (IOException ignored) {
            // 目录已被占用或不存在时放弃清理，不影响主流程
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 单个文件删不掉不阻断整体清理
        }
    }

    /** 异常原因：没有 message 时退回类名，避免给管理端展示一个空字符串 */
    static String reason(Throwable e) {
        if (e == null) {
            return "未知错误";
        }
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    /** 截断长文案：保留前缀并加省略号 */
    static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "…";
    }

    /**
     * 内容哈希（MD5 十六进制）。与 {@code KnowledgeVectorStore} 保持同一算法，
     * 这样「正文没变就复用旧向量」的判定口径在文本库与媒体库之间是一致的。
     */
    static String md5(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(digest.digest(
                    (text == null ? "" : text).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }
}
