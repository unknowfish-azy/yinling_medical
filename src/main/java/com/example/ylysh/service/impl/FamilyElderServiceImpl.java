package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyElder;
import com.example.ylysh.mapper.FamilyElderMapper;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;

@Service
@RequiredArgsConstructor
public class FamilyElderServiceImpl extends ServiceImpl<FamilyElderMapper, FamilyElder>
        implements FamilyElderService {

    private final ElderService elderService;

    @Override
    public List<Long> elderIdsOf(Long userId) {
        return list(Wrappers.<FamilyElder>lambdaQuery().eq(FamilyElder::getUserId, userId))
                .stream()
                .map(FamilyElder::getElderId)
                .distinct()
                .toList();
    }

    @Override
    public List<Long> userIdsOfElder(Long elderId) {
        return list(Wrappers.<FamilyElder>lambdaQuery().eq(FamilyElder::getElderId, elderId))
                .stream()
                .map(FamilyElder::getUserId)
                .distinct()
                .toList();
    }

    @Override
    public List<Elder> eldersOf(Long userId) {
        List<Long> elderIds = elderIdsOf(userId);
        if (elderIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Elder> elders = elderService.listByIds(elderIds);
        elders.sort(Comparator.comparing(Elder::getId));
        return elders;
    }

    @Override
    public boolean bind(Long userId, Long elderId, String relation) {
        long exists = count(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getUserId, userId)
                .eq(FamilyElder::getElderId, elderId));
        if (exists > 0) {
            return false;
        }
        FamilyElder binding = new FamilyElder();
        binding.setUserId(userId);
        binding.setElderId(elderId);
        binding.setRelation(relation == null || relation.isBlank() ? "家属" : relation);
        return save(binding);
    }

    @Override
    public boolean unbind(Long userId, Long elderId) {
        return remove(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getUserId, userId)
                .eq(FamilyElder::getElderId, elderId));
    }
}
