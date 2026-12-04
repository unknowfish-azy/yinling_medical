package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.DepthService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 「做深」能力出口：不确定性、因果稳健性、最优分配、知识推理。
 * <p>
 * 数据范围与家属端看板一致：只统计当前账号绑定的老人，避免越权。
 * 四个接口都返回"可用性 + 口径说明"，前端在数据不足时应展示说明而不是空图。
 */
@RestController
@RequestMapping("/api/depth")
@RequiredArgsConstructor
public class DepthController {

    private final DepthService depthService;
    private final FamilyElderService familyElderService;

    /** 不确定性量化：风险分区间 + 是否弃权 */
    @GetMapping("/uncertainty")
    public Result<Map<String, Object>> uncertainty() {
        return Result.ok(depthService.uncertainty(scopedElderIds()));
    }

    /**
     * 因果稳健性：E-value、显著性、可选负对照。
     *
     * @param windowDays 前后窗口天数，非正数回退 7
     * @param ncEffect   负对照效应，未知可不传
     * @param ncSe       负对照标准误，未知可不传
     */
    @GetMapping("/causal")
    public Result<Map<String, Object>> causal(
            @RequestParam(defaultValue = "7") Integer windowDays,
            @RequestParam(required = false) Double ncEffect,
            @RequestParam(required = false) Double ncSe) {
        return Result.ok(depthService.causal(scopedElderIds(),
                windowDays == null ? 7 : windowDays, ncEffect, ncSe));
    }

    /**
     * 最优资源分配：给定人力上限，比较"按风险"与"按总收益最优"。
     *
     * @param capacityMinutes 总可用分钟数，默认 3 人 × 120 分钟
     * @param visitMinutes    单次上门分钟数，默认 20
     */
    @GetMapping("/allocation")
    public Result<Map<String, Object>> allocation(
            @RequestParam(defaultValue = "360") Integer capacityMinutes,
            @RequestParam(defaultValue = "20") Integer visitMinutes) {
        return Result.ok(depthService.allocation(scopedElderIds(),
                capacityMinutes == null ? 360 : capacityMinutes,
                visitMinutes == null ? 20 : visitMinutes));
    }

    /** 知识多跳推理：在服药物的路径、冲突与知识缺口 */
    @GetMapping("/knowledge")
    public Result<Map<String, Object>> knowledge(@RequestParam Long elderId) {
        List<Long> scope = scopedElderIds();
        if (elderId == null || !scope.contains(elderId)) {
            return Result.fail("无权查看该老人的用药信息");
        }
        return Result.ok(depthService.knowledge(elderId));
    }

    private List<Long> scopedElderIds() {
        return familyElderService.elderIdsOf(UserContext.getUserId());
    }
}
