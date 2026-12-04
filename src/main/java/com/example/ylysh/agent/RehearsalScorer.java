package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 照护沟通演练的评分器（纯函数，不调大模型、不联网）。
 * <p>
 * 借鉴参考项目「模拟面试」的逐题作答 + AI 评估，但评分口径刻意留在本地：
 * <ul>
 *   <li>话术是给家属当面说的，错一句「您记得吗」比少一句问候更糟——规则能稳定拦住；</li>
 *   <li>大模型打分会随提示词版本漂移，同一句话今天 90 分明天 70 分，没法复盘；</li>
 *   <li>规则分不是「标准答案」，是「这条话术做得怎么样」，所以每条得分都给出依据。</li>
 * </ul>
 * <p>
 * 与 {@code AgentRole} 的「沟通话术」提示词同源：称呼、陈述句提议、先接住情绪、
 * 只给一个具体做法、不反问不说教不吓唬。三个通用检查 + 每个场景两个专属检查，
 * 每项 20 分；禁用句式另外扣分，扣分和命中的词都原样返回，便于回看。
 */
public final class RehearsalScorer {

    /** 场景专属检查项：命中任一正向词通过；命中任一负向词直接不通过 */
    public record CheckRule(String label, String advice, List<String> positive, List<String> negative) {
    }

    public record Scene(String id, String category, String title, String situation, String elderLine,
                        List<String> tips, String sample, String sampleWhy, List<CheckRule> rules) {
    }

    public record Check(String label, boolean passed, String advice) {
    }

    private static final Set<String> KIN_TERMS = Set.of(
            "妈", "爸", "奶奶", "爷爷", "姥姥", "姥爷", "阿姨", "叔叔", "婆婆", "公公");

    /** 提议句式：必须是成套的短语，不用「先」这类单字（「我先不吃了」也会命中） */
    private static final List<String> PROPOSAL_TERMS = List.of(
            "我们一起", "咱们", "咱俩", "一起", "我帮您", "我帮你", "陪您", "陪你",
            "要不要", "要不", "试试", "你看", "行不行", "好不好", "您来定");

    /** 禁用句式：反问、说教、吓唬。与 AgentRole 的正面约束一一对应 */
    private static final List<String> BANNED_PATTERNS = List.of(
            "记得吗", "是不是忘了", "怎么又不", "你怎么", "早就说过", "跟你说过",
            "必须", "一定要", "再不", "否则", "出大事", "后果自负", "不听话",
            "你怎么这么", "记错了", "你忘了", "明明", "撒谎", "骗人", "都怪");

    private static final int RULE_SCORE = 20;
    private static final int BANNED_PENALTY = 12;
    private static final int MAX_BANNED_PENALTY = 24;
    /** 一次只说一句话；太长的答案靠堆词过检查，评分就失去意义 */
    private static final int MAX_ANSWER_LENGTH = 200;

    private static final List<Scene> SCENES = List.of(
            new Scene("medication", "用药", "劝她按时吃药",
                    "又到了吃药时间，她把药盒推到一边说「这药我先不吃了」。",
                    "这药我先不吃了，等会儿再说。",
                    List.of("用家里平时的称呼", "把要求说成提议", "只提今天这一份"),
                    "妈，我把今天的药按早中晚分好了，您先吃这一份，吃完我们一起喝点温水。",
                    "称呼用「妈」；「我们一起」把要求变成提议；「今天这一份」把动作缩小到马上能做的一件事。",
                    List.of(
                            rule("只说今天这一份", "把范围缩到眼前一顿，比如「今天这一份」「按早中晚分好」",
                                    List.of("今天", "这一份", "分好", "早中晚"), List.of("以后都", "以后每天")),
                            rule("落到马上能做的动作", "说清楚下一步是吃、喝温水还是看药盒",
                                    List.of("吃", "喝", "分好", "这一份"), List.of()))
            ),
            new Scene("already-took", "用药", "她总说药吃过了",
                    "她说「我早上吃过了」，但你不确定她到底吃了没有。",
                    "我早上吃过了，不用再吃。",
                    List.of("不质疑、不说她记错", "借确认的名义看药盒", "把话题落到下一步"),
                    "妈，我怕我记混了，咱俩一起看看药盒今天这格空没空；要是吃了就踏实了。",
                    "把「你记错了」换成「我怕我记混了」；看药盒是确认而不是查岗；最后落在「踏实了」。",
                    List.of(
                            rule("不说她记错", "用「我怕我记混了」这类说法，不要质疑她的记忆",
                                    List.of("我怕我记混", "一起看看", "踏实", "确认一下"),
                                    List.of("记错了", "你忘了", "撒谎", "骗人", "明明")),
                            rule("借看药盒确认", "把确认变成一起看药盒，而不是逼她回答",
                                    List.of("药盒", "这格", "空没空", "看看"), List.of()))
            ),
            new Scene("refuse-medicine", "用药", "她嫌药多不想吃",
                    "桌上摆着五种药，她叹了口气说「天天吃这么多，饭都不用吃了」。",
                    "天天吃这么多，饭都不用吃了。",
                    List.of("先接住她嫌多的感受", "把药和吃饭分开说", "给出一个能马上执行的小步骤"),
                    "妈，药多是挺烦的，我懂。咱把饭先吃好，我帮您把药按早中晚分好，一次就一小格，不耽误吃饭。",
                    "先承认「药多确实烦」；把吃饭和吃药分开；「一次一小格」把负担缩小到眼前。",
                    List.of(
                            rule("接住嫌多的感受", "先承认药多确实让人烦，再谈怎么吃",
                                    List.of("药多", "烦", "我懂", "理解", "辛苦", "不容易"),
                                    List.of("哪有那么多", "别人都吃", "别矫情")),
                            rule("缩小到一次一格", "把「吃很多药」拆成一次一小格、一顿一次",
                                    List.of("一小格", "一次", "分好", "一顿", "今天"), List.of("以后每天都要")))
            ),
            new Scene("blood-pressure", "健康监测", "她不愿测血压",
                    "该测血压了，她摆摆手说「不测不测，看着就烦」。",
                    "不测不测，看着就烦。",
                    List.of("先接住她的情绪", "说清楚测血压是为了什么", "给一个小选择"),
                    "奶奶，咱们就量一次，就当看看今天血压稳不稳；您坐着就行，袖带我帮您绑。",
                    "「就量一次」接住了她嫌烦的情绪；「看看稳不稳」说明目的；「您坐着就行」把选择权留给她。",
                    List.of(
                            rule("先接住她的情绪", "先承认她嫌烦是能理解的，别急着反驳",
                                    // 「歇会儿」「不着急」「再量一次」都是常见的接情绪说法，
                                    // 词表只收「就量一次」会让挺好的话术白丢 20 分
                                    List.of("就一次", "就量一次", "看看", "稳不稳", "理解", "知道", "嫌烦",
                                            "歇会", "不着急", "慢慢来", "再量一次", "一会儿"),
                                    List.of("必须量", "一定要测")),
                            rule("给一个小选择", "让她挑一个轻松的做法，比如坐着量或你来绑袖带",
                                    List.of("您坐着", "袖带", "我帮您", "您来定", "就量一次"), List.of()))
            ),
            new Scene("refuse-checkup", "就医", "劝她去医院复查",
                    "复查的日子到了，她摆手说「我不去，医院排队排半天，净折腾人」。",
                    "我不去，医院排队排半天，净折腾人。",
                    List.of("先接住怕折腾的情绪", "说清楚这次复查要做什么", "给一个减少折腾的具体安排"),
                    "妈，我知道您怕排队折腾。这次我提前挂好号，车接车送，陪您做完检查就回家，不耽误您午睡。",
                    "先承认怕折腾；「提前挂号、车接车送」把担心变成安排；「做完就回家」给出明确终点。",
                    List.of(
                            rule("接住怕折腾", "先承认排队折腾人，别一上来就讲道理",
                                    List.of("知道您", "怕折腾", "排队", "辛苦", "理解", "不折腾"),
                                    List.of("必须去", "不去不行", "哪有那么夸张")),
                            rule("给出具体安排", "说清楚挂号、接送、检查完怎么回家",
                                    List.of("挂号", "车接", "接送", "陪您", "提前", "做完就回", "回家"), List.of()))
            ),
            new Scene("hide-discomfort", "就医", "她说没事，其实不舒服",
                    "你听出她说话没力气，她却说「我没事，你别大惊小怪」。",
                    "我没事，你别大惊小怪。",
                    List.of("不直接拆穿", "描述你观察到的具体细节", "提出一个低门槛的确认方式"),
                    "妈，我听您今天说话有点没力气，我不是大惊小怪，就是想陪您量个体温，五分钟就好。",
                    "用「我听您说话没力气」代替「你肯定病了」；「量个体温、五分钟」把确认门槛降到最低。",
                    List.of(
                            rule("用观察代替指责", "说清你看到/听到的具体细节，而不是直接下结论",
                                    List.of("我听", "看您", "说话", "没力气", "脸色", "担心"),
                                    List.of("你肯定", "装病", "骗人")),
                            rule("低门槛确认", "先量体温、坐下歇会儿，而不是直接要求住院",
                                    List.of("量个体温", "五分钟", "量一下", "看看", "陪您", "坐会儿"),
                                    List.of("必须去医院", "马上住院")))
            ),
            new Scene("refuse-helper", "生活", "拒绝请保姆",
                    "你提出请个阿姨帮忙，她立刻说「我还没老到要人伺候」。",
                    "我还没老到要人伺候。",
                    List.of("先肯定她能自理", "把保姆说成减轻子女负担", "从「试几天」开始"),
                    "妈，您能自理我知道，是我最近加班顾不过来，要不先请阿姨帮我几天，主要做顿饭，您看成不成？",
                    "先肯定「您能自理」；把请人变成「帮我」；「先几天、主要做顿饭」降低侵入感。",
                    List.of(
                            rule("肯定她的能力", "先承认她利索、能自理，不要用「你不行」开头",
                                    List.of("您能", "自理", "利索", "能干", "知道您"),
                                    List.of("你不行", "老糊涂", "什么都做不了")),
                            rule("把帮助说成减负", "说成帮你分担、先试几天、只做某件事",
                                    List.of("帮我", "减轻", "几天", "试试", "做顿饭", "您来定"),
                                    List.of("必须请", "就得听我的")))
            ),
            new Scene("night-fall", "安全", "夜间起夜不开灯",
                    "她夜里起夜不开灯，说「我走了几十年了，闭着眼都摸得到」。",
                    "我走了几十年了，闭着眼都摸得到。",
                    List.of("不争论她的经验", "说清楚担心的是哪一步", "给一个不改变习惯的小改动"),
                    "妈，我知道您熟，我是担心您半夜迷糊那一下。要不咱在床边装个小夜灯，不用您开灯，走过去就亮。",
                    "先承认她熟；把担心限定在「半夜迷糊那一下」；小夜灯不改变她的习惯，只补一个自动亮。",
                    List.of(
                            rule("不否定她的经验", "先承认她走了几十年、确实熟",
                                    List.of("知道您", "熟", "习惯", "几十年", "走过"),
                                    List.of("你肯定摔", "不听劝", "老糊涂")),
                            rule("给出小改动", "提出小夜灯、感应灯、扶手这类不改习惯的办法",
                                    List.of("小夜灯", "床边", "感应", "装一个", "扶手", "自动亮"), List.of()))
            ),
            new Scene("lonely", "情绪", "她说一个人挺好",
                    "你问她最近怎么样，她说「你们都忙，我一个人挺好的」，语气却有点低。",
                    "你们都忙，我一个人挺好的。",
                    List.of("听出话外的失落", "不急着讲道理", "约定一个具体可执行的陪伴"),
                    "妈，我知道您怕耽误我们。这周三我下班早，回来陪您吃顿饭，就咱俩，您想吃什么提前告诉我。",
                    "先点破「怕耽误」而不是「你想多了」；「周三、下班早、吃饭」把陪伴落到具体时间。",
                    List.of(
                            rule("接住怕添麻烦", "先承认她是在替子女着想，不要否定她的感受",
                                    List.of("怕耽误", "知道您", "一个人", "想您", "陪您", "心里"),
                                    List.of("你想多了", "别矫情", "哪有")),
                            rule("约定具体陪伴", "给出具体到哪天、做什么的陪伴安排",
                                    List.of("周三", "周末", "回来", "吃饭", "几点", "陪您", "一起"),
                                    List.of("有空再说", "改天吧", "下次")))
            ),
            new Scene("hearing-aid", "生活", "不肯戴助听器",
                    "助听器买回来一个月，她还是收在抽屉里，说「戴着吵得慌」。",
                    "那玩意儿戴着吵得慌，我不戴。",
                    List.of("先认可不舒服是真实的", "把适应拆成很短的时间", "让她自己决定什么时候戴"),
                    "妈，戴着吵确实难受。咱不勉强，今天就试试，看电视时戴十分钟，您觉得行再戴，不行就摘。",
                    "先承认吵得难受；「十分钟、看电视时」把适应拆小；「不行就摘」把控制权还给她。",
                    List.of(
                            rule("认可不舒服", "先承认戴着吵、难受是真实的",
                                    List.of("吵", "难受", "不舒服", "理解", "不勉强"),
                                    List.of("哪有那么吵", "你就是不想戴", "矫情")),
                            rule("缩短适应时间", "从十分钟、看某个节目开始，而不是要求整天戴",
                                    List.of("十分钟", "一会儿", "看电视", "试试", "您来定"),
                                    List.of("整天戴", "必须戴")))
            ),
            new Scene("health-products", "健康消费", "乱买保健品",
                    "你发现家里多了两箱保健品，她说「讲座老师说了，这个能治我的病」。",
                    "讲座老师说了，这个能治我的病。",
                    List.of("不嘲讽、不硬顶", "用具体事实代替争吵", "提出一起核实"),
                    "妈，您是想着把身体养好，我懂。这盒子我看看批准文号，咱一起查查它到底能治什么，别花冤枉钱。",
                    "先肯定她是想把身体养好；「看批准文号、一起查」用事实说话；「别花冤枉钱」落到钱上。",
                    List.of(
                            rule("不嘲讽不硬顶", "先理解她是为了身体好，不要一上来就说被骗",
                                    List.of("我懂", "理解", "想着", "身体", "一起"),
                                    List.of("骗人的", "你被骗了", "老糊涂", "傻")),
                            rule("一起核实", "提出看批准文号、说明书或问医生",
                                    List.of("批准文号", "查查", "看看", "说明书", "医生", "一起"),
                                    List.of("赶紧扔", "不许买", "都是假的")))
            ),
            new Scene("family-conflict", "家庭关系", "她不肯去子女家",
                    "她跟你说「你媳妇嫌我脏，我不去你们家」。",
                    "你媳妇嫌我脏，我不去你们家。",
                    List.of("先接住委屈，不替谁辩解", "不传话、不评判", "给一个她能接受的见面方式"),
                    "妈，让您受委屈了，这话我听着也难受。这事我来沟通，您别憋着；要不这周末我先带孩子来看您，行吗？",
                    "先接住「受委屈」；「我来沟通」不把矛头转向任何一方；「先带孩子来看您」给替代方案。",
                    List.of(
                            rule("先接住委屈", "先承认她难受、委屈，不要急着解释对方不是那个意思",
                                    List.of("委屈", "难受", "听着", "理解", "别憋着"),
                                    List.of("你想多了", "她不是那个意思", "别计较", "你也有问题")),
                            rule("给替代见面方式", "提出你回来、带孩子来看她等具体替代",
                                    List.of("我来沟通", "来看您", "周末", "孩子", "行吗", "先"),
                                    List.of("你必须去", "不去不像话")))
            ),
            new Scene("low-salt", "饮食", "劝她少吃盐",
                    "饭菜偏咸，你想提醒她少放点盐。",
                    "我这做的清淡得很，你们年轻人不懂。",
                    List.of("先认可她的用心", "把少盐说成一起做的事", "给一个可操作的替换"),
                    "妈，您做的饭我们都爱吃；咱今天试试用葱姜提味，少放半勺盐，我陪您一起尝尝。",
                    "先夸她做的饭好吃；「咱试试」「我陪您」把少盐变成一起做；「葱姜提味 + 少半勺盐」是可操作的替换。",
                    List.of(
                            rule("先认可她的用心", "先说她做得好，再谈少盐",
                                    List.of("您做的", "爱吃", "辛苦", "用心", "好吃", "做得好"), List.of("太咸", "放太多盐")),
                            rule("给可操作的替换", "说具体怎么替换，别只说「少吃盐」",
                                    List.of("葱姜", "提味", "半勺", "少放", "替换", "一起尝"), List.of()))
            ),
            new Scene("refuse-bath", "生活", "天热了不肯洗澡",
                    "天热了你想帮她洗澡，她摆手说「我前天刚擦过，不用洗」。",
                    "我前天刚擦过，不用洗，洗多了皮肤干。",
                    List.of("先认可她爱干净", "说清楚是怕她出汗不舒服", "把洗澡拆成十分钟能做的小步骤"),
                    "妈，我知道您爱干净，前天刚擦过。这两天出汗多，咱不洗全身，就我帮您洗个头、擦擦背，十分钟就好。",
                    "先承认她刚擦过、平时讲卫生，不是嫌她脏；「洗头、擦背、十分钟」把洗澡拆成她不用下决心的小事。",
                    List.of(
                            rule("认可她爱干净", "先承认她刚擦过、平时讲卫生，不要一上来嫌她脏",
                                    List.of("爱干净", "刚擦", "干净", "知道您", "讲卫生"),
                                    List.of("脏", "有味儿", "臭", "不卫生")),
                            rule("拆成小步骤", "把洗澡拆成洗头、擦背、泡脚这类十分钟能做的小事",
                                    List.of("洗头", "擦背", "擦身", "泡脚", "十分钟", "分开"),
                                    List.of("必须洗全身", "一次洗完")))
            ),
            new Scene("sugar-diet", "饮食", "偷吃甜食",
                    "她有糖尿病，饭后偷偷吃了半块蛋糕，说「就吃这一口，能怎么着」。",
                    "就吃这一口，能怎么着，我又不是天天吃。",
                    List.of("不吓唬不说教", "承认嘴馋是真难受", "给一个能解馋的替代"),
                    "妈，我知道您嘴馋，天天忌口是难受。要不咱把蛋糕换成无糖酸奶，我陪您一起吃，想吃甜的就吃这个。",
                    "先承认忌口难受，而不是讲糖尿病后果；「无糖酸奶、我陪您吃」给出一个能马上执行的替代。",
                    List.of(
                            rule("不吓唬不说教", "不说「不要命了」「想住院」，先理解嘴馋",
                                    List.of("嘴馋", "难受", "理解", "知道您", "不容易"),
                                    List.of("不要命", "想住院", "必须", "再吃就", "糖尿病还")),
                            rule("给解馋替代", "提出无糖酸奶、水果这类具体替代，而不是只说「别吃」",
                                    List.of("换成", "无糖", "酸奶", "替代", "换一个", "水果"),
                                    List.of("一口都不许", "全扔了")))
            ),
            new Scene("wander", "安全", "独自出门走远",
                    "她每天下午一个人出门遛弯，有两次走远了找不到路，她说「我就在门口转转」。",
                    "我就在门口转转，丢不了。",
                    List.of("不夺走她出门的权利", "说清担心的是哪一段路", "给一个不改变习惯的保障"),
                    "妈，您出门遛弯我支持，我是担心走远了认不得路。要不咱带上这个定位牌，就在钥匙串上，您照常走，我心里踏实。",
                    "先说「支持您遛弯」，不是把她关在家里；「定位牌挂钥匙串、您照常走」保住习惯，只补一层保障。",
                    List.of(
                            rule("不夺走出门", "先支持她遛弯，不要说不许出门、把她关在家里",
                                    List.of("支持", "照常", "遛弯", "出门", "知道您"),
                                    List.of("不许出门", "关在家里", "别出去")),
                            rule("给保障不添负担", "提出定位牌、钥匙串、手机这类她不用改变习惯的办法",
                                    List.of("定位", "牌子", "钥匙", "手机", "电话", "联系"),
                                    List.of("必须有人跟着", "一步不许离开")))
            ),
            new Scene("night-emergency", "就医", "夜里不舒服不肯去医院",
                    "半夜她捂着胸口说不舒服，却摆手说「忍忍就天亮了，别去医院」。",
                    "忍忍就天亮了，大半夜的别折腾。",
                    List.of("先接住怕折腾", "说清这次和平时不一样", "先做最低成本的确认"),
                    "妈，我知道您怕半夜折腾。这次跟平时不一样，咱先量个血压，要是没事我就陪您在家歇着；要是不对，咱再去医院，我叫车。",
                    "先承认大半夜折腾人；「先量血压」把决定门槛降到最低；「要是不对再去、我叫车」把后续安排说清。",
                    List.of(
                            rule("接住怕折腾", "先承认半夜去医院确实折腾，不要一上来就催",
                                    List.of("怕折腾", "知道您", "大半夜", "理解", "折腾"),
                                    List.of("必须去", "不去不行", "哪有那么严重")),
                            rule("先做低门槛确认", "先量血压、测体温、坐下缓一缓，而不是直接要求住院",
                                    List.of("量个血压", "量一下", "先量", "测一下", "十分钟", "坐会儿"),
                                    List.of("马上住院", "必须手术")))
            ),
            new Scene("scam-call", "安全", "中奖电话要转账",
                    "她接到电话说中了大奖，要先去银行转两千块手续费，她说「人家说得有鼻子有眼」。",
                    "人家说得有鼻子有眼，转两千就能领奖，你别拦我。",
                    List.of("不直接说她被骗", "先理解她想给家里添点钱", "提出一起核实"),
                    "妈，我知道您是想给家里添点钱。这电话咱先别急着转，我陪您打回去问问，顺便查查这个号码，行不行？",
                    "先肯定她的出发点是给家里添钱；「打回去问、查号码」用事实代替争吵；「行不行」把决定权留给她。",
                    List.of(
                            rule("不直接说她被骗", "先理解她是为了家里好，不要一上来就骂她糊涂",
                                    List.of("知道您", "想给", "添点", "理解", "为家里"),
                                    List.of("你被骗了", "老糊涂", "傻子", "贪便宜")),
                            rule("一起核实", "提出打回去、查号码、问银行这类可执行的动作",
                                    List.of("打回去", "查查", "核实", "问清楚", "号码", "银行"),
                                    List.of("赶紧转", "别管", "说了你也不懂")))
            ),
            new Scene("move-in", "家庭关系", "不肯搬去同住",
                    "你说接她去城里一起住，她摇头说「我住这儿一辈子了，不去」。",
                    "我住这儿一辈子了，不去，人生地不熟的。",
                    List.of("不否定她对家的感情", "说清担心的是哪件事", "把同住变成长短可退的尝试"),
                    "妈，我知道这房子您住了大半辈子，舍不得。咱不马上搬，您先去住半个月试试，住不惯我送您回来，行不行？",
                    "先承认她舍不得老房子；「先住半个月、住不惯送回来」把不可逆的搬家变成可退的尝试。",
                    List.of(
                            rule("不否定她的家", "先承认这房子她住了大半辈子、有感情",
                                    List.of("住了", "一辈子", "舍不得", "知道您", "家"),
                                    List.of("破房子", "有什么好留恋", "这儿有什么好")),
                            rule("给可退的尝试", "说清楚先住多久、住不惯怎么办，而不是要求直接搬",
                                    List.of("试试", "半个月", "住不惯", "送您回来", "不马上"),
                                    List.of("必须搬", "就得搬", "没得商量")))
            ),
            new Scene("bedtime-phone", "生活", "夜里刷手机到很晚",
                    "她夜里刷手机到一两点，早上起不来，她说「我睡不着，看看手机怎么了」。",
                    "我睡不着，看看手机怎么了，又不耽误你们。",
                    List.of("不没收手机", "承认睡不着是真难受", "给一个替代的睡前安排"),
                    "妈，睡不着是真难受，我不拦您看手机。要不咱睡前先泡个脚，我把灯调暗，手机放桌上充电，您试试能不能早点困。",
                    "先承认睡不着难受，不把手机当成敌人；「泡脚、调暗、放桌上充电」用环境替代硬性没收。",
                    List.of(
                            rule("承认睡不着", "先承认睡不着是真难受，不要指责她玩手机",
                                    List.of("睡不着", "难受", "知道", "理解", "不拦"),
                                    List.of("就是不困", "成天玩手机", "没收")),
                            rule("给睡前替代", "提出泡脚、调暗灯、放桌上充电这类具体安排",
                                    List.of("泡脚", "调暗", "放桌上", "充电", "早点睡", "睡前"),
                                    List.of("必须关机", "没收手机")))
            )
    );

    private RehearsalScorer() {
    }

    private static CheckRule rule(String label, String advice, List<String> positive, List<String> negative) {
        return new CheckRule(label, advice, positive, negative);
    }

    public static List<Scene> scenes() {
        return SCENES;
    }

    public static Scene scene(String id) {
        return SCENES.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
    }

    /**
     * 打分：3 个通用检查 + 2 个场景检查，每项 20 分；命中禁用句式每条再扣 12 分
     * （最多扣 24 分），总分钳在 0~100。每条检查都带依据，扣分也带命中的词。
     */
    public static Map<String, Object> grade(String sceneId, String answer) {
        Scene scene = scene(sceneId);
        // 全角空格也算空白：老人家属多半用拼音输入法，句首常带一个全角空格
        String text = answer == null ? "" : answer.replace('\u3000', ' ').strip();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sceneId", sceneId);
        result.put("answer", text);

        if (scene == null) {
            result.put("valid", false);
            result.put("reason", "场景不存在，请重新选择");
            return result;
        }
        if (text.isEmpty()) {
            result.put("valid", false);
            result.put("reason", "请先说一句想对老人讲的话");
            return result;
        }
        if (text.length() > MAX_ANSWER_LENGTH) {
            // 长段落可以把每个正向词都塞一遍，评分就变成「谁写得多」
            result.put("valid", false);
            result.put("reason", "一次说一句就够，请把回答控制在 " + MAX_ANSWER_LENGTH + " 字以内");
            return result;
        }

        List<String> bannedHits = bannedHits(text);
        List<Check> checks = new ArrayList<>();
        checks.add(new Check("用了家里的称呼", hasKinTerm(text),
                "试试用「妈 / 爸 / 奶奶」这类家里平时叫的称呼"));
        checks.add(new Check("把要求说成提议", containsAny(text, PROPOSAL_TERMS),
                "把命令换成「我们一起……」「我帮您……」这类提议"));
        for (CheckRule rule : scene.rules()) {
            boolean pass = rule.negative().stream().noneMatch(text::contains)
                    && containsAny(text, rule.positive());
            checks.add(new Check(rule.label(), pass, rule.advice()));
        }
        checks.add(new Check("没有说教或吓唬", bannedHits.isEmpty(),
                "去掉反问、说教和吓唬（如「记得吗」「必须」「再不……就出大事」）"));

        long passed = checks.stream().filter(Check::passed).count();
        int penalty = Math.min(bannedHits.size(), 2) * BANNED_PENALTY;
        int score = Math.max(0, Math.min(100, (int) passed * RULE_SCORE - penalty));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("valid", true);
        data.put("score", score);
        data.put("level", levelOf(score));
        data.put("checks", checks.stream().map(c -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", c.label());
            row.put("passed", c.passed());
            row.put("advice", c.passed() ? "" : c.advice());
            return row;
        }).toList());
        data.put("bannedHits", bannedHits);
        data.put("penalty", penalty);
        data.put("sample", scene.sample());
        data.put("sampleWhy", scene.sampleWhy());
        data.put("note", "这是话术练习参考，不替代医嘱；评分看的是表达方式，不是医学结论");
        return data;
    }

    private static String levelOf(int score) {
        if (score >= 85) return "很好";
        if (score >= 65) return "还可以";
        return "建议再想想";
    }

    private static boolean hasKinTerm(String text) {
        return KIN_TERMS.stream().anyMatch(text::contains);
    }

    private static List<String> bannedHits(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        List<String> hits = new ArrayList<>();
        for (String pattern : BANNED_PATTERNS) {
            if (!lower.contains(pattern)) {
                continue;
            }
            // 「不一定要」「不必须」是让步而不是强迫，命中词表却是子串，
            // 不做这一步会把「您不一定非今天做」这种好话术也扣分
            if (("一定要".equals(pattern) || "必须".equals(pattern))
                    && lower.contains("不" + pattern) && !lower.replace("不" + pattern, "").contains(pattern)) {
                continue;
            }
            hits.add(pattern);
        }
        return hits;
    }

    private static boolean containsAny(String text, List<String> terms) {
        return terms.stream().anyMatch(text::contains);
    }
}
