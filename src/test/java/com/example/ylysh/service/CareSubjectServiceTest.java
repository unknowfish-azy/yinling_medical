package com.example.ylysh.service;

import com.example.ylysh.entity.CareSubject;
import com.example.ylysh.mapper.CareSubjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * C-01 主体层单元测试：只验证解析口径，不触库。
 */
@ExtendWith(MockitoExtension.class)
class CareSubjectServiceTest {

    @Mock
    private CareSubjectMapper careSubjectMapper;

    @InjectMocks
    private CareSubjectService careSubjectService;

    @Test
    void findReturnsNullWhenArgumentsIncomplete() {
        assertThat(careSubjectService.find(null, CareSubject.TYPE_ELDER)).isNull();
        assertThat(careSubjectService.find(1L, null)).isNull();
    }

    @Test
    void subjectIdOfElderReturnsIdWhenMapped() {
        CareSubject subject = new CareSubject();
        subject.setId(100L);
        when(careSubjectMapper.selectOne(any())).thenReturn(subject);

        assertThat(careSubjectService.subjectIdOfElder(7L)).isEqualTo(100L);
    }

    @Test
    void subjectIdOfElderReturnsNullWhenAbsent() {
        when(careSubjectMapper.selectOne(any())).thenReturn(null);

        assertThat(careSubjectService.subjectIdOfElder(7L)).isNull();
    }

    @Test
    void registerIfAbsentInsertsWhenAbsent() {
        when(careSubjectMapper.selectOne(any())).thenReturn(null);
        when(careSubjectMapper.insert(any(CareSubject.class))).thenReturn(1);

        CareSubject created = careSubjectService.registerIfAbsent(7L, CareSubject.TYPE_ELDER, "张奶奶");

        assertThat(created.getRefId()).isEqualTo(7L);
        assertThat(created.getSubjectType()).isEqualTo(CareSubject.TYPE_ELDER);
        assertThat(created.getStatus()).isEqualTo(CareSubject.STATUS_ACTIVE);
    }

    @Test
    void registerIfAbsentReturnsExistingWithoutInsert() {
        CareSubject existing = new CareSubject();
        existing.setId(55L);
        existing.setRefId(7L);
        when(careSubjectMapper.selectOne(any())).thenReturn(existing);

        assertThat(careSubjectService.registerIfAbsent(7L, CareSubject.TYPE_ELDER, "张奶奶").getId())
                .isEqualTo(55L);
    }
}
