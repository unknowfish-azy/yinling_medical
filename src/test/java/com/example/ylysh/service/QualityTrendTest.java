package com.example.ylysh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 质量趋势的分桶与结论口径。
 * <p>
 * 这里最需要盯住的不是"能不能画出折线"，而是三件会让管理员误判的事：<br>
 * 1. 本周的单子大多还没结案，超时率天然偏低，不能被读成"整改有效"；<br>
 * 2. 三单里少一单超时，超时率就从 33% 跳到 0%，不能拿这种样本下结论；<br>
 * 3. 用"上一周"当基线，一周好一周坏会被反复读成改善/恶化，得用多周均值。
 */
class QualityTrendTest {

    /** 固定"今天"为周三，分桶边界不随运行时间变化 */
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 18);

    @Test
    @DisplayName("按创建日分批：最近的批次排最后，本周那批带「本周」标记")
    void bucketsGroupByCreateWeek() {
        List<QualityTrend.Item> items = new ArrayList<>();
        // 四周各 5 单，样本够，按周一批
        for (int back = 3; back >= 0; back--) {
            for (int i = 0; i < 5; i++) {
                items.add(item(TODAY.minusDays(7L * back), true, false));
            }
        }
        // 窗口外（5 周前）不该被算进任何批次
        items.add(item(TODAY.minusDays(35), true, false));

        Map<String, Object> data = QualityTrend.trend(items, TODAY, 4);
        List<QualityTrend.Bucket> buckets = buckets(data);

        assertEquals(4, buckets.size());
        assertEquals(1, data.get("bucketWeeks"));
        assertEquals(LocalDate.of(2026, 11, 12), buckets.get(3).start());
        assertEquals(TODAY, buckets.get(3).end());
        assertEquals("11-12~11-18（本周）", buckets.get(3).label());
        assertEquals(5, buckets.get(3).orders());
        assertEquals(5, buckets.get(0).orders());
    }

    @Test
    @DisplayName("每周只有两三单时自动合并成多周一批，不画一排永远凑不够样本的灰条")
    void sparseWeeksAreMerged() {
        List<QualityTrend.Item> items = new ArrayList<>();
        // 8 周、每周 2 单：按周/按两周单批都不到 5 单，合并到四周一批才够 8 单
        for (int back = 7; back >= 0; back--) {
            for (int i = 0; i < 2; i++) {
                items.add(item(TODAY.minusDays(7L * back), true, i == 0));
            }
        }

        Map<String, Object> data = QualityTrend.trend(items, TODAY, 8);
        List<QualityTrend.Bucket> buckets = buckets(data);

        assertEquals(4, data.get("bucketWeeks"));
        assertEquals(2, buckets.size());
        assertEquals(8, buckets.get(1).orders());
        // 合并这件事要写在口径说明里，否则用户会以为系统只看了两周
        assertTrue(String.valueOf(data.get("notes")).contains("每 4 周合并一批"));
    }

    @Test
    @DisplayName("结案率不够的批次标为不可比：本周没结案不代表没超时")
    void unfinishedBucketIsNotComparable() {
        List<QualityTrend.Item> items = new ArrayList<>();
        // 本周 10 单只结了 3 单：0/3 超时也说明不了任何问题
        for (int i = 0; i < 10; i++) {
            items.add(item(TODAY.minusDays(i % 3), i < 3, false));
        }

        QualityTrend.Bucket bucket = last(QualityTrend.trend(items, TODAY, 4));

        assertEquals(10, bucket.orders());
        assertEquals(7, bucket.openOrders());
        assertEquals(0.3, bucket.settledRatio(), 0.001);
        assertFalse(bucket.comparable());
        // 超时率仍然算出来给人看，但结论里不能引用它
        assertEquals(0.0, bucket.overdueRate(), 0.001);
    }

    @Test
    @DisplayName("只有最近一批可比时不给趋势结论，明确说样本不够")
    void singleBucketIsInsufficient() {
        List<QualityTrend.Item> items = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            items.add(item(TODAY.minusDays(i % 5), true, i < 2));
        }

        Map<String, Object> data = QualityTrend.trend(items, TODAY, 4);
        Map<String, Object> verdict = castMap(data.get("verdict"));

        assertEquals("insufficient", verdict.get("level"));
        assertTrue(String.valueOf(verdict.get("text")).contains("1 个可比较"));
        assertNull(verdict.get("baselineLabel"));
    }

    @Test
    @DisplayName("超时率下降超过 3 个百分点判为改善，并给出对比基准")
    void decliningOverdueRateIsImproving() {
        List<QualityTrend.Item> items = new ArrayList<>();
        // 前两周各 10 单、各 4 单超时（40%）
        for (int week = 2; week >= 1; week--) {
            for (int i = 0; i < 10; i++) {
                items.add(item(TODAY.minusDays(7L * week + i % 7), true, i < 4));
            }
        }
        // 本周 10 单只有 1 单超时
        for (int i = 0; i < 10; i++) {
            items.add(item(TODAY.minusDays(i % 7), true, i == 0));
        }

        Map<String, Object> verdict = castMap(QualityTrend.trend(items, TODAY, 4).get("verdict"));

        assertEquals("improving", verdict.get("level"));
        assertEquals(-30.0, number(verdict.get("overdueRateDelta")), 0.01);
        assertEquals(40.0, number(verdict.get("baselineOverdueRate")), 0.01);
        assertEquals(2, number(verdict.get("baselineWeeks")), 0.01);
        assertTrue(String.valueOf(verdict.get("text")).contains("下降 30.0 个百分点"));
    }

    @Test
    @DisplayName("超时率上升判为恶化，提示复查派单")
    void risingOverdueRateIsWorsening() {
        List<QualityTrend.Item> items = new ArrayList<>();
        for (int week = 2; week >= 1; week--) {
            for (int i = 0; i < 10; i++) {
                items.add(item(TODAY.minusDays(7L * week + i % 7), true, i < 1));
            }
        }
        for (int i = 0; i < 10; i++) {
            items.add(item(TODAY.minusDays(i % 7), true, i < 5));
        }

        Map<String, Object> verdict = castMap(QualityTrend.trend(items, TODAY, 4).get("verdict"));

        assertEquals("worsening", verdict.get("level"));
        assertTrue(String.valueOf(verdict.get("text")).contains("上升 40.0 个百分点"));
    }

    @Test
    @DisplayName("变化不足 3 个百分点判为持平，不把抖动说成改善")
    void smallChangeIsFlat() {
        List<QualityTrend.Item> items = new ArrayList<>();
        for (int week = 2; week >= 1; week--) {
            for (int i = 0; i < 10; i++) {
                items.add(item(TODAY.minusDays(7L * week + i % 7), true, i < 3));
            }
        }
        // 历史两周各 10 单 3 单超时（30%），本周也是 3 单：差值为 0，属于持平
        for (int i = 0; i < 10; i++) {
            items.add(item(TODAY.minusDays(i % 7), true, i < 3));
        }

        Map<String, Object> verdict = castMap(QualityTrend.trend(items, TODAY, 4).get("verdict"));

        assertEquals("flat", verdict.get("level"));
        assertTrue(String.valueOf(verdict.get("text")).contains("基本持平"));
    }

    @Test
    @DisplayName("处理时长与首响只在明显变化时写进结论，避免噪音淹没主结论")
    void secondarySignalsOnlyWhenMeaningful() {
        List<QualityTrend.Item> items = new ArrayList<>();
        for (int week = 2; week >= 1; week--) {
            // 历史：首响 5 分钟、处理 10 小时、各 3 单超时
            for (int i = 0; i < 10; i++) {
                items.add(new QualityTrend.Item(TODAY.minusDays(7L * week + i % 7).atTime(9, 0),
                        true, i < 3, false, 5, 10.0, false, false));
            }
        }
        // 本周：超时 0 单，但处理时长变成 20 小时、首响 20 分钟
        for (int i = 0; i < 10; i++) {
            items.add(new QualityTrend.Item(TODAY.minusDays(i % 7).atTime(9, 0),
                    true, false, false, 20, 20.0, false, false));
        }

        Map<String, Object> verdict = castMap(QualityTrend.trend(items, TODAY, 4).get("verdict"));

        assertEquals("improving", verdict.get("level"));
        assertEquals(10.0, number(verdict.get("handleHoursDelta")), 0.01);
        assertEquals(15.0, number(verdict.get("firstResponseDelta")), 0.01);
        // 超时率降了但处理时长翻倍，文案必须点出来：这是"拖到最后才做"，不是真变快
        String text = String.valueOf(verdict.get("text"));
        assertTrue(text.contains("处理时长同步延长 10.0 小时"));
        assertTrue(text.contains("首响时间推迟 15 分钟"));
    }

    @Test
    @DisplayName("周数被夹在 4~26，传 1 和传 99 都不会画出半年的空图")
    void weeksAreClamped() {
        assertEquals(4, QualityTrend.trend(List.of(), TODAY, 1).get("weeks"));
        assertEquals(26, QualityTrend.trend(List.of(), TODAY, 99).get("weeks"));
    }

    @Test
    @DisplayName("没有工单时给「无法判断」，不是给一条平线")
    void emptyDataSaysNothingToJudge() {
        Map<String, Object> data = QualityTrend.trend(List.of(), TODAY, 8);
        Map<String, Object> verdict = castMap(data.get("verdict"));

        assertEquals("insufficient", verdict.get("level"));
        assertTrue(String.valueOf(verdict.get("text")).contains("没有工单"));
        assertEquals(8, buckets(data).size());
    }

    @Test
    @DisplayName("没有接单时间不按 0 分钟算「秒接」，避免首响均值被拉低")
    void missingAcceptTimeIsExcluded() {
        List<QualityTrend.Item> items = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            items.add(new QualityTrend.Item(TODAY.atTime(9, 0), true, false, false, 8, 5.0, false, false));
        }
        // 两条从没被接单（也还没结案）
        for (int i = 0; i < 2; i++) {
            items.add(new QualityTrend.Item(TODAY.atTime(10, 0), false, false, false, null, null, false, false));
        }

        QualityTrend.Bucket bucket = last(QualityTrend.trend(items, TODAY, 4));

        assertEquals(6, bucket.orders());
        assertEquals(8.0, bucket.avgFirstResponseMin(), 0.01);
        // 处理时长只对已完成的 4 单求均值
        assertEquals(5.0, bucket.avgHandleHours(), 0.01);
        // 这一批没有要求上门的单子，上门率给 null 而不是 0%
        assertNull(bucket.visitRate());
    }

    @Test
    @DisplayName("处理时长由完成时间减创建时间算，未完成返回 null")
    void handleHoursFromFinishTime() {
        LocalDateTime created = LocalDateTime.of(2026, 11, 10, 8, 0);
        assertEquals(2.5, QualityTrend.handleHours(created, created.plusHours(2).plusMinutes(30)));
        assertNull(QualityTrend.handleHours(created, null));
        assertNull(QualityTrend.handleHours(null, created));
    }

    private QualityTrend.Item item(LocalDate day, boolean finished, boolean overdue) {
        return new QualityTrend.Item(day.atTime(10, 0), finished, overdue, false, 4, 2.0, false, false);
    }

    @SuppressWarnings("unchecked")
    private List<QualityTrend.Bucket> buckets(Map<String, Object> data) {
        return (List<QualityTrend.Bucket>) data.get("buckets");
    }

    private QualityTrend.Bucket last(Map<String, Object> data) {
        List<QualityTrend.Bucket> all = buckets(data);
        return all.get(all.size() - 1);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    private double number(Object value) {
        return value instanceof Number n ? n.doubleValue() : Double.NaN;
    }
}
