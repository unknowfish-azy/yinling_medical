package com.example.ylysh.service.multimodal;

/**
 * 媒体知识切片：多模态检索的最小召回单元。
 * <p>
 * 与文本侧的 {@code KnowledgeChunk} 同构，但元数据换成了媒体特有的溯源字段：
 * 文本切片能标注「来源文献 + 发布机构」，媒体切片能标注「哪个文件 + 哪个时间点」。
 * 这两个字段必须随切片一起进向量库——召回什么就能标注什么，回答里才能写
 * 「这段内容来自 术后宣教.mp4 的 00:05 画面」。
 *
 * @param key         切片唯一键（资产 ID + 序号）
 * @param assetId     所属媒体资产 ID
 * @param fileName    原始文件名，进向量文本与溯源展示
 * @param kind        媒体类型
 * @param locator     位置描述：图片为「整图」，音视频为时间码
 * @param content     切片正文
 * @param contentHash 正文哈希，用于「内容没变就复用旧向量」
 */
public record MediaChunk(String key, Long assetId, String fileName, MediaKind kind,
                         String locator, String content, String contentHash) {

    public MediaChunk {
        key = key == null ? "" : key.trim();
        fileName = fileName == null || fileName.isBlank() ? "未命名媒体" : fileName.trim();
        locator = locator == null ? "" : locator.trim();
        content = content == null ? "" : content.trim();
        contentHash = contentHash == null ? "" : contentHash;
    }

    /**
     * 向量化文本：文件名进向量，避免「只记得是哪个视频里的内容」时召不回。
     * 与 {@code KnowledgeChunk.text()} 把标题拼进向量是同一思路。
     */
    public String text() {
        return fileName + "。" + content;
    }

    /** 构造切片并计算内容哈希；哈希基于 {@link #text()}，与向量复用判定口径一致 */
    public static MediaChunk of(String key, Long assetId, String fileName, MediaKind kind,
                                String locator, String content) {
        MediaChunk chunk = new MediaChunk(key, assetId, fileName, kind, locator, content, "");
        return new MediaChunk(chunk.key(), chunk.assetId(), chunk.fileName(), chunk.kind(),
                chunk.locator(), chunk.content(), MediaFiles.md5(chunk.text()));
    }
}
