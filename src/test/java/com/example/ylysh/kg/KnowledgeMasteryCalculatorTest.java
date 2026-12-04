package com.example.ylysh.kg;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("掌握度：按遗忘曲线衰减后再按答题结果修正")
class KnowledgeMasteryCalculatorTest {

    @Test
    @DisplayName("半衰期 21 天：满分放置 21 天后剩 0.5")
    void halfLife() {
        assertEquals(0.5, KnowledgeMasteryCalculator.decay(1.0, 21), 1e-9);
        assertEquals(0.25, KnowledgeMasteryCalculator.decay(1.0, 42), 1e-9);
        assertEquals(1.0, KnowledgeMasteryCalculator.decay(1.0, 0), 1e-9);
    }

    @Test
    @DisplayName("首次答对从 0 起跳到 0.45，答错仍是 0")
    void firstAnswer() {
        assertEquals(0.45, KnowledgeMasteryCalculator.next(0, true, 0), 1e-9);
        assertEquals(0.0, KnowledgeMasteryCalculator.next(0, false, 0), 1e-9);
    }

    @Test
    @DisplayName("放置三周后答对，先衰减再上修，不会直接回到 1")
    void decayThenGain() {
        // 1.0 衰减 21 天 → 0.5；答对 → 0.5 + 0.5×0.45 = 0.725
        assertEquals(0.725, KnowledgeMasteryCalculator.next(1.0, true, 21), 1e-9);
    }

    @Test
    @DisplayName("当天答错按比例下修")
    void wrongAnswer() {
        assertEquals(0.65, KnowledgeMasteryCalculator.next(1.0, false, 0), 1e-9);
    }

    @Test
    @DisplayName("分数始终落在 [0,1]，异常输入不炸")
    void clamped() {
        assertTrue(KnowledgeMasteryCalculator.next(5, true, 0) <= 1);
        assertTrue(KnowledgeMasteryCalculator.next(-3, false, 0) >= 0);
        // NaN 当作 0 分处理，再按「首次答对」上修，而不是把 NaN 传出去
        assertEquals(0.45, KnowledgeMasteryCalculator.next(Double.NaN, true, 0), 1e-9);
    }

    @Test
    @DisplayName("展示分数按上次答题时间衰减，没有时间戳就按原分数")
    void displayed() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 17, 10, 0);
        assertEquals(0.5, KnowledgeMasteryCalculator.displayed(
                1.0, now.minusDays(21), now), 1e-9);
        assertEquals(0.8, KnowledgeMasteryCalculator.displayed(0.8, null, now), 1e-9);
    }
}
