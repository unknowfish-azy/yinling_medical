package com.example.ylysh.security.vault;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 临时文件清理测试：按保留天数删除过期普通文件，未过期与开关关闭时不动。
 */
class CredentialTempCleanupTaskTest {

    @TempDir
    Path tempDir;

    private CredentialTempCleanupTask task(int retentionDays, List<String> directories) {
        KeyVaultCleanupProperties properties = new KeyVaultCleanupProperties();
        properties.setEnabled(true);
        properties.setRetentionDays(retentionDays);
        properties.setDirectories(directories);
        return new CredentialTempCleanupTask(properties);
    }

    @Test
    @DisplayName("超过保留天数的文件被删除，未过期的保留")
    void deletesOnlyExpiredFiles() throws Exception {
        Path expired = tempDir.resolve("old.txt");
        Path fresh = tempDir.resolve("new.txt");
        Files.writeString(expired, "expired");
        Files.writeString(fresh, "fresh");
        Files.setLastModifiedTime(expired,
                FileTime.from(Instant.now().minus(10, ChronoUnit.DAYS)));

        int deleted = task(7, List.of(tempDir.toString())).cleanExpiredFiles();

        assertThat(deleted).isEqualTo(1);
        assertThat(Files.exists(expired)).isFalse();
        assertThat(Files.exists(fresh)).isTrue();
    }

    @Test
    @DisplayName("清理目录不存在时安全返回 0")
    void missingDirectoryReturnsZero() {
        int deleted = task(7, List.of(tempDir.resolve("not-exists").toString()))
                .cleanExpiredFiles();
        assertThat(deleted).isZero();
    }

    @Test
    @DisplayName("开关关闭：不删除任何文件")
    void disabledDeletesNothing() throws Exception {
        Path expired = tempDir.resolve("old.txt");
        Files.writeString(expired, "expired");
        Files.setLastModifiedTime(expired,
                FileTime.from(Instant.now().minus(10, ChronoUnit.DAYS)));

        KeyVaultCleanupProperties properties = new KeyVaultCleanupProperties();
        properties.setEnabled(false);
        properties.setRetentionDays(7);
        properties.setDirectories(List.of(tempDir.toString()));

        int deleted = new CredentialTempCleanupTask(properties).cleanExpiredFiles();

        assertThat(deleted).isZero();
        assertThat(Files.exists(expired)).isTrue();
    }

    @Test
    @DisplayName("递归清理：子目录中的过期文件被删除，目录骨架保留")
    void recursesIntoSubdirectories() throws Exception {
        Path nested = tempDir.resolve("nested/deeper");
        Files.createDirectories(nested);
        Path expired = nested.resolve("old.txt");
        Files.writeString(expired, "expired");
        Files.setLastModifiedTime(expired,
                FileTime.from(Instant.now().minus(10, ChronoUnit.DAYS)));

        int deleted = task(7, List.of(tempDir.toString())).cleanExpiredFiles();

        assertThat(deleted).isEqualTo(1);
        assertThat(Files.exists(expired)).isFalse();
        assertThat(Files.isDirectory(nested)).isTrue();
    }

    @Test
    @DisplayName("未配置目录：仅清理 tmpdir 下 ylysh 白名单目录，不动其他应用目录")
    void defaultDirectoriesOnlyCleanWhitelistedTmpdirs() throws Exception {
        String original = System.getProperty("java.io.tmpdir");
        System.setProperty("java.io.tmpdir", tempDir.toString());
        try {
            Path whitelisted = tempDir.resolve("ylysh-temp");
            Path other = tempDir.resolve("other-app");
            Files.createDirectories(whitelisted);
            Files.createDirectories(other);
            Path expiredInWhitelist = whitelisted.resolve("old.txt");
            Path expiredOutside = other.resolve("old.txt");
            Files.writeString(expiredInWhitelist, "expired");
            Files.writeString(expiredOutside, "expired");
            FileTime old = FileTime.from(Instant.now().minus(10, ChronoUnit.DAYS));
            Files.setLastModifiedTime(expiredInWhitelist, old);
            Files.setLastModifiedTime(expiredOutside, old);

            int deleted = task(7, List.of()).cleanExpiredFiles();

            assertThat(deleted).isEqualTo(1);
            assertThat(Files.exists(expiredInWhitelist)).isFalse();
            assertThat(Files.exists(expiredOutside)).isTrue();
        } finally {
            System.setProperty("java.io.tmpdir", original);
        }
    }
}
