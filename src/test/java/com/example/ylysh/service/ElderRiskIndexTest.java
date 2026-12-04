package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.Elder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 全量风险索引的口径与缓存行为。
 * <p>
 * 这个类存在的最大风险不是算错分，而是<b>分数随看板窗口漂移</b>：
 * 一旦有人把"调用方的 days"传进来当风险窗口，同一位老人换个页面就换个风险档，
 * 社区名单、编制测算、干预优先级会同时跟着动，而且没人看得出是哪一天开始错的。
 * 所以这里把"没有窗口参数"这件事固定住：接口只有 {@code rows()}。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ElderRiskIndexTest {

    @Mock
    private ElderService elderService;
    @Mock
    private VoiceRecordService voiceRecordService;
    @Mock
    private MedicationPlanService medicationPlanService;
    @Mock
    private RiskScoringService riskScoringService;

    private ElderRiskIndex index;

    @BeforeEach
    void setUp() {
        index = new ElderRiskIndex(elderService, voiceRecordService, medicationPlanService, riskScoringService);
        when(voiceRecordService.list(any(Wrapper.class))).thenReturn(List.of());
        when(medicationPlanService.list(any(Wrapper.class))).thenReturn(List.of());
        // 一号 80 分、二号 30 分、三号 45 分
        when(riskScoringService.analyze(anyLong(), anyString(), anyList(), anyList()))
                .thenAnswer(invocation -> riskOf(invocation.getArgument(0)));
    }

    @Test
    @DisplayName("分档阈值 60/40/20：边界值归到更高一档，与风险引擎和资源配置口径一致")
    void bandsFollowThresholds() {
        assertEquals(ElderRiskIndex.CRITICAL, ElderRiskIndex.band(100));
        assertEquals(ElderRiskIndex.CRITICAL, ElderRiskIndex.band(60));
        assertEquals(ElderRiskIndex.HIGH, ElderRiskIndex.band(59));
        assertEquals(ElderRiskIndex.HIGH, ElderRiskIndex.band(40));
        assertEquals(ElderRiskIndex.MEDIUM, ElderRiskIndex.band(39));
        assertEquals(ElderRiskIndex.MEDIUM, ElderRiskIndex.band(20));
        assertEquals(ElderRiskIndex.LOW, ElderRiskIndex.band(19));
        assertEquals(ElderRiskIndex.LOW, ElderRiskIndex.band(0));
    }

    @Test
    @DisplayName("社区为空或空白归到「未分配社区」，不冒充一个真实片区")
    void blankCommunityIsUnassigned() {
        assertEquals(ElderRiskIndex.UNASSIGNED, ElderRiskIndex.communityOf(null));
        assertEquals(ElderRiskIndex.UNASSIGNED, ElderRiskIndex.communityOf(""));
        assertEquals(ElderRiskIndex.UNASSIGNED, ElderRiskIndex.communityOf("   "));
        assertEquals("朝阳社区", ElderRiskIndex.communityOf("朝阳社区"));
    }

    @Test
    @DisplayName("全量结果按人给出分数与档位，社区沿用档案值")
    void rowsCarryScoreAndCommunity() {
        when(elderService.list()).thenReturn(List.of(
                elder(1L, "张秀兰", "朝阳社区"),
                elder(2L, "李国强", "幸福社区"),
                elder(3L, "王桂英", null)));

        List<ElderRiskIndex.Row> rows = index.rows();

        assertEquals(3, rows.size());
        assertEquals(80, rows.get(0).score());
        assertEquals(ElderRiskIndex.CRITICAL, rows.get(0).band());
        assertEquals("朝阳社区", rows.get(0).community());
        assertEquals(30, rows.get(1).score());
        assertEquals(ElderRiskIndex.MEDIUM, rows.get(1).band());
        // 档案没填社区时不能编一个片区出来
        assertEquals(ElderRiskIndex.UNASSIGNED, rows.get(2).community());
        assertNull(rows.get(2).rawCommunity());
    }

    @Test
    @DisplayName("一分钟内重复取用只算一次：三个页面打开不会把全量评分跑三遍")
    void rowsAreCached() {
        when(elderService.list()).thenReturn(List.of(elder(1L, "张秀兰", "朝阳社区")));

        index.rows();
        index.rows();
        index.byElderId();

        // 一人只算一次，而不是每人被三个页面各算一遍
        verify(riskScoringService, times(1)).analyze(anyLong(), anyString(), anyList(), anyList());
    }

    @Test
    @DisplayName("显式失效后重算，保证写操作后的看板能立刻跟上")
    void invalidateRefreshes() {
        when(elderService.list()).thenReturn(List.of(elder(1L, "张秀兰", "朝阳社区")));

        index.rows();
        index.invalidate();
        index.rows();

        verify(riskScoringService, times(2)).analyze(anyLong(), anyString(), anyList(), anyList());
    }

    @Test
    @DisplayName("缓存里没有的老人单独补算，不按 0 分兜底")
    void missingElderIsComputedOnDemand() {
        when(elderService.list()).thenReturn(List.of(elder(1L, "张秀兰", "朝阳社区")));
        index.rows();

        // 刚建档的老人（最近 60 秒内出现）不在快照里，兜底成 0 分等于说他低风险
        ElderRiskIndex.Row row = index.rowOf(elder(3L, "王桂英", "幸福社区"));

        assertEquals(45, row.score());
        assertEquals(ElderRiskIndex.HIGH, row.band());
        assertEquals("幸福社区", row.community());
    }

    @Test
    @DisplayName("没有老人时不炸，也不缓存空结果")
    void emptyDatasetIsSafe() {
        when(elderService.list()).thenReturn(List.of());

        assertEquals(0, index.rows().size());
        assertEquals(0, index.byElderId().size());
    }

    @Test
    @DisplayName("四档风险分压成工单三档码时只走一个入口")
    void riskLevelCodeUsesSingleThresholdTable() {
        // 55 分在风险页叫「高风险」，落到工单必须是 medium；
        // 过去三处各写 >=60 / >=40，导致同一个老人在两页叫两个等级
        assertEquals(ElderRiskIndex.HIGH, ElderRiskIndex.band(55));
        assertEquals("高风险", ElderRiskIndex.levelLabel(55));
        assertEquals("medium", ElderRiskIndex.riskLevelCode(55));
        assertEquals("high", ElderRiskIndex.riskLevelCode(60));
        assertEquals("low", ElderRiskIndex.riskLevelCode(39));
    }

    private Elder elder(Long id, String name, String community) {
        Elder elder = new Elder();
        elder.setId(id);
        elder.setName(name);
        elder.setAge(78);
        elder.setCommunity(community);
        return elder;
    }

    /** 三号老人 45 分（高风险），用来验证"缓存未命中时按真实分数补算" */
    private Map<String, Object> riskOf(Long elderId) {
        long score = Long.valueOf(1L).equals(elderId) ? 80L
                : Long.valueOf(2L).equals(elderId) ? 30L : 45L;
        Map<String, Object> risk = new LinkedHashMap<>();
        risk.put("score", score);
        risk.put("level", score >= 60 ? "极高风险" : score >= 40 ? "高风险" : "中风险");
        risk.put("levelColor", score >= 60 ? "#dc2626" : "#d97706");
        return risk;
    }
}
