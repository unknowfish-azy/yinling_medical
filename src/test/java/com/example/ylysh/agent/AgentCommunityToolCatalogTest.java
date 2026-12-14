package com.example.ylysh.agent;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityTicketCategory;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.CommunityWorkOrderEvent;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityTicketCategoryService;
import com.example.ylysh.service.CommunityWorkOrderEventService;
import com.example.ylysh.service.CommunityWorkOrderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 社区侧工单工具测试：覆盖工具清单、只读查询、状态流转、分类管理与异常兜底，
 * 并验证注册表会把社区工具并入同一张工具表。
 */
@DisplayName("社区侧工单工具")
class AgentCommunityToolCatalogTest {

    private CommunityWorkOrderService workOrderService;
    private CommunityTicketCategoryService categoryService;
    private CommunityWorkOrderEventService eventService;
    private AuditLogService auditLogService;
    private AgentCommunityToolCatalog catalog;

    @BeforeEach
    void setUp() {
        workOrderService = mock(CommunityWorkOrderService.class);
        categoryService = mock(CommunityTicketCategoryService.class);
        eventService = mock(CommunityWorkOrderEventService.class);
        auditLogService = mock(AuditLogService.class);
        catalog = new AgentCommunityToolCatalog(workOrderService, categoryService, eventService,
                auditLogService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    // ------------------------------------------------------------------
    // 工具清单与风险登记
    // ------------------------------------------------------------------

    @Test
    @DisplayName("清单：11 个工具齐备，写操作标记 mutating 且已登记")
    void exposesAllToolsWithMutatingFlags() {
        Map<String, AgentTool> tools = catalog.tools();

        assertEquals(11, tools.size());
        for (String name : List.of("community.workorder.create", "community.workorder.accept",
                "community.workorder.finish", "community.workorder.escalate",
                "community.category.create", "community.category.update", "community.category.delete")) {
            assertTrue(tools.get(name).mutating(), name + " 必须是写操作");
            assertTrue(AgentTool.MUTATING_TOOLS.contains(name), name + " 必须登记为写工具");
        }
        for (String name : List.of("community.workorder.list", "community.workorder.detail",
                "community.category.list", "community.category.statistics")) {
            assertFalse(tools.get(name).mutating(), name + " 必须是只读操作");
        }
    }

    @Test
    @DisplayName("风险分级：升级/删除分类二次确认，建单/完成/改分类普通确认")
    void riskLevelsRegistered() {
        assertEquals(AgentRiskPolicy.Level.HIGH, AgentRiskPolicy.of("community.workorder.escalate"));
        assertEquals(AgentRiskPolicy.Level.HIGH, AgentRiskPolicy.of("community.category.delete"));
        assertEquals(AgentRiskPolicy.Level.MEDIUM, AgentRiskPolicy.of("community.workorder.create"));
        assertEquals(AgentRiskPolicy.Level.MEDIUM, AgentRiskPolicy.of("community.workorder.finish"));
        assertEquals(AgentRiskPolicy.Level.MEDIUM, AgentRiskPolicy.of("community.category.create"));
        assertEquals(AgentRiskPolicy.Level.MEDIUM, AgentRiskPolicy.of("community.category.update"));
        assertEquals(AgentRiskPolicy.Level.LOW, AgentRiskPolicy.of("community.workorder.accept"));
    }

    @Test
    @DisplayName("集成：注册表把社区工具并入同一张工具表")
    void registryMergesCommunityTools() {
        AgentFamilyToolCatalog family = mock(AgentFamilyToolCatalog.class);
        when(family.tools()).thenReturn(Map.of());
        AgentToolRegistry registry = new AgentToolRegistry(null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                family, catalog);

        assertNotNull(registry.find("community.workorder.list"));
        assertNotNull(registry.find("community.workorder.escalate"));
        assertNotNull(registry.find("community.category.statistics"));
        assertTrue(registry.all().stream()
                .anyMatch(tool -> "community.category.delete".equals(tool.name())));
    }

    // ------------------------------------------------------------------
    // 工单查询
    // ------------------------------------------------------------------

    @Test
    @DisplayName("查询：未指定老人范围时返回空列表，不越权查全量")
    void listWithoutElderScopeReturnsEmpty() {
        Map<String, Object> result = invoke("community.workorder.list", map("status", 0));

        assertEquals(0, ((Number) data(result).get("total")).longValue());
        verify(workOrderService, never()).pageOrders(any(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("查询：合并 elderId/elderIds 去重后分页查询")
    void listMergesAndDeduplicatesElderIds() {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("total", 2L);
        page.put("items", List.of());
        when(workOrderService.pageOrders(eq(0), eq(true), eq(7L), eq(List.of(1L, 2L)), eq("张"),
                eq("sos"), eq("2026-12-01"), eq("2026-12-31"), eq(1), eq(5))).thenReturn(page);
        UserContext.setUserId(7L);

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("status", 0);
        args.put("onlyMine", true);
        args.put("elderId", 1);
        args.put("elderIds", List.of(1L, 2L));
        args.put("keyword", "张");
        args.put("source", "sos");
        args.put("from", "2026-12-01");
        args.put("to", "2026-12-31");
        args.put("page", 1);
        args.put("size", 5);

        Map<String, Object> result = invoke("community.workorder.list", args);

        assertEquals(2L, ((Number) data(result).get("total")).longValue());
        assertTrue(((String) result.get("summary")).contains("2"));
    }

    @Test
    @DisplayName("边界：size 超出 1~50 时按边界收敛")
    void listClampsPageSize() {
        when(workOrderService.pageOrders(any(), anyBoolean(), any(), any(), any(), any(), any(),
                any(), anyInt(), eq(50))).thenReturn(Map.of("total", 0, "items", List.of()));

        invoke("community.workorder.list", map("elderId", 1, "size", 999));

        verify(workOrderService).pageOrders(any(), anyBoolean(), any(), any(), any(), any(), any(),
                any(), anyInt(), eq(50));
    }

    @Test
    @DisplayName("详情：缺少工单ID / 工单不存在时给出可读错误")
    void detailGuardsMissingOrder() {
        assertTrue(data(invoke("community.workorder.detail", Map.of())).containsKey("error"));
        when(workOrderService.getById(404L)).thenReturn(null);
        Map<String, Object> result = invoke("community.workorder.detail", map("orderId", 404));
        assertTrue(data(result).containsKey("error"));
    }

    @Test
    @DisplayName("详情：正常返回工单字段与处理时间线")
    void detailReturnsFieldsAndTimeline() {
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setId(1L);
        order.setOrderNo("WO20261201-001");
        order.setElderName("张桂兰");
        order.setSource("sos");
        order.setStatus(CommunityWorkOrder.STATUS_PENDING);
        order.setRiskLevel("high");
        when(workOrderService.getById(1L)).thenReturn(order);
        CommunityWorkOrderEvent event = new CommunityWorkOrderEvent();
        event.setAction("create");
        event.setActionLabel("创建工单");
        event.setOperatorName("社区专员小李");
        when(eventService.timeline(1L)).thenReturn(List.of(event));

        Map<String, Object> result = invoke("community.workorder.detail", map("orderId", 1));

        assertEquals("WO20261201-001", data(result).get("orderNo"));
        assertEquals("待接单", data(result).get("statusLabel"));
        List<?> timeline = (List<?>) data(result).get("timeline");
        assertEquals(1, timeline.size());
        assertEquals("创建工单", ((Map<?, ?>) timeline.get(0)).get("actionLabel"));
    }

    // ------------------------------------------------------------------
    // 工单状态流转
    // ------------------------------------------------------------------

    @Test
    @DisplayName("建单：缺老人ID 时拒绝；来源留空按 manual 兜底并写审计")
    void createWorkOrderGuardsAndDefaults() {
        assertTrue(data(invoke("community.workorder.create", map("title", "x")))
                .containsKey("error"));

        CommunityWorkOrder created = new CommunityWorkOrder();
        created.setId(10L);
        created.setOrderNo("WO10");
        created.setStatus(CommunityWorkOrder.STATUS_PENDING);
        created.setSlaMinutes(30);
        when(workOrderService.createOrder(eq(5L), any(), any(), eq("manual"), any(), any(), any()))
                .thenReturn(created);

        Map<String, Object> result = invoke("community.workorder.create",
                map("elderId", 5, "title", "上门关怀"));

        assertEquals(10L, ((Number) data(result).get("id")).longValue());
        verify(auditLogService).record(eq("community.workorder.create"),
                eq("community_work_order"), eq(10L), anyString(), eq(5L));
    }

    @Test
    @DisplayName("接单/完成：失败时返回错误，成功时写审计")
    void acceptAndFinishAuditAndGuard() {
        UserContext.setUserId(9L);
        when(workOrderService.accept(1L, 9L)).thenReturn(false);
        assertTrue(data(invoke("community.workorder.accept", map("orderId", 1)))
                .containsKey("error"));

        when(workOrderService.accept(2L, 9L)).thenReturn(true);
        Map<String, Object> accepted = invoke("community.workorder.accept", map("orderId", 2));
        assertEquals(2L, ((Number) data(accepted).get("id")).longValue());
        verify(auditLogService).record(eq("community.workorder.accept"),
                eq("community_work_order"), eq(2L), anyString(), isNull());

        when(workOrderService.finish(eq(2L), eq(9L), eq("已处理"))).thenReturn(true);
        Map<String, Object> finished = invoke("community.workorder.finish",
                map("orderId", 2, "remark", "已处理"));
        assertEquals(2L, ((Number) data(finished).get("id")).longValue());
        verify(auditLogService).record(eq("community.workorder.finish"),
                eq("community_work_order"), eq(2L), anyString(), isNull());
    }

    @Test
    @DisplayName("升级：失败返回错误；成功回显级别")
    void escalateGuardsAndEchoesLevel() {
        UserContext.setUserId(9L);
        when(workOrderService.escalate(eq(3L), eq(9L), eq("street"), eq("风险升级"), eq(true)))
                .thenReturn(true);
        Map<String, Object> result = invoke("community.workorder.escalate",
                map("orderId", 3, "level", "street", "reason", "风险升级", "visitRequired", true));
        assertEquals("street", data(result).get("level"));

        when(workOrderService.escalate(eq(4L), eq(9L), any(), any(), anyBoolean())).thenReturn(false);
        assertTrue(data(invoke("community.workorder.escalate", map("orderId", 4, "level", "street")))
                .containsKey("error"));
    }

    // ------------------------------------------------------------------
    // 分类管理
    // ------------------------------------------------------------------

    @Test
    @DisplayName("分类：缺失ID / 删除失败 / 新增成功分支")
    void categoryGuardsAndCreate() {
        assertTrue(data(invoke("community.category.update", Map.of())).containsKey("error"));
        when(categoryService.delete(1L)).thenReturn(false);
        assertTrue(data(invoke("community.category.delete", map("id", 1))).containsKey("error"));

        CommunityTicketCategory saved = new CommunityTicketCategory();
        saved.setId(20L);
        saved.setCategoryName("上门关怀");
        saved.setCategoryCode("visit");
        when(categoryService.create(eq("上门关怀"), eq("visit"), any(), any(), any())).thenReturn(saved);
        Map<String, Object> created = invoke("community.category.create",
                map("categoryName", "上门关怀", "categoryCode", "visit"));
        assertEquals(1, ((List<?>) data(created).get("items")).size());
        verify(auditLogService).record(eq("community.category.create"),
                eq("community_ticket_category"), eq(20L), anyString(), isNull());
    }

    @Test
    @DisplayName("异常：底层抛出时由 safely 兜底成错误出参，不外泄堆栈")
    void safelySwallowsExceptions() {
        when(categoryService.create(any(), any(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("分类编码已存在：sos"));

        Map<String, Object> result = invoke("community.category.create",
                map("categoryName", "x", "categoryCode", "sos"));

        assertTrue(data(result).containsKey("error"));
        assertTrue(((String) result.get("summary")).contains("已存在"));
    }

    @Test
    @DisplayName("统计：汇总分类与工单数量")
    void statisticsAggregates() {
        List<Map<String, Object>> stats = new ArrayList<>();
        stats.add(Map.of("orderCount", 5L));
        stats.add(Map.of("orderCount", 0L));
        when(categoryService.statistics()).thenReturn(stats);

        Map<String, Object> result = invoke("community.category.statistics", Map.of());

        assertEquals(5L, ((Number) data(result).get("total")).longValue());
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private Map<String, Object> invoke(String toolName, Map<String, Object> args) {
        AgentTool tool = catalog.tools().get(toolName);
        assertNotNull(tool, "工具不存在：" + toolName);
        return tool.handler().apply(args);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(Map<String, Object> result) {
        return (Map<String, Object>) result.get("data");
    }

    /** 可变参数构造一个有序入参 Map，避免 Map.of 最多 10 对的长度限制。 */
    private static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> args = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            args.put((String) keyValues[i], keyValues[i + 1]);
        }
        return args;
    }
}
