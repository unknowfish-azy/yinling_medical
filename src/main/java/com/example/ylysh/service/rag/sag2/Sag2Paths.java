package com.example.ylysh.service.rag.sag2;

import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * SAG2 索引库路径解析：跨平台、可兜底。
 * <p>
 * 规则（与 Spring 的占位符解析解耦，避免在字段默认值里写 {@code ${user.dir}} 这类不会被解析的字面量）：
 * <ol>
 *   <li>配置了 {@code care.sag2.index-path}：绝对路径原样使用，相对路径按 JVM 工作目录展开；</li>
 *   <li>未配置或配置非法：使用 {@code <工作目录>/data/sag2/sag2.db}；</li>
 *   <li>目标目录无法创建或不可写：回退到 {@code <java.io.tmpdir>/ylysh-sag2/sag2.db}，只告警不抛错。</li>
 * </ol>
 * 全程使用 {@link Paths}/{@link Path#resolve} 拼接，Windows、macOS、Linux 的分隔符差异由 JDK 处理。
 */
@Slf4j
public final class Sag2Paths {

    /** 默认相对路径；刻意放在工作目录的 data/ 下，运行时不再往 src/main/resources 里写文件 */
    public static final String DEFAULT_RELATIVE = "data/sag2/sag2.db";
    /** 兜底目录（位于系统临时目录下） */
    static final String FALLBACK_DIR = "ylysh-sag2";
    /** 兜底文件名 */
    static final String FALLBACK_FILE = "sag2.db";

    private Sag2Paths() {
    }

    /** 生产环境入口：工作目录 + 系统临时目录 */
    public static Path resolve(String configured) {
        Path base = Paths.get(System.getProperty("user.dir", "."));
        Path fallbackDir = Paths.get(System.getProperty("java.io.tmpdir", ".")).resolve(FALLBACK_DIR);
        return resolve(configured, base, fallbackDir);
    }

    /**
     * 可注入基准目录的解析实现，便于覆盖正常 / 边界 / 异常三类场景。
     *
     * @param configured  配置值，可空
     * @param baseDir     工作目录（相对路径的基准）
     * @param fallbackDir 兜底目录
     * @return 绝对且规范化的文件路径；即使目录不可写也不抛错，保证调用方不因路径问题启动失败
     */
    static Path resolve(String configured, Path baseDir, Path fallbackDir) {
        Path base = baseDir.toAbsolutePath().normalize();
        Path candidate = parse(configured, base);
        if (candidate == null) {
            candidate = base.resolve(DEFAULT_RELATIVE).toAbsolutePath().normalize();
        }
        if (ensureParent(candidate)) {
            return candidate;
        }
        Path fallback = fallbackDir.toAbsolutePath().normalize().resolve(FALLBACK_FILE);
        if (ensureParent(fallback)) {
            log.warn("SAG2 索引目录不可写，回退到临时目录：{}（原路径 {}）", fallback, candidate);
            return fallback;
        }
        // 两处都不可写：保留原路径交给上层记录错误，不在这里吞掉成「看似成功」
        log.warn("SAG2 索引目录与回退目录均不可用，沿用原路径：{}", candidate);
        return candidate;
    }

    /** 解析配置值；空白返回 null（走默认），非法路径告警后返回 null */
    private static Path parse(String configured, Path base) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        String raw = configured.trim();
        try {
            Path path = Paths.get(raw);
            return (path.isAbsolute() ? path : base.resolve(path)).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            log.warn("SAG2 索引路径非法，改用默认路径：{}（{}）", raw, e.getMessage());
            return null;
        }
    }

    private static boolean ensureParent(Path file) {
        Path parent = file.getParent();
        if (parent == null) {
            return false;
        }
        try {
            Files.createDirectories(parent);
            return Files.isWritable(parent);
        } catch (Exception e) {
            return false;
        }
    }
}