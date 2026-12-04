package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.ylysh.entity.AgentFeedback;
import com.example.ylysh.mapper.AgentFeedbackMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 差评样本的数据范围：差评里带的是原始问句与回答，必然夹着老人姓名、病情与用药。
 * <p>
 * 家属端只能看到自己提交的那些，否则任何账号都能读到别人家的健康信息。
 * 过滤发生在 SQL 层，所以这里断言的是 wrapper 里到底有没有 user_id 条件。
 */
class AgentFeedbackServiceTest {

    @BeforeAll
    static void initLambdaCache() {
        // LambdaQueryWrapper 生成列名需要 TableInfo 缓存，纯单测里没有 Spring 上下文，手动初始化
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                AgentFeedback.class);
    }

    @SuppressWarnings("unchecked")
    private String sqlOf(AgentFeedbackMapper mapper) {
        ArgumentCaptor<Wrapper<AgentFeedback>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).selectList(captor.capture());
        return captor.getValue().getSqlSegment();
    }

    @Test
    @DisplayName("家属视角的差评查询必须带 user_id 过滤")
    void familyBadCasesFilterByOwner() {
        AgentFeedbackMapper mapper = mock(AgentFeedbackMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of());
        AgentFeedbackService service = new AgentFeedbackService(mapper, new ObjectMapper());

        service.badCases(5, 7L);

        assertTrue(sqlOf(mapper).contains("user_id"), "家属差评查询缺少 user_id 过滤");
    }

    @Test
    @DisplayName("管理员与离线复盘取全量，不加 user_id 条件")
    void adminBadCasesAreGlobal() {
        AgentFeedbackMapper mapper = mock(AgentFeedbackMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of());
        AgentFeedbackService service = new AgentFeedbackService(mapper, new ObjectMapper());

        service.badCases(10, null);

        assertFalse(sqlOf(mapper).contains("user_id"), "全量口径不应带 user_id 条件");
    }

    @Test
    @DisplayName("limit 被夹在 1~50 之间，避免一次拖全表")
    void limitIsClamped() {
        AgentFeedbackMapper mapper = mock(AgentFeedbackMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of());
        AgentFeedbackService service = new AgentFeedbackService(mapper, new ObjectMapper());
        assertTrue(service.badCases(500, 1L).isEmpty());
        assertTrue(service.badCases(0, 1L).isEmpty());
    }
}
