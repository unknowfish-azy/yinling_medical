package com.example.ylysh.service.multimodal;

/**
 * 抽取出的一个内容片段：媒体文件里「某一段位置」上的文字。
 * <p>
 * 片段是溯源的最小粒度——切片可以跨片段合并，但每片会记下自己覆盖了哪些 locator，
 * 回答里才能标注「这段话来自 xxx.mp4 的 00:05 画面」。
 *
 * @param index   片段序号，从 0 开始
 * @param locator 位置描述：图片为「整图」，音频/视频为时间码（如 {@code 00:05 画面}）
 * @param text    该位置抽取到的文字
 */
public record MediaSegment(int index, String locator, String text) {

    public MediaSegment {
        locator = locator == null ? "" : locator.trim();
        text = text == null ? "" : text.trim();
    }

    /** 是否有实际内容；空片段不进切片，避免生成只有时间码的空条目 */
    public boolean hasText() {
        return !text.isBlank();
    }
}
