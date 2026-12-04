package com.example.ylysh.service;

import java.time.LocalDate;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工单质量趋势：按「创建周」把工单分批，看每一批的最终结果有没有变好。
 * <p>
 * 为什么不建快照表：要回答"整改有没有用"，需要的是<b>同口径可比的批次</b>，不是"当时那一刻的数字"。
 * 按创建时间分批（cohort）可以从现有工单表直接算出来，历史也能立刻补齐；
 * 而每日快照只能从建表那天开始积累，还要额外维护一个每天必须跑成功的定时任务。
 * 代价是：正在办的批次会被算成"还没超时"，所以这里给每个批次标 {@code comparable}，
 * 只有结案率够高、样本够大的批次才参与结论，避免拿"本周还没人超时"去汇报改善。
 * <p>
 * 纯函数、无 Spring 依赖，时间由调用方传入，便于单测固定"今天"。
 */
public final class QualityTrend {

    /** 每批至少这么多单才下结论：3 单里少 1 单超时，超时率就从 33% 跳到 0% */
    public static final int MIN_SAMPLE = 5;

    /** 结案率低于这个值，这批单子的"超时"还没定性，不参与比较 */
    public static final double MIN_SETTLED = 0.8;

    /** 超时率变化小于这个幅度（百分点）视为持平，避免把 1 个百分点的抖动说成"改善" */
    public static final double FLAT_BAND = 3.0;

    public static final int MIN_WEEKS = 4;
    public static final int MAX_WEEKS = 26;

    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("MM-dd");

    private QualityTrend() {
    }

    /**
     * 一个工单对趋势而言需要的事实。超时与否由调用方判定，
     * 这里不重复实现"什么算超时"，否则又会出现两套口径。
     *
     * @param visitRequired 是否要求上门；null 表示这条不参与上门统计
     */
    public record Item(LocalDateTime createTime, boolean finished, boolean overdue, boolean lateFinished,
                       Integer firstResponseMin, Double handleHours,
                       Boolean visitRequired, boolean visitDone) {
    }

    /**
     * 一个批次的汇总。
     *
     * @param settledRatio 结案率：还没结案的批次，"超时率"只是阶段性数字
     * @param comparable   样本够大且结案率够高，才可以拿来做结论
     */
    public record Bucket(String label, LocalDate start, LocalDate end,
                         int orders, int finished, int openOrders, int overdue, int lateFinished,
                         Double overdueRate, Double settledRatio,
                         Double avgFirstResponseMin, Double avgHandleHours, Double visitRate,
                         boolean comparable) {
    }

    /**
     * @param weeks 要回溯多少周（含本周），会被夹在 {@link #MIN_WEEKS}~{@link #MAX_WEEKS}
     */
    public static Map<String, Object> trend(List<Item> items, LocalDate today, int weeks) {
        int count = Math.min(MAX_WEEKS, Math.max(MIN_WEEKS, weeks));
        LocalDate anchor = today == null ? LocalDate.now() : today;
        List<Item> safe = items == null ? List.of() : items;
        // 每周只有两三单时，"每周一批"永远凑不够样本，图上一排灰条等于什么也没说。
        // 按数据量自动合并成两周或四周一批，先把样本攒够再看变化。
        int size = pickBucketWeeks(safe, anchor, count);

        // 最近的批次排最后，和折线图的阅读方向一致。
        // 批次数向上取整：count 不是 size 的整数倍时（如 6 周按 4 周合并），
        // 最老的这一批会向前多伸几周——宁可多算一点历史，也不能让最近一批落在未来
        int bucketCount = Math.max(1, (count + size - 1) / size);
        List<Bucket> buckets = new ArrayList<>(bucketCount);
        for (int index = bucketCount - 1; index >= 0; index--) {
            LocalDate end = anchor.minusDays(7L * index * size);
            LocalDate start = end.minusDays(7L * size - 1);
            buckets.add(bucket(start, end, safe, anchor));
        }

        List<String> notes = new ArrayList<>();
        notes.add("按工单创建时间分批，看的是「每一批新产生的单子最终处理得怎么样」，不是「当时的存量」");
        if (size > 1) {
            notes.add("单周工单量不到 " + MIN_SAMPLE + " 单，已按每 " + size + " 周合并一批，凑够样本才有可比性");
        }
        notes.add("最近一批的单子很多还没结案，超时率会偏低；结案率低于 "
                + Math.round(MIN_SETTLED * 100) + "% 的批次不参与结论");
        notes.add("超时口径与质量治理页一致：逾期完成 + 在办已过 SLA + 超时后重派，都算违约");
        notes.add("每批至少 " + MIN_SAMPLE + " 单、且变化超过 " + (int) FLAT_BAND + " 个百分点才给「改善/恶化」的判断");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("weeks", count);
        data.put("bucketWeeks", size);
        data.put("buckets", buckets);
        data.put("verdict", verdict(buckets, count, size));
        data.put("notes", notes);
        return data;
    }

    /** 每批合并几周：让每批平均至少有 {@link #MIN_SAMPLE} 单，最多合并到 4 周 */
    private static int pickBucketWeeks(List<Item> items, LocalDate anchor, int weeks) {
        LocalDate from = anchor.minusDays(7L * weeks);
        int total = 0;
        for (Item item : items) {
            if (item == null || item.createTime() == null) {
                continue;
            }
            LocalDate day = item.createTime().toLocalDate();
            if (!day.isBefore(from) && !day.isAfter(anchor)) {
                total++;
            }
        }
        if (total == 0) {
            return 1;
        }
        int size = 1;
        while (size < 4 && total * 1.0 / (weeks / size) < MIN_SAMPLE) {
            size *= 2;
        }
        return size;
    }

    private static Bucket bucket(LocalDate start, LocalDate end, List<Item> items, LocalDate today) {
        List<Item> group = new ArrayList<>();
        for (Item item : items) {
            if (item == null || item.createTime() == null) {
                continue;
            }
            LocalDate day = item.createTime().toLocalDate();
            if (!day.isBefore(start) && !day.isAfter(end)) {
                group.add(item);
            }
        }

        int orders = group.size();
        int finished = (int) group.stream().filter(Item::finished).count();
        int overdue = (int) group.stream().filter(Item::overdue).count();
        int lateFinished = (int) group.stream().filter(Item::lateFinished).count();
        // 空批次不是「全部结案」，是没有结案率可算
        Double settledRatio = orders == 0 ? null : finished * 1.0 / orders;

        List<Item> responded = group.stream().filter(item -> item.firstResponseMin() != null).toList();
        List<Item> handled = group.stream().filter(item -> item.handleHours() != null).toList();
        List<Item> visits = group.stream().filter(item -> Boolean.TRUE.equals(item.visitRequired())).toList();
        long visitDone = visits.stream().filter(Item::visitDone).count();

        boolean comparable = orders >= MIN_SAMPLE && settledRatio != null && settledRatio >= MIN_SETTLED;
        String label = start.format(LABEL) + "~" + end.format(LABEL)
                + (end.equals(today) ? "（本周）" : "");

        return new Bucket(label, start, end, orders, finished, orders - finished, overdue, lateFinished,
                orders == 0 ? null : round(overdue * 100.0 / orders),
                settledRatio == null ? null : round(settledRatio, 2),
                responded.isEmpty() ? null : round(responded.stream()
                        .mapToInt(Item::firstResponseMin).average().orElse(0)),
                handled.isEmpty() ? null : round(handled.stream()
                        .mapToDouble(Item::handleHours).average().orElse(0)),
                visits.isEmpty() ? null : round(visitDone * 100.0 / visits.size()),
                comparable);
    }

    /**
     * 结论：最近一个可比的批次 vs 更早的若干可比批次的均值。
     * <p>
     * 用均值而不是"上一周"做基线：单周波动太大，一周好一周坏就会被反复读成"改善/恶化"。
     */
    private static Map<String, Object> verdict(List<Bucket> buckets, int weeks, int size) {
        Map<String, Object> data = new LinkedHashMap<>();
        List<Bucket> comparable = buckets.stream().filter(Bucket::comparable).toList();
        String unit = size > 1 ? "每 " + size + " 周" : "每周";

        if (comparable.size() < 2) {
            boolean anyOrders = buckets.stream().anyMatch(bucket -> bucket.orders() > 0);
            String text;
            if (!anyOrders) {
                text = "所选区间内没有工单，无法判断趋势";
            } else if (comparable.isEmpty()) {
                text = "各批次都还没有结案到可以比较的程度（" + unit + "一批，需每批 " + MIN_SAMPLE
                        + " 单以上且结案率 " + Math.round(MIN_SETTLED * 100) + "% 以上），先积累数据再回来看";
            } else {
                text = "只有 1 个可比较的批次，还不够看出趋势；至少需要两批完整走完工单的数据";
            }
            data.put("level", "insufficient");
            data.put("text", text);
            data.put("baselineLabel", null);
            data.put("recentLabel", comparable.isEmpty() ? null : comparable.get(comparable.size() - 1).label());
            return data;
        }

        Bucket recent = comparable.get(comparable.size() - 1);
        List<Bucket> history = comparable.subList(0, comparable.size() - 1);
        double baseRate = average(history.stream().map(Bucket::overdueRate).toList());
        double baseHandle = average(history.stream().map(Bucket::avgHandleHours).toList());
        double baseFirst = average(history.stream().map(Bucket::avgFirstResponseMin).toList());

        double rateDelta = recent.overdueRate() == null ? 0 : round(recent.overdueRate() - baseRate);
        Double handleDelta = recent.avgHandleHours() == null ? null
                : round(recent.avgHandleHours() - baseHandle);
        Double firstDelta = recent.avgFirstResponseMin() == null ? null
                : round(recent.avgFirstResponseMin() - baseFirst);

        String level;
        String text;
        if (Math.abs(rateDelta) < FLAT_BAND) {
            level = "flat";
            text = String.format("最近一批（%s）超时率 %.1f%%，与之前 %d 批的均值 %.1f%% 基本持平。",
                    recent.label(), recent.overdueRate(), history.size(), baseRate);
        } else if (rateDelta < 0) {
            level = "improving";
            text = String.format("最近一批（%s）超时率 %.1f%%，比之前 %d 批的均值 %.1f%% 下降 %.1f 个百分点，整改有效。",
                    recent.label(), recent.overdueRate(), history.size(), baseRate, -rateDelta);
        } else {
            level = "worsening";
            text = String.format("最近一批（%s）超时率 %.1f%%，比之前 %d 批的均值 %.1f%% 上升 %.1f 个百分点，需要复查派单与人员安排。",
                    recent.label(), recent.overdueRate(), history.size(), baseRate, rateDelta);
        }
        // 处理时长与首响是"改善质量"的旁证：超时率降了但处理时长变长，说明是拖到最后才做
        if (handleDelta != null && Math.abs(handleDelta) >= 2) {
            text += String.format("处理时长同步%s %.1f 小时。",
                    handleDelta < 0 ? "缩短" : "延长", Math.abs(handleDelta));
        }
        if (firstDelta != null && Math.abs(firstDelta) >= 5) {
            text += String.format("首响时间%s %.0f 分钟。",
                    firstDelta < 0 ? "提前" : "推迟", Math.abs(firstDelta));
        }

        data.put("level", level);
        data.put("text", text);
        data.put("overdueRateDelta", rateDelta);
        data.put("handleHoursDelta", handleDelta);
        data.put("firstResponseDelta", firstDelta);
        data.put("recentLabel", recent.label());
        data.put("baselineLabel", String.format("前 %d 批均值", history.size()));
        data.put("baselineOverdueRate", round(baseRate));
        data.put("baselineWeeks", history.size());
        // 最近一批还没结案时"超时率"必然偏低，结论里必须带上这句，否则就成了自欺
        data.put("settledRatio", recent.settledRatio());
        data.put("openOrders", recent.openOrders());
        return data;
    }

    /** 只对非空值求均值；全空返回 0，调用方自己判断是否为 null */
    private static double average(List<Double> values) {
        double sum = 0;
        int count = 0;
        for (Double value : values) {
            if (value != null) {
                sum += value;
                count++;
            }
        }
        return count == 0 ? 0 : sum / count;
    }

    /** 工单处理时长（小时）：完成时间 - 创建时间 */
    public static Double handleHours(LocalDateTime createTime, LocalDateTime finishTime) {
        if (createTime == null || finishTime == null) {
            return null;
        }
        return round(Duration.between(createTime, finishTime).toMinutes() / 60.0);
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private static double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}
