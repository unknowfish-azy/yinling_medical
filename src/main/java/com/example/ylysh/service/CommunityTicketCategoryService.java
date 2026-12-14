package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.CommunityTicketCategory;

import java.util.List;
import java.util.Map;

/**
 * 社区工单分类字典：维护工单来源/业务分类，供建单下拉、列表筛选与分类统计使用。
 */
public interface CommunityTicketCategoryService extends IService<CommunityTicketCategory> {

    /** 启用中的分类，按排序号升序 */
    List<CommunityTicketCategory> listEnabled();

    /** 全部分类（含停用），按排序号升序 */
    List<CommunityTicketCategory> listAll();

    /** 按编码查询，未找到返回 null */
    CommunityTicketCategory getByCode(String categoryCode);

    /** 编码是否可用（未被占用，或仅被 excludeId 自身占用） */
    boolean isCodeAvailable(String categoryCode, Long excludeId);

    /**
     * 新增分类。
     *
     * @throws IllegalArgumentException 名称为空、编码为空或编码已存在
     */
    CommunityTicketCategory create(String categoryName, String categoryCode, String source,
                                   Integer sortNo, String remark);

    /**
     * 更新分类。
     *
     * @return false 表示分类不存在
     * @throws IllegalArgumentException 编码被其他分类占用
     */
    boolean updateCategory(Long id, String categoryName, String categoryCode, String source,
                           Integer sortNo, Integer enabled, String remark);

    /**
     * 删除分类。已被工单引用的分类不允许删除，避免历史工单查不到归属。
     *
     * @return false 表示分类不存在或仍被工单引用
     */
    boolean delete(Long id);

    /**
     * 分类统计：每个分类的启用状态、排序、关联来源与工单数量。
     * 数量为 0 的分类也会返回，便于管理端发现长期无单的分类。
     */
    List<Map<String, Object>> statistics();
}
