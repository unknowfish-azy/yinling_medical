package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.response.TwinSnapshot;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.TwinSnapshotService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数字孪生状态快照（只读）。
 * <p>
 * 只聚合、不改状态：前端据此把真实数据映射成角色动作/表情，但角色表现不能代替真实业务状态。
 * 权限与既有读写接口一致：需要健康档案 READ，并做老人归属校验。
 */
@RestController
@RequestMapping("/api/twin")
@RequiredArgsConstructor
public class TwinController {

    private final TwinSnapshotService twinSnapshotService;
    private final AuthorizationService authorizationService;

    /** 返回某个老人的数字孪生快照（设备 / 体征 / 事件 / 用药 + 来源与新鲜度）。 */
    @GetMapping("/{elderId}")
    public Result<TwinSnapshot> snapshot(@PathVariable Long elderId) {
        boolean allowed = authorizationService.canAccessAndAudit(UserContext.getUserId(), UserContext.getRole(),
                elderId, CaregiverAuthorization.DOMAIN_HEALTH, CaregiverAuthorization.ACTION_READ,
                "twin_snapshot", String.valueOf(elderId));
        if (!allowed) {
            return Result.fail("只能查看已绑定老人的数字孪生快照");
        }
        return Result.ok(twinSnapshotService.snapshot(elderId));
    }
}
