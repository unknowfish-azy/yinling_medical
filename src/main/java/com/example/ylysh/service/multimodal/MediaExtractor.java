package com.example.ylysh.service.multimodal;

/**
 * 媒体内容抽取器：把一个媒体文件变成可供检索的文本片段。
 * <p>
 * 三种媒体类型各有一个实现（图片走 OCR、音频走 ASR、视频走抽帧 OCR + 音轨 ASR），
 * 统一由 {@code MediaAssetService} 按 {@link MediaKind} 分派。
 * <p>
 * 实现约定：<b>不抛异常</b>。所有失败（能力未配置、解析失败、内容为空、超时）
 * 都收敛成 {@link MediaExtractResult} 的状态与原因，由上层决定写什么状态、给管理端看什么提示。
 * 这样新增一种抽取器时不会因为漏 catch 把整个入库流程打断。
 */
public interface MediaExtractor {

    /** 本抽取器负责的媒体类型 */
    MediaKind kind();

    /** 抽取器标识，写进资产记录，便于排查是哪条链路产出的内容 */
    String name();

    /**
     * 抽取内容。
     *
     * @param source 待处理的媒体文件
     * @return 抽取结果；任何失败都以结果状态表达，不抛异常
     */
    MediaExtractResult extract(MediaSource source);
}
