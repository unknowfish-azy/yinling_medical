package com.example.ylysh.service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

/**
 * 服药照片的图像质量前置校验。
 * <p>
 * 为什么要有这一层：OCR 对模糊、过暗、过小的照片会返回"识别不到药名"，
 * 系统只能笼统地说"未能识别"。家属看到这句话不知道该怎么办，往往反复重拍同一张烂照片。
 * 在调用云端 OCR 之前先算三个客观指标（尺寸、亮度、清晰度），就能把
 * "拍糊了 / 太黑了 / 太远了"直接说出来，也省掉一次云端调用。
 * <p>
 * 只做<b>质量</b>判断，不做内容判断：这里不识别药名，也不给"照片合格=服药正确"的暗示。
 * <p>
 * 口径：
 * <ul>
 *   <li>亮度 = 灰度均值（0~255），低于 40 判过暗、高于 230 判过曝；</li>
 *   <li>清晰度 = 4 邻域拉普拉斯响应的平均绝对值，低于 4 判模糊（手机翻拍药盒通常在 10 以上，
 *       抖动模糊通常在 2 以下）；</li>
 *   <li>尺寸 = 解码后的宽高，任一边小于 480 判过小。</li>
 * </ul>
 * 图像无法解码时<b>放行</b>（返回 unknown），让后续 OCR 去判断——不能因为格式不认识
 * 就把家属的照片判成"不合格"。
 */
public final class ImageQuality {

    /** 最小边长 */
    public static final int MIN_SIDE = 480;

    /** 亮度下限 / 上限 */
    public static final double MIN_BRIGHTNESS = 40;
    public static final double MAX_BRIGHTNESS = 230;

    /** 清晰度下限 */
    public static final double MIN_SHARPNESS = 4.0;

    /** 计算前缩到这个宽度以内，避免大图拖慢接口 */
    private static final int WORK_WIDTH = 320;

    public static final String OK = "ok";
    public static final String BLURRY = "blurry";
    public static final String TOO_DARK = "too_dark";
    public static final String TOO_BRIGHT = "too_bright";
    public static final String TOO_SMALL = "too_small";
    public static final String UNKNOWN = "unknown";

    private ImageQuality() {
    }

    /**
     * 质量报告。
     *
     * @param ok         是否可以继续做 OCR
     * @param verdict    ok / blurry / too_dark / too_bright / too_small / unknown
     * @param text       给家属看的一句话
     * @param suggestion 具体怎么重拍
     */
    public record Report(boolean ok, String verdict, int width, int height,
                         double brightness, double sharpness, String text, String suggestion) {
    }

    /** 从字节分析；解码失败时返回 unknown 并放行 */
    public static Report analyze(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            return new Report(false, UNKNOWN, 0, 0, 0, 0,
                    "没有收到照片内容", "请重新拍摄并上传");
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (image == null) {
                return new Report(true, UNKNOWN, 0, 0, 0, 0,
                        "照片格式无法在本机解析，已交给云端识别",
                        "如识别失败请改用 JPG 重拍");
            }
            return of(image);
        } catch (Exception e) {
            return new Report(true, UNKNOWN, 0, 0, 0, 0,
                    "照片解析失败，已交给云端识别", "如识别失败请改用 JPG 重拍");
        }
    }

    /** 对已解码图像做质量判断（单测直接调用） */
    public static Report of(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        BufferedImage work = source;
        if (width > WORK_WIDTH) {
            int targetHeight = Math.max(1, (int) Math.round(height * (WORK_WIDTH * 1.0 / width)));
            work = new BufferedImage(WORK_WIDTH, targetHeight, BufferedImage.TYPE_INT_RGB);
            work.getGraphics().drawImage(source, 0, 0, WORK_WIDTH, targetHeight, null);
        }
        double[] gray = toGray(work);
        double brightness = mean(gray);
        double sharpness = sharpness(gray, work.getWidth(), work.getHeight());

        if (width < MIN_SIDE || height < MIN_SIDE) {
            return new Report(false, TOO_SMALL, width, height, round(brightness), round(sharpness),
                    "照片分辨率过低（" + width + "×" + height + "）",
                    "请靠近药盒重拍，保证药名占画面一半以上");
        }
        if (brightness < MIN_BRIGHTNESS) {
            return new Report(false, TOO_DARK, width, height, round(brightness), round(sharpness),
                    "照片太暗，药名看不清",
                    "请打开灯或在白天靠窗重拍，避免背光");
        }
        if (brightness > MAX_BRIGHTNESS) {
            return new Report(false, TOO_BRIGHT, width, height, round(brightness), round(sharpness),
                    "照片过曝，药名反光看不清",
                    "请避开灯光直射，稍微换个角度重拍");
        }
        if (sharpness < MIN_SHARPNESS) {
            return new Report(false, BLURRY, width, height, round(brightness), round(sharpness),
                    "照片模糊，无法稳定识别药名",
                    "请拿稳手机、对准药盒停顿一秒再拍");
        }
        return new Report(true, OK, width, height, round(brightness), round(sharpness),
                "照片质量可用", "");
    }

    /** 灰度化（BT.601 权重） */
    private static double[] toGray(BufferedImage image) {
        double[] gray = new double[image.getWidth() * image.getHeight()];
        int index = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                gray[index++] = 0.299 * r + 0.587 * g + 0.114 * b;
            }
        }
        return gray;
    }

    /**
     * 清晰度：4 邻域拉普拉斯响应的平均绝对值。
     * 边缘越锐利响应越大；整图均匀（拍糊或对着白墙）时接近 0。
     */
    private static double sharpness(double[] gray, int width, int height) {
        if (width < 3 || height < 3) {
            return 0;
        }
        double sum = 0;
        int count = 0;
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int center = y * width + x;
                double laplace = 4 * gray[center]
                        - gray[center - 1] - gray[center + 1]
                        - gray[center - width] - gray[center + width];
                sum += Math.abs(laplace);
                count++;
            }
        }
        return count == 0 ? 0 : sum / count;
    }

    private static double mean(double[] values) {
        if (values.length == 0) {
            return 0;
        }
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum / values.length;
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
