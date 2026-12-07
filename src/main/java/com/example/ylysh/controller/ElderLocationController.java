package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.ElderLocationReportRequest;
import com.example.ylysh.dto.request.ElderLocationUpdateSettingRequest;
import com.example.ylysh.entity.ElderLocationSetting;
import com.example.ylysh.service.LocationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 老人端：查看自己的位置、用手机浏览器上报一次定位、随时关闭定位上报。
 * <p>
 * 定位属于敏感个人信息，老人端必须有可见的开关与授权痕迹。
 */
@RestController
@RequestMapping("/api/elder/location")
@RequiredArgsConstructor
public class ElderLocationController {

    private final LocationService locationService;

    /** 我的位置：最新定位 + 隐私开关状态 */
    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        Long elderId = UserContext.getUserId();
        Map<String, Object> data = new LinkedHashMap<>(locationService.latest(elderId));
        ElderLocationSetting setting = locationService.settingOf(elderId);
        data.put("enabled", Integer.valueOf(1).equals(setting.getEnabled()));
        data.put("retainDays", setting.getRetainDays());
        data.put("consentTime", setting.getConsentTime() == null ? null
                : setting.getConsentTime().toString());
        return Result.ok(data);
    }

    /** 老人用手机浏览器上报一次当前位置 */
    @PostMapping("/report")
    public Result<Map<String, Object>> report(@Valid @RequestBody ElderLocationReportRequest body) {
        Long elderId = UserContext.getUserId();
        BigDecimal lng = body.lng();
        BigDecimal lat = body.lat();
        Integer accuracy = body.accuracy();
        String address = body.address();
        try {
            var result = locationService.report(elderId, "ELDER-APP", lng, lat, accuracy,
                    null, "manual", address, null);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("recorded", result.point() != null);
            data.put("message", result.message());
            data.put("alertTriggered", result.alertTriggered());
            if (result.point() != null) {
                data.put("address", result.point().getAddress());
                data.put("recordTime", result.point().getRecordTime().toString());
            }
            return Result.ok(data);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 读取定位隐私设置 */
    @GetMapping("/setting")
    public Result<ElderLocationSetting> setting() {
        return Result.ok(locationService.settingOf(UserContext.getUserId()));
    }

    /** 开启或关闭定位上报 */
    @PutMapping("/setting")
    public Result<ElderLocationSetting> updateSetting(@Valid @RequestBody ElderLocationUpdateSettingRequest body) {
        String enabled = body.enabled();
        if (enabled == null) {
            return Result.fail("缺少 enabled 参数");
        }
        boolean value = "1".equals(String.valueOf(enabled)) || "true".equalsIgnoreCase(String.valueOf(enabled));
        return Result.ok(locationService.updateSetting(UserContext.getUserId(), value, "老人本人"));
    }

    private BigDecimal decimalValue(Object value) {
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return new BigDecimal(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
