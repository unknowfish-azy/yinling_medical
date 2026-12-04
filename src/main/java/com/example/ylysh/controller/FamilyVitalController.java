package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.ElderVital;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderVitalService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.VitalRules;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 家属录入体征：血压、血糖、心率、体重、血氧。
 * <p>
 * 数据按家庭绑定关系隔离，只读成员可查看但不能录入或删除。
 * 判定统一走 VitalRules，列表与趋势图不会出现两套阈值。
 */
@RestController
@RequestMapping("/api/family/vitals")
@RequiredArgsConstructor
public class FamilyVitalController {

    private static final DateTimeFormatter INPUT_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter ISO_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
    private static final DateTimeFormatter POINT_FORMATTER =
            DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final ElderVitalService vitalService;
    private final FamilyElderService familyElderService;
    private final AuditLogService auditLogService;

    /** 新增体征：body: { elderId, type, systolic?, diastolic?, value?, measuredAt?, note? } */
    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        Long elderId = toLong(body.get("elderId"));
        if (elderId == null) {
            return Result.fail("请选择老人");
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("未绑定该老人，无法录入体征");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), elderId)) {
            return Result.fail("只读成员不能录入体征");
        }

        String type = text(body.get("type"));
        if (!VitalRules.isSupported(type)) {
            return Result.fail("请选择体征类型");
        }

        Integer systolic = toInt(body.get("systolic"));
        Integer diastolic = toInt(body.get("diastolic"));
        BigDecimal value = toDecimal(body.get("value"));

        if (ElderVital.TYPE_BP.equals(type)) {
            if (systolic == null || diastolic == null) {
                return Result.fail("血压需要填写收缩压和舒张压");
            }
            if (systolic < 60 || systolic > 260 || diastolic < 30 || diastolic > 160) {
                return Result.fail("血压数值超出可记录范围，请核对后重填");
            }
            if (systolic <= diastolic) {
                return Result.fail("收缩压应高于舒张压，请核对后重填");
            }
        } else {
            if (value == null) {
                return Result.fail("请填写测量数值");
            }
            String rangeError = validateRange(type, value);
            if (rangeError != null) {
                return Result.fail(rangeError);
            }
        }

        LocalDateTime measuredAt = parseTime(text(body.get("measuredAt")));
        if (measuredAt == null) {
            measuredAt = LocalDateTime.now();
        }
        if (measuredAt.isAfter(LocalDateTime.now().plusMinutes(5))) {
            return Result.fail("测量时间不能晚于当前时间");
        }

        String note = text(body.get("note"));
        ElderVital vital = new ElderVital();
        vital.setElderId(elderId);
        vital.setVitalType(type);
        vital.setSystolic(systolic);
        vital.setDiastolic(diastolic);
        vital.setValue(value);
        vital.setUnit(VitalRules.unitOf(type));
        vital.setMeasuredAt(measuredAt);
        vital.setRecorderUserId(UserContext.getUserId());
        vital.setNote(note == null ? null : (note.length() > 200 ? note.substring(0, 200) : note));
        vital.setCreatedAt(LocalDateTime.now());
        vitalService.save(vital);

        auditLogService.record("family.vital.create", "elder_vital", vital.getId(),
                "录入" + VitalRules.typeText(type) + "：" + valueText(vital), elderId);
        return Result.ok(toView(vital));
    }

    /** 明细：按时间倒序，type 为空返回全部类型 */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam Long elderId,
                                                  @RequestParam(required = false) String type,
                                                  @RequestParam(defaultValue = "30") int days) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能查看已绑定老人的体征");
        }
        int window = Math.min(365, Math.max(1, days));
        List<ElderVital> list = query(elderId, type, window);
        return Result.ok(list.stream().map(this::toView).collect(Collectors.toList()));
    }

    /** 汇总：每类体征的最新值、均值、越界次数与趋势点 */
    @GetMapping("/summary")
    public Result<Map<String, Object>> summary(@RequestParam Long elderId,
                                               @RequestParam(defaultValue = "30") int days) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能查看已绑定老人的体征");
        }
        int window = Math.min(365, Math.max(1, days));
        List<ElderVital> list = query(elderId, null, window);

        Map<String, List<ElderVital>> grouped = list.stream()
                .collect(Collectors.groupingBy(ElderVital::getVitalType));
        List<Map<String, Object>> types = new ArrayList<>();
        for (String type : List.of(ElderVital.TYPE_BP, ElderVital.TYPE_GLUCOSE,
                ElderVital.TYPE_HEART, ElderVital.TYPE_WEIGHT, ElderVital.TYPE_SPO2)) {
            List<ElderVital> items = grouped.get(type);
            if (items == null || items.isEmpty()) {
                continue;
            }
            types.add(summaryOf(type, items));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rangeDays", window);
        data.put("total", list.size());
        data.put("types", types);
        return Result.ok(data);
    }

    /** 删除一条记录：只允许删自己家庭绑定老人的数据 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        ElderVital vital = vitalService.getById(id);
        if (vital == null) {
            return Result.fail("记录不存在或已删除");
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(vital.getElderId())) {
            return Result.fail("只能删除已绑定老人的体征记录");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), vital.getElderId())) {
            return Result.fail("只读成员不能删除体征记录");
        }
        vitalService.removeById(id);
        auditLogService.record("family.vital.delete", "elder_vital", id,
                "删除体征记录：" + valueText(vital), vital.getElderId());
        return Result.ok();
    }

    private List<ElderVital> query(Long elderId, String type, int days) {
        LocalDateTime from = LocalDateTime.now().minusDays(days);
        return vitalService.list(Wrappers.<ElderVital>lambdaQuery()
                .eq(ElderVital::getElderId, elderId)
                .eq(type != null && !type.isBlank(), ElderVital::getVitalType, type)
                .ge(ElderVital::getMeasuredAt, from)
                .orderByDesc(ElderVital::getMeasuredAt)
                .last("LIMIT 500"));
    }

    private Map<String, Object> summaryOf(String type, List<ElderVital> items) {
        List<ElderVital> ascending = new ArrayList<>(items);
        ascending.sort(Comparator.comparing(ElderVital::getMeasuredAt));

        ElderVital latest = items.get(0);
        int abnormal = (int) items.stream()
                .filter(item -> !VitalRules.LEVEL_NORMAL.equals(levelOf(item)))
                .count();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", type);
        data.put("typeText", VitalRules.typeText(type));
        data.put("unit", VitalRules.unitOf(type));
        data.put("count", items.size());
        data.put("abnormalCount", abnormal);
        data.put("latest", toView(latest));
        data.put("reference", VitalRules.assess(type, latest.getSystolic(),
                latest.getDiastolic(), latest.getValue()).reference());

        if (ElderVital.TYPE_BP.equals(type)) {
            List<BigDecimal> systolic = items.stream()
                    .map(item -> BigDecimal.valueOf(item.getSystolic())).toList();
            List<BigDecimal> diastolic = items.stream()
                    .map(item -> BigDecimal.valueOf(item.getDiastolic())).toList();
            data.put("avgSystolic", VitalRules.average(systolic));
            data.put("avgDiastolic", VitalRules.average(diastolic));
        } else {
            List<BigDecimal> values = items.stream().map(ElderVital::getValue).toList();
            data.put("avgValue", VitalRules.average(values));
        }

        // 趋势点最多 60 个，避免一年的数据把图挤成一团
        List<ElderVital> points = ascending.size() > 60
                ? ascending.subList(ascending.size() - 60, ascending.size())
                : ascending;
        List<Map<String, Object>> chart = new ArrayList<>();
        for (ElderVital item : points) {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("time", item.getMeasuredAt() == null ? null
                    : item.getMeasuredAt().format(POINT_FORMATTER));
            point.put("systolic", item.getSystolic());
            point.put("diastolic", item.getDiastolic());
            point.put("value", item.getValue());
            point.put("level", levelOf(item));
            chart.add(point);
        }
        data.put("points", chart);
        return data;
    }

    private Map<String, Object> toView(ElderVital vital) {
        VitalRules.Assessment assessment = VitalRules.assess(vital.getVitalType(),
                vital.getSystolic(), vital.getDiastolic(), vital.getValue());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", vital.getId());
        item.put("elderId", vital.getElderId());
        item.put("type", vital.getVitalType());
        item.put("typeText", VitalRules.typeText(vital.getVitalType()));
        item.put("systolic", vital.getSystolic());
        item.put("diastolic", vital.getDiastolic());
        item.put("value", vital.getValue());
        item.put("unit", vital.getUnit());
        item.put("measuredAt", vital.getMeasuredAt() == null ? null
                : vital.getMeasuredAt().format(INPUT_FORMATTER));
        item.put("note", vital.getNote());
        item.put("level", assessment.level());
        item.put("levelText", assessment.levelText());
        item.put("reference", assessment.reference());
        return item;
    }

    private String levelOf(ElderVital vital) {
        return VitalRules.assess(vital.getVitalType(), vital.getSystolic(),
                vital.getDiastolic(), vital.getValue()).level();
    }

    private String valueText(ElderVital vital) {
        if (ElderVital.TYPE_BP.equals(vital.getVitalType())) {
            return vital.getSystolic() + "/" + vital.getDiastolic() + " mmHg";
        }
        return vital.getValue() + " " + vital.getUnit();
    }

    private String validateRange(String type, BigDecimal value) {
        double number = value.doubleValue();
        return switch (type) {
            case ElderVital.TYPE_GLUCOSE -> number < 1 || number > 35
                    ? "血糖数值超出可记录范围，请核对后重填" : null;
            case ElderVital.TYPE_HEART -> number < 30 || number > 220
                    ? "心率数值超出可记录范围，请核对后重填" : null;
            case ElderVital.TYPE_WEIGHT -> number < 20 || number > 200
                    ? "体重数值超出可记录范围，请核对后重填" : null;
            case ElderVital.TYPE_SPO2 -> number < 50 || number > 100
                    ? "血氧数值超出可记录范围，请核对后重填" : null;
            default -> null;
        };
    }

    private LocalDateTime parseTime(String text) {
        if (text == null) {
            return null;
        }
        for (DateTimeFormatter formatter : List.of(INPUT_FORMATTER, ISO_FORMATTER)) {
            try {
                return LocalDateTime.parse(text, formatter);
            } catch (DateTimeParseException ignored) {
                // 尝试下一种格式
            }
        }
        return null;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer toInt(Object value) {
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

    private static BigDecimal toDecimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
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
}
