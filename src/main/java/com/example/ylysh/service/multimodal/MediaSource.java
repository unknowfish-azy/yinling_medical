package com.example.ylysh.service.multimodal;

import java.nio.file.Path;

/**
 * 抽取器的输入：一次待处理的媒体文件。
 * <p>
 * 刻意只带抽取真正需要的字段（落盘路径、文件名、类型），不带数据库实体，
 * 让抽取器可以在不依赖持久层的情况下单独测试。
 *
 * @param assetId  资产 ID，用于切片溯源；测试时可传 {@code null}
 * @param title    管理端填写的标题，可为空
 * @param fileName 原始文件名，进向量文本与溯源展示
 * @param file     落盘后的文件路径
 * @param kind     媒体类型
 */
public record MediaSource(Long assetId, String title, String fileName, Path file, MediaKind kind) {

    public MediaSource {
        fileName = fileName == null || fileName.isBlank() ? "未命名媒体" : fileName.trim();
        title = title == null ? "" : title.trim();
    }
}
