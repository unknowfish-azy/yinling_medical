package com.example.ylysh.eda;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 启用 EDA 配置属性绑定。 */
@Configuration
@EnableConfigurationProperties(EdaProperties.class)
public class EdaConfiguration {
}
