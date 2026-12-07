package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.CareSubject;
import com.example.ylysh.mapper.CareSubjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 统一照护主体解析。
 * <p>
 * 本阶段只做「主体解析」：为既有 elder 等提供 subject_id 口径，不改变旧 elder_id 链路。
 * 新授权/同意表以外键方式挂到 subject_id；旧接口行为保持不变。
 */
@Service
@RequiredArgsConstructor
public class CareSubjectService {

    private final CareSubjectMapper careSubjectMapper;

    /** 按 ref_id + subject_type 查主体；参数不完整或不存在时返回 null */
    public CareSubject find(Long refId, String subjectType) {
        if (refId == null || subjectType == null) {
            return null;
        }
        return careSubjectMapper.selectOne(Wrappers.<CareSubject>lambdaQuery()
                .eq(CareSubject::getRefId, refId)
                .eq(CareSubject::getSubjectType, subjectType)
                .last("limit 1"));
    }

    /** 老人主体解析 */
    public CareSubject findElder(Long elderId) {
        return find(elderId, CareSubject.TYPE_ELDER);
    }

    /** 供新授权/同意表解析 subject_id；无映射时返回 null，不自动建主体 */
    public Long subjectIdOfElder(Long elderId) {
        CareSubject subject = findElder(elderId);
        return subject == null ? null : subject.getId();
    }

    /** 显式注册主体（写路径使用）；已存在则返回既有主体，重复注册不产生第二行 */
    public CareSubject registerIfAbsent(Long refId, String subjectType, String displayName) {
        CareSubject existing = find(refId, subjectType);
        if (existing != null) {
            return existing;
        }
        CareSubject subject = new CareSubject();
        subject.setSubjectType(subjectType);
        subject.setRefId(refId);
        subject.setDisplayName(displayName);
        subject.setStatus(CareSubject.STATUS_ACTIVE);
        subject.setCreatedAt(LocalDateTime.now());
        subject.setUpdatedAt(LocalDateTime.now());
        careSubjectMapper.insert(subject);
        return subject;
    }
}
