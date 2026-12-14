package com.example.ylysh.agent;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityTicketCategory;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.CommunityWorkOrderEvent;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityTicketCategoryService;
import com.example.ylysh.service.CommunityWorkOrderEventService;
import com.example.ylysh.service.CommunityWorkOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 社区侧工单工具：把社区端的工单查询、状态流转与分类字典管理暴露成智能体工具。
 * <p>
 * 为什么单独成类：{@link AgentToolRegistry} 已承载家庭/老人端的核心工具，
 * 社区端的建单、接单、完成、升级与分类维护是另一套权限与术语，混在一起会让
 * 注册表继续膨胀、也不利于按端评审。注册表只在启动时把这里定义的工具并入同一张表，
 * 确认、审计、轨迹链路完全一致。
 * <p>
 * 约定：
 * <ul>
 *   <li>查询类工具只读并给出缓存时效；写操作标记 mutating 且在
 *       {@link AgentTool#MUTATING_TOOLS} 与 {@link AgentRiskPolicy} 中登记；</li>
 *   <li>操作人以 {@link UserContext} 当前登录社区账号为准，不由入参指定，
 *       避免智能体越权操作他人名下的工单；</li>
 *   <li>所有处理器统一经 {@link #safely} 兜底，异常以 summary + error 返回，
 *       不把堆栈直接抛给对话层。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentCommunityToolCatalog {

    private final CommunityWorkOrderService communityWorkOrderService;
    private final CommunityTicketCategoryService categoryService;
    private final CommunityWorkOrderEventService eventService;
    private final AuditLogService auditLogService;

    /** 合并进注册表的全部社区侧工具 */
    public Map<String, AgentTool> tools() {
        Map<String, AgentTool> tools = new LinkedHashMap<>();
        registerReadTools(tools);
        registerWriteTools(tools);
        return tools;
    }

    private void registerReadTools(Map<String, AgentTool> tools) {
        tools.put("community.workorder.list", new AgentTool("community.workorder.list", "社区工单列表",
                "按状态、来源、关键词与时间范围查询社区工单，带 SLA 剩余时间与超时标记；"
                        + "用于回答「今天有哪些待接单」「超时工单有几张」",
                false,
                params(param("status", "integer", "0-待接单，1-处理中，2-已完成，3-已超时，不填为全部"),
                        param("onlyMine", "boolean", "只看本人处理的工单，默认 false"),
                        param("elderId", "integer", "指定老人ID，用于按老人过滤"),
                        param("elderIds", "array", "老人ID列表，与 elderId 合并去重"),
                        param("keyword", "string", "工单号/老人姓名/标题关键词"),
                        param("source", "string", "工单来源编码，如 sos/missed/heart/device"),
                        param("from", "string", "起始日期 yyyy-MM-dd"),
                        param("to", "string", "结束日期 yyyy-MM-dd（含当日）"),
                        param("page", "integer", "页码，从 1 开始，默认 1"),
                        param("size", "integer", "每页条数，1~50，默认 10")),
                (args -> safely(args, this::listWorkOrders))).withCacheTtl(15));

        tools.put("community.workorder.detail", new AgentTool("community.workorder.detail", "社区工单详情",
                "查看一张工单的老人、来源、风险等级、SLA 与处理时间线，"
                        + "用于回答「这张工单处理到哪一步了」",
                false,
                params(param("orderId", "integer", "工单ID")),
                (args -> safely(args, this::workOrderDetail))).withCacheTtl(10));

        tools.put("community.category.list", new AgentTool("community.category.list", "工单分类列表",
                "查看工单分类字典（含编码、关联来源、排序与启用状态），"
                        + "用于建单时选择分类、解释来源编码含义",
                false,
                params(param("includeDisabled", "boolean", "是否包含已停用分类，默认 false")),
                (args -> safely(args, this::listCategories))).withCacheTtl(60));

        tools.put("community.category.statistics", new AgentTool("community.category.statistics", "工单分类统计",
                "按分类统计工单数量，包含数量为 0 的分类，"
                        + "用于回答「哪类工单最多」「有没有长期无单的分类」",
                false, params(), (args -> safely(args, this::categoryStatistics))).withCacheTtl(30));
    }

    private void registerWriteTools(Map<String, AgentTool> tools) {
        tools.put("community.workorder.create", new AgentTool("community.workorder.create", "新建社区工单",
                "为老人手动建立社区工单并按来源自动派单，带 SLA 时限；属于写操作，需用户确认后执行",
                true,
                params(param("elderId", "integer", "老人ID"),
                        param("elderName", "string", "老人姓名，不填时按老人档案补齐"),
                        param("elderPhone", "string", "联系电话，不填时按老人档案补齐"),
                        param("source", "string", "工单来源编码，如 sos/missed/heart/device/visit/manual"),
                        param("title", "string", "工单标题"),
                        param("content", "string", "工单内容"),
                        param("riskLevel", "string", "风险等级 high/medium/low，默认 medium")),
                (args -> safely(args, this::createWorkOrder))));

        tools.put("community.workorder.accept", new AgentTool("community.workorder.accept", "社区工单接单",
                "认领一张待接单工单，开始处理；属于写操作，需用户确认后执行",
                true,
                params(param("orderId", "integer", "工单ID")),
                (args -> safely(args, this::acceptWorkOrder))));

        tools.put("community.workorder.finish", new AgentTool("community.workorder.finish", "完成社区工单",
                "登记处理结果并完成工单，完成后进入家属回访确认环节；属于写操作，需用户确认后执行",
                true,
                params(param("orderId", "integer", "工单ID"),
                        param("remark", "string", "处理结果说明")),
                (args -> safely(args, this::finishWorkOrder))));

        tools.put("community.workorder.escalate", new AgentTool("community.workorder.escalate", "升级社区工单",
                "把工单上报街道或联动急救，可同时标记需要上门；仅未完成工单可升级，"
                        + "属于高风险写操作，需用户二次确认后执行",
                true,
                params(param("orderId", "integer", "工单ID"),
                        param("level", "string", "升级级别 street-上报街道，emergency-联动急救"),
                        param("reason", "string", "升级原因"),
                        param("visitRequired", "boolean", "是否需要上门，默认 false")),
                (args -> safely(args, this::escalateWorkOrder))));

        tools.put("community.category.create", new AgentTool("community.category.create", "新增工单分类",
                "在分类字典中新增一个工单分类，编码全局唯一；属于写操作，需用户确认后执行",
                true,
                params(param("categoryName", "string", "分类名称"),
                        param("categoryCode", "string", "分类编码，全局唯一"),
                        param("source", "string", "关联工单来源 community_work_order.source，可空"),
                        param("sortNo", "integer", "排序号，默认 0"),
                        param("remark", "string", "备注")),
                (args -> safely(args, this::createCategory))));

        tools.put("community.category.update", new AgentTool("community.category.update", "修改工单分类",
                "修改分类名称、编码、关联来源、排序或启用状态；属于写操作，需用户确认后执行",
                true,
                params(param("id", "integer", "分类ID"),
                        param("categoryName", "string", "分类名称"),
                        param("categoryCode", "string", "分类编码，全局唯一"),
                        param("source", "string", "关联工单来源，可空"),
                        param("sortNo", "integer", "排序号"),
                        param("enabled", "boolean", "是否启用"),
                        param("remark", "string", "备注")),
                (args -> safely(args, this::updateCategory))));

        tools.put("community.category.delete", new AgentTool("community.category.delete", "删除工单分类",
                "删除一个未被工单引用的分类；仍被工单引用时拒绝删除，"
                        + "属于高风险写操作，需用户二次确认后执行",
                true,
                params(param("id", "integer", "分类ID")),
                (args -> safely(args, this::deleteCategory))));
    }

    // ------------------------------------------------------------------
    // 只读工具
    // ------------------------------------------------------------------

    private Map<String, Object> listWorkOrders(Map<String, Object> args) {
        Integer status = intArg(args, "status");
        boolean onlyMine = boolArg(args, "onlyMine");
        String keyword = textArg(args, "keyword");
        String source = textArg(args, "source");
        String from = textArg(args, "from");
        String to = textArg(args, "to");
        int page = clamp(intArg(args, "page"), 1, Integer.MAX_VALUE, 1);
        int size = clamp(intArg(args, "size"), 1, 50, 10);

        List<Long> elderIds = elderIdsArg(args);
        if (elderIds.isEmpty()) {
            return result("请指定要查询的老人范围（elderId 或 elderIds）", Map.of("items", List.of(),
                    "total", 0, "page", page, "size", size));
        }
        Long viewerId = UserContext.getUserId();
        Map<String, Object> data = communityWorkOrderService.pageOrders(status, onlyMine, viewerId,
                elderIds, keyword, source, from, to, page, size);
        return result("查询到 " + data.get("total") + " 张工单", data);
    }

    private Map<String, Object> workOrderDetail(Map<String, Object> args) {
        Long orderId = longArg(args, "orderId");
        if (orderId == null) {
            return result("请提供工单ID（orderId）", Map.of("error", "缺少 orderId"));
        }
        CommunityWorkOrder order = communityWorkOrderService.getById(orderId);
        if (order == null) {
            return result("工单不存在：" + orderId, Map.of("error", "工单不存在"));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", order.getId());
        data.put("orderNo", order.getOrderNo());
        data.put("elderId", order.getElderId());
        data.put("elderName", order.getElderName());
        data.put("elderPhone", order.getElderPhone());
        data.put("source", order.getSource());
        data.put("title", order.getTitle());
        data.put("content", order.getContent());
        data.put("riskLevel", order.getRiskLevel());
        data.put("status", order.getStatus());
        data.put("statusLabel", statusLabel(order.getStatus()));
        data.put("assigneeName", order.getAssigneeName());
        data.put("assigneeRole", order.getAssigneeRole());
        data.put("slaMinutes", order.getSlaMinutes());
        data.put("deadline", order.getDeadline());
        data.put("acceptTime", order.getAcceptTime());
        data.put("finishTime", order.getFinishTime());
        data.put("finishRemark", order.getFinishRemark());
        data.put("escalateLevel", order.getEscalateLevel());
        data.put("visitRequired", order.getVisitRequired());
        data.put("confirmStatus", order.getConfirmStatus());
        data.put("createTime", order.getCreateTime());

        List<Map<String, Object>> timeline = new ArrayList<>();
        for (CommunityWorkOrderEvent event : eventService.timeline(orderId)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("action", event.getAction());
            item.put("actionLabel", event.getActionLabel());
            item.put("operatorName", event.getOperatorName());
            item.put("operatorRole", event.getOperatorRole());
            item.put("remark", event.getRemark());
            item.put("createdAt", event.getCreatedAt());
            timeline.add(item);
        }
        data.put("timeline", timeline);
        return result("工单 " + order.getOrderNo() + " 当前状态：" + statusLabel(order.getStatus()), data);
    }

    private Map<String, Object> listCategories(Map<String, Object> args) {
        boolean includeDisabled = boolArg(args, "includeDisabled");
        List<CommunityTicketCategory> categories = includeDisabled
                ? categoryService.listAll() : categoryService.listEnabled();
        List<Map<String, Object>> items = new ArrayList<>();
        for (CommunityTicketCategory category : categories) {
            items.add(categoryVo(category));
        }
        return result("共 " + items.size() + " 个分类", Map.of("items", items));
    }

    private Map<String, Object> categoryStatistics(Map<String, Object> args) {
        List<Map<String, Object>> items = categoryService.statistics();
        long total = items.stream().mapToLong(item -> ((Number) item.get("orderCount")).longValue()).sum();
        return result("共 " + items.size() + " 个分类，累计 " + total + " 张工单",
                Map.of("items", items, "total", total));
    }

    // ------------------------------------------------------------------
    // 写工具
    // ------------------------------------------------------------------

    private Map<String, Object> createWorkOrder(Map<String, Object> args) {
        Long elderId = longArg(args, "elderId");
        if (elderId == null) {
            return result("请提供老人ID（elderId）", Map.of("error", "缺少 elderId"));
        }
        String source = textArg(args, "source");
        if (source.isEmpty()) {
            source = "manual";
        }
        CommunityWorkOrder order = communityWorkOrderService.createOrder(elderId,
                textArg(args, "elderName"), textArg(args, "elderPhone"), source,
                textArg(args, "title"), textArg(args, "content"), textArg(args, "riskLevel"));
        auditLogService.record("community.workorder.create", "community_work_order", order.getId(),
                "创建工单：" + order.getOrderNo(), elderId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", order.getId());
        data.put("orderNo", order.getOrderNo());
        data.put("status", order.getStatus());
        data.put("assigneeName", order.getAssigneeName());
        data.put("slaMinutes", order.getSlaMinutes());
        return result("已创建工单 " + order.getOrderNo() + "，SLA " + order.getSlaMinutes() + " 分钟", data);
    }

    private Map<String, Object> acceptWorkOrder(Map<String, Object> args) {
        Long orderId = requireOrderId(args);
        if (orderId == null) {
            return missingOrderId();
        }
        boolean accepted = communityWorkOrderService.accept(orderId, UserContext.getUserId());
        if (!accepted) {
            return result("接单失败：工单不存在、已派他人或状态不允许", Map.of("error", "接单失败"));
        }
        auditLogService.record("community.workorder.accept", "community_work_order", orderId, "已接单", null);
        return result("已接单：" + orderId, Map.of("id", orderId));
    }

    private Map<String, Object> finishWorkOrder(Map<String, Object> args) {
        Long orderId = requireOrderId(args);
        if (orderId == null) {
            return missingOrderId();
        }
        boolean finished = communityWorkOrderService.finish(orderId, UserContext.getUserId(),
                textArg(args, "remark"));
        if (!finished) {
            return result("完成失败：工单不存在或状态不允许", Map.of("error", "完成失败"));
        }
        auditLogService.record("community.workorder.finish", "community_work_order", orderId,
                "已完成：" + textArg(args, "remark"), null);
        return result("已完成工单：" + orderId, Map.of("id", orderId));
    }

    private Map<String, Object> escalateWorkOrder(Map<String, Object> args) {
        Long orderId = requireOrderId(args);
        if (orderId == null) {
            return missingOrderId();
        }
        String level = textArg(args, "level");
        boolean escalated = communityWorkOrderService.escalate(orderId, UserContext.getUserId(),
                level, textArg(args, "reason"), boolArg(args, "visitRequired"));
        if (!escalated) {
            return result("升级失败：工单不存在、已完成或升级级别无效", Map.of("error", "升级失败"));
        }
        auditLogService.record("community.workorder.escalate", "community_work_order", orderId,
                "升级到 " + level, null);
        return result("已升级工单：" + orderId + "，级别 " + level, Map.of("id", orderId, "level", level));
    }

    private Map<String, Object> createCategory(Map<String, Object> args) {
        CommunityTicketCategory category = categoryService.create(textArg(args, "categoryName"),
                textArg(args, "categoryCode"), textArg(args, "source"), intArg(args, "sortNo"),
                textArg(args, "remark"));
        auditLogService.record("community.category.create", "community_ticket_category", category.getId(),
                "新增分类：" + category.getCategoryName(), null);
        return result("已新增分类：" + category.getCategoryName(), Map.of("items", List.of(categoryVo(category))));
    }

    private Map<String, Object> updateCategory(Map<String, Object> args) {
        Long id = longArg(args, "id");
        if (id == null) {
            return result("请提供分类ID（id）", Map.of("error", "缺少 id"));
        }
        boolean updated = categoryService.updateCategory(id, textArg(args, "categoryName"),
                textArg(args, "categoryCode"), textArg(args, "source"), intArg(args, "sortNo"),
                boolOrNull(args, "enabled"), textArg(args, "remark"));
        if (!updated) {
            return result("分类不存在：" + id, Map.of("error", "分类不存在"));
        }
        auditLogService.record("community.category.update", "community_ticket_category", id,
                "修改分类", null);
        return result("已更新分类：" + id, Map.of("id", id));
    }

    private Map<String, Object> deleteCategory(Map<String, Object> args) {
        Long id = longArg(args, "id");
        if (id == null) {
            return result("请提供分类ID（id）", Map.of("error", "缺少 id"));
        }
        boolean deleted = categoryService.delete(id);
        if (!deleted) {
            return result("删除失败：分类不存在或仍被工单引用", Map.of("error", "删除失败"));
        }
        auditLogService.record("community.category.delete", "community_ticket_category", id,
                "删除分类", null);
        return result("已删除分类：" + id, Map.of("id", id));
    }

    // ------------------------------------------------------------------
    // 通用辅助
    // ------------------------------------------------------------------

    /** 异常兜底：把处理器抛出的异常转成工具出参，避免堆栈直接进入对话层。 */
    private Map<String, Object> safely(Map<String, Object> args,
                                       java.util.function.Function<Map<String, Object>, Map<String, Object>> handler) {
        try {
            return handler.apply(args);
        } catch (Exception ex) {
            String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            log.warn("社区工具执行失败：{}", message);
            return result("操作失败：" + message, Map.of("error", message));
        }
    }

    private Map<String, Object> categoryVo(CommunityTicketCategory category) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", category.getId());
        item.put("categoryName", category.getCategoryName());
        item.put("categoryCode", category.getCategoryCode());
        item.put("source", category.getSource());
        item.put("sortNo", category.getSortNo());
        item.put("enabled", category.getEnabled());
        item.put("remark", category.getRemark());
        return item;
    }

    private Long requireOrderId(Map<String, Object> args) {
        return longArg(args, "orderId");
    }

    private Map<String, Object> missingOrderId() {
        return result("请提供工单ID（orderId）", Map.of("error", "缺少 orderId"));
    }

    private List<Long> elderIdsArg(Map<String, Object> args) {
        List<Long> ids = new ArrayList<>();
        Long single = longArg(args, "elderId");
        if (single != null) {
            ids.add(single);
        }
        Object raw = args == null ? null : args.get("elderIds");
        if (raw instanceof Iterable<?> iterable) {
            for (Object value : iterable) {
                Long id = toLong(value);
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        return ids.stream().distinct().toList();
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private Long longArg(Map<String, Object> args, String name) {
        return args == null ? null : toLong(args.get(name));
    }

    private Integer intArg(Map<String, Object> args, String name) {
        Long value = longArg(args, name);
        return value == null ? null : value.intValue();
    }

    private boolean boolArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw instanceof Boolean value) {
            return value;
        }
        return raw != null && ("true".equalsIgnoreCase(String.valueOf(raw))
                || "是".equals(String.valueOf(raw)) || "1".equals(String.valueOf(raw)));
    }

    private Integer boolOrNull(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Boolean value) {
            return value ? CommunityTicketCategory.ENABLED : CommunityTicketCategory.DISABLED;
        }
        if ("true".equalsIgnoreCase(String.valueOf(raw)) || "1".equals(String.valueOf(raw))) {
            return CommunityTicketCategory.ENABLED;
        }
        if ("false".equalsIgnoreCase(String.valueOf(raw)) || "0".equals(String.valueOf(raw))) {
            return CommunityTicketCategory.DISABLED;
        }
        return null;
    }

    private String textArg(Map<String, Object> args, String name) {
        Object raw = args == null ? null : args.get(name);
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private int clamp(Integer value, int min, int max, int fallback) {
        if (value == null) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private String statusLabel(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case CommunityWorkOrder.STATUS_PENDING -> "待接单";
            case CommunityWorkOrder.STATUS_PROCESSING -> "处理中";
            case CommunityWorkOrder.STATUS_DONE -> "已完成";
            case CommunityWorkOrder.STATUS_OVERDUE -> "已超时";
            default -> "未知";
        };
    }

    @SafeVarargs
    private final Map<String, Object> params(Map.Entry<String, Map<String, Object>>... entries) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : entries) {
            properties.put(entry.getKey(), entry.getValue());
        }
        return properties;
    }

    private Map.Entry<String, Map<String, Object>> param(String name, String type, String description) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        schema.put("description", description);
        return Map.entry(name, schema);
    }

    private Map<String, Object> result(String summary, Map<String, Object> data) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("data", data == null ? Map.of() : data);
        return result;
    }
}
