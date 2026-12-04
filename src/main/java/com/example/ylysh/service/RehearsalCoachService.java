package com.example.ylysh.service;

import com.example.ylysh.agent.RehearsalScorer;
import com.example.ylysh.common.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 数字人陪练：让大模型扮演场景里的老人，和家属进行多轮口语对话。
 * <p>
 * 智能感来自四件事：
 * <ol>
 *   <li>每个场景都有隐藏顾虑、抵触方式和松口条件，数字人不是泛泛地「嗯嗯」，而是有立场地回应；</li>
 *   <li>态度不是由单句话决定，而是从整段历史重新推算「抵触程度」，好话术累积才松动，一句失言也不会立刻翻脸；</li>
 *   <li>会根据阶段主动试探——动摇后追问时间、钱、谁来做，而不是被说服就立刻答应；</li>
 *   <li>记住家属已经答应过的事，在后续轮次拿出来确认，而不是每轮从零开始。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RehearsalCoachService {

    private static final int MAX_HISTORY = 18;
    private static final int MAX_CONTENT = 300;
    private static final int MAX_REPLY = 140;
    private static final int HARD_MAX_REPLY = 160;
    /** 初始信任度：一上来还端着，但一句到位的话就能让她动摇 */
    private static final int INITIAL_TRUST = 18;
    /** 一句话对信任度的影响系数：满分约 +25，零分约 -30，中等分数几乎不变 */
    private static final float TRUST_FACTOR = 0.55f;
    /** 评分基准线：55 分左右算「一般」，高于它才积累信任 */
    private static final int NEUTRAL_SCORE = 55;

    private final LlmClientService llmClientService;

    /**
     * 场景人格：隐藏顾虑、抵触表现、什么能让她松口。
     * <p>
     * 三个字段一律用第三人称写她与「对方」，不要写「你先…」「你来…」——
     * 提示词里的「你」指王秀兰本人，混进家属口吻会让模型把照护者的台词安到老人嘴里
     * （表现就是老人反过来问家属「您现在感觉怎么样」）。
     */
    private record Persona(String concern, String resistance, String soften) {
    }

    /** 多轮状态：抵触程度 0~100、所处阶段、家属已经答应过的事 */
    private record DialogueState(int resistance, String stage, List<String> commitments) {
    }

    private static final Map<String, Persona> PERSONAS = Map.ofEntries(
            Map.entry("medication", new Persona(
                    "怕吃错药、怕副作用，也怕承认自己记不住，给儿女添麻烦",
                    "嘴上说「等会儿再说」，其实盼着对方别急着走，坐下来陪你说说话",
                    "对方先把今晚这份药分好，说清吃错了怎么办，并答应今晚陪着你吃")),
            Map.entry("already-took", new Persona(
                    "怕被当成老糊涂，也怕真的重复吃",
                    "一被质疑就提高嗓门，反复强调自己吃过了",
                    "对方先说他怕记混，再提出一起看看药盒")),
            Map.entry("refuse-medicine", new Persona(
                    "药太多、吃久了没盼头，觉得自己像个药罐子",
                    "叹气、嫌烦，不愿正面回答",
                    "对方先承认药多确实烦，再把一次缩成一小格")),
            Map.entry("blood-pressure", new Persona(
                    "怕测出来高又要去医院，也嫌机器夹得疼",
                    "摆手说烦，觉得儿女小题大做",
                    "对方说只量一次、坐着就行、袖带由对方来绑")),
            Map.entry("refuse-checkup", new Persona(
                    "怕排队折腾、怕给子女添麻烦、怕查出问题",
                    "一口回绝，强调医院净折腾人",
                    "对方把挂号、接送安排好，并说清做完就回家")),
            Map.entry("hide-discomfort", new Persona(
                    "怕花钱、怕查出问题，也怕被说矫情",
                    "硬说没事，反过来嫌对方大惊小怪",
                    "对方先说出他自己观察到的细节，再提出量体温这种低门槛确认")),
            Map.entry("refuse-helper", new Persona(
                    "怕被嫌没用，也怕外人进家门不自在",
                    "强调自己还能干，反问是不是嫌你麻烦",
                    "对方先肯定你能自理，把请人说成帮子女几天")),
            Map.entry("night-fall", new Persona(
                    "怕被说老、怕麻烦别人，也觉得儿女瞎操心",
                    "强调自己走了几十年，闭着眼都摸得到",
                    "对方不否定你的经验，提出小夜灯这种不改习惯的小改动")),
            Map.entry("lonely", new Persona(
                    "怕打扰子女、嘴上说挺好，其实希望有人回来看看",
                    "轻描淡写，说儿女忙他们的",
                    "对方听出「怕耽误」这层意思，并约定具体哪天回来")),
            Map.entry("hearing-aid", new Persona(
                    "怕吵、怕戴上显老、怕别人盯着看",
                    "把助听器收进抽屉，说自己听得见",
                    "对方承认戴着吵，从看十分钟电视试起，并让你自己决定摘不摘")),
            Map.entry("health-products", new Persona(
                    "怕病好不了，也怕被子女说被骗、丢面子",
                    "搬出讲座老师，强调吃了身上有劲",
                    "对方先理解你是想把身体养好，再提出一起查批准文号")),
            Map.entry("family-conflict", new Persona(
                    "觉得被媳妇嫌弃，怕去了子女家看脸色",
                    "直接拒绝去子女家，语气发紧",
                    "对方先接住委屈、不替谁辩解，再给出他自己回来或带孩子来看你的替代方案")),
            Map.entry("low-salt", new Persona(
                    "觉得自己做了一辈子饭，被年轻人挑毛病",
                    "强调自己做得清淡，说年轻人不懂",
                    "对方先夸你做的饭好吃，再给葱姜提味这种可操作替换")),
            Map.entry("refuse-bath", new Persona(
                    "怕麻烦子女、怕在浴室摔跤，也觉得被人帮着洗很没面子",
                    "强调自己刚擦过、洗多了皮肤干，把话题岔开",
                    "对方承认你爱干净，再把洗澡拆成洗头、擦背这种十分钟的小事")),
            Map.entry("sugar-diet", new Persona(
                    "忌口太久觉得活着没滋味，也怕被当成不懂事的老小孩",
                    "说就吃这一口，反问能怎么着",
                    "对方先承认嘴馋难受，再给无糖酸奶这类能解馋的替代")),
            Map.entry("wander", new Persona(
                    "怕被管住、怕承认自己记不住路，也怕给儿女添麻烦",
                    "强调就在门口转转、丢不了",
                    "对方不拦你出门，只加一个定位牌这种不改变习惯的保障")),
            Map.entry("night-emergency", new Persona(
                    "怕半夜折腾子女、怕进医院就出不来，也怕花钱",
                    "摆手说忍忍就天亮，反过来嫌对方大惊小怪",
                    "对方先做量血压这种低门槛确认，再把去医院、叫车说清楚")),
            Map.entry("scam-call", new Persona(
                    "想给家里留点钱、怕被说老糊涂丢面子",
                    "强调人家说得有鼻子有眼，嫌对方拦着你",
                    "对方先理解你是为家里好，再提出打回去、查号码一起核实")),
            Map.entry("move-in", new Persona(
                    "舍不得住了一辈子的老房子，也怕去子女家看脸色、没处说话",
                    "一口回绝，说人生地不熟",
                    "对方不否定你对家的感情，把搬家变成先住半个月、住不惯就回来的尝试")),
            Map.entry("bedtime-phone", new Persona(
                    "夜里睡不着心里空，手机是唯一的伴，也怕被没收",
                    "说看看手机怎么了，又不耽误儿女",
                    "对方承认睡不着难受，用泡脚、调暗灯替代硬性没收"))
    );

    /**
     * 场景专属的试探点：topic 是老人心里还没被交代清楚的事，keywords 用来判断
     * 家属是否已经回答过、老人是否已经问过，question 是她会怎么说出口。
     * 追问按「没答过也没问过」的顺序取，问过的不再重复。
     */
    private record Probe(String topic, List<String> keywords, String question) {
    }

    private static Probe probe(String topic, List<String> keywords, String question) {
        return new Probe(topic, keywords, question);
    }

    private static final Map<String, List<Probe>> PROBES = Map.ofEntries(
            Map.entry("medication", List.of(
                    probe("今晚家里有没有人", List.of("今晚", "晚上", "在家"), "那你今晚在家吗？"),
                    probe("吃了会不会犯困", List.of("犯困", "副作用", "困"), "这药吃了会不会犯困？"))),
            Map.entry("already-took", List.of(
                    probe("到底吃没吃", List.of("吃没", "吃过了", "吃过了没"), "那你说我到底吃没吃？"),
                    probe("药盒放在哪", List.of("药盒", "放哪", "抽屉"), "药盒你放哪儿了？"))),
            Map.entry("refuse-medicine", List.of(
                    probe("能不能少吃一顿", List.of("少吃", "一顿", "停"), "少吃一顿行不行？"),
                    probe("药到底管什么用", List.of("管什么", "有什么用", "治什么"), "这药到底管什么用？"))),
            Map.entry("blood-pressure", List.of(
                    probe("高了是不是又要去医院", List.of("医院", "高了", "住院"), "量出来高了你又要我去医院吧？"),
                    probe("机器准不准", List.of("准", "机器", "水银"), "这机器准不准？"))),
            Map.entry("refuse-checkup", List.of(
                    probe("挂哪个科空腹不", List.of("哪个科", "空腹", "挂号"), "挂号挂哪个科？要空腹不？"),
                    probe("做完检查谁接", List.of("接我", "谁接", "回来"), "做完检查谁接我回来？"))),
            Map.entry("hide-discomfort", List.of(
                    probe("量体温花不花钱", List.of("花钱", "要钱", "免费"), "量个体温要花钱不？"),
                    probe("有没有告诉哥哥", List.of("你哥", "告诉", "跟他说"), "你跟你哥说了没？"))),
            Map.entry("refuse-helper", List.of(
                    probe("阿姨的钱谁出", List.of("钱谁出", "工资", "我出"), "那阿姨的钱谁出？"),
                    probe("饭吃不惯怎么办", List.of("吃不惯", "口味", "做饭"), "她做的饭我吃不惯怎么办？"))),
            Map.entry("night-fall", List.of(
                    probe("电费", List.of("费电", "电费", "一直亮"), "那灯半夜一直亮着？费不费电？"),
                    probe("安装位置", List.of("装哪", "哪儿装", "绊", "床边"), "装哪儿？别绊着我。"))),
            Map.entry("lonely", List.of(
                    probe("几点能到", List.of("几点", "下班", "到"), "你周三几点能到？"),
                    probe("留不留宿", List.of("留宿", "住一宿", "住下"), "就吃顿饭？不留一宿？"))),
            Map.entry("hearing-aid", List.of(
                    probe("能不能听清电视", List.of("听清", "电视", "声音"), "戴十分钟就能听清电视？"),
                    probe("出门要不要戴", List.of("出门", "外面", "难看"), "出门也得戴？多难看。"))),
            Map.entry("health-products", List.of(
                    probe("查出来没用怎么办", List.of("查出来", "没用", "怎么说"), "你帮我查？查出来没用怎么说？"),
                    probe("钱能不能退", List.of("退钱", "能退", "退款"), "那钱能退不？"))),
            Map.entry("family-conflict", List.of(
                    probe("给脸色看怎么办", List.of("脸色", "受气", "怎么办"), "那她给我脸色看怎么办？"),
                    probe("去了住哪儿", List.of("住哪", "住哪间", "房间"), "我去了住哪儿？"))),
            Map.entry("low-salt", List.of(
                    probe("少半勺尝不尝得出来", List.of("半勺", "尝", "味道"), "少半勺真能尝出来？"),
                    probe("腌菜还能不能吃", List.of("腌菜", "咸菜", "还能吃"), "那腌菜还让不让我吃？"))),
            Map.entry("refuse-bath", List.of(
                    probe("浴室滑不滑", List.of("滑", "摔", "防滑"), "浴室那么滑，摔了怎么办？"),
                    probe("谁来搭把手", List.of("我帮", "你帮", "谁帮"), "那你帮我洗？你哪有空。"))),
            Map.entry("sugar-diet", List.of(
                    probe("无糖的不好喝", List.of("无糖", "不好喝", "酸奶"), "无糖酸奶好喝吗？别糊弄我。"),
                    probe("就今天这一口", List.of("今天", "一口", "就一次"), "就今天这一口，也不行？"))),
            Map.entry("wander", List.of(
                    probe("牌子麻不麻烦", List.of("定位", "牌子", "麻烦"), "这牌子挂钥匙上，不沉吧？"),
                    probe("走远了谁来找", List.of("谁找", "来找", "电话"), "真走远了，谁来找我？"))),
            Map.entry("night-emergency", List.of(
                    probe("去医院谁陪着", List.of("谁陪", "叫车", "陪着"), "去医院谁陪我？你明天不上班？"),
                    probe("量出来没事呢", List.of("没事", "正常", "不用去"), "量出来没事，是不是就不用去了？"))),
            Map.entry("scam-call", List.of(
                    probe("万一是真的呢", List.of("真的", "万一", "领奖"), "万一是真的呢？两千块换大奖。"),
                    probe("钱能不能追回来", List.of("追回", "退钱", "银行"), "钱转出去还能追回来吗？"))),
            Map.entry("move-in", List.of(
                    probe("住不惯真能回来", List.of("回来", "住不惯", "送我"), "住不惯你真送我回来？"),
                    probe("老房子怎么办", List.of("房子", "空着", "租"), "那我这房子怎么办？空着？"))),
            Map.entry("bedtime-phone", List.of(
                    probe("泡脚真管用吗", List.of("泡脚", "管用", "睡得着"), "泡个脚就能睡着？"),
                    probe("手机不在手边更睡不着", List.of("手机", "放桌上", "手边"), "手机不在手边，我更睡不着。"))));

    /** 兜底台词按「抵触 / 犹豫 / 松动」三档排列，没有大模型时也能随话术好坏变化 */
    private static final Map<String, List<String>> FALLBACKS = Map.ofEntries(
            Map.entry("medication", List.of(
                    "我不是不想吃，是怕吃错了……你们又都不在家。",
                    "知道了知道了，我一会儿就吃，你别老催我。",
                    "你要是这么说，我就吃。其实我是怕吃错了没人管。")),
            Map.entry("already-took", List.of(
                    "我吃过了，真的吃了，你怎么老不信我。",
                    "药盒我收起来了，记不清哪顿吃了哪顿没吃。",
                    "行，你陪我看看，我也怕自己记岔了。")),
            Map.entry("refuse-medicine", List.of(
                    "天天吃这么多，饭都不用吃了。",
                    "这药吃了这么多年，也没见好到哪去。",
                    "那你帮我分好，我就按你说的吃。")),
            Map.entry("blood-pressure", List.of(
                    "测什么测，我头不晕就不碍事。",
                    "那机器夹得胳膊疼，我不爱用。",
                    "那……就量一次，你轻点。")),
            Map.entry("refuse-checkup", List.of(
                    "去医院太折腾，我这把老骨头经不起排队。",
                    "查来查去还不是那些话，我不去。",
                    "你都安排好了，那我就去一趟。")),
            Map.entry("hide-discomfort", List.of(
                    "我真没事，你别老盯着我看。",
                    "小毛病，睡一觉就好了。",
                    "那你给我量量吧，别跟你哥他们说。")),
            Map.entry("refuse-helper", List.of(
                    "外人进家门我不自在，我自己能做。",
                    "我还没老到要人伺候。",
                    "那就先试几天，不合适我可要说的。")),
            Map.entry("night-fall", List.of(
                    "我走了几十年，闭着眼都摸得到，你别瞎操心。",
                    "开灯太亮，晃得我睡不着。",
                    "行，你装一个，别太亮。")),
            Map.entry("lonely", List.of(
                    "你们忙你们的，我一个人挺好。",
                    "电话里说两句就行了，不用特意回来。",
                    "那你周三真回来？别又加班。")),
            Map.entry("hearing-aid", List.of(
                    "那东西吵得慌，戴上头疼。",
                    "别人说话我听得见，不用戴。",
                    "那就先戴十分钟，吵我就摘。")),
            Map.entry("health-products", List.of(
                    "人家老师讲了，这个对我的病有好处。",
                    "你们不舍得给我花钱，我自己买还不行？",
                    "你帮我看看，要是没用我就不买了。")),
            Map.entry("family-conflict", List.of(
                    "我不去，去了也是看人脸色。",
                    "你媳妇嫌我脏，我心里清楚。",
                    "那你先回来一趟，别带她。")),
            Map.entry("low-salt", List.of(
                    "吃了一辈子咸菜，现在让我少盐，那还有什么味道。",
                    "少盐少油，你们回来吃一口试试。",
                    "行，今天少放半勺，你尝尝。")),
            Map.entry("refuse-bath", List.of(
                    "我前天刚擦过，不用洗，洗多了身上干。",
                    "浴室那么滑，我自己都怕，别说让你帮。",
                    "那你帮我洗个头就成，别洗全身，我自己来。")),
            Map.entry("sugar-diet", List.of(
                    "就吃这一口，能怎么着，我又不是天天吃。",
                    "这也不能吃那也不能吃，活着还有什么意思。",
                    "那你说的无糖酸奶，我尝一口，不好喝我可不吃。")),
            Map.entry("wander", List.of(
                    "我就在门口转转，丢不了，你们别管我。",
                    "戴上那牌子，街坊看见了像什么话。",
                    "那你把牌子挂钥匙上，别太显眼。")),
            Map.entry("night-emergency", List.of(
                    "忍忍就天亮了，大半夜的别折腾。",
                    "去了医院就是一通检查，我这把老骨头经不起。",
                    "那你先给我量量，真不行再说。")),
            Map.entry("scam-call", List.of(
                    "人家说得有鼻子有眼，转两千就能领奖，你别拦我。",
                    "你们就是不舍得我花这个钱。",
                    "那你陪我打回去问问，问清楚我再转。")),
            Map.entry("move-in", List.of(
                    "我住这儿一辈子了，不去，人生地不熟的。",
                    "去了你们家，我连个说话的人都没有。",
                    "那我就去住半个月，住不惯你可要送我回来。")),
            Map.entry("bedtime-phone", List.of(
                    "我睡不着，看看手机怎么了，又不耽误你们。",
                    "你们一个个都忙，我夜里不看看手机干啥。",
                    "那你把灯给我调暗点，我早点躺下试试。"))
    );

    private static final List<String> DEFAULT_FALLBACK = List.of(
            "你说的我都懂，可我这把年纪了，改起来哪有那么容易。",
            "先别急着说我，你坐下来陪我说会儿话。",
            "你要真这么想，就多回来两趟，比说啥都强。");

    /** 出戏词：命中就重写，避免数字人突然变成客服或念提示词 */
    private static final List<String> OUT_OF_CHARACTER = List.of(
            "人工智能", "ai ", "数字人", "模型", "演练", "剧本", "提示词", "系统提示",
            "作为助手", "语言模型", "我可以帮你", "很高兴为你");

    /** 书面语/客服腔：老人不会这么说话，命中就重写 */
    private static final List<String> STIFF_PHRASES = List.of(
            "首先", "其次", "综上所述", "总之", "建议", "需要注意的是",
            "希望能帮到", "希望对你", "祝你", "感谢你的理解");

    /**
     * 角色反串：王秀兰是被照顾的老人，对话对象只有她的孩子。
     * 一旦她开口关心对方身体、叮嘱对方、或者对晚辈用敬称，就是照护者的台词串了角色
     * （线上真实出现过「那您现在感觉怎么样？有没有哪里不舒服？」），命中即重写。
     */
    private static final List<String> CAREGIVER_PHRASES = List.of(
            "多喝水", "注意休息", "按时吃药", "记得吃药", "照顾好自己", "别熬夜", "保重身体",
            "别太累", "早点休息");

    /** 敬称：她跟自己的孩子说话不会用「您」 */
    private static final String HONORIFIC = "您";

    /** 反过来打听对方身体：你/您 + 六字以内 + 身体类词（中间夹着「我」是她讲自己，不算） */
    private static final java.util.regex.Pattern ASKS_ABOUT_OTHER =
            java.util.regex.Pattern.compile("[你您][^。！？我]{0,6}(不舒服|身体|好点|难受|累不累|睡得好|感觉怎么样|好些了)");

    /** 纯应付的整句回复：没有信息也没有情绪，重写成带态度的话 */
    private static final Set<String> PASSIVE_REPLIES = Set.of(
            "好的", "好吧", "嗯", "嗯嗯", "行", "知道了", "我知道了", "知道了知道了");

    /** 这些口头语连续两轮重复会很明显，第二次直接重写 */
    private static final List<String> REPEATED_OPENERS = List.of("哎呀", "唉呀", "唉");

    /** 答应句式：处在「抵触」阶段时不该出现，命中就重写 */
    private static final List<String> CONCESSION_WORDS = List.of(
            "也行", "可以", "那就试", "那就装", "那就买", "我听你的", "听你的",
            "麻烦你了", "好吧", "行吧", "依你", "你安排");

    /** 承诺线索：出现这些词的短句，视为家属答应过的事，会被数字人记住并追问 */
    private static final List<String> PROMISE_WORDS = List.of(
            "我陪", "我帮", "我来", "我接", "我送", "我买", "我装", "我挂", "我回", "我带",
            "会陪", "会帮", "会回", "会提前", "提前", "安排", "挂号", "接送", "分好", "每天", "每顿",
            "回来", "陪您", "陪你", "下班");

    public Map<String, Object> chat(String sceneId, String message,
                                    List<Map<String, Object>> history) {
        RehearsalScorer.Scene scene = RehearsalScorer.scene(sceneId);
        if (scene == null) {
            throw new IllegalArgumentException("场景不存在，请重新选择");
        }
        String text = message == null ? "" : message.trim();
        if (!StringUtils.hasText(text)) {
            throw new IllegalArgumentException("请先说一句话");
        }
        if (text.length() > MAX_CONTENT) {
            throw new IllegalArgumentException("一次说一句就够，请控制在 " + MAX_CONTENT + " 字以内");
        }

        // 先评分，再让数字人根据这句话的质量决定态度，回复才不会千篇一律
        Map<String, Object> graded = RehearsalScorer.grade(sceneId, text);
        boolean gradeValid = Boolean.TRUE.equals(graded.get("valid"));
        int score = gradeValid ? ((Number) graded.get("score")).intValue() : 55;
        List<String> failed = gradeValid ? failedLabels(graded) : List.of("这句话太短或说不清楚");
        List<String> previousReplies = lastAssistantReplies(history);
        List<String> userTurns = userTurns(history);
        // 态度由整段历史累积而来：好话术要连着说几轮才真正松动
        DialogueState state = stateOf(scene, userTurns, score, gradeValid);
        // 还没答过、也还没问过的顾虑，才会被拿来追问；本轮这句话也算回答
        List<String> answeredTurns = new ArrayList<>(userTurns);
        answeredTurns.add(text);
        List<Probe> pending = pendingProbes(scene, answeredTurns, previousReplies);

        String reply = generate(scene, text, history, state, pending, score, failed, previousReplies, false);
        if (!usable(reply, previousReplies, text, state.stage())) {
            reply = generate(scene, text, history, state, pending, score, failed, previousReplies, true);
        }
        boolean fallback = false;
        if (!usable(reply, previousReplies, text, state.stage())) {
            reply = fallbackReply(scene, state, previousReplies);
            fallback = true;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reply", cleanReply(reply));
        result.put("fallback", fallback);
        result.put("resistance", state.resistance());
        result.put("stage", state.stage());
        result.put("commitments", state.commitments());
        result.put("probes", pending.stream().map(Probe::topic).toList());
        if (gradeValid) {
            Map<String, Object> coach = new LinkedHashMap<>();
            coach.put("score", graded.get("score"));
            coach.put("level", graded.get("level"));
            coach.put("checks", graded.get("checks"));
            coach.put("bannedHits", graded.get("bannedHits"));
            result.put("coach", coach);
        }
        return result;
    }

    private String generate(RehearsalScorer.Scene scene, String text,
                            List<Map<String, Object>> history, DialogueState state,
                            List<Probe> pending, int score, List<String> failed,
                            List<String> previousReplies, boolean retry) {
        try {
            if (!llmClientService.isAvailable()) {
                return null;
            }
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system",
                    "content", systemPrompt(scene, state, pending, score, failed, previousReplies)));
            if (history != null) {
                int start = Math.max(0, history.size() - MAX_HISTORY);
                for (Map<String, Object> row : history.subList(start, history.size())) {
                    if (row == null) {
                        continue;
                    }
                    String role = "assistant".equals(String.valueOf(row.get("role"))) ? "assistant" : "user";
                    String content = row.get("content") == null ? "" : String.valueOf(row.get("content")).trim();
                    if (!StringUtils.hasText(content)) {
                        continue;
                    }
                    messages.add(Map.of("role", role,
                            "content", content.length() > MAX_CONTENT
                                    ? content.substring(0, MAX_CONTENT) : content));
                }
            }
            messages.add(Map.of("role", "user", "content", text));
            if (retry) {
                messages.add(Map.of("role", "system", "content",
                        "你上一次的回答出戏、复述了对方的话、开头和上一轮一样、像书面语，"
                                + "或者把角色弄反了——本该被照顾的人，却用照护者的口气去关心、叮嘱对方。"
                                + "请重新以王秀兰的口吻说一句属于她自己的话，不要解释、不要提演练，只输出台词。"));
            }
            return llmClientService.streamChat(messages, retry ? 0.55 : 0.75, piece -> {
                // 陪练不需要流式展示，收集完整台词后一次性下发
            });
        } catch (Exception e) {
            log.warn("数字人陪练调用大模型失败：{}", e.getMessage());
            return null;
        }
    }

    private String systemPrompt(RehearsalScorer.Scene scene, DialogueState state,
                                List<Probe> pending, int score, List<String> failed,
                                List<String> previousReplies) {
        Persona persona = PERSONAS.getOrDefault(scene.id(),
                new Persona("怕给子女添麻烦，也怕被当成什么都不懂的老人",
                        "嘴上敷衍，不太愿意配合", "对方先接住情绪、再给一个具体可执行的小提议"));
        String lastReplies = previousReplies.isEmpty() ? "（还没有）" : String.join(" / ", previousReplies);
        String promises = state.commitments().isEmpty()
                ? "（还没有）" : String.join("、", state.commitments());
        // 抵触阶段不该主动打听细节；已经答过或问过的，也不再重复
        String probeHint = "";
        if (!"抵触".equals(state.stage())) {
            if (pending.isEmpty()) {
                probeHint = "\n该问的细节你都问过了，可以围绕对方答应过的事再确认一次，或提出一个具体条件。";
            } else {
                List<String> lines = pending.stream().limit(2)
                        .map(probe -> probe.topic() + "（比如：" + probe.question() + "）")
                        .toList();
                probeHint = "\n对方还没交代清楚这些事，可以挑一件追问：\n- " + String.join("\n- ", lines);
            }
        }

        // 提示词里只有一个「你」，永远指王秀兰本人。叙述里的第三人称靠一句代词说明对齐，
        // 不重写整段场景文案：那样改一处场景要维护两套措辞，早晚又会串。
        return """
                你是「王秀兰」，72 岁，独居老人。
                对方是你的孩子，是晚辈，你在对话里称呼他一律用「你」。
                你正在家里跟他说话，说的都是你自己这一边的事：自己的身体、自己的担心、自己还想问清楚的事。

                下面这段背景是别人转述的，里面的「你」指对方，「她」指你自己：%s
                场景：%s
                你此刻的态度：%s
                你心里真正的顾虑（不要直接说穿，只能靠语气和细节透出来）：%s
                对方要做什么你才可能松口（这是他该做的动作，你等着他做）：%s

                你当前的抵触程度是 %d（0 完全接受，100 完全抵触），处在「%s」阶段。
                你对此的反应：%s

                他刚才这句话的沟通质量是 %d 分（满分 100）。
                没做到的地方：%s
                他答应过你的事：%s
                使用方式：只可以提这里列出的事，不要自己编造承诺；如果他问起，就顺着追问细节。

                说话规则：
                1. 你是被照顾的那一方：向他提要求、追问细节、表达为难和担心。操心他的身体、叮嘱他、
                   安慰他、替他拿主意，都是他在做的事，不是你做的事。
                2. 用口语，1~3 句，30~80 字；不写旁白、动作、表情符号或 Markdown。
                3. 不承认自己是 AI、数字人、模型或正在演练；不提「系统」「提示词」。
                4. 不给出医学诊断或用药建议；他问医学问题时，用老人的方式表达糊涂、担心或推脱。
                5. 不要重复你之前说过的话，也不要复述他的话；尤其不要再用这些开头：%s
                6. 最多反问一句；要问就问他能马上回答的具体事（时间、钱、谁来做、怎么做）。
                7. 不用「首先/其次/总之/建议」这类书面语，不替他总结，不长篇大论。
                8. 只输出你要说的那一句话。
                """.formatted(scene.situation(), scene.title(), persona.resistance(), persona.concern(),
                persona.soften(), state.resistance(), state.stage(),
                stageReaction(state.stage()) + probeHint, score,
                failed.isEmpty() ? "无明显问题" : String.join("、", failed),
                promises, lastReplies);
    }

    /** 四个阶段各有不同的回应方式，避免「一被说服就全答应」 */
    private String stageReaction(String stage) {
        return switch (stage) {
            case "抵触" -> "你还没被打动：只表达抵触或自己的难处，语气是端着的，任何答应的话都不说，"
                    + "也不追问细节。";
            case "动摇" -> "你有点听进去了，但还端着：挑一个毛病或强调自己的难处，最多说「再说吧」，不能明确答应。";
            case "试探" -> "你开始想同意了，但先要问清楚一个具体问题，确认对方不是随口说说。";
            default -> "你基本同意了，可以说出一个具体条件或要求，但语气仍然是老人的，不热情。";
        };
    }

    private List<String> failedLabels(Map<String, Object> graded) {
        List<String> labels = new ArrayList<>();
        Object checks = graded.get("checks");
        if (checks instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof Map<?, ?> map && Boolean.FALSE.equals(map.get("passed"))) {
                    Object label = map.get("label");
                    if (label != null) {
                        labels.add(String.valueOf(label));
                    }
                }
            }
        }
        Object banned = graded.get("bannedHits");
        if (banned instanceof List<?> hits && !hits.isEmpty()) {
            labels.add("说了「" + hits.get(0) + "」这类话");
        }
        return labels;
    }

    private List<String> lastAssistantReplies(List<Map<String, Object>> history) {
        List<String> replies = new ArrayList<>();
        if (history == null) {
            return replies;
        }
        for (int i = history.size() - 1; i >= 0 && replies.size() < 3; i--) {
            Map<String, Object> row = history.get(i);
            if (row == null || !"assistant".equals(String.valueOf(row.get("role")))) {
                continue;
            }
            String content = row.get("content") == null ? "" : String.valueOf(row.get("content")).trim();
            if (StringUtils.hasText(content)) {
                replies.add(content);
            }
        }
        return replies;
    }

    /** 依据历史里的每一句家属发言重新推算：好话术累积信任，坏话术往回退 */
    private DialogueState stateOf(RehearsalScorer.Scene scene, List<String> userTurns,
                                  int currentScore, boolean currentValid) {
        int trust = INITIAL_TRUST;
        for (String turn : userTurns) {
            Map<String, Object> graded = RehearsalScorer.grade(scene.id(), turn);
            if (!Boolean.TRUE.equals(graded.get("valid"))) {
                continue;
            }
            trust = moveTrust(trust, ((Number) graded.get("score")).intValue());
        }
        if (currentValid) {
            trust = moveTrust(trust, currentScore);
        }
        return new DialogueState(100 - trust, stageOf(trust), commitmentsOf(userTurns));
    }

    private int moveTrust(int trust, int score) {
        int next = trust + Math.round((score - NEUTRAL_SCORE) * TRUST_FACTOR);
        return Math.max(5, Math.min(88, next));
    }

    private String stageOf(int trust) {
        if (trust < 20) {
            return "抵触";
        }
        if (trust < 45) {
            return "动摇";
        }
        return trust < 70 ? "试探" : "松动";
    }

    /** 家属没交代过、老人也没问过的顾虑，按配置顺序作为追问优先级 */
    private List<Probe> pendingProbes(RehearsalScorer.Scene scene, List<String> userTurns,
                                      List<String> previousReplies) {
        List<Probe> probes = PROBES.getOrDefault(scene.id(), List.of());
        if (probes.isEmpty()) {
            return List.of();
        }
        String answered = String.join(" ", userTurns);
        String asked = String.join(" ", previousReplies);
        List<Probe> pending = new ArrayList<>();
        for (Probe probe : probes) {
            boolean covered = probe.keywords().stream().anyMatch(answered::contains);
            boolean askedBefore = probe.keywords().stream().anyMatch(asked::contains);
            if (!covered && !askedBefore) {
                pending.add(probe);
            }
        }
        return pending;
    }

    private List<String> userTurns(List<Map<String, Object>> history) {
        List<String> turns = new ArrayList<>();
        if (history == null) {
            return turns;
        }
        for (Map<String, Object> row : history) {
            if (row == null || "assistant".equals(String.valueOf(row.get("role")))) {
                continue;
            }
            String content = row.get("content") == null ? "" : String.valueOf(row.get("content")).trim();
            if (StringUtils.hasText(content)) {
                turns.add(content.length() > MAX_CONTENT ? content.substring(0, MAX_CONTENT) : content);
            }
        }
        return turns;
    }

    /** 从家属说过的话里挑出「答应过什么」，只取最近 4 条，避免提示词膨胀 */
    private List<String> commitmentsOf(List<String> userTurns) {
        Set<String> found = new LinkedHashSet<>();
        for (String turn : userTurns) {
            for (String clause : turn.split("[，。！？；,.!?;]")) {
                String text = clause.trim();
                if (text.length() < 4 || text.length() > 30) {
                    continue;
                }
                if (PROMISE_WORDS.stream().anyMatch(text::contains)) {
                    found.add(text);
                }
            }
        }
        List<String> all = new ArrayList<>(found);
        return all.size() <= 4 ? all : all.subList(all.size() - 4, all.size());
    }

    private boolean usable(String reply, List<String> previousReplies, String userText, String stage) {
        if (!StringUtils.hasText(reply)) {
            return false;
        }
        String normalized = normalize(reply);
        if (normalized.length() < 4 || reply.length() > HARD_MAX_REPLY) {
            return false;
        }
        for (String bad : OUT_OF_CHARACTER) {
            if (normalized.contains(normalize(bad))) {
                return false;
            }
        }
        for (String stiff : STIFF_PHRASES) {
            if (normalized.contains(normalize(stiff))) {
                return false;
            }
        }
        // 串了角色：老人不该反过来关心、叮嘱晚辈，也不会用敬称
        if (reply.contains(HONORIFIC)) {
            return false;
        }
        if (CAREGIVER_PHRASES.stream().anyMatch(normalized::contains)
                || ASKS_ABOUT_OTHER.matcher(normalized).find()) {
            return false;
        }
        // 整句只剩「知道了」这类应付，等于没有态度
        if (PASSIVE_REPLIES.contains(normalized)) {
            return false;
        }
        // 还没被打动就答应下来，会显得「一句话就被说服」，和抵触阶段对不上
        if ("抵触".equals(stage) && CONCESSION_WORDS.stream().anyMatch(normalized::contains)) {
            return false;
        }
        // 复述家属原话：听着像回声，不像在对话
        if (echoesUser(normalized, normalize(userText))) {
            return false;
        }
        for (String opener : REPEATED_OPENERS) {
            if (reply.trim().startsWith(opener) && previousReplies.stream()
                    .anyMatch(previous -> previous.trim().startsWith(opener))) {
                return false;
            }
        }
        for (String previous : previousReplies) {
            String old = normalize(previous);
            if (!old.isEmpty() && old.equals(normalized)) {
                return false;
            }
        }
        return true;
    }

    private boolean echoesUser(String reply, String asked) {
        if (asked.length() < 8) {
            return false;
        }
        if (reply.contains(asked)) {
            return true;
        }
        return bigramSimilarity(reply, asked) >= 0.7;
    }

    private double bigramSimilarity(String a, String b) {
        if (a.length() < 2 || b.length() < 2) {
            return 0;
        }
        Set<String> left = bigrams(a);
        Set<String> right = bigrams(b);
        int common = 0;
        for (String gram : left) {
            if (right.contains(gram)) {
                common++;
            }
        }
        return (double) common / Math.min(left.size(), right.size());
    }

    private Set<String> bigrams(String text) {
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i + 1 < text.length(); i++) {
            grams.add(text.substring(i, i + 2));
        }
        return grams;
    }

    private String normalize(String text) {
        return text == null ? "" : text.replaceAll("[\\s，。！？、,.!?；;：:]", "").toLowerCase(Locale.ROOT);
    }

    private String fallbackReply(RehearsalScorer.Scene scene, DialogueState state,
                                 List<String> previousReplies) {
        List<String> lines = FALLBACKS.getOrDefault(scene.id(), DEFAULT_FALLBACK);
        int index = switch (state.stage()) {
            case "抵触" -> 0;
            case "动摇" -> Math.min(1, lines.size() - 1);
            default -> lines.size() - 1;
        };
        for (int i = 0; i < lines.size(); i++) {
            String candidate = lines.get((index + i) % lines.size());
            if (previousReplies.stream().noneMatch(previous -> previous.trim().equals(candidate))) {
                return candidate;
            }
        }
        return lines.get(index);
    }

    /** 大模型偶尔会带角色前缀或引号，清掉后再展示/朗读 */
    private String cleanReply(String reply) {
        String text = reply == null ? "" : reply.trim();
        text = text.replaceFirst("^(王秀兰|老人|奶奶)[:：]\\s*", "");
        text = text.replaceAll("[*#>`\"]", "").trim();
        if (text.length() > MAX_REPLY) {
            text = text.substring(0, MAX_REPLY);
        }
        return text;
    }

    /** 仅家属端可使用数字人陪练 */
    public static void requireFamily() {
        if (!UserContext.ROLE_FAMILY.equals(UserContext.getRole())) {
            throw new IllegalArgumentException("仅家属端可以使用照护沟通演练");
        }
    }
}
