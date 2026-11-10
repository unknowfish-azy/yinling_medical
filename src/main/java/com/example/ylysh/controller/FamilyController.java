package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 家属端：查看可绑定老人、管理自己绑定的老人。
 */
@RestController
@RequestMapping("/api/family")
@RequiredArgsConstructor
public class FamilyController {

    private final FamilyElderService familyElderService;
    private final ElderService elderService;

    /** 当前家属已绑定的老人 */
    @GetMapping("/elders")
    public Result<List<Elder>> myElders() {
        return Result.ok(familyElderService.eldersOf(UserContext.getUserId()));
    }

    /** 系统内全部老人，注册/绑定时供选择 */
    @GetMapping("/elders/all")
    public Result<List<Elder>> allElders() {
        return Result.ok(elderService.list());
    }

    /** 绑定老人 */
    @PostMapping("/elders/bind")
    public Result<Boolean> bind(@RequestBody Map<String, Object> body) {
        Object elderId = body.get("elderId");
        if (!(elderId instanceof Number number)) {
            return Result.fail("请选择要绑定的老人");
        }
        if (elderService.getById(number.longValue()) == null) {
            return Result.fail("老人不存在");
        }
        String relation = body.get("relation") == null ? "家属" : String.valueOf(body.get("relation"));
        boolean bound = familyElderService.bind(UserContext.getUserId(), number.longValue(), relation);
        return bound ? Result.ok(true) : Result.fail("该老人已绑定");
    }

    /** 解绑老人 */
    @DeleteMapping("/elders/bind/{elderId}")
    public Result<Boolean> unbind(@PathVariable Long elderId) {
        boolean removed = familyElderService.unbind(UserContext.getUserId(), elderId);
        return removed ? Result.ok(true) : Result.fail("未绑定该老人");
    }
}
