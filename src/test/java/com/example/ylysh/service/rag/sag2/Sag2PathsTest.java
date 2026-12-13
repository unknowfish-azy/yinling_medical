package com.example.ylysh.service.rag.sag2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SAG2 索引路径解析：正常、边界（空白 / 相对 / 绝对）与异常（非法字符 / 目录不可写回退）。
 */
class Sag2PathsTest {

    @TempDir
    Path tmp;

    private Path base() {
        return tmp.resolve("work");
    }

    private Path fallback() {
        return tmp.resolve("fallback");
    }

    @Test
    @DisplayName("未配置时落到 <工作目录>/data/sag2/sag2.db，且为绝对路径")
    void blankUsesDefaultUnderWorkDir() {
        Path resolved = Sag2Paths.resolve("", base(), fallback());

        assertEquals(base().toAbsolutePath().normalize().resolve(Sag2Paths.DEFAULT_RELATIVE), resolved);
        assertTrue(resolved.isAbsolute());
        assertTrue(Files.isDirectory(resolved.getParent()), "父目录应被自动创建");
    }

    @Test
    @DisplayName("null 与纯空白等价于未配置")
    void nullAndBlankAreTreatedAsUnset() {
        Path expected = base().toAbsolutePath().normalize().resolve(Sag2Paths.DEFAULT_RELATIVE);

        assertEquals(expected, Sag2Paths.resolve(null, base(), fallback()));
        assertEquals(expected, Sag2Paths.resolve("   ", base(), fallback()));
    }

    @Test
    @DisplayName("相对路径按工作目录展开，不依赖配置里拼 user.dir")
    void relativePathIsResolvedAgainstWorkDir() {
        Path resolved = Sag2Paths.resolve("data/custom/index.db", base(), fallback());

        assertEquals(base().toAbsolutePath().normalize().resolve("data/custom/index.db"), resolved);
    }

    @Test
    @DisplayName("绝对路径原样使用（Windows / macOS / Linux 均由 JDK 处理分隔符）")
    void absolutePathIsKept() {
        Path absolute = tmp.resolve("abs/sag2.db").toAbsolutePath();

        assertEquals(absolute.normalize(), Sag2Paths.resolve(absolute.toString(), base(), fallback()));
    }

    @Test
    @DisplayName("非法路径字符不抛异常，回落到默认路径")
    void illegalPathFallsBackToDefault() {
        Path resolved = Sag2Paths.resolve("bad\u0000name.db", base(), fallback());

        assertEquals(base().toAbsolutePath().normalize().resolve(Sag2Paths.DEFAULT_RELATIVE), resolved);
    }

    @Test
    @DisplayName("目标目录不可写时回退到兜底目录，保证调用方拿得到可用路径")
    void unwritableParentFallsBack() throws IOException {
        // 用一个普通文件当工作目录：在其下建子目录必然失败
        Path blocked = tmp.resolve("not-a-dir");
        Files.writeString(blocked, "x");

        Path resolved = Sag2Paths.resolve("", blocked, fallback());

        assertEquals(fallback().toAbsolutePath().normalize().resolve(Sag2Paths.FALLBACK_FILE), resolved);
        assertTrue(Files.isDirectory(resolved.getParent()));
    }

    @Test
    @DisplayName("生产入口基于 user.dir 与 java.io.tmpdir，返回可用绝对路径")
    void productionEntryReturnsUsablePath() {
        Path resolved = Sag2Paths.resolve("");

        assertTrue(resolved.isAbsolute());
        assertTrue(Files.isDirectory(resolved.getParent()));
        assertTrue(resolved.getFileName().toString().endsWith(".db"));
    }
}