package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.example.ylysh.entity.KnowledgeGap;
import com.example.ylysh.mapper.KnowledgeGapMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 知识缺口中心：类目推断、状态机流转、统计聚合。
 */
class KnowledgeGapServiceTest {

    private final KnowledgeGapMapper mapper = mock(KnowledgeGapMapper.class);
    private final KnowledgeGapService service = new KnowledgeGapService(mapper);

    @Test
    void 零命中应归为未收录且落库为OPEN() {
        when(mapper.insert(any(KnowledgeGap.class))).thenReturn(1);

        service.record("血压怎么测", "血压怎么测", "agent", 1L, 2L, 0D, 0);

        ArgumentCaptor<KnowledgeGap> captor = ArgumentCaptor.forClass(KnowledgeGap.class);
        verify(mapper).insert(captor.capture());
        KnowledgeGap gap = captor.getValue();
        assertThat(gap.getStatus()).isEqualTo(KnowledgeGapService.STATUS_OPEN);
        assertThat(gap.getCategory()).isEqualTo(KnowledgeGapService.CATEGORY_MISSING);
        assertThat(gap.getHits()).isZero();
    }

    @Test
    void 有命中但低分应归为未给推荐量() {
        when(mapper.insert(any(KnowledgeGap.class))).thenReturn(1);

        service.record("降压药吃多少", "降压药吃多少", "agent", 1L, 2L, 3.2D, 2);

        ArgumentCaptor<KnowledgeGap> captor = ArgumentCaptor.forClass(KnowledgeGap.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getCategory()).isEqualTo(KnowledgeGapService.CATEGORY_WEAK_HIT);
    }

    @Test
    void 归一化问法为空不应落库() {
        service.record("x", "  ", "agent", null, null, 0D, 0);
        verify(mapper, never()).insert(any(KnowledgeGap.class));
    }

    @Test
    void 非法状态应被拒绝() {
        when(mapper.selectById(1L)).thenReturn(new KnowledgeGap());
        assertThatThrownBy(() -> service.updateStatus(1L, "DONE", 9L, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("非法的缺口状态");
    }

    @Test
    void 标记已解决应写入解决时间与处理人() {
        when(mapper.selectById(1L)).thenReturn(new KnowledgeGap());
        when(mapper.update(isNull(), any())).thenReturn(1);

        service.updateStatus(1L, KnowledgeGapService.STATUS_RESOLVED, 9L, "已补录条目");

        ArgumentCaptor<UpdateWrapper<KnowledgeGap>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        UpdateWrapper<KnowledgeGap> wrapper = captor.getValue();
        assertThat(wrapper.getSqlSet()).contains("status").contains("resolved_at").contains("resolved_by");
    }

    @Test
    void 重新打开应清空解决信息() {
        when(mapper.selectById(1L)).thenReturn(new KnowledgeGap());
        when(mapper.update(isNull(), any())).thenReturn(1);

        service.updateStatus(1L, KnowledgeGapService.STATUS_OPEN, 9L, null);

        ArgumentCaptor<UpdateWrapper<KnowledgeGap>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSet()).contains("resolved_at").contains("resolution_note");
    }

    @Test
    void 批量闭环按归一化问法更新() {
        when(mapper.update(isNull(), any())).thenReturn(3);

        int rows = service.batchStatus("血压怎么测", KnowledgeGapService.STATUS_IGNORED, 9L, "重复类目");

        assertThat(rows).isEqualTo(3);
        ArgumentCaptor<UpdateWrapper<KnowledgeGap>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSet()).contains("status");
        assertThat(captor.getValue().getSqlSet()).contains("status");
        assertThat(captor.getValue().getTargetSql()).contains("normalized");
    }

    @Test
    void 统计应返回状态与类目分布() {
        when(mapper.selectMaps(any())).thenReturn(
                List.of(Map.of("status", "OPEN", "cnt", 5), Map.of("status", "RESOLVED", "cnt", 2)),
                List.of(Map.of("category", "未收录", "cnt", 4)));
        when(mapper.selectCount(any())).thenReturn(7L);

        Map<String, Object> stats = service.stats(30);

        assertThat(stats).containsEntry("total", 7L).containsEntry("openCount", 5);
        assertThat((Map<String, Object>) stats.get("byStatus")).containsEntry("OPEN", 5);
        assertThat((Map<String, Object>) stats.get("byCategory")).containsEntry("未收录", 4);
    }

    @Test
    void 明细查询应按状态过滤() {
        when(mapper.selectList(any())).thenReturn(List.of(new KnowledgeGap()));

        List<KnowledgeGap> items = service.list(30, KnowledgeGapService.STATUS_OPEN, null, 50);

        assertThat(items).hasSize(1);
        ArgumentCaptor<QueryWrapper<KnowledgeGap>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(mapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("status");
    }

    @Test
    void 顶部聚合应透传归一化问法() {
        when(mapper.selectMaps(any())).thenReturn(List.of(
                Map.of("normalized", "血压怎么测", "sample_query", "血压怎么测", "hits", 7)));

        List<Map<String, Object>> top = service.top(30, 20);

        assertThat(top).hasSize(1);
        assertThat(top.get(0)).containsEntry("normalized", "血压怎么测").containsEntry("hits", 7);
        verify(mapper).selectMaps(any());
    }
}
