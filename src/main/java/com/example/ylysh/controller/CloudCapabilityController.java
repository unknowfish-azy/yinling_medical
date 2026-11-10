package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.CloudCapabilityService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 华为云能力中心：查看配置状态与最近自检结果，并支持一键真实调用测试。
 */
@RestController
@RequestMapping("/api/cloud")
@RequiredArgsConstructor
public class CloudCapabilityController {

    private final CloudCapabilityService cloudCapabilityService;

    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        return Result.ok(cloudCapabilityService.status());
    }

    @PostMapping("/probe")
    public Result<Map<String, Object>> probe() {
        return Result.ok(cloudCapabilityService.probeAll());
    }
}
