package com.example.ylysh.service.nurse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 数字护士意图路由回归。
 * <p>
 * 重点守住「未服药反馈」与「今日服药情况查询」「主动跳过」的边界：
 * 「我没吃药」是事实反馈，必须落成预警，不能当成查询；疑问句仍走查询。
 */
class NurseIntentTest {

    @Test
    @DisplayName("「我没吃药」识别为未服药反馈，而不是查询")
    void negativeFeedbackIsNotQuery() {
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我没吃药"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我还没吃药"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我今天没吃药"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我忘记吃药了"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我漏服了"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我还没服药"));
    }

    @Test
    @DisplayName("未服药的口语变体都要覆盖，不能只认「没吃药」")
    void negativeFeedbackVariants() {
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我没吃"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我还没吃"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("今天没吃"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("今天还没吃"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("药没吃"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("药还没吃"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我忘了吃药"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我忘记吃药"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我漏了一顿"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我漏了一次药"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我没按时吃药"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我没有按时吃药"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我没吃过"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我没服用过"));
        assertEquals(NurseIntent.NOT_TAKEN, NurseIntent.match("我没服"));
    }

    @Test
    @DisplayName("带疑问语气的否定句仍按今日服药情况查询")
    void negatedQuestionStaysQuery() {
        assertEquals(NurseIntent.TAKEN_TODAY, NurseIntent.match("我没吃药吗"));
        assertEquals(NurseIntent.TAKEN_TODAY, NurseIntent.match("我还没吃吗"));
        assertEquals(NurseIntent.TAKEN_TODAY, NurseIntent.match("我漏了一顿吗"));
        assertEquals(NurseIntent.TAKEN_TODAY, NurseIntent.match("我吃药了吗"));
    }

    @Test
    @DisplayName("进食与固定搭配不属于用药反馈，避免扩大误伤")
    void mealTalkAndIdiomsAreNotMedicationFeedback() {
        assertEquals(NurseIntent.UNKNOWN, NurseIntent.match("我没吃饭"));
        assertEquals(NurseIntent.UNKNOWN, NurseIntent.match("我忘了吃饭"));
        assertEquals(NurseIntent.UNKNOWN, NurseIntent.match("我没吃早饭"));
        assertEquals(NurseIntent.UNKNOWN, NurseIntent.match("我没吃错药"));
        assertEquals(NurseIntent.UNKNOWN, NurseIntent.match("我没服气"));
    }

    @Test
    @DisplayName("主动不想吃仍按跳过处理，与忘记吃区分")
    void refusalStaysSkip() {
        assertEquals(NurseIntent.SKIP, NurseIntent.match("我不想吃"));
        assertEquals(NurseIntent.SKIP, NurseIntent.match("这顿不吃了"));
    }

    @Test
    @DisplayName("紧急与不适意图优先级不变")
    void urgentIntentsKeepPriority() {
        assertEquals(NurseIntent.FALL, NurseIntent.match("我摔倒了还没吃药"));
        assertEquals(NurseIntent.DISCOMFORT, NurseIntent.match("我头晕，还没吃药"));
    }

    @Test
    @DisplayName("其他既有意图不受新增反馈意图影响")
    void otherIntentsUnaffected() {
        assertEquals(NurseIntent.TAKEN_TODAY, NurseIntent.match("我吃药了"));
        assertEquals(NurseIntent.NEXT_DOSE, NurseIntent.match("下一顿什么时候"));
        assertEquals(NurseIntent.MED_INFO, NurseIntent.match("这个药怎么吃"));
        assertEquals(NurseIntent.GREETING, NurseIntent.match("你好"));
        assertEquals(NurseIntent.HELP, NurseIntent.match("你能做什么"));
        assertEquals(NurseIntent.UNKNOWN, NurseIntent.match(""));
        assertEquals(NurseIntent.UNKNOWN, NurseIntent.match("我这两天腿有点肿"));
    }
}