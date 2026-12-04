package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.home.HomeOverviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 家属首页的一站式概览：每日小结 + 个性化模块提示。
 * <p>
 * 单独的入口，不塞进 StatisticsController——那边是图表用的聚合统计，
 * 这里是「一进首页就能读的一段话」，口径可以复用但消费者不同。
 */
@RestController
@RequestMapping("/api/home")
@RequiredArgsConstructor
public class HomeController {

    private final HomeOverviewService service;

    /** 首页概览：数字与文案同源，前端不自己拼口径 */
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        return Result.ok(service.overview(userId));
    }
}
