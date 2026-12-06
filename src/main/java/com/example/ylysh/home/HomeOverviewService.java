package com.example.ylysh.home;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.KnowledgeMastery;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.kg.KnowledgeMasteryCalculator;
import com.example.ylysh.mapper.KnowledgeMasteryMapper;
import com.example.ylysh.service.DoseLedger;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.ElderRiskIndex;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationMetrics;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 家属首页的一站式取数：每日小结 + 个性化模块顺序 + 摸底状态。
 * <p>
 * 首页如果把 dashboard / risk / kg 三个接口各调一遍，口径会在前端被重新拼一次；
 * 这里在服务端把 facts 装好交给 {@link DailyBriefComposer}，数字出处唯一。
 * <p>
 * 两个窗口必须分清：{@code yesterday} 的应服走 {@link DoseLedger}（台账优先），
 * 依从率走 {@link MedicationMetrics.Snapshot}；{@code risk/forecast} 走
 * {@link RiskScoringService} 的近 14 天口径。{@code alerts} 例外——它必须与
 * 「异常预警」页同范围（所有绑定老人、全部时间），否则首页写 2 条、点进去 7 条。
 * 不要把 14 天的值塞进昨天的句子。
 */
@Service
@RequiredArgsConstructor
public class HomeOverviewService {

    private static final double WEAK_THRESHOLD = 0.4;
    private static final int WEAK_LIMIT = 3;
    private static final DateTimeFormatter DAY_FORMAT = DateTimeFormatter.ofPattern("M月d日");

    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final DoseTaskService doseTaskService;
    private final RiskScoringService riskScoringService;
    private final KnowledgeMasteryMapper masteryMapper;

    /** 首页概览：一次取齐，前端不再自己拼口径 */
    public Map<String, Object> overview(Long userId) {
        List<Long> elderIds = familyElderService.elderIdsOf(userId);
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);

        // —— 昨日口径：应服走台账，结果走 MedicationMetrics 的状态常量 ——
        List<VoiceRecord> yesterdayRecords = recordsOn(elderIds, yesterday);
        MedicationMetrics.Snapshot snapshot = snapshotOf(elderIds, yesterday, yesterdayRecords);
        int due = snapshot.due();
        int confirmed = snapshot.confirmed();
        int known = snapshot.known();
        int missed = snapshot.missed();
        double adherence = snapshot.roundedRate();

        // —— 近 14 天口径：风险分 / 预警 / 预测全部来自 RiskScoringService ——
        Map<String, Object> risk = primaryRisk(elderIds);
        @SuppressWarnings("unchecked")
        Map<String, Object> stats = risk.get("stats") instanceof Map<?, ?> s
                ? (Map<String, Object>) s : Map.of();
        @SuppressWarnings("unchecked")
        Map<String, Object> forecast = risk.get("forecast") instanceof Map<?, ?> f
                ? (Map<String, Object>) f : Map.of();

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("due", due);
        facts.put("confirmed", confirmed);
        facts.put("known", known);
        facts.put("missed", missed);
        // MedicationMetrics 的分母含「应服剂次」，零确认时会算出 0%；
        // 但对话叙事口径要求 known==0 时说「没有结果」，不能报 0%。这里按叙事口径转成 -1。
        facts.put("adherence", known == 0 ? -1 : adherence);
        facts.put("yesterdayLabel", yesterday.format(DAY_FORMAT));
        facts.put("elderName", text(risk.get("elderName")));
        facts.put("elderCount", elderIds.size());
        // 预警条数必须和「异常预警」页对得上：那边是「所有绑定老人 + 全部时间」的需关注记录，
        // 而 stats.alert 只是第一个老人、近 14 天的数。两处数字不一致时，
        // 首页写着 2 条、点进去列出 7 条，用户会以为数据错了。
        int alerts = alertCount(elderIds);
        facts.put("alerts", alerts);
        facts.put("windowDays", RiskScoringService.WINDOW_DAYS);
        facts.put("risk", risk.get("score"));
        facts.put("riskLevel", risk.get("level"));
        facts.put("forecast", forecast);
        facts.put("expectedMissed", forecast.get("expectedMissed"));
        // 依从率无证据时是 null，别用 number() 把它转成 0——简报会据此说「依从率 0%」
        Object adherence14d = stats.get("adherence");
        facts.put("adherence14d", adherence14d instanceof Number n && n.doubleValue() >= 0
                ? n.doubleValue() : null);

        // 掌握度只查一次：摸底状态与薄弱药都从同一批数据算，薄弱药用衰减后的展示值
        List<KnowledgeMastery> masteryRows = rowsOf(userId);
        boolean hasMastery = !masteryRows.isEmpty();
        facts.put("weakDrugs", weakDrugs(masteryRows));

        Map<String, Object> brief = DailyBriefComposer.compose(facts);
        brief.put("generatedAt", LocalDateTime.now().format(
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("brief", brief);
        result.put("elderCount", elderIds.size());
        result.put("assessed", hasMastery);
        result.put("moduleHints", moduleHints(due - known, alerts,
                risk, hasMastery, text(risk.get("elderName"))));
        return result;
    }

    /** 模块排序提示：只给「哪个入口该往前放」，不替前端决定菜单结构 */
    private List<Map<String, Object>> moduleHints(long unknown, long alerts,
                                                  Map<String, Object> risk, boolean hasMastery,
                                                  String elderName) {
        List<Map<String, Object>> hints = new ArrayList<>();
        if (alerts > 0) {
            hints.add(hint("/alerts", "有 " + alerts + " 条需关注的记录待查看", 3));
        }
        // 用「应服 - 已知结果」而不是「应服 - 已确认」：已判漏服的不能再说成没确认
        if (unknown > 0) {
            hints.add(hint("/records", "昨天还有 " + unknown + " 剂结果未确认", 2));
        }
        if (risk.get("score") instanceof Number score
                && ElderRiskIndex.band(score.intValue()) == ElderRiskIndex.CRITICAL) {
            String who = elderName.isEmpty() ? "老人" : elderName;
            hints.add(hint("/agent", who + "风险分 " + score.intValue() + "，建议先问问智能体", 2));
        }
        if (!hasMastery) {
            hints.add(hint("/kg/quiz", "用药知识还没摸底", 1));
        }
        hints.sort((a, b) -> Integer.compare(number(b.get("priority")), number(a.get("priority"))));
        return hints;
    }

    /**
     * 昨日应服剂次：台账优先、缺台账回退计划，由 {@link DoseTaskService} 统一入口。
     * <p>
     * 状态计数交给 {@link MedicationMetrics#of}：分母取 max(应服, 已知结果)、
     * 未知状态不进分母这些规则只在那一处实现。这里不再自己 switch 一遍——
     * 首页、看板、报告、对话只要有一处自己算，依从率迟早各说各话。
     */
    private MedicationMetrics.Snapshot snapshotOf(List<Long> elderIds, LocalDate day,
                                                  List<VoiceRecord> records) {
        return doseTaskService.snapshotOf(elderIds, this::enabledPlansOf, day, day.plusDays(1), records);
    }

    /** 该老人启用中的用药计划：台账缺该日时用于回退推算 */
    private List<MedicationPlan> enabledPlansOf(Long elderId) {
        return medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
    }

    /** 与 {@code /api/record/alerts} 同范围：所有绑定老人、全部时间的需关注 + 严重漏服记录 */
    private int alertCount(List<Long> elderIds) {
        if (elderIds.isEmpty()) {
            return 0;
        }
        long total = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .in(VoiceRecord::getStatus, VoiceRecord.STATUS_ALERT, VoiceRecord.STATUS_SEVERE));
        return (int) total;
    }

    private List<VoiceRecord> recordsOn(List<Long> elderIds, LocalDate day) {
        if (elderIds.isEmpty()) {
            return List.of();
        }
        LocalDateTime start = day.atStartOfDay();
        return voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .ge(VoiceRecord::getCreatedAt, start)
                .lt(VoiceRecord::getCreatedAt, start.plusDays(1)));
    }

    /** 摸底状态按掌握度是否有记录判断，不额外加表 */
    private List<KnowledgeMastery> rowsOf(Long userId) {
        String role = UserContext.getRole() == null ? UserContext.ROLE_FAMILY : UserContext.getRole();
        return masteryMapper.selectList(Wrappers.<KnowledgeMastery>lambdaQuery()
                .eq(KnowledgeMastery::getRole, role)
                .eq(KnowledgeMastery::getUserId, userId));
    }

    /** 最该补的三味药：用衰减到今天的展示分，与图谱着色、画像薄弱项同一口径 */
    private List<String> weakDrugs(List<KnowledgeMastery> rows) {
        LocalDateTime now = LocalDateTime.now();
        return rows.stream()
                .map(row -> Map.entry(row,
                        KnowledgeMasteryCalculator.displayed(
                                row.getScore() == null ? 0 : row.getScore().doubleValue(),
                                row.getLastAnswerAt(), now)))
                .filter(entry -> entry.getValue() < WEAK_THRESHOLD)
                .sorted(Comparator.comparingDouble(Map.Entry::getValue))
                .limit(WEAK_LIMIT)
                .map(entry -> {
                    String label = entry.getKey().getNodeLabel();
                    return label == null || label.isBlank() ? "未命名药品" : label;
                })
                .toList();
    }

    private Map<String, Object> hint(String path, String reason, int priority) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("path", path);
        row.put("reason", reason);
        row.put("priority", priority);
        return row;
    }

    /** 风险分取第一只绑定老人（与首页「照看 XX」一致），并带回姓名供文案点名 */
    private Map<String, Object> primaryRisk(List<Long> elderIds) {
        if (elderIds.isEmpty()) {
            return Map.of();
        }
        Long elderId = elderIds.get(0);
        Elder elder = elderService.getById(elderId);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS)));
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
        return riskScoringService.analyze(elderId, elder == null ? "老人" : elder.getName(), records, plans);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static int number(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        return 0;
    }
}
