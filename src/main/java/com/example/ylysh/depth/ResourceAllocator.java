package com.example.ylysh.depth;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 有限资源下的最优干预分配。
 * <p>
 * 现有 {@code UpliftService} 回答"谁最值得帮"，本类再往前一步回答
 * <b>"只有这么多人力，怎么分配使总收益最大"</b>——这是带约束的组合优化，
 * 不是简单的按分数截断。
 * <p>
 * 同时给出三个对照方案，让决策者看到差在哪：
 * <ul>
 *   <li>按风险分从高到低（直觉做法）；</li>
 *   <li>按单次收益从高到低；</li>
 *   <li>按收益/成本比贪心；</li>
 *   <li>0/1 背包求最优。</li>
 * </ul>
 * 收益与成本都来自业务输入（预期依从率提升、上门分钟数），本类不自行估算。
 */
public final class ResourceAllocator {

    /** 背包容量上限：超过则改用贪心，避免 DP 表过大 */
    public static final int CAPACITY_LIMIT = 5000;

    /** 收益换算为整数的精度（保留两位小数） */
    private static final int GAIN_SCALE = 100;

    private ResourceAllocator() {
    }

    /**
     * 一个候选干预对象。
     *
     * @param id        老人 ID
     * @param name      姓名，仅用于展示
     * @param gain      预期收益（百分点），必须来自显式的效果估计，不由本类臆测
     * @param cost      占用资源（分钟/人次），最小按 1 计
     * @param riskScore 风险分，仅用于"按风险排序"的对照方案
     */
    public record Candidate(long id, String name, double gain, int cost, double riskScore) {

        public double efficiency() {
            return cost <= 0 ? gain : gain / cost;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", id);
            item.put("elderName", name);
            item.put("gain", round(gain, 2));
            item.put("cost", cost);
            item.put("riskScore", round(riskScore, 3));
            item.put("efficiency", round(efficiency(), 4));
            return item;
        }
    }

    /** 一个分配方案 */
    public record Selection(List<Candidate> items, double totalGain, int used, double utilization) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            List<Map<String, Object>> list = new ArrayList<>();
            for (Candidate item : items) {
                list.add(item.toMap());
            }
            data.put("items", list);
            data.put("count", items.size());
            data.put("totalGain", round(totalGain, 2));
            data.put("used", used);
            data.put("utilization", round(utilization, 3));
            return data;
        }
    }

    /**
     * 分配结果。
     *
     * @param liftVsRisk 最优方案相对"按风险排序"的总收益提升（百分比），负数表示按风险反而更好
     */
    public record Result(int capacity, Selection riskFirst, Selection gainFirst, Selection optimal,
                         Selection greedy, double liftVsRisk, boolean exact, String text) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("capacity", capacity);
            data.put("riskFirst", riskFirst == null ? null : riskFirst.toMap());
            data.put("gainFirst", gainFirst == null ? null : gainFirst.toMap());
            data.put("optimal", optimal == null ? null : optimal.toMap());
            data.put("greedy", greedy == null ? null : greedy.toMap());
            data.put("liftVsRisk", round(liftVsRisk, 1));
            data.put("exact", exact);
            data.put("text", text);
            return data;
        }
    }

    /**
     * 执行分配。
     *
     * @param candidates 候选列表，允许为空
     * @param capacity   总资源上限（分钟），非正数时返回空方案
     */
    public static Result allocate(List<Candidate> candidates, int capacity) {
        List<Candidate> pool = sanitize(candidates);
        if (pool.isEmpty() || capacity <= 0) {
            Selection empty = new Selection(List.of(), 0, 0, 0);
            return new Result(Math.max(0, capacity), empty, empty, empty, empty, 0, true,
                    "没有可分配的候选或资源上限，暂不生成方案。");
        }

        Selection riskFirst = takeByOrder(pool, capacity,
                Comparator.comparingDouble(Candidate::riskScore).reversed()
                        .thenComparing(Comparator.comparingDouble(Candidate::gain).reversed())
                        .thenComparingLong(Candidate::id));
        Selection gainFirst = takeByOrder(pool, capacity,
                Comparator.comparingDouble(Candidate::gain).reversed()
                        .thenComparingDouble(Candidate::efficiency)
                        .thenComparingLong(Candidate::id));
        Selection greedy = takeByOrder(pool, capacity,
                Comparator.comparingDouble(Candidate::efficiency).reversed()
                        .thenComparing(Comparator.comparingDouble(Candidate::gain).reversed())
                        .thenComparingLong(Candidate::id));

        boolean exact = capacity <= CAPACITY_LIMIT && pool.size() <= 500;
        Selection optimal = exact ? knapsack(pool, capacity) : greedy;

        double lift = riskFirst.totalGain() <= 0
                ? (optimal.totalGain() > 0 ? 100 : 0)
                : (optimal.totalGain() - riskFirst.totalGain()) / riskFirst.totalGain() * 100;

        String text = buildText(riskFirst, gainFirst, greedy, optimal, lift, exact);
        return new Result(capacity, riskFirst, gainFirst, optimal, greedy, lift, exact, text);
    }

    /** 清理非法输入：负收益视为 0，成本至少 1 分钟 */
    private static List<Candidate> sanitize(List<Candidate> candidates) {
        List<Candidate> pool = new ArrayList<>();
        if (candidates == null) {
            return pool;
        }
        for (Candidate candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            double gain = Double.isNaN(candidate.gain()) ? 0 : Math.max(0, candidate.gain());
            int cost = Math.max(1, candidate.cost());
            pool.add(new Candidate(candidate.id(), candidate.name(), gain, cost,
                    Double.isNaN(candidate.riskScore()) ? 0 : candidate.riskScore()));
        }
        return pool;
    }

    /** 贪心截断：按给定顺序取，装不下就跳过（继续看后面的小件，而不是直接停） */
    private static Selection takeByOrder(List<Candidate> pool, int capacity,
                                         Comparator<Candidate> order) {
        List<Candidate> sorted = new ArrayList<>(pool);
        sorted.sort(order);
        List<Candidate> chosen = new ArrayList<>();
        int used = 0;
        double gain = 0;
        for (Candidate candidate : sorted) {
            if (used + candidate.cost() <= capacity) {
                chosen.add(candidate);
                used += candidate.cost();
                gain += candidate.gain();
            }
        }
        return new Selection(chosen, gain, used, capacity <= 0 ? 0 : used / (double) capacity);
    }

    /** 0/1 背包：容量与收益都转成整数，求总收益最大；同收益时优先低占用 */
    private static Selection knapsack(List<Candidate> pool, int capacity) {
        int n = pool.size();
        int[] cost = new int[n];
        int[] value = new int[n];
        for (int i = 0; i < n; i++) {
            cost[i] = pool.get(i).cost();
            value[i] = (int) Math.round(pool.get(i).gain() * GAIN_SCALE);
        }

        int[][] dp = new int[n + 1][capacity + 1];
        for (int i = 1; i <= n; i++) {
            for (int c = 0; c <= capacity; c++) {
                dp[i][c] = dp[i - 1][c];
                if (cost[i - 1] <= c) {
                    dp[i][c] = Math.max(dp[i][c], dp[i - 1][c - cost[i - 1]] + value[i - 1]);
                }
            }
        }

        List<Candidate> chosen = new ArrayList<>();
        int c = capacity;
        for (int i = n; i >= 1; i--) {
            if (dp[i][c] != dp[i - 1][c]) {
                chosen.add(pool.get(i - 1));
                c -= cost[i - 1];
            }
        }
        chosen.sort(Comparator.comparingLong(Candidate::id));
        int used = chosen.stream().mapToInt(Candidate::cost).sum();
        double gain = chosen.stream().mapToDouble(Candidate::gain).sum();
        return new Selection(chosen, gain, used, capacity <= 0 ? 0 : used / (double) capacity);
    }

    private static String buildText(Selection riskFirst, Selection gainFirst, Selection greedy,
                                    Selection optimal, double lift, boolean exact) {
        StringBuilder text = new StringBuilder();
        text.append("在同样的资源上限下，按风险排序可覆盖 ").append(riskFirst.items().size())
                .append(" 位、预期总收益 ").append(round(riskFirst.totalGain(), 1))
                .append("；按收益最优可覆盖 ").append(optimal.items().size())
                .append(" 位、预期总收益 ").append(round(optimal.totalGain(), 1)).append("。");
        if (lift > 0.5) {
            text.append("最优分配比按风险排序多 ").append(round(lift, 1)).append("% 的总收益。");
        } else if (lift < -0.5) {
            text.append("本次按风险排序反而略优（").append(round(-lift, 1))
                    .append("%），说明高风险未必高收益。");
        } else {
            text.append("两种方案收益接近，可按可执行性选择。");
        }
        if (!exact) {
            text.append("候选或容量过大，已用贪心近似替代精确求解。");
        }
        text.append("收益为预期值，实际效果需事后用因果方法核验。");
        return text.toString();
    }

    private static double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}
