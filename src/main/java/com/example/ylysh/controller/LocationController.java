package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.LocationGeofenceRequest;
import com.example.ylysh.entity.ElderGeofence;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.LocationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 家属端：老人定位与一天轨迹。
 * <p>
 * 所有查询都按家属绑定关系做对象级归属校验，查看轨迹会写入审计日志，
 * 越权访问单独留痕，便于事后追溯。
 */
@RestController
@RequestMapping("/api/location")
@RequiredArgsConstructor
public class LocationController {

    private final LocationService locationService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;

    /** 绑定老人的最新位置汇总，用于地图打点 */
    @GetMapping("/overview")
    public Result<List<Map<String, Object>>> overview() {
        return Result.ok(locationService.overview(familyElderService.elderIdsOf(UserContext.getUserId())));
    }

    /** 单个老人最新定位 */
    @GetMapping("/latest")
    public Result<Map<String, Object>> latest(@RequestParam Long elderId) {
        if (!allowed(elderId, "location.latest.view")) {
            return Result.fail("无权查看该老人的定位");
        }
        return Result.ok(locationService.latest(elderId));
    }

    /** 某一天轨迹：轨迹点、里程、外出时长、停留点与围栏状态 */
    @GetMapping("/track")
    public Result<Map<String, Object>> track(@RequestParam Long elderId,
                                             @RequestParam(required = false) String date) {
        if (!allowed(elderId, "location.track.view")) {
            return Result.fail("无权查看该老人的轨迹");
        }
        LocalDate day = LocalDate.now();
        if (date != null && !date.isBlank()) {
            try {
                day = LocalDate.parse(date.trim());
            } catch (DateTimeParseException e) {
                return Result.fail("日期格式应为 yyyy-MM-dd");
            }
        }
        auditLogService.record("location.track.view", "elder", elderId,
                "查看 " + day + " 的一天轨迹", elderId);
        return Result.ok(locationService.track(elderId, day));
    }

    /** 最近有轨迹的日期列表 */
    @GetMapping("/days")
    public Result<List<Map<String, Object>>> days(@RequestParam Long elderId,
                                                  @RequestParam(defaultValue = "14") int days) {
        if (!allowed(elderId, "location.days.view")) {
            return Result.fail("无权查看该老人的轨迹");
        }
        return Result.ok(locationService.days(elderId, days));
    }

    /** 围栏列表 */
    @GetMapping("/geofences")
    public Result<List<ElderGeofence>> geofences(@RequestParam Long elderId) {
        if (!allowed(elderId, "location.geofence.view")) {
            return Result.fail("无权查看该老人的电子围栏");
        }
        return Result.ok(locationService.fencesOf(elderId));
    }

    /** 新增或更新围栏 */
    @PostMapping("/geofences")
    public Result<ElderGeofence> saveGeofence(@RequestParam Long elderId,
                                              @Valid @RequestBody LocationGeofenceRequest body) {
        if (!allowed(elderId, "location.geofence.edit")) {
            return Result.fail("无权修改该老人的电子围栏");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", body.id());
        payload.put("name", body.name());
        payload.put("radius", body.radius());
        payload.put("centerLng", body.centerLng());
        payload.put("centerLat", body.centerLat());
        payload.put("enabled", body.enabled());
        try {
            return Result.ok(locationService.saveFence(elderId, payload));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 删除围栏 */
    @DeleteMapping("/geofences/{id}")
    public Result<Void> deleteGeofence(@PathVariable Long id, @RequestParam Long elderId) {
        if (!allowed(elderId, "location.geofence.edit")) {
            return Result.fail("无权修改该老人的电子围栏");
        }
        try {
            locationService.deleteFence(elderId, id);
            return Result.ok();
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 归属校验：家属只能查看自己绑定的老人 */
    private boolean allowed(Long elderId, String action) {
        boolean ok = elderId != null
                && familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId);
        if (!ok) {
            auditLogService.record("location.access.denied", "elder", elderId,
                    "越权尝试：" + action, elderId);
        }
        return ok;
    }
}
