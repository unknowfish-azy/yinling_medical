package com.example.ylysh.service.ocr;

import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.mapper.DrugMasterMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 药品标准化：主数据优先、内置词典兜底、未命中不猜。
 */
@ExtendWith(MockitoExtension.class)
class DrugStandardizationServiceTest {

    @Mock
    private DrugMasterMapper drugMasterMapper;

    @InjectMocks
    private DrugStandardizationService service;

    @Test
    @DisplayName("主数据通用名归一命中：去掉剂型后缀后相等")
    void matchesDrugMasterGenericName() {
        when(drugMasterMapper.selectList(any())).thenReturn(List.of(
                master(1L, "苯磺酸氨氯地平", "氨氯地平", "络活喜")));

        DrugStandardizationResult result = service.standardize("苯磺酸氨氯地平片");

        assertTrue(result.standardized());
        assertEquals(DrugStandardizationResult.SOURCE_DRUG_MASTER, result.source());
        assertEquals(1L, result.drugId());
        assertEquals("苯磺酸氨氯地平", result.genericName());
        assertEquals("氨氯地平", result.ingredient());
    }

    @Test
    @DisplayName("主数据别名命中：商品名可映射到同一药品")
    void matchesDrugMasterAlias() {
        when(drugMasterMapper.selectList(any())).thenReturn(List.of(
                master(2L, "阿司匹林", "阿司匹林", "拜阿司匹灵,乙酰水杨酸")));

        DrugStandardizationResult result = service.standardize("拜阿司匹灵");

        assertTrue(result.standardized());
        assertEquals("阿司匹林", result.genericName());
    }

    @Test
    @DisplayName("主数据未命中时回退内置词典，来源需如实标记")
    void fallsBackToBuiltinCatalog() {
        when(drugMasterMapper.selectList(any())).thenReturn(List.of());

        DrugStandardizationResult result = service.standardize("盐酸二甲双胍");

        assertTrue(result.standardized());
        assertEquals(DrugStandardizationResult.SOURCE_BUILTIN_CATALOG, result.source());
        assertEquals("二甲双胍", result.genericName());
        assertNull(result.drugId());
    }

    @Test
    @DisplayName("未知药名标记未标准化，不返回猜测结果")
    void unknownDrugIsUnstandardized() {
        when(drugMasterMapper.selectList(any())).thenReturn(List.of());

        DrugStandardizationResult result = service.standardize("完全不存在的药品XYZ");

        assertFalse(result.standardized());
        assertEquals(DrugStandardizationResult.STATUS_UNSTANDARDIZED, result.status());
        assertEquals(DrugStandardizationResult.SOURCE_NONE, result.source());
        assertNull(result.genericName());
        assertNull(result.ingredient());
    }

    @Test
    @DisplayName("空输入直接返回未标准化，不查库")
    void blankInputDoesNotQuery() {
        DrugStandardizationResult result = service.standardize("   ");

        assertFalse(result.standardized());
        assertEquals("", result.query());
    }

    private DrugMaster master(Long id, String genericName, String ingredient, String aliases) {
        DrugMaster row = new DrugMaster();
        row.setId(id);
        row.setGenericName(genericName);
        row.setIngredient(ingredient);
        row.setAliases(aliases);
        row.setCriticality("L2");
        return row;
    }
}