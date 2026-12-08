package com.example.ylysh.kg;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.entity.KnowledgeAnswerLog;
import com.example.ylysh.entity.KnowledgeMastery;
import com.example.ylysh.mapper.KnowledgeAnswerLogMapper;
import com.example.ylysh.mapper.KnowledgeMasteryMapper;
import com.example.ylysh.service.DrugInteractionService;
import com.example.ylysh.service.DrugInteractionService.InteractionRule;
import com.example.ylysh.service.DrugKnowledgeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 用药知识图谱服务：图谱、测评、掌握度、画像都由这里出口。
 * <p>
 * 三条边界：
 * <ul>
 *   <li>图谱与题目都是「算出来的」，不是维护出来的——药品主数据变了，图跟着变；</li>
 *   <li>判分在服务端重算标准答案，客户端只提交「题目键 + 选项」；</li>
 *   <li>没有数据就说没有数据，不返回「正确率 0%」这种看着像评价、其实只是空表的数字。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CareKnowledgeGraphService {

    private static final int DEFAULT_DRUG_LIMIT = 40;
    private static final int MAX_DRUG_LIMIT = 200;
    private static final int RADAR_DAYS = 30;
    private static final int GROWTH_DAYS = 14;
    private static final int WEAK_LIMIT = 5;
    /** 单药知识卡里「同类药」最多列几条，再多就得去列表页按类别筛了 */
    private static final int RELATED_LIMIT = 12;
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("MM-dd");

    private final DrugKnowledgeService drugKnowledgeService;
    private final DrugInteractionService drugInteractionService;
    private final KnowledgeMasteryMapper masteryMapper;
    private final KnowledgeAnswerLogMapper answerLogMapper;
    private final DrugAssetKnowledgeService drugAssetKnowledgeService;

    /** 一次答题提交项 */
    public record Answer(String questionKey, String choice) {
    }

    /** 图谱 + 本人掌握度着色 */
    public Map<String, Object> graph(Long userId, Integer drugLimit) {
        int limit = drugLimit == null || drugLimit <= 0
                ? DEFAULT_DRUG_LIMIT : Math.min(drugLimit, MAX_DRUG_LIMIT);
        List<DrugMaster> drugs = drugKnowledgeService.all();
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(
                drugs, drugInteractionService.rules(), limit);

        Map<String, Double> drugMastery = loadMastery(userId);
        Map<String, double[]> neighbourSum = new LinkedHashMap<>();
        for (CareKnowledgeGraph.Edge edge : graph.edges()) {
            Double score = drugMastery.get(edge.source());
            if (score == null) {
                score = drugMastery.get(edge.target());
            }
            if (score == null) {
                continue;
            }
            String other = drugMastery.containsKey(edge.source()) ? edge.target() : edge.source();
            double[] acc = neighbourSum.computeIfAbsent(other, k -> new double[2]);
            acc[0] += score;
            acc[1] += 1;
        }

        List<Map<String, Object>> nodes = new ArrayList<>();
        int rated = 0;
        double sum = 0;
        for (CareKnowledgeGraph.Node node : graph.nodes()) {
            Double score = drugMastery.get(node.key());
            if (score != null) {
                rated++;
                sum += score;
            } else if (neighbourSum.containsKey(node.key())) {
                double[] acc = neighbourSum.get(node.key());
                score = acc[1] == 0 ? null : round3(acc[0] / acc[1]);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", node.key());
            row.put("type", node.type());
            row.put("label", node.label());
            row.put("detail", node.detail());
            row.put("weight", node.weight());
            row.put("mastery", score);
            row.put("rated", drugMastery.containsKey(node.key()));
            row.put("level", levelOf(score));
            nodes.add(row);
        }

        List<Map<String, Object>> edges = new ArrayList<>();
        for (CareKnowledgeGraph.Edge edge : graph.edges()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("source", edge.source());
            row.put("target", edge.target());
            row.put("relation", edge.relation());
            row.put("detail", edge.detail());
            row.put("weight", edge.weight());
            edges.add(row);
        }

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("drugCount", graph.nodes().stream()
                .filter(n -> CareKnowledgeGraph.TYPE_DRUG.equals(n.type())).count());
        stats.put("nodeCount", nodes.size());
        stats.put("edgeCount", edges.size());
        stats.put("ratedDrugCount", rated);
        stats.put("avgMastery", rated == 0 ? null : round3(sum / rated));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("nodes", nodes);
        result.put("edges", edges);
        result.put("stats", stats);
        result.put("legend", legend());
        return result;
    }

    /**
     * 生成一轮测评题；答案不下发，判分在服务端重算。
     *
     * @param dimension  只考某一维度，传空表示四个维度混合
     * @param exclude    上一轮的题目键（逗号分隔），题目够用时优先避开，保证「换一组」真的换题
     */
    public Map<String, Object> quiz(Long userId, Integer size, String dimension, String exclude) {
        int count = size == null || size <= 0 ? 8 : Math.min(size, 20);
        KnowledgeDimension parsedDimension = KnowledgeDimension.of(dimension);
        List<DrugMaster> drugs = drugKnowledgeService.all();
        // 轮转起点随机：点「换一组」才真的换题；判分按题目键重算，与起点无关
        List<KnowledgeQuizBuilder.Question> questions = KnowledgeQuizBuilder.build(
                drugs, drugInteractionService.rules(), count,
                KnowledgeQuizBuilder.randomRotation(), parsedDimension, splitKeys(exclude));

        List<Map<String, Object>> items = new ArrayList<>();
        for (KnowledgeQuizBuilder.Question question : questions) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", question.key());
            row.put("dimension", question.dimension().name());
            row.put("dimensionLabel", question.dimension().label());
            row.put("drug", question.drug());
            row.put("question", question.question());
            row.put("options", question.options());
            items.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("questions", items);
        result.put("size", items.size());
        result.put("requestedSize", count);
        result.put("dimension", parsedDimension == null ? "" : parsedDimension.name());
        result.put("note", items.isEmpty()
                ? "药品主数据里缺少可出题的字段（给药时机/类别/特殊人群提示），请先补齐 drug 表"
                : "答案在提交时由服务端重算，客户端不持有标准答案");
        return result;
    }

    /**
     * 测评配置元信息：每个维度能出多少题、最近答得怎么样、还有多少错题待重练。
     * <p>
     * 设置页要靠这份数据决定「薄弱维度」是否可选，以及每个维度显示多少道题；
     * 没有数据时返回 0 而不是省略字段，前端不用为字段缺失写分支。
     */
    public Map<String, Object> quizMeta(Long userId) {
        List<DrugMaster> drugs = drugKnowledgeService.all();
        List<KnowledgeQuizBuilder.Question> all = KnowledgeQuizBuilder.build(
                drugs, drugInteractionService.rules(), 2000);
        Map<KnowledgeDimension, Integer> available = new LinkedHashMap<>();
        for (KnowledgeDimension dimension : KnowledgeDimension.values()) {
            available.put(dimension, 0);
        }
        for (KnowledgeQuizBuilder.Question question : all) {
            available.merge(question.dimension(), 1, Integer::sum);
        }

        String role = currentRole();
        LocalDateTime now = LocalDateTime.now();
        List<KnowledgeAnswerLog> logs = answerLogMapper.selectList(Wrappers.<KnowledgeAnswerLog>lambdaQuery()
                .eq(KnowledgeAnswerLog::getRole, role)
                .eq(KnowledgeAnswerLog::getUserId, userId)
                .ge(KnowledgeAnswerLog::getCreatedAt, now.minusDays(RADAR_DAYS)));
        Map<KnowledgeDimension, int[]> stats = new LinkedHashMap<>();
        for (KnowledgeDimension dimension : KnowledgeDimension.values()) {
            stats.put(dimension, new int[2]);
        }
        for (KnowledgeAnswerLog log : logs) {
            KnowledgeDimension dimension = KnowledgeDimension.of(log.getDimension());
            if (dimension == null) {
                continue;
            }
            int[] acc = stats.get(dimension);
            acc[0]++;
            if (Integer.valueOf(1).equals(log.getCorrect())) {
                acc[1]++;
            }
        }

        List<Map<String, Object>> dimensions = new ArrayList<>();
        String weakest = null;
        String weakestLabel = null;
        double weakestAccuracy = 2;
        for (Map.Entry<KnowledgeDimension, int[]> entry : stats.entrySet()) {
            KnowledgeDimension dimension = entry.getKey();
            int attempts = entry.getValue()[0];
            int correct = entry.getValue()[1];
            Double accuracy = attempts == 0 ? null : round3((double) correct / attempts);
            int count = available.getOrDefault(dimension, 0);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("dimension", dimension.name());
            row.put("label", dimension.label());
            row.put("available", count);
            row.put("attempts", attempts);
            row.put("correct", correct);
            row.put("accuracy", accuracy);
            dimensions.add(row);
            // 薄弱维度必须在近期答过、且题库里真有题，否则「只练薄弱」会得到一轮空题
            if (accuracy != null && count > 0 && accuracy < weakestAccuracy) {
                weakestAccuracy = accuracy;
                weakest = dimension.name();
                weakestLabel = dimension.label();
            }
        }

        List<KnowledgeAnswerLog> recent = answerLogMapper.selectList(Wrappers.<KnowledgeAnswerLog>lambdaQuery()
                .eq(KnowledgeAnswerLog::getRole, role)
                .eq(KnowledgeAnswerLog::getUserId, userId)
                .orderByDesc(KnowledgeAnswerLog::getCreatedAt)
                .last("LIMIT 200"));
        int mistakesPending = (int) MistakeAggregator.aggregate(recent).stream()
                .filter(item -> !item.resolved())
                .count();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dimensions", dimensions);
        result.put("totalAvailable", all.size());
        result.put("weakestDimension", weakest);
        result.put("weakestLabel", weakestLabel);
        result.put("mistakesPending", mistakesPending);
        result.put("windowDays", RADAR_DAYS);
        result.put("note", all.isEmpty()
                ? "药品主数据里缺少可出题的字段，请先补齐 drug 表"
                : "题目由药品主数据实时生成，题库随数据更新自动变化");
        return result;
    }

    /** 「换一组」的排除键按逗号拆分；题目键里不含逗号，拆分是安全的 */
    private Set<String> splitKeys(String raw) {
        Set<String> keys = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return keys;
        }
        for (String part : raw.split(",")) {
            String key = part.trim();
            if (!key.isEmpty()) {
                keys.add(key);
            }
        }
        return keys;
    }

    /** 提交答案：逐题重算标准答案判分，更新掌握度并写流水 */
    public Map<String, Object> submit(Long userId, List<Answer> answers) {
        if (answers == null || answers.isEmpty()) {
            throw new IllegalArgumentException("请至少提交一道题的答案");
        }
        List<DrugMaster> drugs = drugKnowledgeService.all();
        // 一份答卷只做一次归一化预计算：规则侧解析是大头，逐题重算会拖垮接口
        KnowledgeQuizBuilder.Context ctx =
                KnowledgeQuizBuilder.prepare(drugs, drugInteractionService.rules());
        String role = currentRole();
        LocalDateTime now = LocalDateTime.now();

        int graded = 0;
        int correctCount = 0;
        List<Map<String, Object>> details = new ArrayList<>();
        List<String> updatedNodes = new ArrayList<>();

        for (Answer answer : answers) {
            if (answer == null || answer.questionKey() == null) {
                continue;
            }
            Optional<KnowledgeQuizBuilder.Question> found =
                    KnowledgeQuizBuilder.byKey(answer.questionKey(), ctx);
            if (found.isEmpty()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("key", answer.questionKey());
                item.put("valid", false);
                item.put("reason", "题目已失效（药品数据变更），请重新获取题目");
                details.add(item);
                continue;
            }
            KnowledgeQuizBuilder.Question question = found.get();
            boolean correct = question.answer().equals(answer.choice());
            graded++;
            if (correct) {
                correctCount++;
            }

            double score = applyMastery(role, userId, question, correct, now);
            writeLog(role, userId, question, answer.choice(), correct, now);
            updatedNodes.add(question.drug());

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", question.key());
            item.put("valid", true);
            item.put("correct", correct);
            item.put("choice", answer.choice());
            item.put("answer", question.answer());
            item.put("explain", question.explain());
            item.put("mastery", score);
            details.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", graded);
        result.put("correct", correctCount);
        result.put("accuracy", graded == 0 ? null : round3((double) correctCount / graded));
        result.put("details", details);
        result.put("updatedDrugs", updatedNodes);
        result.put("summary", graded == 0
                ? "本次没有可判分的题目"
                : "本次答对 " + correctCount + "/" + graded + " 题，正确率 "
                        + Math.round(correctCount * 100.0 / graded) + "%");
        return result;
    }

    /** 画像：维度雷达 + 近 14 天趋势 + 薄弱药品 + 覆盖率 */
    public Map<String, Object> portrait(Long userId) {
        String role = currentRole();
        LocalDateTime now = LocalDateTime.now();
        List<KnowledgeAnswerLog> logs = answerLogMapper.selectList(Wrappers.<KnowledgeAnswerLog>lambdaQuery()
                .eq(KnowledgeAnswerLog::getRole, role)
                .eq(KnowledgeAnswerLog::getUserId, userId)
                .ge(KnowledgeAnswerLog::getCreatedAt, now.minusDays(RADAR_DAYS))
                .orderByAsc(KnowledgeAnswerLog::getCreatedAt));

        Map<KnowledgeDimension, int[]> dimensionStats = new LinkedHashMap<>();
        for (KnowledgeDimension dimension : KnowledgeDimension.values()) {
            dimensionStats.put(dimension, new int[2]);
        }
        for (KnowledgeAnswerLog log : logs) {
            KnowledgeDimension dimension = KnowledgeDimension.of(log.getDimension());
            if (dimension == null) {
                continue;
            }
            int[] acc = dimensionStats.get(dimension);
            acc[0]++;
            if (Integer.valueOf(1).equals(log.getCorrect())) {
                acc[1]++;
            }
        }

        List<Map<String, Object>> radar = new ArrayList<>();
        String weakest = null;
        double weakestAccuracy = 2;
        for (Map.Entry<KnowledgeDimension, int[]> entry : dimensionStats.entrySet()) {
            int attempts = entry.getValue()[0];
            int correct = entry.getValue()[1];
            Double accuracy = attempts == 0 ? null : round3((double) correct / attempts);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("dimension", entry.getKey().name());
            row.put("label", entry.getKey().label());
            row.put("attempts", attempts);
            row.put("correct", correct);
            row.put("accuracy", accuracy);
            radar.add(row);
            if (accuracy != null && accuracy < weakestAccuracy) {
                weakestAccuracy = accuracy;
                weakest = entry.getKey().label();
            }
        }

        Map<LocalDate, int[]> byDay = new LinkedHashMap<>();
        for (int i = GROWTH_DAYS - 1; i >= 0; i--) {
            byDay.put(now.toLocalDate().minusDays(i), new int[2]);
        }
        for (KnowledgeAnswerLog log : logs) {
            if (log.getCreatedAt() == null) {
                continue;
            }
            int[] acc = byDay.get(log.getCreatedAt().toLocalDate());
            if (acc == null) {
                continue;
            }
            acc[0]++;
            if (Integer.valueOf(1).equals(log.getCorrect())) {
                acc[1]++;
            }
        }
        List<Map<String, Object>> growth = new ArrayList<>();
        for (Map.Entry<LocalDate, int[]> entry : byDay.entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", entry.getKey().format(DATE_FORMAT));
            row.put("attempts", entry.getValue()[0]);
            row.put("correct", entry.getValue()[1]);
            growth.add(row);
        }

        List<KnowledgeMastery> rows = masteryMapper.selectList(Wrappers.<KnowledgeMastery>lambdaQuery()
                .eq(KnowledgeMastery::getRole, role)
                .eq(KnowledgeMastery::getUserId, userId)
                .gt(KnowledgeMastery::getAttempts, 0));
        List<Map<String, Object>> weak = new ArrayList<>();
        rows.stream()
                .map(row -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    double decayed = KnowledgeMasteryCalculator.displayed(
                            row.getScore() == null ? 0 : row.getScore().doubleValue(),
                            row.getLastAnswerAt(), now);
                    item.put("nodeKey", row.getNodeKey());
                    item.put("label", row.getNodeLabel());
                    item.put("mastery", decayed);
                    item.put("level", levelOf(decayed));
                    item.put("attempts", row.getAttempts());
                    item.put("correct", row.getCorrect());
                    item.put("lastAnswerAt", row.getLastAnswerAt());
                    return item;
                })
                .sorted(Comparator.comparingDouble(item -> (double) item.get("mastery")))
                .limit(WEAK_LIMIT)
                .forEach(weak::add);

        long drugCount = drugKnowledgeService.all().stream()
                .filter(d -> d.getGenericName() != null && !d.getGenericName().isBlank())
                .count();

        Map<String, Object> coverage = new LinkedHashMap<>();
        coverage.put("ratedDrugCount", rows.size());
        coverage.put("drugCount", drugCount);
        coverage.put("rate", drugCount == 0 ? null : round3((double) rows.size() / drugCount));

        int total = logs.size();
        int correct = (int) logs.stream()
                .filter(l -> Integer.valueOf(1).equals(l.getCorrect())).count();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("hasData", total > 0);
        summary.put("answerCount", total);
        summary.put("correctCount", correct);
        summary.put("accuracy", total == 0 ? null : round3((double) correct / total));
        summary.put("weakestDimension", weakest);
        summary.put("text", summaryText(total, correct, weakest, weakestAccuracy));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("radar", radar);
        result.put("growth", growth);
        result.put("weak", weak);
        result.put("coverage", coverage);
        result.put("summary", summary);
        result.put("window", Map.of("radarDays", RADAR_DAYS, "growthDays", GROWTH_DAYS));
        return result;
    }

    /**
     * 错题本：从答题流水里按 correct=0 回查，题干/选项/解析用同一题目键现算。
     * <p>
     * 两条边界：
     * <ol>
     *   <li>流水里记了标准答案，但那只是当时的快照；这里用 {@code byKey} 重新生成，
     *       药品数据改了就以现值为准，避免错题本里留着过期答案；</li>
     *   <li>题目若已被删（药品下架），给「题目已失效」而不是空白——
     *       让用户知道这题不用再练，而不是以为系统坏了。</li>
     * </ol>
     */
    public Map<String, Object> mistakes(Long userId) {
        String role = currentRole();
        // 取最近一段流水（含答对记录）：判断「是否已改正」必须看最近一次作答，
        // 只查 correct=0 会把重练答对的题永远留在错题本里。
        List<KnowledgeAnswerLog> logs = answerLogMapper.selectList(Wrappers.<KnowledgeAnswerLog>lambdaQuery()
                .eq(KnowledgeAnswerLog::getRole, role)
                .eq(KnowledgeAnswerLog::getUserId, userId)
                .orderByDesc(KnowledgeAnswerLog::getCreatedAt)
                .last("LIMIT 200"));
        if (logs.isEmpty()) {
            return emptyMistakes("还没有错题记录，做完一轮测评这里会列出需要重练的题目");
        }

        List<MistakeAggregator.Item> aggregated = MistakeAggregator.aggregate(logs);
        if (aggregated.isEmpty()) {
            return emptyMistakes("最近没有答错的题，继续保持；新错题会在测评后出现在这里");
        }

        // 一份答卷只预计算一次规则上下文，别在错题循环里反复归一化
        KnowledgeQuizBuilder.Context ctx = KnowledgeQuizBuilder.prepare(
                drugKnowledgeService.all(), drugInteractionService.rules());
        List<Map<String, Object>> items = new ArrayList<>();
        int unresolved = 0;
        int resolved = 0;
        int invalid = 0;
        for (MistakeAggregator.Item entry : aggregated) {
            KnowledgeAnswerLog log = entry.latestWrong();
            Optional<KnowledgeQuizBuilder.Question> question =
                    KnowledgeQuizBuilder.byKey(entry.questionKey(), ctx);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", entry.questionKey());
            item.put("drug", log.getDrugName());
            item.put("dimension", log.getDimension());
            item.put("dimensionLabel", dimensionLabel(log.getDimension()));
            item.put("choice", log.getChoice());
            item.put("answeredAt", log.getCreatedAt());
            item.put("wrongTimes", entry.wrongTimes());
            item.put("resolved", entry.resolved());
            if (question.isEmpty()) {
                item.put("valid", false);
                item.put("reason", "题目已失效（药品数据变更），不需要再练");
                invalid++;
            } else {
                item.put("valid", true);
                item.put("question", question.get().question());
                item.put("options", question.get().options());
                item.put("answer", question.get().answer());
                item.put("explain", question.get().explain());
                if (entry.resolved()) {
                    resolved++;
                } else {
                    unresolved++;
                }
            }
            items.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", unresolved);
        result.put("resolvedTotal", resolved);
        result.put("invalidTotal", invalid);
        result.put("note", "同一题只显示一条；最近一次答对即标为已改正，历史答错次数仍保留。" +
                "题干与解析按题目键现算，药品下架的题目会单独标注失效");
        return result;
    }

    /** 空错题本的返回结构要与有数据时一致，前端不用为「有没有 invalidTotal」写分支 */
    private Map<String, Object> emptyMistakes(String note) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", List.of());
        result.put("total", 0);
        result.put("resolvedTotal", 0);
        result.put("invalidTotal", 0);
        result.put("note", note);
        return result;
    }

    private String dimensionLabel(String dimension) {
        KnowledgeDimension parsed = KnowledgeDimension.of(dimension);
        return parsed == null ? dimension : parsed.label();
    }

    /**
     * 药品知识库列表：筛选、排序、分页都在服务端做完，前端只负责展示。
     * <p>
     * 掌握度取「衰减到今天」的展示值，与图谱着色、画像薄弱项口径一致；
     * 未测评返回 null 而不是 0，避免把「没测过」显示成「一点不会」。
     */
    public Map<String, Object> drugList(Long userId, String keyword, String category, String level,
                                        String sort, Integer page, Integer size) {
        List<DrugMaster> drugs = drugKnowledgeService.all();
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(
                drugs, drugInteractionService.rules(), MAX_DRUG_LIMIT);
        Map<String, Integer> interactionCount = new LinkedHashMap<>();
        Map<String, Integer> cautionCount = new LinkedHashMap<>();
        for (CareKnowledgeGraph.Edge edge : graph.edges()) {
            if (CareKnowledgeGraph.REL_INTERACTS.equals(edge.relation())) {
                interactionCount.merge(edge.source(), 1, Integer::sum);
                interactionCount.merge(edge.target(), 1, Integer::sum);
            } else if (CareKnowledgeGraph.REL_CAUTION.equals(edge.relation())) {
                cautionCount.merge(edge.source(), 1, Integer::sum);
            }
        }

        Map<String, KnowledgeMastery> mastery = masteryByNode(userId);
        LocalDateTime now = LocalDateTime.now();
        List<String> keywords = splitKeyword(keyword);
        String cat = category == null ? "" : category.trim();
        String lv = normalizeLevel(level);

        int drugCount = 0;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (DrugMaster drug : drugs) {
            String name = drug.getGenericName() == null ? "" : drug.getGenericName().trim();
            if (name.isEmpty()) {
                continue;
            }
            drugCount++;
            if (!keywords.isEmpty() && !matchesKeyword(drug, keywords)) {
                continue;
            }
            // 类别是多值的（「降压/抗心律失常」），必须按拆分后的集合比，
            // 直接比整串会让 chip 有计数、点进去却是空列表
            if (!cat.isEmpty() && !CareKnowledgeGraph.splitCategories(drug.getCategory()).contains(cat)) {
                continue;
            }
            String key = CareKnowledgeGraph.drugKey(name);
            KnowledgeMastery row = mastery.get(key);
            Double score = displayedScore(mastery, name, now);
            String nodeLevel = levelOf(score);
            if (!lv.isEmpty() && !lv.equals(nodeLevel)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", name);
            item.put("aliases", drug.getAliases());
            item.put("ingredient", drug.getIngredient());
            item.put("category", drug.getCategory());
            item.put("mealAdvice", drug.getMealAdvice());
            item.put("criticality", drug.getCriticality());
            item.put("dosageForm", drug.getDosageForm());
            item.put("standardDose", drug.getStandardDose());
            item.put("mastery", score == null ? null : round3(score));
            item.put("rated", score != null);
            item.put("level", nodeLevel);
            item.put("attempts", row == null || row.getAttempts() == null ? 0 : row.getAttempts());
            item.put("correct", row == null || row.getCorrect() == null ? 0 : row.getCorrect());
            item.put("interactionCount", interactionCount.getOrDefault(key, 0));
            item.put("cautionCount", cautionCount.getOrDefault(key, 0));
            rows.add(item);
        }

        Comparator<Map<String, Object>> comparator = switch (sort == null ? "" : sort) {
            case "name" -> Comparator.comparing(item -> String.valueOf(item.get("name")));
            case "interactions" -> Comparator
                    .<Map<String, Object>>comparingInt(item -> (int) item.get("interactionCount"))
                    .reversed()
                    .thenComparing(item -> String.valueOf(item.get("name")));
            case "weak" -> Comparator
                    .comparingDouble((Map<String, Object> item) -> item.get("mastery") == null
                            ? 2.0 : (double) item.get("mastery"))
                    .thenComparing(item -> String.valueOf(item.get("name")));
            default -> Comparator
                    .comparingDouble((Map<String, Object> item) -> item.get("mastery") == null
                            ? -1.0 : (double) item.get("mastery"))
                    .reversed()
                    .thenComparing(item -> String.valueOf(item.get("name")));
        };
        rows.sort(comparator);

        int pageSize = size == null || size <= 0 ? 12 : Math.min(size, 60);
        int total = rows.size();
        int pageCount = Math.max(1, (total + pageSize - 1) / pageSize);
        // 页码收敛：删了筛选条件再翻页、或手改 URL 传 page=99 时，
        // 不能一边回显 99 一边给空列表，那会让分页器停在不存在的一页
        int pageNo = page == null || page <= 0 ? 1 : Math.min(page, pageCount);
        int from = Math.min((pageNo - 1) * pageSize, total);
        int to = Math.min(from + pageSize, total);

        long ratedCount = rows.stream().filter(item -> item.get("mastery") != null).count();
        boolean filtered = !keywords.isEmpty() || !cat.isEmpty() || !lv.isEmpty();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", new ArrayList<>(rows.subList(from, to)));
        result.put("total", total);
        result.put("page", pageNo);
        result.put("size", pageSize);
        result.put("pageCount", pageCount);
        result.put("totalAll", drugCount);
        result.put("filtered", filtered);
        result.put("categories", categories(drugs));
        result.put("summary", summaryOf(total, drugCount, ratedCount, filtered));
        return result;
    }

    /** 汇总口径要写清楚是「筛出来的」还是「全库的」，别把筛选结果说成全库 */
    private String summaryOf(int total, int drugCount, long ratedCount, boolean filtered) {
        if (!filtered) {
            return "共 " + total + " 味药，其中已测评 " + ratedCount + " 味";
        }
        if (total == 0) {
            return "全库 " + drugCount + " 味药里没有符合条件的，换个关键词或放宽筛选";
        }
        return "筛出 " + total + " 味（全库 " + drugCount + " 味），其中已测评 " + ratedCount + " 味";
    }

    /** 单药知识卡：基础信息 + 掌握度 + 相互作用 + 慎用提示 + 同类药 */
    public Map<String, Object> drugDetail(Long userId, String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("药品名不能为空");
        }
        List<DrugMaster> drugs = drugKnowledgeService.all();
        String wanted = name.trim();
        // 药品主数据（西药）优先；不在主数据里、但素材清单有知识的药材（中药）走知识字段兜底，
        // 两条路径共用同一套详情结构，前端不需要区分数据来源。
        DrugMaster drug = drugs.stream()
                .filter(item -> matchDrugName(item, wanted))
                .findFirst()
                .orElse(null);
        Map<String, Object> knowledge = drugAssetKnowledgeService.knowledgeFor(wanted);
        if (drug == null && knowledge.isEmpty()) {
            throw new IllegalArgumentException("药品主数据里没有「" + wanted + "」");
        }
        String canonical = drug != null ? drug.getGenericName().trim() : String.valueOf(knowledge.get("name"));
        String key = drug == null ? null : CareKnowledgeGraph.drugKey(canonical);

        List<Map<String, Object>> interactions = new ArrayList<>();
        List<Map<String, Object>> cautions = new ArrayList<>();
        if (drug != null) {
            collectGraphEdges(drugs, key, interactions, cautions);
        }

        Map<String, KnowledgeMastery> mastery = masteryByNode(userId);
        KnowledgeMastery row = mastery.get(key);
        Double score = displayedScore(mastery, canonical, LocalDateTime.now());

        Map<String, Object> base = new LinkedHashMap<>();
        if (drug != null) {
            base.put("name", canonical);
            base.put("ingredient", drug.getIngredient());
            base.put("aliases", drug.getAliases());
            base.put("atcCode", drug.getAtcCode());
            base.put("category", drug.getCategory());
            base.put("criticality", drug.getCriticality());
            base.put("dosageForm", drug.getDosageForm());
            base.put("standardDose", drug.getStandardDose());
            base.put("maxDailyDose", drug.getMaxDailyDose());
            base.put("doseUnit", drug.getDoseUnit());
            base.put("mealAdvice", drug.getMealAdvice());
            base.put("renalNote", drug.getRenalNote());
            base.put("hepaticNote", drug.getHepaticNote());
            base.put("elderlyNote", drug.getElderlyNote());
            base.put("source", drug.getSource());
            base.put("usageInstructions", usageInstructions(drug));
        } else {
            // 药材兜底卡：不伪造剂量/肾肝等主数据字段，只给知识性内容与来源
            base.put("name", canonical);
            base.put("category", knowledge.getOrDefault("tcmCategory", "中药"));
            base.put("tcm", true);
            base.put("latinName", knowledge.get("latinName"));
            base.put("source", drugAssetKnowledgeService.find(wanted)
                    .map(item -> item.get("source")).orElse(null));
        }
        // 素材清单里的详解字段（概述/适应证/用法/风险/证据等级）叠加到详情上
        base.putAll(knowledge);

        Map<String, Object> masteryInfo = new LinkedHashMap<>();
        masteryInfo.put("score", score == null ? null : round3(score));
        masteryInfo.put("level", levelOf(score));
        masteryInfo.put("attempts", row == null || row.getAttempts() == null ? 0 : row.getAttempts());
        masteryInfo.put("correct", row == null || row.getCorrect() == null ? 0 : row.getCorrect());
        masteryInfo.put("lastAnswerAt", row == null ? null : row.getLastAnswerAt());

        List<String> targetCategories = drug == null
                ? List.of() : CareKnowledgeGraph.splitCategories(drug.getCategory());
        List<Map<String, Object>> related = new ArrayList<>();
        for (DrugMaster other : drug == null ? List.<DrugMaster>of() : drugs) {
            if (other.getGenericName() == null || other.getGenericName().isBlank()
                    || other.getGenericName().trim().equals(canonical)) {
                continue;
            }
            // 「降压/抗心律失常」与「降压」算同类：比整串相等会让多值类别的同类药整组消失
            List<String> otherCategories = CareKnowledgeGraph.splitCategories(other.getCategory());
            if (targetCategories.isEmpty()
                    || otherCategories.stream().noneMatch(targetCategories::contains)) {
                continue;
            }
            String otherName = other.getGenericName().trim();
            double otherScore = displayedScoreOrMiss(mastery, otherName, LocalDateTime.now());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", otherName);
            item.put("mealAdvice", other.getMealAdvice());
            item.put("level", levelOf(otherScore));
            item.put("mastery", otherScore < 0 ? null : round3(otherScore));
            related.add(item);
        }
        // 同类药可能几十条：先按「该复习的排前面」，再按药名稳定排序，最多给 12 条
        related.sort(Comparator
                .comparingInt((Map<String, Object> item) -> relatedRank(String.valueOf(item.get("level"))))
                .thenComparing(item -> String.valueOf(item.get("name"))));
        int relatedTotal = related.size();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("nodeKey", key);
        result.put("drug", base);
        result.put("mastery", masteryInfo);
        result.put("interactions", interactions);
        result.put("cautions", cautions);
        result.put("related", related.size() > RELATED_LIMIT
                ? new ArrayList<>(related.subList(0, RELATED_LIMIT)) : related);
        result.put("relatedTotal", relatedTotal);
        result.put("legend", legend());
        return result;
    }

    /**
     * 收集与某个药品节点直接相连的相互作用/注意事项边，逻辑与原内联实现一致。
     * 抽成方法是为了让「主数据外药材」的兜底详情不必构建整张图。
     */
    private void collectGraphEdges(List<DrugMaster> drugs, String key,
                                   List<Map<String, Object>> interactions,
                                   List<Map<String, Object>> cautions) {
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(
                drugs, drugInteractionService.rules(), MAX_DRUG_LIMIT);
        Map<String, CareKnowledgeGraph.Node> nodes = new LinkedHashMap<>();
        for (CareKnowledgeGraph.Node node : graph.nodes()) {
            nodes.put(node.key(), node);
        }
        for (CareKnowledgeGraph.Edge edge : graph.edges()) {
            boolean outgoing = key.equals(edge.source());
            if (!outgoing && !key.equals(edge.target())) {
                continue;
            }
            String otherKey = outgoing ? edge.target() : edge.source();
            CareKnowledgeGraph.Node other = nodes.get(otherKey);
            if (other == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", other.label());
            row.put("type", other.type());
            row.put("detail", edge.detail());
            row.put("weight", edge.weight());
            if (CareKnowledgeGraph.REL_INTERACTS.equals(edge.relation())) {
                row.put("severity", edge.weight() >= 3 ? "high" : edge.weight() >= 2 ? "medium" : "low");
                // 只有药品才有知识卡可跳；西柚、造影剂这类目录外对象点不出东西
                row.put("inCatalog", CareKnowledgeGraph.TYPE_DRUG.equals(other.type()));
                interactions.add(row);
            } else if (CareKnowledgeGraph.REL_CAUTION.equals(edge.relation())) {
                cautions.add(row);
            }
        }
        interactions.sort(Comparator.comparingInt(
                (Map<String, Object> item) -> -(int) item.get("weight")));
    }

    /**
     * 用药使用说明：把主数据里已审核过的结构化字段拼成一段人读说明，
     * 不新增任何未经复核的临床结论；字段全空时返回 null，前端不显示该区块。
     */
    private String usageInstructions(DrugMaster drug) {
        List<String> lines = new ArrayList<>();
        if (drug.getStandardDose() != null && !drug.getStandardDose().isBlank()) {
            lines.add("常用剂量：" + drug.getStandardDose().trim());
        }
        if (drug.getMaxDailyDose() != null) {
            String unit = drug.getDoseUnit() == null ? "" : drug.getDoseUnit().trim();
            lines.add("每日上限：" + drug.getMaxDailyDose().toPlainString() + unit);
        }
        if (drug.getMealAdvice() != null && !drug.getMealAdvice().isBlank()) {
            lines.add("给药时机：" + drug.getMealAdvice().trim());
        }
        if (drug.getRenalNote() != null && !drug.getRenalNote().isBlank()) {
            lines.add("肾功能不全：" + drug.getRenalNote().trim());
        }
        if (drug.getHepaticNote() != null && !drug.getHepaticNote().isBlank()) {
            lines.add("肝功能不全：" + drug.getHepaticNote().trim());
        }
        if (drug.getElderlyNote() != null && !drug.getElderlyNote().isBlank()) {
            lines.add("老年人：" + drug.getElderlyNote().trim());
        }
        return lines.isEmpty() ? null : String.join("\n", lines);
    }

    /** 薄弱最先、待巩固次之、未测评再次、已掌握最后 */
    private int relatedRank(String level) {
        return switch (level == null ? "" : level) {
            case "weak" -> 0;
            case "fair" -> 1;
            case "none" -> 2;
            default -> 3;
        };
    }

    /** 与 displayedScore 同口径，但用 -1 表示「未测评」，便于同类药排序 */
    private double displayedScoreOrMiss(Map<String, KnowledgeMastery> mastery, String drugName,
                                        LocalDateTime now) {
        Double score = displayedScore(mastery, drugName, now);
        return score == null ? -1 : score;
    }

    private Map<String, KnowledgeMastery> masteryByNode(Long userId) {
        String role = currentRole();
        List<KnowledgeMastery> rows = masteryMapper.selectList(Wrappers.<KnowledgeMastery>lambdaQuery()
                .eq(KnowledgeMastery::getRole, role)
                .eq(KnowledgeMastery::getUserId, userId));
        Map<String, KnowledgeMastery> map = new LinkedHashMap<>();
        for (KnowledgeMastery row : rows) {
            if (row.getNodeKey() != null) {
                map.put(row.getNodeKey(), row);
            }
        }
        return map;
    }

    /** 某味药当前展示掌握度；没有测评记录返回 null（不是 0） */
    private Double displayedScore(Map<String, KnowledgeMastery> mastery, String drugName,
                                  LocalDateTime now) {
        KnowledgeMastery row = mastery.get(CareKnowledgeGraph.drugKey(drugName));
        if (row == null) {
            return null;
        }
        return KnowledgeMasteryCalculator.displayed(
                row.getScore() == null ? 0 : row.getScore().doubleValue(),
                row.getLastAnswerAt(), now);
    }

    /**
     * 关键词按空白拆成多个词，全部命中才算匹配。
     * <p>
     * 搜索框提示的是「搜药名 / 别名 / 成分 / 类别」，用户自然会写成「阿司匹林 肠溶」；
     * 整串 contains 只会返回 0 条，看着像「库里没有这味药」。
     */
    private List<String> splitKeyword(String keyword) {
        List<String> tokens = new ArrayList<>();
        if (keyword == null) {
            return tokens;
        }
        for (String part : keyword.trim().split("[\\s\\u3000]+")) {
            String token = part.trim().toLowerCase(Locale.ROOT);
            if (!token.isEmpty() && !tokens.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    /** 掌握度筛选只认四个档位；传了别的值当作「不筛」，而不是静默返回空列表 */
    private String normalizeLevel(String level) {
        String value = level == null ? "" : level.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "none", "weak", "fair", "good" -> value;
            default -> "";
        };
    }

    /** 每个关键词都要在任一字段里命中 */
    private boolean matchesKeyword(DrugMaster drug, List<String> keywords) {
        for (String keyword : keywords) {
            if (!matchesSingleKeyword(drug, keyword)) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesSingleKeyword(DrugMaster drug, String keyword) {
        String[] fields = {drug.getGenericName(), drug.getIngredient(), drug.getAliases(),
                drug.getCategory(), drug.getAtcCode()};
        for (String field : fields) {
            if (field != null && field.toLowerCase(Locale.ROOT).contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchDrugName(DrugMaster drug, String wanted) {
        if (drug.getGenericName() != null && drug.getGenericName().trim().equalsIgnoreCase(wanted)) {
            return true;
        }
        if (drug.getIngredient() != null && drug.getIngredient().trim().equalsIgnoreCase(wanted)) {
            return true;
        }
        if (drug.getAliases() != null) {
            for (String alias : drug.getAliases().split("[,，、/]")) {
                if (alias.trim().equalsIgnoreCase(wanted)) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<Map<String, Object>> categories(List<DrugMaster> drugs) {
        Map<String, Integer> counter = new LinkedHashMap<>();
        for (DrugMaster drug : drugs) {
            // 拆分规则与图谱节点、类别筛选共用同一份，避免数字对不上
            for (String name : CareKnowledgeGraph.splitCategories(drug.getCategory())) {
                counter.merge(name, 1, Integer::sum);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        counter.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(entry -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("name", entry.getKey());
                    row.put("count", entry.getValue());
                    rows.add(row);
                });
        return rows;
    }

    private String summaryText(int total, int correct, String weakest, double weakestAccuracy) {
        if (total == 0) {
            return "最近 " + RADAR_DAYS + " 天还没有测评记录，先做一轮 8 道题，画像才有内容。";
        }
        int percent = (int) Math.round(correct * 100.0 / total);
        if (weakest == null) {
            return "最近 " + RADAR_DAYS + " 天答了 " + total + " 题，正确率 " + percent + "%。";
        }
        int weakestPercent = (int) Math.round(weakestAccuracy * 100);
        String advice = weakestPercent < 60
                ? "建议先从这一类补起。"
                : "整体还可以，这一类相对最弱。";
        return "最近 " + RADAR_DAYS + " 天答了 " + total + " 题，正确率 " + percent
                + "%；相对最弱的是「" + weakest + "」（正确率 " + weakestPercent + "%）。" + advice;
    }

    /** 更新掌握度，返回更新后的分数（已按遗忘曲线衰减后再修正） */
    private double applyMastery(String role, Long userId, KnowledgeQuizBuilder.Question question,
                               boolean correct, LocalDateTime now) {
        KnowledgeMastery row = masteryMapper.selectOne(Wrappers.<KnowledgeMastery>lambdaQuery()
                .eq(KnowledgeMastery::getRole, role)
                .eq(KnowledgeMastery::getUserId, userId)
                .eq(KnowledgeMastery::getNodeKey, CareKnowledgeGraph.drugKey(question.drug()))
                .last("limit 1"));
        String nodeKey = CareKnowledgeGraph.drugKey(question.drug());
        if (row == null) {
            double score = KnowledgeMasteryCalculator.next(0, correct, 0);
            KnowledgeMastery created = new KnowledgeMastery();
            created.setRole(role);
            created.setUserId(userId);
            created.setNodeKey(nodeKey);
            created.setNodeLabel(question.drug());
            created.setScore(BigDecimal.valueOf(score));
            created.setAttempts(1);
            created.setCorrect(correct ? 1 : 0);
            created.setLastAnswerAt(now);
            created.setUpdatedAt(now);
            try {
                masteryMapper.insert(created);
            } catch (DuplicateKeyException e) {
                // 并发下另一条请求先插入了，退回更新路径
                return applyMastery(role, userId, question, correct, now);
            }
            return score;
        }
        long days = row.getLastAnswerAt() == null ? 0
                : Math.max(0, ChronoUnit.DAYS.between(row.getLastAnswerAt(), now));
        double base = row.getScore() == null ? 0 : row.getScore().doubleValue();
        double score = KnowledgeMasteryCalculator.next(base, correct, days);
        row.setScore(BigDecimal.valueOf(score));
        row.setAttempts((row.getAttempts() == null ? 0 : row.getAttempts()) + 1);
        row.setCorrect((row.getCorrect() == null ? 0 : row.getCorrect()) + (correct ? 1 : 0));
        row.setLastAnswerAt(now);
        row.setUpdatedAt(now);
        masteryMapper.updateById(row);
        return score;
    }

    private void writeLog(String role, Long userId, KnowledgeQuizBuilder.Question question,
                          String choice, boolean correct, LocalDateTime now) {
        KnowledgeAnswerLog log = new KnowledgeAnswerLog();
        log.setRole(role);
        log.setUserId(userId);
        log.setQuestionKey(question.key());
        log.setNodeKey(CareKnowledgeGraph.drugKey(question.drug()));
        log.setDimension(question.dimension().name());
        log.setDrugName(question.drug());
        log.setChoice(choice);
        log.setCorrectOption(question.answer());
        log.setCorrect(correct ? 1 : 0);
        log.setCreatedAt(now);
        answerLogMapper.insert(log);
    }

    private Map<String, Double> loadMastery(Long userId) {
        String role = currentRole();
        List<KnowledgeMastery> rows = masteryMapper.selectList(Wrappers.<KnowledgeMastery>lambdaQuery()
                .eq(KnowledgeMastery::getRole, role)
                .eq(KnowledgeMastery::getUserId, userId));
        LocalDateTime now = LocalDateTime.now();
        Map<String, Double> map = new LinkedHashMap<>();
        for (KnowledgeMastery row : rows) {
            if (row.getAttempts() == null || row.getAttempts() == 0) {
                continue;
            }
            map.put(row.getNodeKey(), KnowledgeMasteryCalculator.displayed(
                    row.getScore() == null ? 0 : row.getScore().doubleValue(), row.getLastAnswerAt(), now));
        }
        return map;
    }

    private String currentRole() {
        String role = UserContext.getRole();
        return role == null || role.isBlank() ? UserContext.ROLE_FAMILY : role;
    }

    private List<Map<String, Object>> legend() {
        List<Map<String, Object>> legend = new ArrayList<>();
        legend.add(Map.of("level", "none", "label", "未测评"));
        legend.add(Map.of("level", "weak", "label", "薄弱（<40%）"));
        legend.add(Map.of("level", "fair", "label", "待巩固（40%~70%）"));
        legend.add(Map.of("level", "good", "label", "已掌握（≥70%）"));
        return legend;
    }

    private String levelOf(Double score) {
        if (score == null) {
            return "none";
        }
        if (score < 0.4) {
            return "weak";
        }
        return score < 0.7 ? "fair" : "good";
    }

    private double round3(double value) {
        return BigDecimal.valueOf(value).setScale(3, java.math.RoundingMode.HALF_UP).doubleValue();
    }
}
