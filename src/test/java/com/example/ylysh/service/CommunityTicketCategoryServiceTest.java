package com.example.ylysh.service;

import com.example.ylysh.entity.CommunityTicketCategory;
import com.example.ylysh.mapper.CommunityTicketCategoryMapper;
import com.example.ylysh.service.impl.CommunityTicketCategoryServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 社区工单分类字典单元测试：正常新增/更新/删除、编码唯一与引用校验、异常分支。
 * 数据访问层用 Mockito 打桩，聚焦服务自身的校验与编排逻辑。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("社区工单分类字典")
class CommunityTicketCategoryServiceTest {

    @Mock
    private CommunityTicketCategoryMapper mapper;
    @Mock
    private CommunityWorkOrderService communityWorkOrderService;

    private CommunityTicketCategoryServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new CommunityTicketCategoryServiceImpl(communityWorkOrderService);
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
    }

    private static CommunityTicketCategory category(Long id, String code, String source) {
        CommunityTicketCategory entity = new CommunityTicketCategory();
        entity.setId(id);
        entity.setCategoryName(code + "名称");
        entity.setCategoryCode(code);
        entity.setSource(source);
        entity.setSortNo(10);
        entity.setEnabled(CommunityTicketCategory.ENABLED);
        return entity;
    }

    @Test
    @DisplayName("正常：新增分类并落库，默认启用、排序号兜底为 0")
    void createPersistsCategory() {
        when(mapper.selectOne(any(), eq(false))).thenReturn(null);
        when(mapper.insert(any(CommunityTicketCategory.class))).thenReturn(1);

        CommunityTicketCategory created = service.create("紧急呼救 ", " sos ", "SOS", null, "备注");

        assertEquals("紧急呼救", created.getCategoryName());
        assertEquals("sos", created.getCategoryCode());
        assertEquals("SOS", created.getSource());
        assertEquals(0, created.getSortNo());
        assertEquals(CommunityTicketCategory.ENABLED, created.getEnabled());
        assertNotNull(created.getCreateTime());
        verify(mapper).insert(any(CommunityTicketCategory.class));
    }

    @Test
    @DisplayName("边界：名称或编码为空时拒绝创建")
    void createRejectsBlankFields() {
        assertThrows(IllegalArgumentException.class,
                () -> service.create("  ", "sos", "sos", 1, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.create("紧急呼救", " ", "sos", 1, null));
        verify(mapper, never()).insert(any(CommunityTicketCategory.class));
    }

    @Test
    @DisplayName("异常：编码已存在时拒绝创建")
    void createRejectsDuplicateCode() {
        when(mapper.selectOne(any(), eq(false))).thenReturn(category(9L, "sos", "sos"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create("紧急呼救", "sos", "sos", 1, null));
        assertTrue(ex.getMessage().contains("sos"));
        verify(mapper, never()).insert(any(CommunityTicketCategory.class));
    }

    @Test
    @DisplayName("正常：更新分类名称、来源与排序")
    void updateCategoryAppliesChanges() {
        CommunityTicketCategory existing = category(1L, "sos", "sos");
        when(mapper.selectById(1L)).thenReturn(existing);
        when(mapper.selectOne(any(), eq(false))).thenReturn(null);
        when(mapper.updateById(any(CommunityTicketCategory.class))).thenReturn(1);

        boolean updated = service.updateCategory(1L, "一键呼救", "sos", "sos", 5,
                CommunityTicketCategory.DISABLED, "新备注");

        assertTrue(updated);
        assertEquals("一键呼救", existing.getCategoryName());
        assertEquals("sos", existing.getCategoryCode());
        assertEquals(5, existing.getSortNo());
        assertEquals(CommunityTicketCategory.DISABLED, existing.getEnabled());
        assertEquals("新备注", existing.getRemark());
    }

    @Test
    @DisplayName("边界：更新不存在的分类返回 false")
    void updateMissingReturnsFalse() {
        when(mapper.selectById(404L)).thenReturn(null);
        assertFalse(service.updateCategory(404L, "名称", "code", "sos", 1, 1, null));
    }

    @Test
    @DisplayName("异常：更新为他人占用的编码时拒绝")
    void updateRejectsCodeOwnedByOthers() {
        CommunityTicketCategory existing = category(1L, "old", "sos");
        when(mapper.selectById(1L)).thenReturn(existing);
        when(mapper.selectOne(any(), eq(false))).thenReturn(category(2L, "sos", "sos"));

        assertThrows(IllegalArgumentException.class,
                () -> service.updateCategory(1L, "名称", "sos", "sos", 1, 1, null));
        verify(mapper, never()).updateById(any(CommunityTicketCategory.class));
    }

    @Test
    @DisplayName("正常：未被工单引用的分类可删除")
    void deleteUnreferencedCategory() {
        CommunityTicketCategory existing = category(1L, "sos", "sos");
        when(mapper.selectById(1L)).thenReturn(existing);
        when(communityWorkOrderService.countBySource("sos")).thenReturn(0L);
        when(mapper.deleteById((java.io.Serializable) 1L)).thenReturn(1);

        assertTrue(service.delete(1L));
        verify(mapper).deleteById((java.io.Serializable) 1L);
    }

    @Test
    @DisplayName("异常：仍被工单引用的分类拒绝删除")
    void deleteRefusesReferencedCategory() {
        CommunityTicketCategory existing = category(1L, "sos", "sos");
        when(mapper.selectById(1L)).thenReturn(existing);
        when(communityWorkOrderService.countBySource("sos")).thenReturn(3L);

        assertFalse(service.delete(1L));
        verify(mapper, never()).deleteById(any(java.io.Serializable.class));
    }

    @Test
    @DisplayName("边界：无关联来源的分类删除不受引用校验影响")
    void deleteCategoryWithoutSourceSkipsReferenceCheck() {
        CommunityTicketCategory existing = category(1L, "general", null);
        when(mapper.selectById(1L)).thenReturn(existing);
        when(mapper.deleteById(1L)).thenReturn(1);

        assertTrue(service.delete(1L));
        verify(communityWorkOrderService, never()).countBySource(any());
    }

    @Test
    @DisplayName("边界：删除不存在的分类返回 false")
    void deleteMissingReturnsFalse() {
        when(mapper.selectById(404L)).thenReturn(null);
        assertFalse(service.delete(404L));
    }

    @Test
    @DisplayName("查询：按编码取分类，空白编码返回 null")
    void getByCodeTrimsAndGuards() {
        when(mapper.selectOne(any(), eq(false))).thenReturn(category(1L, "sos", "sos"));
        assertNotNull(service.getByCode(" sos "));
        assertNull(service.getByCode("   "));
        assertNull(service.getByCode(null));
    }

    @Test
    @DisplayName("校验：编码可用性与自身占用排除")
    void codeAvailabilityExcludesSelf() {
        when(mapper.selectOne(any(), eq(false))).thenReturn(category(1L, "sos", "sos"));
        assertFalse(service.isCodeAvailable("sos", null));
        assertTrue(service.isCodeAvailable("sos", 1L));
        assertFalse(service.isCodeAvailable("  ", null));
    }

    @Test
    @DisplayName("统计：汇总每个分类的工单数量，含 0 值分类")
    void statisticsAggregatesOrderCounts() {
        when(mapper.selectList(any())).thenReturn(List.of(
                category(1L, "sos", "sos"), category(2L, "manual", null)));
        when(communityWorkOrderService.countBySource("sos")).thenReturn(7L);

        List<Map<String, Object>> items = service.statistics();

        assertEquals(2, items.size());
        assertEquals(7L, ((Number) items.get(0).get("orderCount")).longValue());
        assertEquals(0L, ((Number) items.get(1).get("orderCount")).longValue());
        verify(communityWorkOrderService, never()).countBySource(null);
    }

    @Test
    @DisplayName("列表：启用/全部两个口径都走排序查询")
    void listEnabledAndAll() {
        when(mapper.selectList(any())).thenReturn(List.of(category(1L, "sos", "sos")));
        assertEquals(1, service.listEnabled().size());
        assertEquals(1, service.listAll().size());
    }
}
