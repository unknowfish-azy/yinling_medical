package com.example.ylysh.service.multimodal;

/**
 * 媒体时间码格式化：溯源要能指回「哪个文件的哪一段」，时间码就是这个「哪一段」。
 * <p>
 * 统一用 {@code mm:ss}（超过一小时用 {@code h:mm:ss}）而不是秒数，
 * 因为管理端和家属看到的都是视频播放器上的时间轴，秒数对不上。
 */
public final class MediaTime {

    private MediaTime() {
    }

    /**
     * 把秒数格式化成时间码。
     *
     * @param seconds 秒数；负数或非法值按 0 处理
     */
    public static String at(double seconds) {
        long total = seconds <= 0 || Double.isNaN(seconds) || Double.isInfinite(seconds)
                ? 0 : Math.round(seconds);
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long secs = total % 60;
        if (hours > 0) {
            return String.format("%d:%02d:%02d", hours, minutes, secs);
        }
        return String.format("%02d:%02d", minutes, secs);
    }

    /** 时间区间，形如 {@code 00:00-00:55} */
    public static String range(double fromSeconds, double toSeconds) {
        return at(fromSeconds) + "-" + at(toSeconds);
    }
}
