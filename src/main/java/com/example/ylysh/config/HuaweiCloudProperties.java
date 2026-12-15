package com.example.ylysh.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 华为云凭据与区域配置（AK/SK/项目/区域/临时令牌）。
 * <p>
 * <b>仅收敛、不热更</b>：凭据属敏感配置，只从环境变量/Secret/KMS 注入，
 * 不纳入 Nacos 动态刷新；使用方在构造时读取并固化，避免运行期凭据轮换带来的
 * 客户端重建与请求中断风险。
 */
@Data
@ConfigurationProperties(prefix = "huawei.cloud")
public class HuaweiCloudProperties {

    /** 访问密钥 AK */
    private String ak = "";
    /** 访问密钥 SK */
    private String sk = "";
    /** 项目 ID */
    private String projectId = "";
    /** SIS/Moderation 区域 */
    private String region = "cn-north-4";
    /** 临时访问令牌（临时 AK/SK 必填） */
    private String securityToken = "";
    /** TTS 音频输出目录，空表示系统临时目录下 tts 子目录 */
    private String ttsOutputDir = "";
    /** OCR 区域 */
    private String ocrRegion = "cn-north-4";
}
