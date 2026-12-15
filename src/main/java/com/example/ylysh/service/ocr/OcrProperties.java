package com.example.ylysh.service.ocr;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OCR 识别配置：字段置信度阈值。
 * <p>
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 在
 * {@code EnvironmentChangeEvent} 时自动 rebind，是构造器注入 {@code @Value} 的
 * 规范化替代路径：使用方在运行时读取，配置中心推送后无需重启即可生效。
 */
@Data
@ConfigurationProperties(prefix = "care.ocr")
public class OcrProperties {

    /** 字段置信度阈值 */
    private Confidence confidence = new Confidence();

    @Data
    public static class Confidence {
        /** 达到该值视为无需强复核，但仍需用户显式提交确认 */
        private double autoAccept = 0.90;
        /** 低于该值的字段必须人工确认 */
        private double review = 0.75;
    }
}
