package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 全量老人的风险分索引：一次算好、短时缓存，管理端各页面共用同一份。
 * <p>
 * 存在的理由有三个，缺一个都不该单独建这个类：
 * <ul>
 *   <li><b>口径</b>：风险窗口固定 {@link RiskScoringService#WINDOW_DAYS} 天。
 *       过去驾驶舱把"看板窗口"当成"风险窗口"传下去，`days=30` 时把 30 天的记录
 *       塞给按 14 天应服剂次算的分母，同一位老人的风险分会随看板窗口变来变去；</li>
 *   <li><b>性能</b>：驾驶舱、社区分层、资源配置三处原来各查一遍全量老人 + 逐人算分，
 *       打开一个页面要跑三遍同样的活；这里只算一次，60 秒内复用；</li>
 *   <li><b>一致</b>：同一时刻三处看到的分数必须相同，否则"资源缺口"和"风险分布"会对不上账。</li>
 * </ul>
 * 缓存只靠 TTL 失效、不做事后失效通知：服药记录确认后最多落后一分钟，
 * 而反向依赖（记录服务回调索引）会形成循环依赖。界面用 {@link #ageSeconds()} 标注数据新鲜度。
 */
@Service
@RequiredArgsConstructor
public class ElderRiskIndex {

    /** 老人档案缺社区时归到这一档，与 AdminController 的 UNASSIGNED_COMMUNITY 同义 */
    public static final String UNASSIGNED = "未分配社区";

    /** 缓存有效期（秒）。管理端看板对一分钟的延迟不敏感，写操作也不需要立刻反映 */
    public static final int CACHE_SECONDS = 60;

    /** 风险分档下标：与 ResourcePlanner 的 critical/high/medium/low 顺序一致 */
    public static final int CRITICAL = 0;
    public static final int HIGH = 1;
    public static final int MEDIUM = 2;
    public static final int LOW = 3;

    private final ElderService elderService;
    private final VoiceRecordService voiceRecordService;
    private final MedicationPlanService medicationPlanService;
    private final RiskScoringService riskScoringService;

    /**
     * 一位老人在某一时刻的风险结论。
     *
     * @param rawCommunity 档案里的原始社区值（可能为空），用于区分"未填"与"填了空串"
     * @param band         风险档下标，见 {@link #CRITICAL} 等常量
     */
    public record Row(Long elderId, String name, String rawCommunity, String community,
                      long score, String level, String levelColor, int band) {
    }

    private record Snapshot(Instant at, List<Row> rows) {
    }

    private volatile Snapshot cache;

    /**
     * 全量风险结论。首次调用或缓存过期时重算，其余情况直接返回缓存。
     * <p>
     * 用 {@code synchronized} 而不是"先查后算"：多个请求同时过期时只让一个真正去算，
     * 其余等它算完直接拿结果，避免一百个并发请求各跑一遍全量评分。
     */
    public synchronized List<Row> rows() {
        Snapshot current = cache;
        if (current != null && Duration.between(current.at(), Instant.now()).getSeconds() < CACHE_SECONDS) {
            return current.rows();
        }
        List<Row> fresh = compute();
        cache = new Snapshot(Instant.now(), fresh);
        return fresh;
    }

    /** 按老人 ID 取，查不到返回 null（老人被删除或尚未纳入索引时） */
    public Map<Long, Row> byElderId() {
        Map<Long, Row> map = new LinkedHashMap<>();
        for (Row row : rows()) {
            map.put(row.elderId(), row);
        }
        return map;
    }

    /** 缓存已用了多少秒；0 表示这份数据是刚算的 */
    public long ageSeconds() {
        Snapshot current = cache;
        return current == null ? 0 : Math.max(0, Duration.between(current.at(), Instant.now()).getSeconds());
    }

    /**
     * 取一位老人的风险结论；缓存里没有时单独算一次。
     * <p>
     * 会走到这条分支的只有"最近 60 秒内新建档的老人"：缓存里还没有他，
     * 这时按 0 分兜底等于把一位刚建档的高风险老人显示成"低风险"，宁可多算一次。
     * 这次结果不写回缓存，避免把单条结果混进整批快照。
     */
    public Row rowOf(Elder elder) {
        if (elder == null || elder.getId() == null) {
            return null;
        }
        Row cached = byElderId().get(elder.getId());
        return cached != null ? cached : computeOne(elder);
    }

    /** 写操作后想让看板立刻反映时调用；不调用也能在一分钟内自动更新 */
    public synchronized void invalidate() {
        cache = null;
    }

    /** 风险分 → 档位下标。阈值与 {@link RiskScoringService} 的 60/40/20 保持一致 */
    public static int band(int score) {
        if (score >= 60) {
            return CRITICAL;
        }
        if (score >= 40) {
            return HIGH;
        }
        if (score >= 20) {
            return MEDIUM;
        }
        return LOW;
    }

    /**
     * 工单/预警用的三档风险码。四档风险分要压成三档时只在这里压一次：
     * 极高 → high，高 → medium，中/低 → low。
     * 过去三处各写一遍 60/40，改阈值时一定有人漏改。
     */
    public static String riskLevelCode(int score) {
        int band = band(score);
        if (band == CRITICAL) {
            return "high";
        }
        return band == HIGH ? "medium" : "low";
    }

    /** 四档中文等级名，风险页与报告里显示的那一个 */
    public static String levelLabel(int score) {
        return switch (band(score)) {
            case CRITICAL -> "极高风险";
            case HIGH -> "高风险";
            case MEDIUM -> "中风险";
            default -> "低风险";
        };
    }

    /** 档案社区为空时归到"未分配社区"，与 AdminController.communityOf 同一规则 */
    public static String communityOf(String community) {
        return community == null || community.isBlank() ? UNASSIGNED : community;
    }

    private List<Row> compute() {
        List<Elder> elders = elderService.list();
        if (elders.isEmpty()) {
            return List.of();
        }
        List<Long> ids = elders.stream().map(Elder::getId).toList();
        // 固定取 14 天：评分内部按 7/14 天切两段看波动，传更长的窗口只会把分母灌水
        LocalDateTime from = LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS);
        Map<Long, List<VoiceRecord>> recordsByElder = voiceRecordService.list(
                        Wrappers.<VoiceRecord>lambdaQuery()
                                .in(VoiceRecord::getElderId, ids)
                                .ge(VoiceRecord::getCreatedAt, from))
                .stream().collect(Collectors.groupingBy(VoiceRecord::getElderId));
        Map<Long, List<MedicationPlan>> plansByElder = medicationPlanService.list(
                        Wrappers.<MedicationPlan>lambdaQuery()
                                .in(MedicationPlan::getElderId, ids)
                                .eq(MedicationPlan::getStatus, 1))
                .stream().collect(Collectors.groupingBy(MedicationPlan::getElderId));

        List<Row> rows = new ArrayList<>(elders.size());
        for (Elder elder : elders) {
            rows.add(toRow(elder,
                    recordsByElder.getOrDefault(elder.getId(), List.of()),
                    plansByElder.getOrDefault(elder.getId(), List.of())));
        }
        return rows;
    }

    /** 单个老人的风险结论：评分本身只认 14 天窗口，与调用方的看板窗口无关 */
    private Row computeOne(Elder elder) {
        LocalDateTime from = LocalDateTime.now().minusDays(RiskScoringService.WINDOW_DAYS);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elder.getId())
                .ge(VoiceRecord::getCreatedAt, from));
        List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elder.getId())
                .eq(MedicationPlan::getStatus, 1));
        return toRow(elder, records, plans);
    }

    private Row toRow(Elder elder, List<VoiceRecord> records, List<MedicationPlan> plans) {
        Map<String, Object> risk = riskScoringService.analyze(elder.getId(), elder.getName(), records, plans);
        long score = number(risk.get("score"));
        return new Row(elder.getId(), elder.getName(), elder.getCommunity(),
                communityOf(elder.getCommunity()), score,
                String.valueOf(risk.get("level")), String.valueOf(risk.get("levelColor")),
                band((int) score));
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }
}
