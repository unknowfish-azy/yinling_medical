package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.TravelPackService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 就医随身包：把老人独自就诊时医生最需要的一页信息聚合起来。
 * <p>
 * 只做数据范围校验，聚合逻辑在 {@link TravelPackService}，智能体工具复用同一份口径。
 */
@RestController
@RequestMapping("/api/family/travel-pack")
@RequiredArgsConstructor
public class FamilyTravelPackController {

    private final ElderService elderService;
    private final FamilyElderService familyElderService;
    private final TravelPackService travelPackService;

    @GetMapping
    public Result<Map<String, Object>> build(@RequestParam Long elderId) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能查看已绑定老人的就医摘要");
        }
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return Result.fail("未找到老人信息");
        }
        return Result.ok(travelPackService.build(elder));
    }
}
