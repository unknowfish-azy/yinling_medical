package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.mapper.DrugMasterMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 药品主数据的运营入口（管理端）。
 * <p>
 * 写入的是 {@code drug} 表，也就是 {@link DrugKnowledgeService} 里的「可运营覆盖层」：
 * 药师在这里补剂量区间、肾肝功能与老年慎用提示，同名条目会覆盖内置词典的结论，
 * 没写的字段继续用词典。写完 {@link DrugKnowledgeService#invalidate()} 立即生效，不必重启。
 * <p>
 * <b>不做的事</b>：不在这里加药、减药、改相互作用规则。药品种类与相互作用是
 * {@link DrugCatalog} 与 {@link DrugInteractionService} 的职责，两处各留一份必然对不上。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DrugAdminService {

    private static final Set<String> CRITICALITY = Set.of(DrugCatalog.L1, DrugCatalog.L2, DrugCatalog.L3);
    private static final int MAX_PAGE_SIZE = 100;
    private static final String DEFAULT_SOURCE = "管理端维护";

    private final DrugMasterMapper drugMasterMapper;
    private final MedicationPlanService medicationPlanService;
    private final DrugKnowledgeService drugKnowledgeService;

    /** 列表：keyword 匹配通用名/成分/别名/类别，category 精确匹配；分页在内存里做（药品目录规模有限）。 */
    public Map<String, Object> list(String keyword, String category, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        int safePage = Math.max(page, 1);
        String kw = DrugCatalog.normalize(keyword);
        String cat = category == null ? "" : category.trim();

        List<DrugMaster> all = drugMasterMapper.selectList(
                Wrappers.<DrugMaster>lambdaQuery().orderByAsc(DrugMaster::getGenericName));
        Map<Long, Integer> usage = planUsage(all);
        List<Map<String, Object>> matched = new ArrayList<>();
        for (DrugMaster row : all) {
            if (!cat.isEmpty() && !cat.equals(row.getCategory())) {
                continue;
            }
            if (!kw.isEmpty() && !matches(row, kw)) {
                continue;
            }
            matched.add(view(row, usage.getOrDefault(row.getId(), 0)));
        }

        int from = Math.min((safePage - 1) * safeSize, matched.size());
        int to = Math.min(from + safeSize, matched.size());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", matched.size());
        data.put("page", safePage);
        data.put("size", safeSize);
        data.put("categories", categories(all));
        data.put("items", matched.subList(from, to));
        return data;
    }

    public DrugMaster create(DrugMaster input) {
        DrugMaster row = validate(input, null);
        drugMasterMapper.insert(row);
        drugKnowledgeService.invalidate();
        return row;
    }

    public DrugMaster update(Long id, DrugMaster input) {
        DrugMaster existing = drugMasterMapper.selectById(id);
        if (existing == null) {
            throw new IllegalArgumentException("药品不存在或已被删除");
        }
        DrugMaster row = validate(input, id);
        row.setId(id);
        drugMasterMapper.updateById(row);
        drugKnowledgeService.invalidate();
        return drugMasterMapper.selectById(id);
    }

    /** 删除前必须确认没有启用中的用药计划在用这个名字，否则家属侧的校验规则会突然失去主数据。 */
    public void delete(Long id) {
        DrugMaster existing = drugMasterMapper.selectById(id);
        if (existing == null) {
            throw new IllegalArgumentException("药品不存在或已被删除");
        }
        List<MedicationPlan> using = plansUsing(existing);
        if (!using.isEmpty()) {
            throw new IllegalArgumentException("该药仍被 " + using.size() + " 条启用中的用药计划使用，请先调整计划"
                    + "（如 " + using.get(0).getMedicineName() + "）");
        }
        drugMasterMapper.deleteById(id);
        drugKnowledgeService.invalidate();
    }

    /** 校验并整理成待写入的行；id 非空表示更新（唯一性检查要排除自己）。 */
    private DrugMaster validate(DrugMaster input, Long selfId) {
        if (input == null) {
            throw new IllegalArgumentException("缺少药品信息");
        }
        String genericName = trim(input.getGenericName());
        if (genericName.isEmpty()) {
            throw new IllegalArgumentException("通用名不能为空");
        }
        if (genericName.length() > 100) {
            throw new IllegalArgumentException("通用名不能超过 100 个字");
        }
        Long duplicated = drugMasterMapper.selectCount(Wrappers.<DrugMaster>lambdaQuery()
                .eq(DrugMaster::getGenericName, genericName)
                .ne(selfId != null, DrugMaster::getId, selfId));
        if (duplicated != null && duplicated > 0) {
            throw new IllegalArgumentException("通用名「" + genericName + "」已存在，请直接编辑那条记录");
        }

        String criticality = trim(input.getCriticality()).toUpperCase(Locale.ROOT);
        if (criticality.isEmpty()) {
            criticality = DrugCatalog.L2;
        }
        if (!CRITICALITY.contains(criticality)) {
            throw new IllegalArgumentException("关键性只能是 L1 / L2 / L3");
        }

        BigDecimal maxDailyDose = input.getMaxDailyDose();
        if (maxDailyDose != null) {
            if (maxDailyDose.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("日剂量上限必须大于 0");
            }
            if (trim(input.getDoseUnit()).isEmpty()) {
                throw new IllegalArgumentException("填了日剂量上限就要填剂量单位（mg/g/ml/U）");
            }
        }

        DrugMaster row = new DrugMaster();
        row.setGenericName(genericName);
        String ingredient = trim(input.getIngredient());
        row.setIngredient(ingredient.isEmpty() ? genericName : ingredient);
        row.setAliases(joinAliases(input.getAliases()));
        row.setAtcCode(trim(input.getAtcCode()));
        row.setCategory(trim(input.getCategory()));
        row.setCriticality(criticality);
        row.setDosageForm(trim(input.getDosageForm()));
        row.setStandardDose(trim(input.getStandardDose()));
        row.setMaxDailyDose(maxDailyDose);
        row.setDoseUnit(trim(input.getDoseUnit()));
        row.setMealAdvice(trim(input.getMealAdvice()));
        row.setRenalNote(trim(input.getRenalNote()));
        row.setHepaticNote(trim(input.getHepaticNote()));
        row.setElderlyNote(trim(input.getElderlyNote()));
        String source = trim(input.getSource());
        row.setSource(source.isEmpty() ? DEFAULT_SOURCE : source);
        row.setUpdatedAt(LocalDateTime.now());
        return row;
    }

    private Map<String, Object> view(DrugMaster row, int planUsage) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", row.getId());
        item.put("genericName", row.getGenericName());
        item.put("ingredient", row.getIngredient());
        item.put("aliases", row.getAliases());
        item.put("atcCode", row.getAtcCode());
        item.put("category", row.getCategory());
        item.put("criticality", row.getCriticality());
        item.put("dosageForm", row.getDosageForm());
        item.put("standardDose", row.getStandardDose());
        item.put("maxDailyDose", row.getMaxDailyDose());
        item.put("doseUnit", row.getDoseUnit());
        item.put("mealAdvice", row.getMealAdvice());
        item.put("renalNote", row.getRenalNote());
        item.put("hepaticNote", row.getHepaticNote());
        item.put("elderlyNote", row.getElderlyNote());
        item.put("source", row.getSource());
        item.put("updatedAt", row.getUpdatedAt());
        item.put("planUsage", planUsage);
        // 词典里已有同名条目：这一行会覆盖词典结论，界面上要让人知道自己改的是什么
        item.put("overridesCatalog", DrugCatalog.resolve(row.getGenericName()).isPresent());
        return item;
    }

    /** 每条主数据被多少条启用中的用药计划使用，删除前用来提示，列表里也直接展示。 */
    private Map<Long, Integer> planUsage(List<DrugMaster> drugs) {
        List<MedicationPlan> plans = activePlans();
        Map<Long, Integer> usage = new LinkedHashMap<>();
        for (DrugMaster drug : drugs) {
            int count = 0;
            for (MedicationPlan plan : plans) {
                if (usesDrug(plan.getMedicineName(), drug)) {
                    count++;
                }
            }
            usage.put(drug.getId(), count);
        }
        return usage;
    }

    private List<MedicationPlan> plansUsing(DrugMaster drug) {
        List<MedicationPlan> result = new ArrayList<>();
        for (MedicationPlan plan : activePlans()) {
            if (usesDrug(plan.getMedicineName(), drug)) {
                result.add(plan);
            }
        }
        return result;
    }

    private List<MedicationPlan> activePlans() {
        // deleted 由 @TableLogic 自动过滤，这里只筛启用状态
        return medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getStatus, 1));
    }

    /** 计划里的药名与主数据是同一种药：通用名、成分、别名任一归一后相等即可。 */
    private boolean usesDrug(String medicineName, DrugMaster drug) {
        if (medicineName == null || medicineName.isBlank()) {
            return false;
        }
        String target = DrugCatalog.normalize(medicineName);
        if (target.isEmpty()) {
            return false;
        }
        if (target.equals(DrugCatalog.normalize(drug.getGenericName()))) {
            return true;
        }
        if (target.equals(DrugCatalog.normalize(drug.getIngredient()))) {
            return true;
        }
        if (drug.getAliases() == null) {
            return false;
        }
        for (String alias : drug.getAliases().split("[,，、/]")) {
            String candidate = DrugCatalog.normalize(alias);
            if (candidate.length() >= 2 && target.contains(candidate)) {
                return true;
            }
        }
        return false;
    }

    private boolean matches(DrugMaster row, String kw) {
        return contains(row.getGenericName(), kw) || contains(row.getIngredient(), kw)
                || contains(row.getAliases(), kw) || contains(row.getCategory(), kw)
                || contains(row.getAtcCode(), kw);
    }

    private boolean contains(String text, String kw) {
        return text != null && DrugCatalog.normalize(text).contains(kw);
    }

    private List<String> categories(List<DrugMaster> rows) {
        Set<String> set = new LinkedHashSet<>();
        for (DrugMaster row : rows) {
            if (row.getCategory() != null && !row.getCategory().isBlank()) {
                set.add(row.getCategory());
            }
        }
        return new ArrayList<>(set);
    }

    /** 别名统一成「逗号分隔 + 去重 + 去掉通用名自身」，避免同义词列表越滚越长。 */
    private String joinAliases(String aliases) {
        if (aliases == null || aliases.isBlank()) {
            return "";
        }
        Set<String> set = new LinkedHashSet<>();
        for (String alias : aliases.split("[,，、/]")) {
            String one = alias.trim();
            if (!one.isEmpty()) {
                set.add(one);
            }
        }
        return String.join(",", set);
    }

    private String trim(String text) {
        return text == null ? "" : text.trim();
    }
}
