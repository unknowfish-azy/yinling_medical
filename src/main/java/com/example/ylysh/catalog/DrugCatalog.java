package com.example.ylysh.catalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 老年常用药主数据（演示版，约 60 种）。
 * <p>
 * 之前系统里"药品"只是一个字符串：相互作用靠 {@code contains} 猜、重复用药跨品牌查不出、
 * 漏服阈值对所有药一视同仁。这里把药名归一到「成分」，并给出三个下游要用的属性：
 * <ul>
 *   <li>{@code aliases}：通用名 + 常见商品名，解决"拜阿司匹灵 = 阿司匹林"的归一问题；</li>
 *   <li>{@code criticality}：L1 关键（漏服/错服后果重，阈值收紧）、L2 常规、L3 低风险；</li>
 *   <li>{@code mealRelation}：餐前/餐后/空腹/随餐，用于提醒话术与计划的适宜性提示。</li>
 * </ul>
 * <b>边界</b>：关键性分级是本项目为"分级提醒"设定的工程约定，不是临床分级标准；
 * 药品目录为演示用精简版，生产环境应替换为医院药师审核的完整药品字典。
 */
public final class DrugCatalog {

    /** L1 关键 / L2 常规 / L3 低风险 */
    public static final String L1 = "L1";
    public static final String L2 = "L2";
    public static final String L3 = "L3";

    /**
     * 一条药品主数据。
     *
     * @param ingredient   成分/通用名，作为归一后的唯一标识
     * @param aliases      通用名、商品名、常见写法（含 ingredient 本身）
     * @param criticality  L1/L2/L3
     * @param mealRelation 餐前/餐后/空腹/随餐/不限
     * @param category     药理类别，用于话术与统计
     */
    public record Drug(String ingredient, List<String> aliases, String criticality,
                       String mealRelation, String category) {
    }

    private static final List<Drug> DRUGS = List.of(
            // ---------------- 抗凝 / 抗血小板：漏服与出血风险最高 ----------------
            drug("华法林", L1, "不限（固定时间）", "抗凝", "华法令", "华法林钠"),
            drug("阿司匹林", L1, "餐后", "抗血小板", "拜阿司匹灵", "乙酰水杨酸", "阿司匹林肠溶片"),
            drug("氯吡格雷", L1, "不限", "抗血小板", "波立维", "泰嘉"),
            drug("利伐沙班", L1, "随餐", "抗凝", "拜瑞妥"),
            drug("达比加群酯", L1, "不限", "抗凝", "泰毕全"),
            drug("替格瑞洛", L1, "不限", "抗血小板", "倍林达"),

            // ---------------- 降糖：漏服与低血糖直接相关 ----------------
            drug("二甲双胍", L1, "餐中或餐后", "降糖", "格华止", "盐酸二甲双胍"),
            drug("格列美脲", L1, "餐前", "降糖", "亚莫利", "万苏平"),
            drug("格列齐特", L1, "餐前", "降糖", "达美康"),
            drug("格列本脲", L1, "餐前", "降糖", "优降糖"),
            drug("阿卡波糖", L1, "随第一口饭嚼服", "降糖", "拜唐苹", "卡博平"),
            drug("西格列汀", L2, "不限", "降糖", "捷诺维"),
            drug("胰岛素", L1, "餐前", "降糖", "甘精胰岛素", "门冬胰岛素", "诺和灵", "优泌乐", "来得时"),

            // ---------------- 心血管 ----------------
            drug("美托洛尔", L1, "餐后", "降压/抗心律失常", "倍他乐克", "琥珀酸美托洛尔", "酒石酸美托洛尔"),
            drug("比索洛尔", L1, "不限", "降压/抗心律失常", "康忻", "博苏"),
            drug("地高辛", L1, "不限", "强心", "地高辛片"),
            drug("胺碘酮", L1, "餐后", "抗心律失常", "可达龙"),
            drug("硝苯地平", L2, "不限", "降压", "拜新同", "伲福达", "硝苯地平控释片"),
            drug("氨氯地平", L2, "不限", "降压", "络活喜", "苯磺酸氨氯地平"),
            drug("非洛地平", L2, "不限", "降压", "波依定"),
            drug("尼莫地平", L2, "餐前", "改善脑循环", "尼膜同"),
            drug("缬沙坦", L2, "不限", "降压", "代文"),
            drug("氯沙坦", L2, "不限", "降压", "科素亚"),
            drug("厄贝沙坦", L2, "不限", "降压", "安博维"),
            drug("卡托普利", L2, "餐前 1 小时", "降压", "开博通"),
            drug("依那普利", L2, "不限", "降压", "依苏"),
            drug("培哚普利", L2, "餐前", "降压", "雅施达"),
            drug("氢氯噻嗪", L2, "晨服", "利尿降压", "双氢克尿噻"),
            drug("呋塞米", L2, "晨服", "利尿", "速尿"),
            drug("螺内酯", L2, "餐后", "保钾利尿", "安体舒通"),
            drug("托拉塞米", L2, "晨服", "利尿", "特苏尼"),
            drug("单硝酸异山梨酯", L2, "不限", "抗心绞痛", "欣康", "依姆多"),
            drug("硝酸甘油", L1, "舌下含服（按需）", "急救用药", "硝酸甘油片"),
            drug("曲美他嗪", L3, "餐后", "抗心绞痛", "万爽力"),

            // ---------------- 调脂 / 抗骨质疏松 ----------------
            drug("阿托伐他汀", L2, "不限（多为晚间）", "调脂", "立普妥"),
            drug("辛伐他汀", L2, "晚间", "调脂", "舒降之"),
            drug("瑞舒伐他汀", L2, "不限", "调脂", "可定"),
            drug("阿仑膦酸钠", L2, "晨起空腹，直立 30 分钟", "抗骨质疏松", "福善美", "固邦"),
            drug("碳酸钙", L3, "餐后", "补钙", "钙尔奇", "钙片", "葡萄糖酸钙"),
            drug("骨化三醇", L3, "不限", "活性维生素 D", "罗钙全"),
            drug("维生素D", L3, "餐后", "维生素", "维生素 D3", "胆钙化醇"),

            // ---------------- 消化 / 营养 ----------------
            drug("奥美拉唑", L3, "餐前", "抑酸", "洛赛克"),
            drug("泮托拉唑", L3, "餐前", "抑酸", "潘妥洛克"),
            drug("雷贝拉唑", L3, "餐前", "抑酸", "波利特"),
            drug("铝碳酸镁", L3, "餐后嚼服", "抗酸", "达喜"),
            drug("乳果糖", L3, "不限", "通便", "杜密克"),
            drug("蒙脱石散", L3, "餐前", "止泻", "思密达"),
            drug("硫酸亚铁", L3, "餐后", "补铁", "琥珀酸亚铁", "速力菲"),
            drug("甲钴胺", L3, "不限", "营养神经", "弥可保"),

            // ---------------- 抗感染：疗程性用药，漏服影响疗效 ----------------
            drug("阿莫西林", L2, "不限", "抗菌药", "阿莫仙"),
            drug("头孢呋辛", L2, "餐后", "抗菌药", "西力欣"),
            drug("头孢克肟", L2, "餐后", "抗菌药", "世福素"),
            drug("左氧氟沙星", L2, "不限", "抗菌药", "可乐必妥", "利复星"),
            drug("阿奇霉素", L2, "空腹或餐前 1 小时", "抗菌药", "希舒美"),
            drug("甲硝唑", L2, "餐后", "抗菌药", "灭滴灵"),

            // ---------------- 镇痛 / 神经 / 精神 ----------------
            drug("对乙酰氨基酚", L3, "不限", "解热镇痛", "泰诺林", "必理通"),
            drug("布洛芬", L3, "餐后", "解热镇痛", "芬必得"),
            drug("双氯芬酸", L2, "餐后", "解热镇痛", "扶他林"),
            drug("塞来昔布", L2, "不限", "解热镇痛", "西乐葆"),
            drug("多奈哌齐", L2, "睡前", "认知改善", "安理申"),
            drug("美金刚", L2, "不限", "认知改善", "易倍申"),
            drug("艾司唑仑", L2, "睡前", "镇静催眠", "舒乐安定"),
            drug("唑吡坦", L2, "睡前", "镇静催眠", "思诺思"),
            drug("左乙拉西坦", L1, "不限", "抗癫痫", "开浦兰"),
            drug("丙戊酸钠", L1, "餐后", "抗癫痫", "德巴金"),
            drug("卡马西平", L1, "餐后", "抗癫痫", "得理多"),
            drug("左甲状腺素", L2, "晨起空腹", "甲状腺激素", "优甲乐", "雷替斯"),
            drug("坦索罗辛", L3, "餐后", "前列腺用药", "哈乐"),
            drug("非那雄胺", L3, "不限", "前列腺用药", "保列治"),

            // ---------------- 呼吸 ----------------
            drug("沙丁胺醇", L2, "按需吸入", "支气管扩张", "万托林"),
            drug("布地奈德福莫特罗", L2, "按需或固定", "哮喘/慢阻肺", "信必可"),
            drug("氨溴索", L3, "餐后", "祛痰", "沐舒坦")
    );

    private DrugCatalog() {
    }

    private static Drug drug(String ingredient, String criticality, String mealRelation,
                             String category, String... aliases) {
        List<String> names = new ArrayList<>();
        names.add(ingredient);
        for (String alias : aliases) {
            if (alias != null && !alias.isBlank()) {
                names.add(alias);
            }
        }
        return new Drug(ingredient, List.copyOf(names), criticality, mealRelation, category);
    }

    /** 全部药品，供前端与文档导出 */
    public static List<Drug> all() {
        return DRUGS;
    }

    /**
     * 把任意药名（通用名/商品名/带剂型的写法）归一到成分。命中多个时取最长匹配，避免"钙片"误配"碳酸钙片"这类短串覆盖。
     */
    public static Optional<Drug> resolve(String text) {
        String normalized = normalize(text);
        if (normalized.length() < 2) {
            return Optional.empty();
        }
        Drug best = null;
        int bestLength = 0;
        for (Drug drug : DRUGS) {
            for (String alias : drug.aliases()) {
                String candidate = normalize(alias);
                if (candidate.length() < 2) {
                    continue;
                }
                if (normalized.contains(candidate) || candidate.contains(normalized)) {
                    if (candidate.length() > bestLength) {
                        best = drug;
                        bestLength = candidate.length();
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /** 成分名；无法归一返回去剂型后的原文本 */
    public static String ingredientOf(String text) {
        return resolve(text).map(Drug::ingredient).orElse(normalize(text));
    }

    /** 关键性分级；无法识别按 L2 处理 */
    public static String criticalityOf(String text) {
        return resolve(text).map(Drug::criticality).orElse(L2);
    }

    /** 餐前餐后提示；无法识别返回空串 */
    public static String mealRelationOf(String text) {
        return resolve(text).map(Drug::mealRelation).orElse("");
    }

    /** 药理类别；无法识别返回空串 */
    public static String categoryOf(String text) {
        return resolve(text).map(Drug::category).orElse("");
    }

    /** 两个药名是否同一成分（跨品牌重复用药判定） */
    public static boolean sameIngredient(String left, String right) {
        Optional<Drug> a = resolve(left);
        Optional<Drug> b = resolve(right);
        if (a.isPresent() && b.isPresent()) {
            return a.get().ingredient().equals(b.get().ingredient());
        }
        return normalize(left).equals(normalize(right));
    }

    /**
     * 归一化：去空格与标点、去常见剂型后缀、全角转半角外的基本清洗。
     */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = text.replaceAll("[\\s\\p{Punct}，。；：、（）()【】《》·]", "")
                .toUpperCase(Locale.ROOT);
        return cleaned.replaceAll("(肠溶片|缓释片|控释片|分散片|咀嚼片|泡腾片|含片|软胶囊|胶囊|颗粒|"
                + "口服液|糖浆|喷雾剂|气雾剂|滴眼液|注射液|粉针剂|粉针|栓剂|贴剂|贴膏|洗剂|酊剂|"
                + "混悬液|干混悬剂|滴剂|合剂|溶液|片|丸|散|锭)+$", "");
    }

    /** 按类别分组，供药品知识页展示 */
    public static List<String> categories() {
        return DRUGS.stream().map(Drug::category).distinct().sorted(Comparator.naturalOrder()).toList();
    }
}
