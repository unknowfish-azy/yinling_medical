package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.mapper.DrugMasterMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 药品知识的读取入口：<b>表优先、词典兜底</b>。
 * <p>
 * 为什么不是「全部搬进表」：{@link DrugCatalog} 有 60 余种药的成分归一与关键性分级，
 * 是提醒阈值、重复用药、餐前后话术的共同依赖，直接搬表会让一张空表把主流程打挂。
 * 所以表定位成「可运营覆盖层」：药师补了剂量区间与肾肝功能提示就覆盖词典，
 * 没补的字段继续用词典的结论。
 * <p>
 * 表读取失败（未执行迁移、离线便携版）只记一次警告，之后全部走词典，不影响用药提醒。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DrugKnowledgeService {

    /** 表缓存有效期：药师改完后最多 10 分钟生效，不必重启 */
    private static final long CACHE_TTL_MILLIS = 10 * 60 * 1000L;

    private final DrugMasterMapper drugMasterMapper;

    private volatile List<DrugMaster> cache = List.of();
    private volatile long loadedAt = 0L;
    private volatile boolean tableUnavailable = false;

    /** 药品主数据全量（表 + 未收录的词典条目） */
    public List<DrugMaster> all() {
        ensureLoaded();
        List<DrugMaster> merged = new ArrayList<>(cache);
        for (DrugCatalog.Drug drug : DrugCatalog.all()) {
            boolean exists = cache.stream().anyMatch(row ->
                    DrugCatalog.normalize(row.getGenericName()).equals(DrugCatalog.normalize(drug.ingredient())));
            if (!exists) {
                merged.add(fromCatalog(drug));
            }
        }
        return merged;
    }

    /** 按药名（通用名/商品名/带剂型写法）解析主数据 */
    public Optional<DrugMaster> resolve(String medicineName) {
        if (medicineName == null || medicineName.isBlank()) {
            return Optional.empty();
        }
        ensureLoaded();
        String target = DrugCatalog.normalize(medicineName);
        if (target.length() < 2) {
            return Optional.empty();
        }
        DrugMaster best = null;
        int bestLength = 0;
        for (DrugMaster row : cache) {
            for (String alias : aliasesOf(row)) {
                String candidate = DrugCatalog.normalize(alias);
                if (candidate.length() < 2) {
                    continue;
                }
                if (target.contains(candidate) || candidate.contains(target)) {
                    if (candidate.length() > bestLength) {
                        best = row;
                        bestLength = candidate.length();
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * 组装剂量校验所需的药品视图：表里有则用表，表里没有则用词典补关键性/餐前后。
     */
    public DoseRules.DrugInfo infoOf(String medicineName) {
        Optional<DrugMaster> row = resolve(medicineName);
        Optional<DrugCatalog.Drug> catalog = DrugCatalog.resolve(medicineName);
        if (row.isEmpty() && catalog.isEmpty()) {
            return null;
        }
        DrugMaster base = row.orElseGet(() -> catalog.map(this::fromCatalog).orElse(null));
        if (base == null) {
            return null;
        }
        String criticality = blank(base.getCriticality())
                ? catalog.map(DrugCatalog.Drug::criticality).orElse(DrugCatalog.L2)
                : base.getCriticality();
        String mealAdvice = blank(base.getMealAdvice())
                ? catalog.map(DrugCatalog.Drug::mealRelation).orElse("")
                : base.getMealAdvice();
        String ingredient = blank(base.getIngredient())
                ? catalog.map(DrugCatalog.Drug::ingredient).orElse(DrugCatalog.normalize(medicineName))
                : base.getIngredient();
        return new DoseRules.DrugInfo(
                blank(base.getGenericName()) ? medicineName : base.getGenericName(),
                ingredient, criticality, base.getStandardDose(), base.getMaxDailyDose(),
                base.getDoseUnit(), mealAdvice, base.getRenalNote(), base.getHepaticNote(),
                base.getElderlyNote(), row.isPresent() ? base.getSource() : "DrugCatalog 内置词典");
    }

    /** 关键性分级：表优先，缺则词典，仍无法识别按 L2 */
    public String criticalityOf(String medicineName) {
        return resolve(medicineName).map(DrugMaster::getCriticality)
                .filter(value -> !blank(value))
                .orElseGet(() -> DrugCatalog.criticalityOf(medicineName));
    }

    /** 餐前后建议：表优先，缺则词典；都识别不了返回空串 */
    public String mealAdviceOf(String medicineName) {
        return resolve(medicineName).map(DrugMaster::getMealAdvice)
                .filter(value -> !blank(value))
                .orElseGet(() -> DrugCatalog.mealRelationOf(medicineName));
    }

    public String ingredientOf(String medicineName) {
        return resolve(medicineName).map(DrugMaster::getIngredient)
                .filter(value -> !blank(value))
                .orElseGet(() -> DrugCatalog.ingredientOf(medicineName));
    }

    /** 药品检索：通用名、别名、类别、ATC 都参与匹配 */
    public List<Map<String, Object>> search(String keyword, int limit) {
        String target = DrugCatalog.normalize(keyword);
        int max = Math.min(Math.max(limit, 1), 50);
        List<Map<String, Object>> items = new ArrayList<>();
        for (DrugMaster row : all()) {
            if (!target.isEmpty() && !matches(row, target)) {
                continue;
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("genericName", row.getGenericName());
            one.put("ingredient", row.getIngredient());
            one.put("category", row.getCategory());
            one.put("criticality", row.getCriticality());
            one.put("standardDose", row.getStandardDose());
            one.put("doseUnit", row.getDoseUnit());
            one.put("maxDailyDose", row.getMaxDailyDose());
            one.put("mealAdvice", row.getMealAdvice());
            one.put("renalNote", row.getRenalNote());
            one.put("hepaticNote", row.getHepaticNote());
            one.put("elderlyNote", row.getElderlyNote());
            one.put("source", row.getSource());
            items.add(one);
            if (items.size() >= max) {
                break;
            }
        }
        return items;
    }

    /** 药师改完立即生效 */
    public void invalidate() {
        loadedAt = 0L;
    }

    private boolean matches(DrugMaster row, String target) {
        for (String alias : aliasesOf(row)) {
            String candidate = DrugCatalog.normalize(alias);
            if (!candidate.isEmpty() && (candidate.contains(target) || target.contains(candidate))) {
                return true;
            }
        }
        String category = DrugCatalog.normalize(row.getCategory());
        String atc = row.getAtcCode() == null ? "" : row.getAtcCode().toUpperCase(Locale.ROOT);
        return (!category.isEmpty() && category.contains(target)) || (!atc.isEmpty() && atc.contains(target));
    }

    private List<String> aliasesOf(DrugMaster row) {
        List<String> names = new ArrayList<>();
        if (row.getGenericName() != null) {
            names.add(row.getGenericName());
        }
        if (row.getIngredient() != null) {
            names.add(row.getIngredient());
        }
        if (row.getAliases() != null) {
            for (String alias : row.getAliases().split("[,，、/]")) {
                if (!alias.isBlank()) {
                    names.add(alias.trim());
                }
            }
        }
        return names;
    }

    private DrugMaster fromCatalog(DrugCatalog.Drug drug) {
        DrugMaster row = new DrugMaster();
        row.setGenericName(drug.ingredient());
        row.setIngredient(drug.ingredient());
        row.setAliases(String.join(",", drug.aliases()));
        row.setCategory(drug.category());
        row.setCriticality(drug.criticality());
        row.setMealAdvice(drug.mealRelation());
        row.setSource("DrugCatalog 内置词典");
        return row;
    }

    private void ensureLoaded() {
        long now = System.currentTimeMillis();
        if (now - loadedAt < CACHE_TTL_MILLIS) {
            return;
        }
        synchronized (this) {
            if (System.currentTimeMillis() - loadedAt < CACHE_TTL_MILLIS) {
                return;
            }
            loadedAt = System.currentTimeMillis();
            if (tableUnavailable) {
                return;
            }
            try {
                cache = List.copyOf(drugMasterMapper.selectList(
                        Wrappers.<DrugMaster>lambdaQuery().orderByAsc(DrugMaster::getGenericName)));
            } catch (Exception e) {
                // 未执行迁移 / 便携版未建表：只警告一次，之后全部回退内置词典
                tableUnavailable = true;
                cache = List.of();
                log.warn("药品主数据表不可用，剂量校验回退内置词典：{}", e.getMessage());
            }
        }
    }

    private boolean blank(String text) {
        return text == null || text.isBlank();
    }
}
