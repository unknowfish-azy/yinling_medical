package com.example.ylysh.service.ocr;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.mapper.DrugMasterMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 药品名称标准化：把 OCR 识别或人工修正后的药名映射到可追溯的药品实体。
 * <p>
 * 匹配顺序：
 * <ol>
 *   <li>药品主数据 {@code drug} 的通用名 / 成分 / 别名精确归一匹配；</li>
 *   <li>内置药品词典 {@link DrugCatalog} 的已知药名；</li>
 *   <li>均未命中时返回 {@code UNSTANDARDIZED}，不估算、不猜通用名。</li>
 * </ol>
 * 命中结果保留来源，前端可据此展示"这条结论来自主数据还是内置词典"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DrugStandardizationService {

    private final DrugMasterMapper drugMasterMapper;

    public DrugStandardizationResult standardize(String rawName) {
        String query = rawName == null ? "" : rawName.trim();
        String normalized = DrugCatalog.normalize(OcrTextCleaner.drugName(query));
        if (normalized.length() < 2) {
            return DrugStandardizationResult.unstandardized(query);
        }

        DrugMaster master = matchDrugMaster(normalized);
        if (master != null) {
            return new DrugStandardizationResult(
                    DrugStandardizationResult.STATUS_STANDARDIZED,
                    query,
                    DrugStandardizationResult.SOURCE_DRUG_MASTER,
                    master.getId(),
                    master.getGenericName(),
                    isBlank(master.getIngredient()) ? master.getGenericName() : master.getIngredient(),
                    master.getCriticality());
        }

        Optional<DrugCatalog.Drug> builtin = DrugCatalog.resolve(normalized);
        if (builtin.isPresent()) {
            DrugCatalog.Drug drug = builtin.get();
            return new DrugStandardizationResult(
                    DrugStandardizationResult.STATUS_STANDARDIZED,
                    query,
                    DrugStandardizationResult.SOURCE_BUILTIN_CATALOG,
                    null,
                    drug.ingredient(),
                    drug.ingredient(),
                    drug.criticality());
        }

        log.debug("药品标准化未命中：query={}，normalized={}", query, normalized);
        return DrugStandardizationResult.unstandardized(query);
    }

    /** 只在通用名/成分/别名归一后完全相等时命中，避免短串包含造成误配 */
    private DrugMaster matchDrugMaster(String normalized) {
        return drugMasterMapper.selectList(Wrappers.<DrugMaster>lambdaQuery()
                        .orderByAsc(DrugMaster::getId))
                .stream()
                .filter(row -> same(normalized, row.getGenericName())
                        || same(normalized, row.getIngredient())
                        || aliasMatched(normalized, row.getAliases()))
                .findFirst()
                .orElse(null);
    }

    private boolean aliasMatched(String normalized, String aliases) {
        if (isBlank(aliases)) {
            return false;
        }
        for (String alias : aliases.split("[,，、/]")) {
            if (same(normalized, alias)) {
                return true;
            }
        }
        return false;
    }

    private boolean same(String normalized, String candidate) {
        return !isBlank(candidate) && normalized.equals(DrugCatalog.normalize(candidate));
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}