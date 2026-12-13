package com.example.ylysh.agent;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 提示词正文的加载器：正文放在 {@code classpath:prompts/*.md}，代码只保留版本号与变更记录。
 * <p>
 * 把提示词从 Java 字面量里搬出来有两个原因：一是评审能直接看到完整提示词而不必在源码里翻，
 * 二是后续做在线编辑/灰度时只需要替换资源目录，不必改代码。
 * <p>
 * 读取失败选择快速失败：提示词缺失意味着模型行为不可预期，宁可启动报错也不要静默降级成别的措辞。
 * 文件按 UTF-8 读取，且<b>保留结尾换行</b>——{@code system(pageTitle)} 会在正文后直接追加页面提示。
 */
public final class PromptText {

    private PromptText() {
    }

    /**
     * 读取一份提示词正文。
     *
     * @param file {@code prompts/} 下的文件名
     * @return 文件正文（原样，含结尾换行）
     */
    public static String load(String file) {
        try (InputStream in = PromptText.class.getResourceAsStream("/prompts/" + file)) {
            if (in == null) {
                throw new IllegalStateException("缺少提示词文件 classpath:prompts/" + file);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取提示词失败：prompts/" + file, e);
        }
    }
}
