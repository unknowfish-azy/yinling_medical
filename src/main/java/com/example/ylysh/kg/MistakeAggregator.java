package com.example.ylysh.kg;

import com.example.ylysh.entity.KnowledgeAnswerLog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 错题本聚合（纯逻辑，便于单测）：同一道题_answer log 可能有多条，
 * 按题目键聚合成一条，并以<b>最近一次作答</b>判断是否已经改正。
 * <p>
 * 为什么要看最近一次而不是「曾经答错」：重练答对后仍把题挂在错题本里，
 * 家属会以为自己没学会；按最新一次判定，答对即移出待重练，错误的旧记录仍可回看次数。
 */
public final class MistakeAggregator {

    /** @param latest 最近一次作答（用于展示当时的选项与时间） */
    public record Item(String questionKey, KnowledgeAnswerLog latest, KnowledgeAnswerLog latestWrong,
                       int wrongTimes, boolean resolved) {
    }

    private MistakeAggregator() {
    }

    /**
     * @param logs 按 {@code createdAt} 倒序的答题流水（可含答对记录）
     * @return 未改正的排前面，已改正的排后面；同组按最近答错时间倒序
     */
    public static List<Item> aggregate(List<KnowledgeAnswerLog> logs) {
        if (logs == null || logs.isEmpty()) {
            return List.of();
        }
        // 纯函数自己保证顺序：调用方传进来的流水可能是无序的，
        // 「最近一次是否答对」依赖倒序，不能把正确性寄托在 mapper 的 orderBy 上。
        List<KnowledgeAnswerLog> ordered = new ArrayList<>(logs);
        ordered.sort(Comparator.comparing(log -> log.getCreatedAt() == null
                ? java.time.LocalDateTime.MIN : log.getCreatedAt(), Comparator.reverseOrder()));
        Map<String, List<KnowledgeAnswerLog>> byKey = new LinkedHashMap<>();
        for (KnowledgeAnswerLog log : ordered) {
            if (log == null || log.getQuestionKey() == null || log.getQuestionKey().isBlank()) {
                continue;
            }
            byKey.computeIfAbsent(log.getQuestionKey(), k -> new ArrayList<>()).add(log);
        }
        List<Item> items = new ArrayList<>();
        for (Map.Entry<String, List<KnowledgeAnswerLog>> entry : byKey.entrySet()) {
            List<KnowledgeAnswerLog> rows = entry.getValue();
            KnowledgeAnswerLog latest = rows.get(0);
            KnowledgeAnswerLog latestWrong = null;
            int wrongTimes = 0;
            for (KnowledgeAnswerLog row : rows) {
                if (row.getCorrect() != null && row.getCorrect() == 1) {
                    continue;
                }
                wrongTimes++;
                if (latestWrong == null) {
                    latestWrong = row;
                }
            }
            if (wrongTimes == 0) {
                continue; // 从没答错过，不是错题
            }
            boolean resolved = latest.getCorrect() != null && latest.getCorrect() == 1;
            items.add(new Item(entry.getKey(), latest, latestWrong, wrongTimes, resolved));
        }
        items.sort(Comparator.comparing(Item::resolved)
                .thenComparing(item -> item.latestWrong().getCreatedAt() == null
                        ? java.time.LocalDateTime.MIN : item.latestWrong().getCreatedAt(),
                        Comparator.reverseOrder()));
        return items;
    }
}
