package com.example.ylysh.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 资源配置测算：把「要跑多少次走访、要处理多少单、要对口多少老人」折算成工时，
 * 再和现有在岗人数比，得出缺编/富余与可执行的调配动作。
 *
 * <p>为什么不做成大模型问答：管理员要拿这份结论去申请编制或调整片区，
 * 每个数字都必须能指回一条口径。所以这里只有加减乘除与固定参数，
 * 参数全部集中在类顶部，社区可按本地实际替换，不需要改逻辑。
 *
 * <p>口径（三选一后取最大，不相加）：
 * <ul>
 *   <li><b>工时口径</b>：月走访需求×40 分钟 + 月工单量×20 分钟，除以每人每月有效工时；</li>
 *   <li><b>对口口径</b>：在册老人数 ÷ 每人最多对口 {@value #MAX_ELDERS_PER_STAFF} 位；</li>
 *   <li>两者取大：人手够但一人管两百位老人，走访必然漏，这种"名义够"要按对口口径算。</li>
 * </ul>
 *
 * <p>有效工时系数 0.6 是给会议、台账、接待、临时任务留的余量。
 * 按满负荷 8 小时排人，一有临时任务就整体超时，排班表会立刻失真。
 */
public final class ResourcePlanner {

    /** 一次上门走访的平均耗时（分钟）：含路途、进门寒暄与现场留痕 */
    public static final int MINUTES_PER_VISIT = 40;
    /** 一单工单的平均处理耗时（分钟） */
    public static final int MINUTES_PER_ORDER = 20;
    /** 每日标准工时 */
    public static final int WORK_HOURS_PER_DAY = 8;
    /** 每月工作日 */
    public static final int WORK_DAYS_PER_MONTH = 22;
    /** 有效工时系数：扣除会议、台账、接待等非走访事务 */
    public static final double EFFECTIVE_RATIO = 0.6;

    /** 一人每月可用有效工时（分钟） */
    public static final int MINUTES_PER_STAFF_MONTH =
            (int) Math.round(WORK_HOURS_PER_DAY * 60 * WORK_DAYS_PER_MONTH * EFFECTIVE_RATIO);

    /** 一名社区人员最多对口服务的老人数，超过就只能"挂名"，走访必然漏 */
    public static final int MAX_ELDERS_PER_STAFF = 120;

    /** 月走访频次：极高风险每周一次 */
    public static final double VISITS_CRITICAL = 4.0;
    /** 月走访频次：高风险每两周一次 */
    public static final double VISITS_HIGH = 2.0;
    /** 月走访频次：中风险每月一次 */
    public static final double VISITS_MEDIUM = 1.0;
    /** 月走访频次：低风险每两月一次 */
    public static final double VISITS_LOW = 0.5;

    /** 老人数低于此值时，测算结果只作参考（规模太小时人均指标没有统计意义） */
    public static final int SMALL_SAMPLE = 30;

    private ResourcePlanner() {
    }

    /**
     * 一个社区的人力需求输入。
     *
     * @param orders     所选窗口内的工单量（未折算，由 {@code windowDays} 折算成月）
     * @param openOrders 当前仍未完结的工单数（不受窗口限制）
     * @param staff      在岗且实际承担走访/工单的人数（不含社区管理员）
     * @param unassigned 是否为「老人档案里没填社区」那一堆，不是真实社区
     */
    public record Demand(String community, int elders, int critical, int high, int medium, int low,
                         int orders, int openOrders, int overdueOrders, int staff, boolean unassigned) {
    }

    /** 一个社区的测算结果。 */
    public record CommunityPlan(String community, int elders, int critical, int high, int medium, int low,
                                int staff, int orders, int openOrders, int overdueOrders,
                                double visitsPerMonth, int visitMinutes, int orderMinutes,
                                int needMinutes, int requiredStaff, int gap,
                                Double loadRate, Double loadRateAfterOne, Double loadRateAfterFill,
                                String bottleneck, String verdict, String tone,
                                String reason, String advice,
                                boolean donatable, boolean unassigned) {
    }

    /** 跨社区调配建议。 */
    public record Transfer(String from, String to, int count, String note) {
    }

    /**
     * 测算入口。
     *
     * @param demands    各社区输入，顺序不敏感
     * @param windowDays 工单统计窗口（天），用于把工单量折算成月
     */
    public static Map<String, Object> plan(List<Demand> demands, int windowDays) {
        int window = Math.max(1, windowDays);
        List<CommunityPlan> rows = new ArrayList<>();
        if (demands != null) {
            for (Demand demand : demands) {
                rows.add(planOne(demand, window));
            }
        }
        // 缺口大的排前面：管理员进来先看谁最缺人；「未分配社区」不是片区，压到最后
        rows.sort(Comparator.comparing(CommunityPlan::unassigned)
                .thenComparing(Comparator.comparingInt(CommunityPlan::gap).reversed())
                .thenComparing(Comparator.comparingInt(CommunityPlan::elders).reversed()));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", window);
        data.put("params", params());
        data.put("summary", summary(rows));
        data.put("communities", rows.stream().map(ResourcePlanner::toMap).toList());
        data.put("transfers", transfers(rows));
        data.put("advices", advices(rows));
        data.put("notes", List.of(
                "月有效工时按 22 个工作日 × 8 小时 × 0.6 计，0.6 是给会议、台账、接待留的余量",
                "走访频次：极高 4 次/月、高 2 次/月、中 1 次/月、低 0.5 次/月；风险档沿用风险引擎 60/40/20 阈值",
                "在册老人 ÷ 在岗社区人员 = 人均对口数，超过 " + MAX_ELDERS_PER_STAFF + " 位时即使工时够也按缺编算",
                "工单量按所选窗口折算成月；在办与超时取当前全部未完结工单，不受窗口限制，否则上期压下来的单子会看不见",
                "「超时」含已自动重派、正在重新计时的单子——它们仍是违约记录，不能因为换了新时限就当没发生",
                "老人档案未填社区的不计入任何片区（单独提示补录），社区管理员（管理岗）不计入走访人力",
                "这是编制测算，不含应急值班与休假替班；实际排班需在此基础上留 1 人机动"));
        return data;
    }

    /** 单社区测算，逻辑全部在这里，公开出来便于单测直接断言。 */
    public static CommunityPlan planOne(Demand demand, int windowDays) {
        int window = Math.max(1, windowDays);
        int elders = Math.max(0, demand.elders());
        int critical = Math.max(0, demand.critical());
        int high = Math.max(0, demand.high());
        int medium = Math.max(0, demand.medium());
        int low = Math.max(0, demand.low());
        int staff = Math.max(0, demand.staff());
        int orders = Math.max(0, demand.orders());

        double visitsPerMonth = critical * VISITS_CRITICAL + high * VISITS_HIGH
                + medium * VISITS_MEDIUM + low * VISITS_LOW;
        int visitMinutes = (int) Math.round(visitsPerMonth * MINUTES_PER_VISIT);
        // 工单量按窗口折算成月：14 天的 40 单 ≈ 月 86 单
        int ordersPerMonth = (int) Math.round(orders * 30.0 / window);
        int orderMinutes = ordersPerMonth * MINUTES_PER_ORDER;
        int needMinutes = visitMinutes + orderMinutes;

        int byTime = needMinutes == 0 ? 0 : ceilDiv(needMinutes, MINUTES_PER_STAFF_MONTH);
        int byElders = elders == 0 ? 0 : ceilDiv(elders, MAX_ELDERS_PER_STAFF);
        // 有人就得有人管：只要有在册老人或工单，至少按 1 人排，不能算出 0 人社区
        int required = Math.max(byTime, byElders);
        if (required == 0 && (elders > 0 || ordersPerMonth > 0)) {
            required = 1;
        }

        Double loadRate = staff == 0 ? null : roundOne(needMinutes * 100.0 / (staff * (double) MINUTES_PER_STAFF_MONTH));
        Double loadAfterOne = roundOne(needMinutes * 100.0 / ((staff + 1) * (double) MINUTES_PER_STAFF_MONTH));
        int gap = required - staff;
        // 建议里要说"按建议增配后负荷降到多少"，就必须按实际增配人数算；
        // 缺 3 人时用 +1 的口径报负荷率，等于把改善幅度夸大了两倍
        Double loadAfterFill = loadRate;
        if (gap > 0) {
            loadAfterFill = roundOne(needMinutes * 100.0 / ((staff + gap) * (double) MINUTES_PER_STAFF_MONTH));
        }

        // 编制算出富余、手上却压着一堆超时单：说明账面对得上、实况对不上。
        // 这种社区不能当支援方，先把积压消化掉，否则"借调"会把积压变成真漏服。
        boolean backlogged = isBacklogged(demand.openOrders(), demand.overdueOrders());
        boolean donatable = gap <= -1 && !backlogged && !demand.unassigned();

        String bottleneck = bottleneck(visitMinutes, orderMinutes);
        String tone = demand.unassigned() ? "medium" : tone(staff, required, gap, backlogged);
        String verdict = demand.unassigned() ? "待补社区归属" : verdict(staff, required, gap, backlogged);
        String reason = demand.unassigned()
                ? String.format("这 %d 位老人档案里没有所属社区，暂时无法归到任何一个服务片区。", elders)
                : reason(elders, critical, high, staff,
                visitsPerMonth, visitMinutes, ordersPerMonth, orderMinutes, needMinutes, required, byTime, byElders);
        String advice = demand.unassigned()
                ? String.format("老人档案缺「所属社区」字段，这 %d 位老人既没有走访责任人也进不了调配测算；"
                        + "先在档案里补齐社区归属，他们才会被算进对应社区的人力需求。", elders)
                : advice(demand, staff, required, gap, loadRate, loadAfterFill, bottleneck, elders, backlogged);

        return new CommunityPlan(demand.community(), elders, critical, high, medium, low,
                staff, orders, demand.openOrders(), demand.overdueOrders(),
                roundOne(visitsPerMonth), visitMinutes, orderMinutes, needMinutes,
                required, gap, loadRate, loadAfterOne, loadAfterFill, bottleneck, verdict, tone,
                reason, advice, donatable, demand.unassigned());
    }

    /**
     * 是否处于"账面对得上、实况对不上"的状态：在办单里已经有明显比例超时。
     * <p>
     * 三单以上且两成超时才判定，单量太少时一单超时就会命中，容易误伤。
     */
    public static boolean isBacklogged(int openOrders, int overdueOrders) {
        if (openOrders < 3 || overdueOrders <= 0) {
            return false;
        }
        return overdueOrders * 100.0 / openOrders >= 20;
    }

    /** 工时花在哪：走访占七成以上就说明缺的是腿，不是系统 */
    private static String bottleneck(int visitMinutes, int orderMinutes) {
        if (visitMinutes + orderMinutes == 0) {
            return "无在办事务";
        }
        double visitShare = visitMinutes * 100.0 / (visitMinutes + orderMinutes);
        if (visitShare >= 70) {
            return "以走访为主";
        }
        if (visitShare <= 40) {
            return "以工单为主";
        }
        return "走访与工单并重";
    }

    private static String tone(int staff, int required, int gap, boolean backlogged) {
        if (staff == 0 && required > 0) {
            return "high";
        }
        if (gap >= 2) {
            return "high";
        }
        if (gap == 1) {
            return "medium";
        }
        if (gap == 0) {
            return "ok";
        }
        // 富余但有积压：标黄提醒人工复核，不能直接标成"可外调"
        return backlogged ? "medium" : "idle";
    }

    private static String verdict(int staff, int required, int gap, boolean backlogged) {
        if (staff == 0 && required > 0) {
            return "无人值守";
        }
        if (gap >= 1) {
            return "缺编 " + gap + " 人";
        }
        if (gap == 0) {
            return "人岗匹配";
        }
        // 账面上富余、手上却压着超时单：直接写"富余"会让人误以为可以抽人
        return backlogged ? "富余但积压" : "富余 " + (-gap) + " 人";
    }

    private static String reason(int elders, int critical, int high, int staff,
                                 double visitsPerMonth, int visitMinutes, int ordersPerMonth,
                                 int orderMinutes, int needMinutes, int required, int byTime, int byElders) {
        String head = String.format("在册 %d 位老人（极高 %d / 高 %d），月需走访 %.0f 次、工单约 %d 单，合计 %.1f 小时，需 %d 人。",
                elders, critical, high, visitsPerMonth, ordersPerMonth, needMinutes / 60.0, required);
        String detail = String.format("其中走访 %d 分钟、工单 %d 分钟；按工时算 %d 人",
                visitMinutes, orderMinutes, byTime);
        if (byElders > byTime) {
            detail += String.format("，但人均对口超过 %d 位，按对口上限算需 %d 人", MAX_ELDERS_PER_STAFF, byElders);
        } else {
            detail += String.format("；人均对口未超 %d 位上限", MAX_ELDERS_PER_STAFF);
        }
        return head + detail + String.format("。现有人在岗 %d 人，月有效工时约 %s 小时。",
                staff, String.format("%.0f", staff * MINUTES_PER_STAFF_MONTH / 60.0));
    }

    private static String advice(Demand demand, int staff, int required, int gap,
                                 Double loadRate, Double loadAfterFill, String bottleneck, int elders,
                                 boolean backlogged) {
        if (staff == 0 && required > 0) {
            return demand.community() + "当前没有在岗社区人员，任何提醒都无人接收，应立即定人";
        }
        if (gap >= 1) {
            String base = "建议增配 " + gap + " 人";
            if (loadRate != null && loadAfterFill != null) {
                base += String.format("，编配到位后负荷率从 %.0f%% 降到约 %.0f%%", loadRate, loadAfterFill);
            }
            if ("以走访为主".equals(bottleneck)) {
                base += "。缺口主要在走访，优先补网格员而不是坐班岗";
            } else if ("以工单为主".equals(bottleneck)) {
                base += "。缺口主要在工单处理，可先看是否能用规则自动关单减少人工量";
            }
            return base;
        }
        if (gap == 0) {
            if (loadRate != null && loadRate >= 90) {
                return String.format("编制刚好够但负荷率已到 %.0f%%，没有余量应对突发，建议纳入下一轮增编预备", loadRate);
            }
            return "编制与工作量基本匹配，保持现有排班即可";
        }
        if (backlogged) {
            return String.format("按工时算富余 %d 人，但在办 %d 单里 %d 单已超时，手上并不空："
                            + "说明有人没在实际承接分片，或派单没落到具体人。先消化积压，不建议现在外调。",
                    -gap, demand.openOrders(), demand.overdueOrders());
        }
        String text = "编制富余 " + (-gap) + " 人，可支援缺口社区或承接新增片区";
        if (staff > 0 && elders * 1.0 / staff < 40) {
            text += String.format("；但人均仅对口 %.0f 位老人，远低于常规配比，先核对这些账号是否都实际在岗",
                    elders * 1.0 / staff);
        }
        return text;
    }

    /** 全区汇总：缺口合计、富余合计、负荷极差、编制结构。 */
    private static Map<String, Object> summary(List<CommunityPlan> rows) {
        int elders = 0, staff = 0, required = 0, gap = 0;
        int under = 0, balanced = 0, surplus = 0;
        int shortage = 0, spare = 0, communities = 0;
        int unassignedElders = 0, unassignedCommunities = 0;
        double maxLoad = 0, minLoad = Double.MAX_VALUE;
        for (CommunityPlan row : rows) {
            // 「未分配社区」不是服务片区：算进去会凭空多出一个缺编社区，
            // 还会让它去接收别社区借调来的人，所以只单独统计人数
            if (row.unassigned()) {
                unassignedElders += row.elders();
                unassignedCommunities++;
                continue;
            }
            communities++;
            elders += row.elders();
            staff += row.staff();
            required += row.requiredStaff();
            gap += row.gap();
            if (row.gap() >= 1) {
                under++;
                shortage += row.gap();
            } else if (row.gap() == 0) {
                balanced++;
            } else {
                surplus++;
                // 只有真能出人的才算可调剂，否则"富余 4 人"里可能有一半压在积压社区
                if (row.donatable()) {
                    spare += Math.min(-row.gap(), Math.max(0, row.staff() - 1));
                }
            }
            if (row.loadRate() != null) {
                maxLoad = Math.max(maxLoad, row.loadRate());
                minLoad = Math.min(minLoad, row.loadRate());
            }
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("communities", communities);
        item.put("elders", elders);
        item.put("staff", staff);
        item.put("requiredStaff", required);
        item.put("gap", gap);
        // 净缺口会互相抵消：两个社区各缺 3 人、三个社区各富余 2 人，净值为 0 却仍然有人手不足。
        // 所以同时给"缺口合计"和"真能调出的富余"，管理者才知道要不要申请增编
        item.put("shortage", shortage);
        item.put("spare", spare);
        item.put("understaffed", under);
        item.put("balanced", balanced);
        item.put("surplus", surplus);
        item.put("unassignedElders", unassignedElders);
        item.put("unassignedCommunities", unassignedCommunities);
        item.put("eldersPerStaff", staff == 0 ? null : roundOne(elders * 1.0 / staff));
        item.put("maxLoadRate", maxLoad);
        item.put("minLoadRate", minLoad == Double.MAX_VALUE ? 0.0 : minLoad);
        // 极差比单点负荷更能说明"人配得不均"：有的社区 160%，有的 40%
        item.put("loadSpread", minLoad == Double.MAX_VALUE ? 0.0 : roundOne(maxLoad - minLoad));
        return item;
    }

    /**
     * 跨社区调配：缺的社区排前面，富余的社区按富余量出人。
     * <p>
     * 只做"对消到刚好匹配"，不把富余社区抽空：出人后至少留 1 人，
     * 否则原本只是富余的社区会立刻变成无人值守。
     * 有积压的社区即使算出富余也不当支援方（{@code donatable=false}）。
     */
    private static List<Map<String, Object>> transfers(List<CommunityPlan> rows) {
        // 缺口按从大到小排队、富余按从多到少排队，逐个对消；用可变队列而不是重建 record
        List<String> receivers = new ArrayList<>();
        List<Integer> needs = new ArrayList<>();
        for (CommunityPlan row : rows) {
            // 未分配社区没有片区，把借调的人派过去是无处落地的
            if (row.gap() >= 1 && !row.unassigned()) {
                receivers.add(row.community());
                needs.add(row.gap());
            }
        }
        List<CommunityPlan> donors = rows.stream()
                .filter(row -> row.gap() <= -1 && row.donatable())
                .sorted(Comparator.comparingInt(CommunityPlan::gap))
                .toList();

        List<Map<String, Object>> list = new ArrayList<>();
        for (CommunityPlan donor : donors) {
            int available = Math.min(-donor.gap(), Math.max(0, donor.staff() - 1));
            for (int i = 0; i < receivers.size() && available > 0; i++) {
                int need = needs.get(i);
                if (need <= 0) {
                    continue;
                }
                int take = Math.min(available, need);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("from", donor.community());
                item.put("to", receivers.get(i));
                item.put("count", take);
                item.put("note", String.format("%s富余 %d 人、%s缺 %d 人，借调 %d 人后两边都接近匹配",
                        donor.community(), -donor.gap(), receivers.get(i), need, take));
                list.add(item);
                available -= take;
                needs.set(i, need - take);
            }
        }
        return list;
    }

    /** 全区层面的结论：只出能落到动作上的那几条，不铺陈。 */
    private static List<Map<String, Object>> advices(List<CommunityPlan> rows) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (rows.isEmpty()) {
            list.add(adviceItem("low", "没有可测算的社区", "在册老人均未标注所属社区时无法按社区测算，先在老人档案里补齐社区字段。"));
            return list;
        }
        for (CommunityPlan row : rows) {
            if (row.gap() >= 1 && !row.unassigned()) {
                list.add(adviceItem("high", row.community() + "缺 " + row.gap() + " 人", row.advice()));
            }
        }
        // 人手不缺但超时高：这种最容易被误判成"缺人"，加人反而掩盖派单问题
        for (CommunityPlan row : rows) {
            if (!row.unassigned() && row.gap() <= 0 && isBacklogged(row.openOrders(), row.overdueOrders())) {
                list.add(adviceItem("medium", row.community() + "人手不缺但超时偏高",
                        String.format("在办 %d 单中 %d 单已超时（%.0f%%），而编制负荷只有 %s%%。这类超时通常来自派单没落到具体人、或值班时段空档，先排查派单规则再谈加人。",
                                row.openOrders(), row.overdueOrders(),
                                row.overdueOrders() * 100.0 / row.openOrders(),
                                row.loadRate() == null ? "—" : String.format("%.0f", row.loadRate()))));
            }
        }
        for (CommunityPlan row : rows) {
            if (row.donatable() && row.elders() > 0) {
                list.add(adviceItem("idle", row.community() + "可外调 " + (-row.gap()) + " 人", row.advice()));
            }
        }
        // 档案缺社区是"数据问题"不是"编制问题"：不补这一栏，测算怎么算都会漏人
        int unassigned = rows.stream().filter(CommunityPlan::unassigned).mapToInt(CommunityPlan::elders).sum();
        if (unassigned > 0) {
            list.add(adviceItem("medium", unassigned + " 位老人未标注所属社区",
                    "这批老人既没有走访责任人，也不会被算进任何社区的人力需求，等于在测算里隐身。"
                            + "先在老人档案里补齐社区归属，再重新测算，否则各社区的缺口都会被低估。"));
        }
        if (rows.stream().noneMatch(row -> !row.unassigned() && Math.abs(row.gap()) >= 1)) {
            list.add(adviceItem("low", "各社区编制与工作量基本匹配", "没有缺口或富余超过 1 人的社区，按现有排班运行即可。"));
        }
        return list;
    }

    private static Map<String, Object> adviceItem(String level, String title, String detail) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("level", level);
        item.put("title", title);
        item.put("detail", detail);
        return item;
    }

    /** 口径参数一并返回，界面直接展示，避免前端另写一份说明。 */
    private static Map<String, Object> params() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("minutesPerVisit", MINUTES_PER_VISIT);
        params.put("minutesPerOrder", MINUTES_PER_ORDER);
        params.put("minutesPerStaffMonth", MINUTES_PER_STAFF_MONTH);
        params.put("maxEldersPerStaff", MAX_ELDERS_PER_STAFF);
        params.put("visitsCritical", VISITS_CRITICAL);
        params.put("visitsHigh", VISITS_HIGH);
        params.put("visitsMedium", VISITS_MEDIUM);
        params.put("visitsLow", VISITS_LOW);
        params.put("smallSample", SMALL_SAMPLE);
        return params;
    }

    private static Map<String, Object> toMap(CommunityPlan row) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("community", row.community());
        item.put("elders", row.elders());
        item.put("critical", row.critical());
        item.put("high", row.high());
        item.put("medium", row.medium());
        item.put("low", row.low());
        item.put("staff", row.staff());
        item.put("orders", row.orders());
        item.put("openOrders", row.openOrders());
        item.put("overdueOrders", row.overdueOrders());
        item.put("visitsPerMonth", row.visitsPerMonth());
        item.put("visitMinutes", row.visitMinutes());
        item.put("orderMinutes", row.orderMinutes());
        item.put("needMinutes", row.needMinutes());
        item.put("needHours", roundOne(row.needMinutes() / 60.0));
        item.put("requiredStaff", row.requiredStaff());
        item.put("gap", row.gap());
        item.put("loadRate", row.loadRate());
        item.put("loadRateAfterOne", row.loadRateAfterOne());
        item.put("loadRateAfterFill", row.loadRateAfterFill());
        item.put("bottleneck", row.bottleneck());
        item.put("verdict", row.verdict());
        item.put("tone", row.tone());
        item.put("reason", row.reason());
        item.put("advice", row.advice());
        item.put("eldersPerStaff", row.staff() == 0 ? null : roundOne(row.elders() * 1.0 / row.staff()));
        item.put("donatable", row.donatable());
        item.put("unassigned", row.unassigned());
        item.put("smallSample", row.elders() < SMALL_SAMPLE);
        return item;
    }

    private static int ceilDiv(int value, int divisor) {
        if (divisor <= 0) {
            return 0;
        }
        return (value + divisor - 1) / divisor;
    }

    private static double roundOne(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
