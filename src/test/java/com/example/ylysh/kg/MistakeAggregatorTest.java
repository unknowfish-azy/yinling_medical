package com.example.ylysh.kg;

import com.example.ylysh.entity.KnowledgeAnswerLog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("错题聚合：同一题只一条，按最近一次作答判断是否已改正")
class MistakeAggregatorTest {

    private static KnowledgeAnswerLog log(String key, int correct, String time, String choice) {
        KnowledgeAnswerLog row = new KnowledgeAnswerLog();
        row.setQuestionKey(key);
        row.setCorrect(correct);
        row.setCreatedAt(LocalDateTime.parse(time));
        row.setChoice(choice);
        row.setDrugName("华法林");
        return row;
    }

    @Test
    @DisplayName("同一题错两次只算一条，最近答对即标为已改正")
    void repeatedWrongThenCorrect() {
        List<MistakeAggregator.Item> items = MistakeAggregator.aggregate(List.of(
                log("TIMING:华法林", 1, "2026-11-18T10:00:00", "餐后"),
                log("TIMING:华法林", 0, "2026-11-17T10:00:00", "空腹"),
                log("TIMING:华法林", 0, "2026-11-16T10:00:00", "餐前")));
        assertEquals(1, items.size());
        MistakeAggregator.Item item = items.get(0);
        assertTrue(item.resolved());
        assertEquals(2, item.wrongTimes());
        assertEquals("空腹", item.latestWrong().getChoice());
    }

    @Test
    @DisplayName("答对后又答错要回到待重练，不能被历史正确分遮住")
    void latestWrongReopensMistake() {
        List<MistakeAggregator.Item> items = MistakeAggregator.aggregate(List.of(
                log("TIMING:华法林", 0, "2026-11-18T10:00:00", "空腹"),
                log("TIMING:华法林", 1, "2026-11-17T10:00:00", "餐后")));
        assertEquals(1, items.size());
        assertFalse(items.get(0).resolved());
        assertEquals("空腹", items.get(0).latestWrong().getChoice());
    }

    @Test
    @DisplayName("待重练排在已改正前面，从没答错的题不进错题本")
    void orderingAndNoWrong() {
        List<MistakeAggregator.Item> items = MistakeAggregator.aggregate(List.of(
                log("CATEGORY:二甲双胍", 1, "2026-11-18T09:00:00", "降糖"),
                log("SPECIAL:二甲双胍", 1, "2026-11-18T08:00:00", "肾功能不全者"),
                log("SPECIAL:二甲双胍", 0, "2026-11-17T08:00:00", "孕妇"),
                log("TIMING:华法林", 0, "2026-11-16T10:00:00", "空腹")));
        assertEquals(2, items.size());
        assertFalse(items.get(0).resolved());
        assertEquals("TIMING:华法林", items.get(0).questionKey());
        assertTrue(items.get(1).resolved());
        assertEquals("SPECIAL:二甲双胍", items.get(1).questionKey());
    }
}
