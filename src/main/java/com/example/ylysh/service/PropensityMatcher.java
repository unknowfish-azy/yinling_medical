package com.example.ylysh.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 倾向得分匹配（Propensity Score Matching, PSM）——纯函数层，不依赖数据库与 Spring。
 * <p>
 * 为什么需要它：双重差分（{@link EffectAnalysisService}）把"被家属忽略的预警"当对照组，
 * 但家属是否忽略本身与老人状况相关（风险低的人更容易被忽略），这叫<b>选择偏倚</b>。
 * DiD 只能扣掉共同的时间趋势，扣不掉"两组人本来就不一样"。
 * PSM 的做法是：先用协变量（年龄、干预前依从率、应服剂次、漏服次数）拟合一个
 * "被转成工单"的概率（倾向得分），再只在得分接近的人之间比较，
 * 相当于人为构造一个"除了有没有被干预之外，其他都差不多"的对照。
 * <p>
 * 实现约定（均为工程约定，不是统计软件替代品）：
 * <ol>
 *   <li>倾向得分用<b>逻辑回归 + Newton-Raphson</b> 拟合，协变量先标准化，加 1e-6 岭项防止共线；</li>
 *   <li>匹配用 <b>1:1 最近邻、无放回</b>，距离取 logit(PS) 之差，卡钳 = 0.2 × logit(PS) 的标准差
 *       （Rosenbaum & Rubin 1985 的经验值）；</li>
 *   <li>平衡性用<b>标准化均值差 SMD</b> 检验，|SMD| &lt; 0.1 视为平衡，&gt; 0.25 明确提示"仍不平衡"；</li>
 *   <li>效应量取 <b>ATT</b>（干预组的平均处理效应）= 匹配对上"干预后-干预前"差值的均值之差的均值，
 *       标准误按配对差值序列计算，并给正态近似 95% 区间。</li>
 * </ol>
 * <b>边界</b>：PSM 只能平衡"观测到的"协变量，未观测混杂（如家属照护能力、经济状况）仍在；
 * 样本量与协变量数接近时逻辑回归会过拟合，此时 {@code overfitRisk=true}，结论只能作方法演示。
 */
public final class PropensityMatcher {

    /** 协变量名称，顺序必须与 {@link Subject#x()} 一致 */
    public static final String[] COVARIATES = {"年龄", "干预前依从率", "应服剂次", "漏服次数"};

    /** 卡钳系数：0.2 × sd(logit PS) */
    public static final double CALIPER_FACTOR = 0.2;
    /** 每组最少人数 */
    public static final int MIN_PER_ARM = 3;
    /** 平衡判据 */
    public static final double SMD_BALANCED = 0.1;
    /** 仍不平衡的告警线 */
    public static final double SMD_ALERT = 0.25;
    /** 正态近似 95% 分位 */
    private static final double Z_95 = 1.96;
    /** 过拟合经验阈值：样本数不足协变量数的 10 倍 */
    private static final int OVERFIT_RATIO = 10;

    private PropensityMatcher() {
    }

    /**
     * 一个分析单位（本项目中是一位老人）。
     *
     * @param id      老人 ID
     * @param name    姓名，仅用于展示
     * @param treated 是否进入干预组（被转成社区工单）
     * @param x       协变量，顺序同 {@link #COVARIATES}
     * @param delta   结局变化量（干预后依从率 - 干预前依从率，单位：百分点）
     */
    public record Subject(long id, String name, boolean treated, double[] x, double delta) {
    }

    /** 单个协变量的平衡性 */
    public record Balance(String covariate, double treatedMean, double controlMean, double smd) {
        public boolean balanced() {
            return Math.abs(smd) < SMD_BALANCED;
        }
    }

    /** 一对匹配样本 */
    public record Pair(long treatedId, String treatedName, long controlId, String controlName,
                       double treatedPs, double controlPs, double distance,
                       double treatedDelta, double controlDelta) {
        public double diff() {
            return treatedDelta - controlDelta;
        }
    }

    /**
     * 匹配结果。
     *
     * @param available     是否有足够样本给出结论
     * @param note          不可用或需要提示的原因（可用时也为空字符串，不返回 null）
     * @param treatedCount  干预组人数（匹配前）
     * @param controlCount  对照组人数（匹配前）
     * @param matchedPairs  匹配成功对数
     * @param caliper       实际使用的卡钳宽度（logit 尺度）
     * @param att           ATT 点估计（百分点）
     * @param stdError      配对差值标准误
     * @param ciLower       95% 区间下界
     * @param ciUpper       95% 区间上界
     * @param balancedAfter 匹配后是否所有协变量 |SMD| &lt; 0.1
     * @param overfitRisk   样本量相对协变量数过少，模型可能过拟合
     * @param caliperRelaxed 卡钳内配不上足够对数，已退化为不限距离的最近邻
     * @param balanceBefore 匹配前平衡性
     * @param balanceAfter  匹配后平衡性
     * @param pairs         匹配对明细（最多保留 20 对）
     */
    public record Result(boolean available, String note, int treatedCount, int controlCount,
                         int matchedPairs, double caliper, double att, double stdError,
                         double ciLower, double ciUpper, boolean balancedAfter, boolean overfitRisk,
                         boolean caliperRelaxed,
                         List<Balance> balanceBefore, List<Balance> balanceAfter, List<Pair> pairs) {

        /** 转为可直接序列化的 Map，字段名与前端/文档保持一致 */
        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("available", available);
            data.put("method", "倾向得分匹配（PSM）：1:1 最近邻、卡钳 0.2×sd(logit PS)、ATT");
            data.put("treatedCount", treatedCount);
            data.put("controlCount", controlCount);
            data.put("matchedPairs", matchedPairs);
            data.put("covariates", List.of(COVARIATES));
            data.put("caliper", round(caliper, 3));
            data.put("balanceBefore", balanceMaps(balanceBefore));
            data.put("balanceAfter", balanceMaps(balanceAfter));
            data.put("balancedAfter", balancedAfter);
            data.put("overfitRisk", overfitRisk);
            data.put("caliperRelaxed", caliperRelaxed);
            data.put("pairs", pairMaps(pairs));
            if (!available) {
                data.put("note", note);
                return data;
            }
            data.put("att", round(att, 1));
            data.put("stdError", round(stdError, 2));
            data.put("ciLower", round(ciLower, 1));
            data.put("ciUpper", round(ciUpper, 1));
            data.put("significant", ciLower > 0 || ciUpper < 0);
            data.put("interpretation", interpretation());
            if (!note.isBlank()) {
                data.put("note", note);
            }
            return data;
        }

        private String interpretation() {
            StringBuilder text = new StringBuilder();
            if (ciLower > 0) {
                text.append("在协变量可比的老人之间，进入处置流程的一组依从率多提升约 ")
                        .append(round(att, 1)).append(" 个百分点（95% 区间 ")
                        .append(round(ciLower, 1)).append(" ~ ").append(round(ciUpper, 1)).append("）。");
            } else if (ciUpper < 0) {
                text.append("匹配后处置组反而低约 ").append(round(-att, 1))
                        .append(" 个百分点（95% 区间 ").append(round(ciLower, 1)).append(" ~ ")
                        .append(round(ciUpper, 1)).append("），提示可能存在未观测混杂或处置延迟。");
            } else {
                text.append("匹配后净效应 ").append(round(att, 1)).append(" 个百分点，95% 区间 ")
                        .append(round(ciLower, 1)).append(" ~ ").append(round(ciUpper, 1))
                        .append(" 跨过 0，尚不能认为处置有效。");
            }
            if (overfitRisk) {
                text.append("注意：当前样本量与协变量数接近，倾向得分模型可能过拟合，结论仅供方法演示。");
            }
            if (!balancedAfter) {
                text.append("注意：匹配后仍有协变量 |SMD| ≥ 0.1，两组并非完全可比。");
            }
            if (caliperRelaxed) {
                text.append("注意：得分过于集中，卡钳内凑不满配对，本次已退化为不限距离的最近邻匹配，"
                        + "配对的相似度弱于标准 PSM。");
            }
            return text.toString();
        }

        private List<Map<String, Object>> balanceMaps(List<Balance> balance) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (Balance item : balance) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("covariate", item.covariate());
                one.put("treatedMean", round(item.treatedMean(), 2));
                one.put("controlMean", round(item.controlMean(), 2));
                one.put("smd", round(item.smd(), 3));
                one.put("balanced", item.balanced());
                list.add(one);
            }
            return list;
        }

        private List<Map<String, Object>> pairMaps(List<Pair> pairs) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (Pair pair : pairs) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("treatedId", pair.treatedId());
                one.put("treatedName", pair.treatedName());
                one.put("controlId", pair.controlId());
                one.put("controlName", pair.controlName());
                one.put("treatedPs", round(pair.treatedPs(), 3));
                one.put("controlPs", round(pair.controlPs(), 3));
                one.put("distance", round(pair.distance(), 3));
                one.put("treatedDelta", round(pair.treatedDelta(), 1));
                one.put("controlDelta", round(pair.controlDelta(), 1));
                list.add(one);
            }
            return list;
        }
    }

    /** 空结果：样本不足时使用，保持字段完整，前端不必判空 */
    public static Result unavailable(String note, int treated, int control) {
        return new Result(false, note, treated, control, 0, 0, 0, 0, 0, 0, false, false, false,
                List.of(), List.of(), List.of());
    }

    /**
     * 执行 1:1 最近邻匹配并估计 ATT。
     *
     * @param subjects 分析单位列表，允许两组人数不等
     */
    public static Result match(List<Subject> subjects) {
        if (subjects == null || subjects.isEmpty()) {
            return unavailable("没有可用于匹配的样本", 0, 0);
        }
        List<Subject> treated = subjects.stream().filter(Subject::treated).toList();
        List<Subject> control = subjects.stream().filter(s -> !s.treated()).toList();
        if (treated.size() < MIN_PER_ARM || control.size() < MIN_PER_ARM) {
            return unavailable("干预组 " + treated.size() + " 位、对照组 " + control.size()
                    + " 位，倾向得分匹配要求每组至少 " + MIN_PER_ARM + " 位", treated.size(), control.size());
        }

        int k = COVARIATES.length;
        double[][] z = standardize(subjects, k);
        boolean[] y = new boolean[subjects.size()];
        for (int i = 0; i < subjects.size(); i++) {
            y[i] = subjects.get(i).treated();
        }

        double[] beta = fitLogistic(z, y, k);
        double[] eta = new double[subjects.size()];
        double[] ps = new double[subjects.size()];
        for (int i = 0; i < subjects.size(); i++) {
            eta[i] = linear(beta, z[i]);
            ps[i] = sigmoid(eta[i]);
        }

        // 卡钳下限 0.1（logit 尺度，约合概率 0.025）：样本量小时 sd(logit PS) 会被压得很小，
        // 若严格按 0.2×sd 执行，等于要求"几乎同一个人"才能配对，实际一对也配不上
        double caliper = Math.max(CALIPER_FACTOR * sd(eta), 0.1);

        List<Pair> pairs = greedyMatch(subjects, treated, control, eta, ps, caliper);
        boolean caliperRelaxed = false;
        if (pairs.size() < MIN_PER_ARM) {
            // 得分过于集中时退化为不限距离的最近邻：宁可给出带警示的估计，也不要假装"样本不足"
            // 而把整块结论藏起来；是否退化会在 caliperRelaxed 与 note 里写明
            List<Pair> relaxed = greedyMatch(subjects, treated, control, eta, ps, Double.MAX_VALUE);
            if (relaxed.size() >= MIN_PER_ARM) {
                pairs = relaxed;
                caliperRelaxed = true;
            }
        }
        if (pairs.size() < MIN_PER_ARM) {
            return new Result(false, "卡钳 " + round(caliper, 3) + "（logit 尺度）下仅匹配到 "
                    + pairs.size() + " 对，不足 " + MIN_PER_ARM + " 对，无法给出稳定估计",
                    treated.size(), control.size(), pairs.size(), caliper, 0, 0, 0, 0,
                    false, true, false, balance(subjects, k, null), List.of(), List.of());
        }

        List<Double> diffs = pairs.stream().map(Pair::diff).toList();
        double att = mean(diffs);
        double se = Math.sqrt(variance(diffs) / diffs.size());
        double lower = att - Z_95 * se;
        double upper = att + Z_95 * se;

        List<Balance> before = balance(subjects, k, null);
        List<Balance> after = balance(subjects, k, pairs);
        boolean balanced = after.stream().allMatch(Balance::balanced);

        boolean overfit = subjects.size() <= OVERFIT_RATIO * k;
        String note = overfit
                ? "样本量 " + subjects.size() + " 与协变量数 " + k + " 接近，倾向得分模型可能过拟合，结论仅供方法演示"
                : "";
        if (caliperRelaxed) {
            note = note.isBlank() ? "得分过于集中，卡钳内配不满，已退化为不限距离的最近邻匹配"
                    : note + "；得分过于集中，已退化为不限距离的最近邻匹配";
        }
        if (!balanced) {
            double worst = after.stream().mapToDouble(item -> Math.abs(item.smd())).max().orElse(0);
            String extra = "匹配后仍有协变量不平衡（最大 |SMD|=" + round(worst, 3) + "），需扩大样本或增删协变量";
            note = note.isBlank() ? extra : note + "；" + extra;
        }

        List<Pair> shown = pairs.size() > 20 ? pairs.subList(0, 20) : pairs;
        return new Result(true, note, treated.size(), control.size(), pairs.size(), caliper,
                att, se, lower, upper, balanced, overfit, caliperRelaxed, before, after, shown);
    }

    /** 1:1 无放回最近邻：干预组按得分从高到低依次挑最接近的未使用对照 */
    private static List<Pair> greedyMatch(List<Subject> subjects, List<Subject> treated,
                                          List<Subject> control, double[] eta, double[] ps,
                                          double caliper) {
        Map<Long, Integer> indexOf = new LinkedHashMap<>();
        for (int i = 0; i < subjects.size(); i++) {
            indexOf.put(subjects.get(i).id(), i);
        }
        List<Integer> treatedIdx = new ArrayList<>(treated.stream().map(s -> indexOf.get(s.id())).toList());
        treatedIdx.sort(Comparator.comparingDouble((Integer i) -> eta[i]).reversed());
        boolean[] used = new boolean[subjects.size()];

        List<Pair> pairs = new ArrayList<>();
        for (int ti : treatedIdx) {
            int best = -1;
            double bestDistance = Double.MAX_VALUE;
            for (int ci : control.stream().map(s -> indexOf.get(s.id())).toList()) {
                if (used[ci]) {
                    continue;
                }
                double distance = Math.abs(eta[ti] - eta[ci]);
                if (distance <= caliper && distance < bestDistance) {
                    bestDistance = distance;
                    best = ci;
                }
            }
            if (best < 0) {
                continue;
            }
            used[best] = true;
            Subject t = subjects.get(ti);
            Subject c = subjects.get(best);
            pairs.add(new Pair(t.id(), t.name(), c.id(), c.name(),
                    ps[ti], ps[best], bestDistance, t.delta(), c.delta()));
        }
        return pairs;
    }

    /**
     * 计算各协变量的标准化均值差。
     *
     * @param pairs 为 null 时用全体样本（匹配前），否则只用匹配上的样本（匹配后）
     */
    private static List<Balance> balance(List<Subject> subjects, int k, List<Pair> pairs) {
        Map<Long, Subject> byId = new LinkedHashMap<>();
        for (Subject subject : subjects) {
            byId.put(subject.id(), subject);
        }
        List<Subject> treated = new ArrayList<>();
        List<Subject> control = new ArrayList<>();
        if (pairs == null) {
            for (Subject subject : subjects) {
                (subject.treated() ? treated : control).add(subject);
            }
        } else {
            for (Pair pair : pairs) {
                treated.add(byId.get(pair.treatedId()));
                control.add(byId.get(pair.controlId()));
            }
        }

        List<Balance> list = new ArrayList<>();
        for (int j = 0; j < k; j++) {
            double[] tv = new double[treated.size()];
            double[] cv = new double[control.size()];
            for (int i = 0; i < treated.size(); i++) {
                tv[i] = treated.get(i).x()[j];
            }
            for (int i = 0; i < control.size(); i++) {
                cv[i] = control.get(i).x()[j];
            }
            double tm = mean(tv);
            double cm = mean(cv);
            double pooled = Math.sqrt((variance(tv) + variance(cv)) / 2.0);
            double smd = pooled < 1e-9 ? 0 : (tm - cm) / pooled;
            list.add(new Balance(COVARIATES[j], tm, cm, smd));
        }
        return list;
    }

    /** 各协变量按全体样本标准化，标准差为 0 时置 0（该变量无区分度，不影响拟合） */
    private static double[][] standardize(List<Subject> subjects, int k) {
        double[][] z = new double[subjects.size()][k];
        for (int j = 0; j < k; j++) {
            double[] column = new double[subjects.size()];
            for (int i = 0; i < subjects.size(); i++) {
                column[i] = subjects.get(i).x()[j];
            }
            double m = mean(column);
            double s = sd(column);
            for (int i = 0; i < subjects.size(); i++) {
                z[i][j] = s < 1e-9 ? 0 : (column[i] - m) / s;
            }
        }
        return z;
    }

    /**
     * 逻辑回归拟合（Newton-Raphson / IRLS）。
     * 返回长度 k+1 的系数，第 0 位为截距；加 1e-6 岭项，避免协变量共线时矩阵奇异。
     */
    static double[] fitLogistic(double[][] z, boolean[] y, int k) {
        int n = z.length;
        double[] beta = new double[k + 1];
        for (int iteration = 0; iteration < 60; iteration++) {
            double[] gradient = new double[k + 1];
            double[][] hessian = new double[k + 1][k + 1];
            for (int i = 0; i < n; i++) {
                double eta = linear(beta, z[i]);
                double p = sigmoid(eta);
                double w = Math.max(p * (1 - p), 1e-6);
                double residual = (y[i] ? 1 : 0) - p;
                gradient[0] += residual;
                hessian[0][0] += w;
                for (int a = 0; a < k; a++) {
                    double za = z[i][a];
                    gradient[a + 1] += residual * za;
                    hessian[0][a + 1] += w * za;
                    hessian[a + 1][0] += w * za;
                    for (int b = 0; b < k; b++) {
                        hessian[a + 1][b + 1] += w * za * z[i][b];
                    }
                }
            }
            for (int a = 1; a <= k; a++) {
                hessian[a][a] += 1e-6;
            }
            double[] step = solve(hessian, gradient);
            if (step == null) {
                break;
            }
            double maxStep = 0;
            for (int a = 0; a <= k; a++) {
                beta[a] += step[a];
                maxStep = Math.max(maxStep, Math.abs(step[a]));
            }
            if (maxStep < 1e-8) {
                break;
            }
        }
        return beta;
    }

    private static double linear(double[] beta, double[] x) {
        double eta = beta[0];
        for (int j = 0; j < x.length; j++) {
            eta += beta[j + 1] * x[j];
        }
        return eta;
    }

    private static double sigmoid(double eta) {
        if (eta >= 0) {
            double e = Math.exp(-eta);
            return 1 / (1 + e);
        }
        double e = Math.exp(eta);
        return e / (1 + e);
    }

    /** 高斯消元（部分主元）；矩阵奇异时返回 null */
    private static double[] solve(double[][] a, double[] b) {
        int n = b.length;
        double[][] m = new double[n][n + 1];
        for (int i = 0; i < n; i++) {
            System.arraycopy(a[i], 0, m[i], 0, n);
            m[i][n] = b[i];
        }
        for (int col = 0; col < n; col++) {
            int pivot = col;
            for (int row = col + 1; row < n; row++) {
                if (Math.abs(m[row][col]) > Math.abs(m[pivot][col])) {
                    pivot = row;
                }
            }
            if (Math.abs(m[pivot][col]) < 1e-12) {
                return null;
            }
            double[] tmp = m[col];
            m[col] = m[pivot];
            m[pivot] = tmp;
            for (int row = 0; row < n; row++) {
                if (row == col) {
                    continue;
                }
                double factor = m[row][col] / m[col][col];
                for (int j = col; j <= n; j++) {
                    m[row][j] -= factor * m[col][j];
                }
            }
        }
        double[] x = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = m[i][n] / m[i][i];
        }
        return x;
    }

    private static double mean(double[] values) {
        if (values.length == 0) {
            return 0;
        }
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum / values.length;
    }

    private static double mean(List<Double> values) {
        if (values.isEmpty()) {
            return 0;
        }
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum / values.size();
    }

    /** 样本方差（n-1）；少于 2 个样本返回 0 */
    private static double variance(double[] values) {
        if (values.length < 2) {
            return 0;
        }
        double m = mean(values);
        double sum = 0;
        for (double value : values) {
            sum += (value - m) * (value - m);
        }
        return sum / (values.length - 1);
    }

    private static double variance(List<Double> values) {
        if (values.size() < 2) {
            return 0;
        }
        double m = mean(values);
        double sum = 0;
        for (double value : values) {
            sum += (value - m) * (value - m);
        }
        return sum / (values.size() - 1);
    }

    private static double sd(double[] values) {
        return Math.sqrt(variance(values));
    }

    private static double round(double value, int digits) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 0;
        }
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}
