package com.example.ylysh;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 银铃药守 —— 适老化用药安全与关怀系统 启动类。
 */
@SpringBootApplication
@EnableScheduling
@EnableCaching
public class YlyshApplication {

    public static void main(String[] args) {
        SpringApplication.run(YlyshApplication.class, args);
    }
}
