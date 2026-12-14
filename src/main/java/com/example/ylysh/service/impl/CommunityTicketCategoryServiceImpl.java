package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CommunityTicketCategory;
import com.example.ylysh.mapper.CommunityTicketCategoryMapper;
import com.example.ylysh.service.CommunityTicketCategoryService;
import com.example.ylysh.service.CommunityWorkOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 社区工单分类字典实现：编码唯一、启用停用、删除前校验是否被工单引用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommunityTicketCategoryServiceImpl
        extends ServiceImpl<CommunityTicketCategoryMapper, CommunityTicketCategory>
        implements CommunityTicketCategoryService {

    private final CommunityWorkOrderService communityWorkOrderService;

    @Override
    public List<CommunityTicketCategory> listEnabled() {
        return list(Wrappers.<CommunityTicketCategory>lambdaQuery()
                .eq(CommunityTicketCategory::getEnabled, CommunityTicketCategory.ENABLED)
                .orderByAsc(CommunityTicketCategory::getSortNo)
                .orderByAsc(CommunityTicketCategory::getId));
    }

    @Override
    public List<CommunityTicketCategory> listAll() {
        return list(Wrappers.<CommunityTicketCategory>lambdaQuery()
                .orderByAsc(CommunityTicketCategory::getSortNo)
                .orderByAsc(CommunityTicketCategory::getId));
    }

    @Override
    public CommunityTicketCategory getByCode(String categoryCode) {
        if (categoryCode == null || categoryCode.isBlank()) {
            return null;
        }
        return getOne(Wrappers.<CommunityTicketCategory>lambdaQuery()
                .eq(CommunityTicketCategory::getCategoryCode, categoryCode.trim()), false);
    }

    @Override
    public boolean isCodeAvailable(String categoryCode, Long excludeId) {
        if (categoryCode == null || categoryCode.isBlank()) {
            return false;
        }
        CommunityTicketCategory existing = getOne(Wrappers.<CommunityTicketCategory>lambdaQuery()
                .eq(CommunityTicketCategory::getCategoryCode, categoryCode.trim()), false);
        return existing == null || existing.getId().equals(excludeId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CommunityTicketCategory create(String categoryName, String categoryCode, String source,
                                          Integer sortNo, String remark) {
        String name = normalize(categoryName);
        String code = normalize(categoryCode);
        if (name == null) {
            throw new IllegalArgumentException("分类名称不能为空");
        }
        if (code == null) {
            throw new IllegalArgumentException("分类编码不能为空");
        }
        if (!isCodeAvailable(code, null)) {
            throw new IllegalArgumentException("分类编码已存在：" + code);
        }
        CommunityTicketCategory category = new CommunityTicketCategory();
        category.setCategoryName(name);
        category.setCategoryCode(code);
        category.setSource(normalize(source));
        category.setSortNo(sortNo == null ? 0 : sortNo);
        category.setEnabled(CommunityTicketCategory.ENABLED);
        category.setRemark(normalize(remark));
        category.setCreateTime(LocalDateTime.now());
        category.setUpdateTime(LocalDateTime.now());
        save(category);
        log.info("社区工单分类已创建：{}[{}]", name, code);
        return category;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateCategory(Long id, String categoryName, String categoryCode, String source,
                                  Integer sortNo, Integer enabled, String remark) {
        CommunityTicketCategory category = getById(id);
        if (category == null) {
            return false;
        }
        String code = normalize(categoryCode);
        if (code == null) {
            throw new IllegalArgumentException("分类编码不能为空");
        }
        if (!isCodeAvailable(code, id)) {
            throw new IllegalArgumentException("分类编码已存在：" + code);
        }
        String name = normalize(categoryName);
        if (name != null) {
            category.setCategoryName(name);
        }
        category.setCategoryCode(code);
        category.setSource(normalize(source));
        if (sortNo != null) {
            category.setSortNo(sortNo);
        }
        if (enabled != null) {
            category.setEnabled(enabled == CommunityTicketCategory.DISABLED
                    ? CommunityTicketCategory.DISABLED : CommunityTicketCategory.ENABLED);
        }
        category.setRemark(normalize(remark));
        category.setUpdateTime(LocalDateTime.now());
        updateById(category);
        log.info("社区工单分类已更新：{}[{}]", category.getCategoryName(), code);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean delete(Long id) {
        CommunityTicketCategory category = getById(id);
        if (category == null) {
            return false;
        }
        String source = category.getSource();
        if (source != null && !source.isBlank() && communityWorkOrderService.countBySource(source) > 0) {
            log.warn("社区工单分类 {} 仍被 {} 张工单引用，拒绝删除", category.getCategoryCode(),
                    communityWorkOrderService.countBySource(source));
            return false;
        }
        removeById(id);
        log.info("社区工单分类已删除：{}[{}]", category.getCategoryName(), category.getCategoryCode());
        return true;
    }

    @Override
    public List<Map<String, Object>> statistics() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (CommunityTicketCategory category : listAll()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", category.getId());
            item.put("categoryName", category.getCategoryName());
            item.put("categoryCode", category.getCategoryCode());
            item.put("source", category.getSource());
            item.put("sortNo", category.getSortNo());
            item.put("enabled", category.getEnabled());
            long count = category.getSource() == null ? 0L
                    : communityWorkOrderService.countBySource(category.getSource());
            item.put("orderCount", count);
            result.add(item);
        }
        return result;
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }
}
