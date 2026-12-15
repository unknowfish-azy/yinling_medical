package com.example.ylysh.security.vault;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Stream;

/**
 * 密钥相关临时文件定期清理：仅删除白名单目录中超过保留期的普通文件。
 * <p>
 * 默认清理 {@code java.io.tmpdir} 下的 ylysh 临时/导出/缓存目录；
 * 生产可通过 {@code security.key-vault.cleanup.directories} 显式指定。
 * 不新增明文落盘，删除即消除残留。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
public class CredentialTempCleanupTask {

    /**
     * 未显式配置目录时的默认清理目标（位于系统临时目录下）。
     * <p>与代码实际落盘位置保持一致：语音识别 voice、语音合成 tts、多媒体 media、
     * 图谱库 ylysh-sag2。历史默认值 ylysh-temp/ylysh-export/ylysh-cache 并不存在，会导致任务空转。
     */
    private static final List<String> DEFAULT_DIRECTORIES =
            List.of("voice", "tts", "media", "ylysh-sag2");

    /** 系统临时目录根下、由业务代码直接创建的临时文件前缀（Files.createTempFile/createTempDirectory） */
    private static final List<String> DEFAULT_FILE_PREFIXES =
            List.of("voice-command-", "media-audio-", "media-video-", "media-ffmpeg-", "cloud-probe-");

    private final KeyVaultCleanupProperties properties;

    @Scheduled(cron = "${security.key-vault.cleanup.cron}")
    public int cleanExpiredFiles() {
        if (!properties.isEnabled()) {
            return 0;
        }
        Instant deadline = Instant.now().minus(properties.getRetentionDays(), ChronoUnit.DAYS);
        int deleted = 0;
        for (Path root : resolveRoots()) {
            deleted += cleanDirectory(root, deadline);
        }
        deleted += cleanRootTempFiles(deadline);
        if (deleted > 0) {
            log.info("密钥临时文件清理完成：删除 {} 个超过 {} 天的文件", deleted, properties.getRetentionDays());
        }
        return deleted;
    }

    private List<Path> resolveRoots() {
        List<String> configured = properties.getDirectories();
        if (configured == null || configured.isEmpty()) {
            Path tmp = Paths.get(System.getProperty("java.io.tmpdir"));
            return DEFAULT_DIRECTORIES.stream().map(tmp::resolve).toList();
        }
        return configured.stream().filter(d -> d != null && !d.isBlank())
                .map(Paths::get).toList();
    }

    /** 清理系统临时目录根下、匹配业务前缀且过期的散落临时文件 */
    private int cleanRootTempFiles(Instant deadline) {
        Path tmp = Paths.get(System.getProperty("java.io.tmpdir"));
        if (!Files.isDirectory(tmp)) {
            return 0;
        }
        int deleted = 0;
        try (Stream<Path> paths = Files.list(tmp)) {
            List<Path> expired = paths.filter(Files::isRegularFile)
                    .filter(path -> DEFAULT_FILE_PREFIXES.stream()
                            .anyMatch(prefix -> path.getFileName().toString().startsWith(prefix)))
                    .filter(path -> isExpired(path, deadline))
                    .toList();
            for (Path path : expired) {
                try {
                    Files.deleteIfExists(path);
                    deleted++;
                } catch (IOException e) {
                    log.warn("删除过期临时文件失败：{}", path, e);
                }
            }
        } catch (IOException e) {
            log.warn("遍历系统临时目录失败：{}", tmp, e);
        }
        return deleted;
    }

    private boolean isExpired(Path path, Instant deadline) {
        try {
            return Files.getLastModifiedTime(path).toInstant().isBefore(deadline);
        } catch (IOException e) {
            return false;
        }
    }

    private int cleanDirectory(Path root, Instant deadline) {
        if (root == null || !Files.isDirectory(root)) {
            return 0;
        }
        int deleted = 0;
        try (Stream<Path> paths = Files.walk(root)) {
            List<Path> expired = paths.filter(Files::isRegularFile)
                    .filter(path -> {
                        try {
                            return Files.getLastModifiedTime(path).toInstant().isBefore(deadline);
                        } catch (IOException e) {
                            return false;
                        }
                    })
                    .toList();
            for (Path path : expired) {
                try {
                    Files.deleteIfExists(path);
                    deleted++;
                } catch (IOException e) {
                    log.warn("删除过期临时文件失败：{}", path, e);
                }
            }
        } catch (IOException e) {
            log.warn("遍历临时文件目录失败：{}", root, e);
        }
        return deleted;
    }
}
