package com.example.ylysh.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Stream;

/**
 * 静态资源清理：每天定时删除超过保留期的确认录音、服药照片与 TTS 音频，
 * 避免长期运行后临时目录无限膨胀。数据库记录保留，图片/音频缺失时接口按 404 处理。
 */
@Slf4j
@Service
public class StorageCleanupService {

    /** 媒体文件保留天数 */
    private static final int RETENTION_DAYS = 30;

    private final Path voiceRoot;
    private final Path ttsRoot;

    public StorageCleanupService(@Value("${voice.upload-dir:}") String uploadDir,
                                 @Value("${huawei.cloud.tts.output-dir:}") String ttsOutputDir) {
        this.voiceRoot = uploadDir == null || uploadDir.isBlank()
                ? Paths.get(System.getProperty("java.io.tmpdir"), "voice")
                : Paths.get(uploadDir);
        this.ttsRoot = ttsOutputDir == null || ttsOutputDir.isBlank()
                ? Paths.get(System.getProperty("java.io.tmpdir"), "tts")
                : Paths.get(ttsOutputDir);
    }

    /** 每天 03:10 清理一次 */
    @Scheduled(cron = "0 10 3 * * ?")
    public void cleanExpiredFiles() {
        Instant deadline = Instant.now().minus(RETENTION_DAYS, ChronoUnit.DAYS);
        int voiceDeleted = cleanDirectory(voiceRoot, deadline);
        int ttsDeleted = cleanDirectory(ttsRoot, deadline);
        if (voiceDeleted + ttsDeleted > 0) {
            log.info("静态资源清理完成：录音/照片 {} 个，TTS 音频 {} 个（保留 {} 天）",
                    voiceDeleted, ttsDeleted, RETENTION_DAYS);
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
                    log.warn("删除过期文件失败：{}", path, e);
                }
            }
        } catch (IOException e) {
            log.warn("遍历静态资源目录失败：{}", root, e);
        }
        return deleted;
    }
}
