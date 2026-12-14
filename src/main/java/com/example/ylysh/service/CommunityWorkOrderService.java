package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.CommunityWorkOrder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 社区工单：自动建单、自动派单、SLA 超时重派、接单/完成与看板统计。
 */
public interface CommunityWorkOrderService extends IService<CommunityWorkOrder> {

    /**
     * 创建工单并按来源自动派单：心率/漏服优先派社区医生，其余优先派网格员。
     *
     * @return 已落库的工单，派单结果包含处理人信息
     */
    CommunityWorkOrder createOrder(Long elderId, String elderName, String elderPhone,
                                   String source, String title, String content, String riskLevel);

    /**
     * 工单列表（带 SLA 剩余时间、超时标记与可操作标记）。
     *
     * @param status   0-待接单，1-处理中，2-已完成，3-已超时，null 为全部
     * @param onlyMine 是否只看当前登录人
     * @param elderIds 当前社区可管辖的老人ID，空集合表示无权查看任何工单
     */
    List<Map<String, Object>> listVo(Integer status, boolean onlyMine, Long viewerId, List<Long> elderIds);

    /**
     * 后端分页工单列表：支持状态、只看我的、关键词（工单号/老人/标题）、来源与时间范围筛选，
     * 并附带每张工单最近一条处理进展。
     *
     * @param from 起始时间 yyyy-MM-dd，可为空
     * @param to   结束时间 yyyy-MM-dd（含当日），可为空
     */
    Map<String, Object> pageOrders(Integer status, boolean onlyMine, Long viewerId, List<Long> elderIds,
                                   String keyword, String source, String from, String to, int page, int size);

    /** 家属视角工单列表：只读，不带接单/完成等操作标记 */
    List<Map<String, Object>> listForFamily(List<Long> elderIds, int limit);

    /** 升级上报：上报街道或联动急救，可同时标记需上门；仅未完成工单可升级 */
    boolean escalate(Long id, Long operatorId, String level, String reason, boolean visitRequired);

    /** 家属回访确认：仅已完成的工单可确认，status 1-已确认，2-有异议 */
    boolean confirm(Long id, Long familyUserId, String familyName, int confirmStatus, String remark);

    /**
     * 社区人员代登记家属回访：老人或家属不会用手机时，由上门人员替家属登记结果。
     * <p>
     * 与家属自证的区别只在事件流里记录的来源（{@code role} 记为 grid/doctor 而不是 family），
     * 这样管理端质量治理能分清"家属自己确认的"和"社区代登记的"，不至于把代登记当成真实反馈率。
     */
    boolean confirmByStaff(Long id, Long staffId, String staffName, String role,
                           int confirmStatus, String remark);


    /** 接单：仅处理人本人或未派单工单可接，返回 false 表示无权/状态不允许 */
    boolean accept(Long id, Long userId);

    /** 完成工单并记录处理结果 */
    boolean finish(Long id, Long userId, String remark);

    /**
     * 转派工单：仅当前处理人或未派单工单可转，目标必须是同社区启用人员。
     * 转派后保留原 SLA 截止时间，由新处理人继续处理。
     */
    boolean transfer(Long id, Long operatorId, Long targetUserId);

    /**
     * 处置权限判断：未派单、当前处理人本人或社区管理员可操作。
     * 供存证等只校验社区归属的接口复用，避免各处各写一套归属规则。
     */
    boolean canOperate(Long orderId, Long userId);

    /** 社区看板：状态分布、今日新增/完成、平均响应与完成时长、超时数量 */
    Map<String, Object> dashboard(Long viewerId, List<Long> elderIds);

    /**
     * 离职交接：把某人名下所有未完成工单转给同社区启用人员，返回转派数量。
     */
    int reassignUnfinished(Long fromUserId, Long toUserId);

    /**
     * 社区协同考核：按天统计每位工作人员的接单量、完成量、超时量与平均响应时长。
     *
     * @param days  统计周期，支持 7 或 30 天
     * @param staff 本社区启用人员
     */
    Map<String, Object> performance(List<Long> elderIds, int days, List<CommunityUser> staff);

    /** 扫描超时未接单工单并自动重派，返回重派数量 */
    int redispatchOverdue();

    /** 指定时间段的工单指标：新建、完成、超时、平均接单/完成时长 */
    Map<String, Object> periodMetrics(LocalDateTime start, LocalDateTime end);

    /**
     * 按来源统计工单数量，用于分类字典的「分类统计」。
     * source 为空时返回 0。
     */
    long countBySource(String source);
}
