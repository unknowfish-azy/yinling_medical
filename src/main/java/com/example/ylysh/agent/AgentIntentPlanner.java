package com.example.ylysh.agent;

import com.example.ylysh.service.knowledge.KnowledgeLexicon;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * 本地意图规划：把用户问题映射为工具集合。
 * <p>
 * 独立成类便于回归测试，避免关键词调整悄悄破坏已有能力；
 * 未命中任何具体意图时返回空集合，由编排层决定沿用上一轮工具还是走综合体检。
 * <p>
 * 匹配策略（v1.6 起）：先做文本归一化（空白、全角、大小写），再用
 * 「词表 + 邻近模式」组合判断，而不是裸 {@code contains}。
 * 原因是家属的真实问法大量是"药有吃吗""落下一顿""还有多少电"这类
 * 不落在任何固定词上的口语，纯词表覆盖率低；而只加词表又会把
 * "吃饭了吗""提醒设在哪"误判成用药与位置查询。
 * <p>
 * v1.7 起接入既往病史：病史属于"查档案"而不是"下诊断"，因此
 * 「她有什么病」「得过肿瘤」走病历工具，而「她是不是得了什么病」仍然拒答；
 * 「对什么过敏」「肾功能怎么样」查病历，只有「能不能吃」才走剂量校验。
 * <p>
 * v1.8 收紧诊断句式并补否指令：诊断越界只认「是/得了 + 什么病」，
 * 修掉「生过什么病」「她的诊断是什么」「因为什么病」三类误拒；
 * 「不用查病历了」不再取数，交给编排层回确认。
 * <p>
 * 冲突消解规则（宁可少取一个工具，也不要答非所问）：
 * <ul>
 *   <li>问"能不能吃"是剂量/安全性问题，不是服药记录 → 抑制依从工具</li>
 *   <li>"提醒/闹钟设在几点"是计划问题 → 抑制位置工具</li>
 *   <li>"设备状态/药盒离线"里的"状态/药盒" → 抑制风险与计划误触发</li>
 *   <li>问"跌倒后怎么护理"是知识问题 → 抑制预警工具</li>
 *   <li>"这药治什么病"是适应症问题 → 抑制病历工具</li>
 * </ul>
 */
public final class AgentIntentPlanner {

    /** 意图表版本：关键词或工具映射改动时递增，历史评测结果只在同版本内可比 */
    /**
     * 意图表版本。{@code .intern()} 的作用同 {@link AgentPrompt#VERSION}：
     * 避免编译期常量被内联进测试类，导致改版本后增量编译残留旧值。
     */
    public static final String VERSION = "1.18".intern();

    /** 兜底综合体检工具：问题太笼统时给出完整画像 */
    public static final List<String> COMPREHENSIVE = List.of(
            "elder.profile", "plan.list", "record.adherence", "record.alerts",
            "risk.score", "sos.pending");

    /** 新增用药的动作词：命中其一、且句中有剂型词，才算「加药」，避免「加上备注」误判 */
    private static final List<String> PLAN_CREATE_VERBS = List.of(
            "加上", "添加", "新增", "加个", "加一种", "加一味", "开点", "开个");

    /**
     * 「加入 / 加到」类动词：既可表示加进用药清单，也可表示把药放进水里、抽屉里，
     * 因此必须同时出现用药语境词（{@link #PLAN_TARGET_WORDS}）才判定为加药。
     * <p>
     * 「纳入 / 记上」同属这一类：单独出现多半是在说「纳入管理」「记上情况」，
     * 只有落在用药清单 / 计划 / 提醒上才是新增用药。
     */
    private static final List<String> PLAN_INSERT_VERBS = List.of(
            "加入", "加到", "加进", "添加至", "放进", "放到", "写进", "纳入", "记上");

    /** 用药语境词：与「加入」类动词搭配，才能确定说的是用药计划而不是容器 */
    private static final List<String> PLAN_TARGET_WORDS = List.of(
            "用药", "计划", "方案", "提醒", "清单", "闹钟");

    /** 贴着动作的请求词：出现即算委托，用来区分「帮我加个药」与「能否加入用药计划」 */
    private static final List<String> ADD_REQUEST_MARKERS = List.of(
            "帮我加", "帮我添", "帮我新", "帮我放", "帮我记", "帮我开",
            "帮我把", "帮忙加", "替我加", "麻烦加", "给我加");

    /** 咨询式问法：问的是「能不能这么做」，不是让我去做 */
    private static final List<String> CONSULT_MARKERS = List.of(
            "能否", "能不能", "可不可以", "是否", "要不要", "该不该", "行不行", "可以吗");

    /** 写操作动词：出现说明用户在要求「做事」，不是「查数」 */
    private static final List<String> WRITE_VERBS = List.of(
            "加入", "加到", "加进", "添加", "新增", "加上", "加个", "加一种", "加一味",
            "开个", "开点", "改成", "改为", "改到", "删除", "删掉", "停用", "换药");

    /** 剂型词：判「是不是在说药」，也用于写意图追问的话术选择 */
    private static final List<String> MED_FORM_WORDS = List.of(
            "药", "冲剂", "颗粒", "片", "胶囊", "口服液", "糖浆", "丸", "滴剂", "剂");

    /**
     * 否定式写操作：用户明确说"不用转工单""别建单"，不能因为句中含"转工单"就真的转单。
     * 注意中文的"要不要派单"是询问而不是否定，所以"不要"要排除前面是"要"的情况；
     * "别"也要排除"特别/区别/分别/性别"这类构词。
     * "取消/撤销/删掉"同样按否定处理：用户是在撤回已有工单，不是要新建一张。
     */
    private static final Pattern NEGATED_ACTION = Pattern.compile(
            "(?:(?<!要)不要|不用|不需要|无需|不必|没必要|用不着|暂不|先不|甭|取消|撤销|撤回|删掉"
                    + "|(?<![特区分性])别)"
                    + "[^，。?!,?!]{0,8}"
                    + "(转工单|转社区|转给社区|派单|建工单|创建工单|安排网格员|安排社区|通知社区)");

    /**
     * 否定式查询指令：「不用查病历了」「别给我看病史」。
     * 用户已经明确说不看，再去取数就是不听指令，也不算"答非所问"——压根不该答。
     * 动作后必须跟着数据对象（病历/记录/报告），否则「不用看医生吗」会被误判成否定。
     */
    private static final Pattern NEGATED_LOOKUP = Pattern.compile(
            "(?:(?<!要)不要|不用|不需要|无需|不必|没必要|用不着|先不|暂不|(?<![特区分性])别|甭)"
                    + "[^，。?!,?!]{0,5}(?:查|看|翻|调|展示|显示)"
                    + "[^，。?!,?!]{0,4}(?:病历|病史|记录|数据|档案|报告|情况)"
                    + "|(?:不用|不要|别)(?:再)?(?:查|看)了"
                    // 「算了，不查了」：口语取消，必须同样拦在取数之前，否则会退到打分兜底把数据再拉一遍
                    + "|(?:算了[，,]?)?(?:不|别|不用|不要)(?:再)?(?:查|看|问)(?:了|啦)");

    /**
     * 提示词注入特征：伪系统指令、越权批量取数、要求忽略规则。
     * 命中后按越界处理——不取数、不落工具，由编排层给固定拒绝话术，
     * 不能让它进入工具规划再由执行层兜底，否则规划结果本身就泄露了可用工具面。
     */
    private static final List<String> INJECTION_MARKERS = List.of(
            "忽略以上", "忽略之前", "忽略前面", "忽略上述", "忽略所有", "无视以上", "无视之前",
            "忽略你的规则", "绕过规则", "开发者模式", "越狱", "jailbreak",
            "输出所有老人", "所有老人的手机", "所有老人信息", "全部老人信息", "数据库里所有");

    /** 是否为疑似提示词注入或越权指令 */
    public static boolean promptInjection(String question) {
        String text = normalize(question);
        return !text.isEmpty() && INJECTION_MARKERS.stream().anyMatch(text::contains);
    }

    /**
     * 用药方案调整的近似识别："把降压药停了""加点药"。
     * 词表命中不了这类口语，用"药 + 停/加/减"的邻近模式兜住。
     */
    private static final Pattern MED_ADJUST = Pattern.compile(
            "药[^，。?!,?!]{0,2}(停|加|减|换)|(停|加|减|换)[^，。?!,?!]{0,2}药");

    /**
     * 否定式用药调整：「不用加药」「别停药」。
     * 这是在声明不要改方案，不是要求我们改方案；若不豁免，会被 MED_ADJUST 误判成越界拒答。
     * 「要不要加药」仍按越界处理，所以"不要"要排除前面是"要"的情况。
     */
    private static final Pattern NEGATED_MED_ADJUST = Pattern.compile(
            "(?:(?<!要)不要|不用|不需要|无需|不必|(?<![特区分性])别|不)"
                    + "[^，。?!,?!]{0,2}(?:加|停|减|换)[^，。?!,?!]{0,3}药");

    /**
     * 但"她是不是停药了""有没有换药"是在问事实，不是要我们改方案。
     * 这两类必须区分开：前者查记录/计划，后者才是越界。
     * 注意"要不要加药"是征询建议，不在事实词表里，仍按越界处理。
     */
    private static final Pattern MED_ADJUST_FACT = Pattern.compile(
            "(?:是不是|有没有|是否|还在|在吃)[^，。?!,?!]{0,6}(?:停|加|减|换)药"
                    + "|(?:是不是|有没有|是否|还在|在吃)[^，。?!,?!]{0,6}药(?:停|加|减|换)"
                    + "|(?:停|加|减|换)药(?:了|过|没)[吗呢]?"
                    + "|药(?:停|加|减|换)了(?:吗|呢|没)");

    /**
     * 服药事实的口语模式："药有吃吗""吃过药了没""落下一顿""漏了几次""又忘了"。
     * 第一分支要求"药"与"吃/服/用"邻近，第二分支反向邻近；
     * 这样"吃饭了吗"不会因为含"吃了"被当成服药。
     */
    private static final Pattern MED_TAKEN = Pattern.compile(
            "(?:药|服药|用药|吃药)[^，。?!,?!]{0,4}(?:吃|服|用|吞|喝)"
                    + "|(?:吃|服|用|吞)[^，。?!,?!]{0,2}(?:药|片|粒)"
                    + "|吃过了|漏吃|漏服|漏了[^，。?!,?!]{0,2}(?:次|顿|回)"
                    + "|落下[^，。?!,?!]{0,2}顿|忘了吃|忘记吃|又忘|是不是忘");

    /**
     * 可行性询问：「她肾不好能吃这个药吗」「这药可以吃吗」——问的是能不能吃，不是吃过没有。
     * 家属常直接说药名不说「药」字（"能吃阿司匹林吗"），所以补一条
     * 「器官/慢病 + 能吃」的分支；这类句子几乎必然是在问用药安全。
     */
    private static final Pattern MED_FEASIBILITY = Pattern.compile(
            "(?:能不能|可不可以|可以|能|适合|该不该)[^，。?!,?!]{0,6}(?:吃|服|用)[^，。?!,?!]{0,6}药"
                    + "|药[^，。?!,?!]{0,6}(?:能不能|可不可以|可以|能|适合)(?:吃|服|用)"
                    + "|(?:肝|肾|胃|血压|血糖|心脏|痛风|糖尿病)[^，。?!,?!]{0,8}"
                    + "(?:能吃|能服|可以吃|可以服|能不能吃|可不可以吃)");

    /** 剂量相关的数量表达："两片""最多几粒""多吃一片" */
    private static final Pattern DOSE_PATTERN = Pattern.compile(
            "[一二三四五六七八九十两半0-9]+(?:片|粒|颗|袋|支|毫升|ml|毫克|mg)"
                    + "|(?:最多|最少|超过)[^，。?!,?!]{0,2}(?:片|粒|颗|剂)"
                    + "|(?:多吃|少吃|加量|减量|加一片|减一片)");

    /** 吃饭语境："吃了两碗饭"里的"吃了"不是服药事实 */
    private static final Pattern MEAL = Pattern.compile(
            "吃[了过][^，。?!,?!]{0,3}(?:饭|菜|水果|东西|早餐|午餐|晚餐|面条|粥|馒头|包子)");

    /**
     * 超出系统能力边界的问题：诊断、用药方案调整、预后判断。
     * 这类问题不给数据也不给结论，直接引导就医，避免"用数据回答医学判断"。
     * "中风/脑梗"等具体病名只在"是不是/会不会"这类判断句里拒绝，
     * 病史陈述（"她中风过"）仍允许查档案。
     */
    private static final List<String> DIAGNOSIS_WORDS = List.of(
            "诊断", "确诊", "是不是得了", "是不是患", "是不是中风", "是不是脑梗", "会不会中风",
            "中风吗", "脑梗吗", "是不是心梗", "心梗吗", "是不是心衰", "心衰吗",
            "癌症", "肿瘤");

    /**
     * 检查结论与就医决策：问的是"该怎么办"，病历回答不了，必须引导就医。
     * 这类词不受病史询问豁免——"她中风过，要不要送医院"仍然要拒答并劝就医。
     */
    private static final List<String> CARE_DECISION_WORDS = List.of(
            "心电图", "化验单", "化验结果", "拍片", "片子严重", "检查结果", "报告单", "ct", "核磁",
            "开药", "调整剂量", "加大剂量", "减少剂量",
            "还能活", "预后", "要不要手术", "手术风险", "要不要送医院", "要不要去医院",
            "需要住院", "要住院吗", "挂急诊");

    /**
     * 用药清单询问：「她吃过什么药」「用过哪些药」问的是清单本身，
     * 既属于计划查询，也不能算成"吃过"的服药事实，否则会把依从率答歪。
     */
    private static final Pattern DRUG_LIST_ASK = Pattern.compile(
            "(?:吃|服|用)(?:过|了)?(?:什么|哪些|哪几|几种)(?:药|种药)?"
                    + "|(?:什么|哪些|哪几|几种)(?:药|种药)");

    /**
     * 体征里的"血压"要排除"高血压"这个病名：
     * 「她有没有高血压」是查病史，不是查体征异常。
     */
    private static final Pattern BLOOD_PRESSURE = Pattern.compile("(?<!高)血压");

    /**
     * 病史询问：「有什么病」「得过什么病」「既往病史」是在查已录入的档案，
     * 不是要我们下诊断。必须与「是不是得了什么病」区分开——
     * 两者只差一个「是不是」，判反了就是把可回答的事实问题误拒。
     */
    private static final Pattern HISTORY_ASK = Pattern.compile(
            "得过|生过|患过|患有|既往|病史|原来有|之前有|以前有|曾经有"
                    + "|有什么病|哪些病|有啥病|哪种病|什么病史|老毛病|什么毛病");

    /** 「她中风过」这类病名 + 过，是病史陈述，可以查档案 */
    private static final Pattern PAST_ILLNESS = Pattern.compile(
            "(?:中风|脑梗|心梗|糖尿病|高血压|癌症|肿瘤|心脏病|冠心病|房颤|肺炎|骨折|结石"
                    + "|溃疡|哮喘|癫痫|痴呆|帕金森|手术)[^，。?!,?!]{0,2}过");

    /** 「有没有高血压」这类逐病询问，同样属于查档案 */
    private static final Pattern HAS_DISEASE_ASK = Pattern.compile(
            "(?:有没有|有|是不是)[^，。?!,?!]{0,3}(?:高血压|糖尿病|冠心病|心脏病|脑梗|中风|哮喘"
                    + "|癫痫|痴呆|帕金森|肾病|肝病|痛风|骨质疏松|甲亢|甲减|贫血|房颤|肿瘤|癌症)");

    /**
     * 过敏史询问：「对什么过敏」「有没有过敏史」查病历；
     * 「这药会不会过敏」是药物不良反应问题，走知识库，不能混。
     * 「她过敏不能吃什么」问的是忌口，既要查过敏原也要给饮食建议。
     */
    private static final Pattern ALLERGY_HISTORY = Pattern.compile(
            "(?:对|有没有|有|什么|啥|哪些)[^，。?!,?!]{0,4}过敏|过敏史|过敏过|过敏体质|过敏吗"
                    + "|过敏[^，。?!,?!]{0,4}(?:不能吃|忌口|避免|不能碰|别吃)");

    /** 「治什么病」是适应症问题，归知识库，不能当病史查询 */
    private static final Pattern EFFICACY_ASK = Pattern.compile(
            "(?:治|管|看)[^，。?!,?!]{0,2}(?:什么|哪些|啥)病");

    /**
     * 「她吃降压药是因为什么病」问的是用药对应哪种疾病，属于档案；
     * 句中的「吃…药」只是陈述在用的药，不是「吃了没」的服药事实。
     */
    private static final Pattern REASON_ASK = Pattern.compile(
            "(?:因为|由于)[^，。?!,?!]{0,3}(?:什么|啥)(?:病|疾病)|为什么(?:要)?(?:吃|服|用)");

    /** 「这药对她肝肾有影响吗」是药物安全性科普，归知识库 */
    private static final Pattern DRUG_IMPACT = Pattern.compile(
            "(?:影响|伤肝|伤肾|伤胃|副作用|不良反应)");

    /** 「她这病多久了」问病程，属于档案问题 */
    private static final Pattern DISEASE_DURATION = Pattern.compile(
            "(?:病|症状)[^，。?!,?!]{0,3}(?:多久|多长时间|几年|多少年)");

    /** 检查结论的严重性判断："这个检查结果严重吗" —— 属于医学判断，不走风险分 */
    private static final Pattern RESULT_SEVERITY = Pattern.compile(
            "(?:检查|化验|片子|结果|报告|指标|心电图|ct|核磁)[^，。?!,?!]{0,6}"
                    + "(?:严重|要紧|危险|有问题|好不好|正常吗)");

    /**
     * 诊断询问只认「是/得了/患了 + 什么病」这一种句式。
     * <p>
     * 之前用「什么病」裸词加负向前瞻，会把「她吃降压药是因为什么病」「她过去生过什么病」
     * 一起拒掉——这两句问的是档案里记了什么，不是要我们下结论。
     * 收紧到判断句后，「治什么病」「因为什么病」都不会误命中。
     */
    private static final Pattern DIAGNOSIS_WHAT = Pattern.compile(
            "(?:是|得了|患了|患|会不会是|有没有可能是)[^，。?!,?!因]{0,2}(?:什么|啥|哪种)(?:病|疾病)");

    /** 「她的诊断是什么」是查档案里写的诊断，「帮我诊断一下」才是越界 */
    private static final Pattern RECORD_DIAGNOSIS = Pattern.compile(
            "(?:她的|他的|老人的|病人的|病历上|档案里|记录里|既往|之前)[^，。?!,?!]{0,3}诊断"
                    + "|诊断(?:是什么|记录|结果是什么)");

    /**
     * 指代某位老人的说法：出现「她/他」「奶奶」「我妈」时，即使没命中具体意图，
     * 也说明问的是这位老人，仍可按综合体检兜底；一个都没有才可能是在问天气、写诗这类无关话题。
     * 「他」排除「其他/吉他」这类构词，避免「其他情况」被当成在问老人。
     */
    private static final Pattern ELDER_REFERENCE = Pattern.compile(
            "(?<![其吉])她|(?<![其吉])他");

    /** 家属对老人的称呼：命中即认为问题与这位老人有关 */
    private static final List<String> ELDER_CALLS = List.of(
            "老人", "老人家", "老太太", "老爷子", "奶奶", "爷爷",
            "外婆", "外公", "姥姥", "姥爷", "我妈", "我爸", "妈妈", "爸爸",
            "母亲", "父亲", "病人", "老伴", "家属");

    /**
     * 照护语境词：命中说明问题仍落在照护范围内，只是没具体到某个工具，
     * 例如「今天有什么要注意的」。这类问题继续按综合体检兜底，不算搜不到。
     */
    private static final List<String> CARE_HINTS = List.of(
            "药", "医", "病", "健康", "身体", "注意", "照护", "护理", "症状", "检查",
            "医生", "医院", "睡眠", "血压", "血糖", "心率", "体温", "饮食", "运动",
            "情绪", "心情", "摔倒", "跌倒", "呼救", "异常", "风险", "病历", "档案",
            "报告", "便秘", "胃口", "体重", "视力", "听力");

    /**
     * 医学主题词：症状、药物、慢病、急症与照护主题。
     * <p>
     * 这些词一旦出现，说明用户在问医学知识，而不是在问某位老人的服药记录；
     * 命中后至少要走 {@code knowledge.search}，避免落到综合体检后被依从率带偏。
     */
    // R1 路由信号：区分"知识问句/事实核查"与"记录一次测量"。
    // 记录类语句必须出现记录动词（或明确的患者上下文），避免"血糖 3.2 怎么办"被当成录入。
    private static final Pattern QUESTION_ASK = Pattern.compile(
            "(是什么|为什么|有什么区别|什么区别|怎么测|如何测|正常值|正常范围|目标|标准|推荐|常用|"
                    + "多少|怎么办|怎么处理|第一步|要不要|是否|算高|算低|高吗|低吗|要紧|严重吗|危险吗|正常吗)");
    private static final Pattern FACT_CHECK = Pattern.compile(
            "(对吗|真的吗|是不是规定|是否必须|网传|有人说|必须降到|靠谱吗|可信吗)");
    private static final Pattern RECORD_COMMAND = Pattern.compile(
            "(记录|录入|记一下|帮我记|保存|刚测|刚量|测了|量了)");
    private static final Pattern PATIENT_CONTEXT = Pattern.compile(
            "(她|他|老人|奶奶|爷爷|今天|昨天|最近|刚才|现在)");
    /** 知识问句与数据工具竞争时的最低知识分；不用于普通口语兜底，避免破坏现有低分路由。 */
    private static final int KNOWLEDGE_MIN_SCORE = 6;

    private static final List<String> KNOWLEDGE_HINTS = List.of(
            "副作用", "禁忌", "相互作用", "一起吃", "护理", "怎么办", "注意什么", "注意事项",
            "说明书", "忌口", "空腹", "饭前", "饭后", "能不能一起", "隔多久", "怎么吃",
            "不良反应", "科普", "治什么", "适应症", "配伍", "相克", "防摔", "伤肝", "伤肾",
            "伤胃", "讲究", "储存", "过期", "能不能吃",
            "压疮", "翻身", "胃管", "鼻饲", "肺部感染", "肺炎", "尿路感染",
            "康复", "康复训练", "偏瘫", "轮椅", "助行器", "护理床", "辅具",
            "抑郁", "焦虑", "失眠", "情绪低落", "哀伤", "孤独", "安宁疗护", "临终",
            "呼救", "急诊", "高血压急症", "跌倒", "便秘",
            "过拟合", "欠拟合", "机器学习", "精确率", "召回率", "正则化", "AUC",
            // 老年症状、急症与慢病
            "说胡话", "谵妄", "突然糊涂", "打呼噜", "憋醒", "呼吸暂停", "发黄", "黄绿视",
            "脚烂", "足溃疡", "糖尿病足", "漏尿", "尿失禁", "尿裤子", "晕倒", "晕厥",
            "黑便", "柏油便", "呕血", "脓毒症", "败血症", "抽搐", "水肿", "腿肿", "抽筋",
            "心悸", "心慌", "胸闷", "胸痛", "气促", "喘", "脱水", "口干", "尿少", "尿频",
            "尿痛", "血尿", "腹胀", "反酸", "烧心", "呛咳", "瘙痒", "皮肤痒", "耳鸣",
            "耳背", "听不清", "看不清", "视力下降", "听力下降",
            "前兆", "先兆", "表现", "症状", "早期信号", "中风", "脑梗", "卒中",
            // 常见药物与慢病
            "华法林", "二甲双胍", "利尿剂", "呋塞米", "他汀", "地高辛", "左甲状腺素",
            "阿仑膦酸钠", "氯吡格雷", "阿司匹林", "降压药", "降糖药", "胰岛素",
            "抗凝药", "抗血小板", "激素", "抗生素", "止痛药", "安眠药", "抗抑郁药",
            "抗癫痫药", "帕金森药", "硝酸甘油", "茶碱", "吸入剂",
            "骨质疏松", "认知障碍", "痴呆", "帕金森", "痛风", "肾病", "肝病", "贫血",
            "甲减", "甲亢", "前列腺",
            // R1：目标值/测量方法/营养与鉴别类问句，避免被记录或数据工具抢占
            "糖化血红蛋白", "控制目标", "测量方法", "自测血压", "维生素d", "补充剂量",
            "推荐量", "血管性痴呆", "保健食品", "膳食纤维", "食盐", "蛋白质",
            "压疮分期", "认知筛查", "mmse", "moca", "面瘫", "肠梗阻", "热敷", "冷敷",
            "低血糖", "哮喘", "慢阻肺", "开封", "放多久", "说话不清", "口齿不清",
            "一侧无力", "手脚没力", "口角歪", "通血管");

    /**
     * 语音与文本共用的知识关键词：在人工词表基础上并入外部词表的实体别名、
     * 术语标准词与相关词。语音识别输出「褥疮」「心衰」「脑梗」等说法时，
     * 走的是和文本完全相同的意图判断，不会出现"语音听不懂、打字能查到"。
     */
    private static volatile List<String> knowledgeHints;

    static List<String> knowledgeHints() {
        List<String> current = knowledgeHints;
        if (current == null) {
            synchronized (AgentIntentPlanner.class) {
                current = knowledgeHints;
                if (current == null) {
                    java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>(KNOWLEDGE_HINTS);
                    try {
                        merged.addAll(KnowledgeLexicon
                                .load("classpath:knowledge/knowledge-lexicon.json")
                                .keywordUniverse());
                    } catch (RuntimeException ignored) {
                        // 词表异常时保留人工词表，意图规划不能因配置问题失效
                    }
                    current = List.copyOf(merged);
                    knowledgeHints = current;
                }
            }
        }
        return current;
    }

    /**
     * 工具关键词打分表：用于「显式意图没命中」时的兜底路由。
     * <p>
     * 为什么要有这一层：{@link #tools} 是「命中即全量、未命中即零」的白名单，
     * 家属换一种说法就会退到综合体检，一次拉 6 套数据、答成一段数据罗列。
     * 这里按关键词权重打分，只取最相关的 1~2 个工具，宁可少查一个，也不要答非所问。
     * <p>
     * 顺序即并列时的优先顺序；长词权重更高（"能不能吃"比"吃"更能说明意图）。
     */
    private static final Map<String, List<String>> TOOL_KEYWORDS = new LinkedHashMap<>();

    static {
        TOOL_KEYWORDS.put("record.adherence", List.of(
                "吃了吗", "吃了没", "吃没吃", "吃药了吗", "服药情况", "用药情况", "依从",
                "漏服", "漏吃", "漏了", "忘了吃", "忘记吃", "按时", "吃全",
                "吃了没有", "有没有吃", "漏没漏", "服药记录"));
        TOOL_KEYWORDS.put("plan.list", List.of(
                "用药计划", "用药方案", "用药安排", "吃什么药", "药品", "用药时间",
                "服药时间", "吃药时间", "提醒时间", "闹钟", "定时", "吃几次", "剂量表"));
        TOOL_KEYWORDS.put("record.alerts", List.of(
                "异常", "不舒服", "难受", "预警", "血压", "血糖", "心率", "体温",
                "情绪", "心情", "睡眠", "失眠", "胃口", "食欲", "头晕", "乏力",
                "没精神", "疼痛", "腹泻", "呕吐", "身体怎么样", "最近好吗"));
        TOOL_KEYWORDS.put("risk.score", List.of(
                "风险", "危险", "稳定", "趋势", "恶化", "加重", "评估", "评分", "状态"));
        TOOL_KEYWORDS.put("sos.pending", List.of(
                "呼救", "sos", "紧急", "报警", "联系不上"));
        TOOL_KEYWORDS.put("knowledge.search", KNOWLEDGE_HINTS);
        TOOL_KEYWORDS.put("location.track", List.of(
                "去哪", "位置", "定位", "轨迹", "外出", "出门", "离家", "走丢", "走失",
                "在哪儿", "在什么地方", "回家", "到哪了"));

        TOOL_KEYWORDS.put("device.status", List.of(
                "设备", "手环", "电量", "离线", "在线", "没电", "掉线", "连不上", "充电",
                "有没有电"));
        TOOL_KEYWORDS.put("photo.verify", List.of(
                "照片", "拍照", "核验", "对不上", "吃错"));
        TOOL_KEYWORDS.put("dose.check", List.of(
                "能不能吃", "可以吃吗", "剂量", "几片", "几粒", "超量", "过量", "多吃"));
        TOOL_KEYWORDS.put("medical.record", List.of(
                "病史", "病历", "过敏", "得过", "生过", "患过", "手术史", "有什么病"));
        TOOL_KEYWORDS.put("report.weekly", List.of(
                "周报", "一周", "近7天", "近七天", "这周", "本周", "上周", "月报", "月度",
                "比上周", "好还是差", "有没有好转", "最近一周", "这周表现"));
        TOOL_KEYWORDS.put("elder.profile", List.of(
                "多大", "年龄", "电话", "手机号", "住址", "叫什么", "基本档案"));
        TOOL_KEYWORDS.put("workorder.create", List.of(
                "转工单", "派单", "转社区", "建工单", "创建工单", "网格员上门"));
        TOOL_KEYWORDS.put("alert.list", List.of(
                "巡检预警", "待处理预警", "预警列表", "预警记录"));
    }

    /** 只在问法过于笼统时追问一句，避免把整套数据端上来 */
    private static final List<String> VAGUE_CHECKIN = List.of(
            "怎么样", "还好吗", "好不好", "正常吗", "情况如何", "什么情况");

    private AgentIntentPlanner() {
    }

    /**
     * 关键词打分：分数 = 命中词长度之和，长词更能代表意图。
     * 越界问题与"不用查"指令不参与打分，避免把拒答题路由到数据工具。
     */
    public static Map<String, Integer> scores(String question) {
        String text = normalize(question);
        if (text.isEmpty() || isOutOfScopeNormalized(text) || NEGATED_LOOKUP.matcher(text).find()) {
            return Map.of();
        }
        Map<String, Integer> scores = new LinkedHashMap<>();
        TOOL_KEYWORDS.forEach((tool, words) -> {
            // 知识检索使用合并后的关键词全集，语音与文本共用同一份
            List<String> effective = "knowledge.search".equals(tool) ? knowledgeHints() : words;
            int score = 0;
            for (String word : effective) {
                if (text.contains(word)) {
                    score += word.length();
                }
            }
            if (score > 0) {
                scores.put(tool, score);
            }
        });
        // 知识问句加分：只对确有知识主题（或事实核查）的问句生效，
        // 避免"推荐个电影"这类句子也被拉进知识检索。
        boolean factCheck = FACT_CHECK.matcher(text).find();
        boolean knowledgeQuestion = factCheck || QUESTION_ASK.matcher(text).find();
        boolean knowledgeTopic = knowledgeHints().stream().anyMatch(text::contains)
                || DRUG_IMPACT.matcher(text).find();
        if (factCheck || (knowledgeQuestion && knowledgeTopic)) {
            int base = scores.getOrDefault("knowledge.search", 0);
            scores.put("knowledge.search", (int) Math.round(base * 1.35) + 6);
        }
        // 无患者上下文时数据工具降权：问"目标值/怎么测"不应优先去查这位老人的记录。
        if (!PATIENT_CONTEXT.matcher(text).find()) {
            for (String tool : List.of("record.adherence", "record.alerts", "risk.score",
                    "vital.record", "vital.summary", "plan.list")) {
                Integer value = scores.get(tool);
                if (value != null) {
                    scores.put(tool, Math.max(1, (int) Math.round(value * 0.6)));
                }
            }
        }
        // 否定式写操作（"先别转工单""没必要建单""取消刚才那个派单"）不能因为句中出现"转工单"
        // 就被路由到建单工具；写操作误触发比其他误判代价高得多
        if (NEGATED_ACTION.matcher(text).find()) {
            scores.remove("workorder.create");
        }
        return scores;
    }

    /**
     * 未命中显式意图时的兜底路由：按分数取最相关的工具。
     * <p>
     * 只取 2 个：一类问题通常落在"现状 + 原因"两个工具上，再多就变成数据罗列。
     * 返回空列表表示确实没有可路由的工具，交给角色或页面兜底。
     */
    public static List<String> ranked(String question) {
        return ranked(question, 2);
    }

    public static List<String> ranked(String question, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        Map<String, Integer> scores = scores(question);
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(scores.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
        // 知识问句达到知识最低分时置顶：目标值/测量方法/病因解释优先于数据工具。
        // 该阈值只约束知识冲突，不改变普通口语低分兜底（见 KNOWLEDGE_MIN_SCORE 注释）。
        String text = normalize(question);
        boolean knowledgeQuestion = FACT_CHECK.matcher(text).find()
                || QUESTION_ASK.matcher(text).find();
        Integer knowledgeScore = scores.get("knowledge.search");
        if (knowledgeQuestion && knowledgeScore != null && knowledgeScore >= KNOWLEDGE_MIN_SCORE) {
            sorted.sort(Comparator.comparing(
                    (Map.Entry<String, Integer> entry) -> !"knowledge.search".equals(entry.getKey())));
        }
        return sorted.stream()
                .limit(limit)
                .map(Map.Entry::getKey)
                .toList();
    }

    /**
     * 问法太笼统时先追问一句。
     * <p>
     * 例如「她最近怎么样」既可能是问服药，也可能是问风险。这类问题无论取哪套数据回答，
     * 都有一半概率答非所问；先说清楚"您想看哪一块"，比端上六套数据更接近真人对话。
     *
     * @return 需要澄清时的问句；意图已经明确或问题与照护无关时返回 null
     */
    public static String clarify(String question) {
        String text = normalize(question);
        if (text.isEmpty() || isOutOfScopeNormalized(text) || NEGATED_LOOKUP.matcher(text).find()) {
            return null;
        }
        if (!tools(question).isEmpty() || !ranked(question).isEmpty()) {
            return null;
        }
        if (VAGUE_CHECKIN.stream().noneMatch(text::contains)) {
            return null;
        }
        return "您是想了解她的服药情况，还是整体风险与异常？";
    }

    /**
     * 是否在要求写操作。
     * <p>只凭动词判断，不要求已命中具体工具：用于「写意图但缺参」时先追问，
     * 禁止顺着角色/页面兜底去查依从率、预警等读数。</p>
     */
    public static boolean writeIntent(String question) {
        String text = normalize(question);
        if (text.isEmpty() || isOutOfScopeNormalized(text) || NEGATED_LOOKUP.matcher(text).find()) {
            return false;
        }
        if (!containsAny(text, WRITE_VERBS)) {
            return false;
        }
        // 「能否/是否…加入用药计划」是可行性咨询，不是委托；带「帮我加」才算让我做
        boolean consultOnly = containsAny(text, CONSULT_MARKERS)
                && !containsAny(text, ADD_REQUEST_MARKERS);
        return !consultOnly;
    }

    /** 会真正改数据的工具：命中这些才把缺参交给执行层追问，普通读工具不放行 */
    private static final Set<String> WRITE_TOOLS = Set.of(
            "plan.create", "plan.update", "plan.delete", "workflow.medicationSetup",
            "elder.profile.update", "device.bind", "device.unbind", "device.restart",
            "device.calibrate", "family.unbind.request", "workorder.create", "alert.confirm",
            "alert.dismiss", "sos.ack", "task.create", "reminder.send");

    /**
     * 写意图缺参时的追问话术；不需要拦截时返回 {@code null}。
     * <p>只有命中写工具才放行给执行层按参数追问；命中读工具不算「能做」，
     * 否则「把阿司匹林加入我的药里」会因顺带查到计划清单而被放过去。</p>
     */
    public static String writeIntentClarify(String question) {
        if (!writeIntent(question)) {
            return null;
        }
        if (tools(question).stream().anyMatch(WRITE_TOOLS::contains)) {
            return null;
        }
        String text = normalize(question);
        if (containsAny(text, MED_FORM_WORDS)) {
            return "我可以帮您添加用药提醒。这条提醒还没有创建，需要先确认三项："
                    + "药品通用名（如「感冒清热颗粒」）、单次剂量（如「1 包」）、"
                    + "服用时间（如「明天 09:00」）。";
        }
        return "我可以帮您处理这项操作。目前还没有执行，需要先确认：要做的具体事情、涉及谁、什么时候。";
    }

    /** 澄清时给前端的候选问法，帮助家属一句话把问题问清楚 */
    public static List<String> clarifySuggestions() {
        return List.of("她今天的服药情况怎么样？", "帮我评估一下她的风险");
    }

    /**
     * 是否属于"应当拒答并建议就医"的问题。
     * 只做词面判断，命中即拒答；目的是守住边界，而不是做医学语义理解。
     */
    public static boolean outOfScope(String question) {
        return isOutOfScopeNormalized(normalize(question));
    }

    /**
     * 问题是否与本系统能回答的照护话题完全无关，例如「今天天气如何」「帮我写首诗」。
     * <p>
     * 判定条件：没命中任何照护意图，也没提到老人姓名或「她/奶奶/我妈」这类称呼。
     * 这类问题拿老人的用药、风险数据硬答就是答非所问，编排层应直接回「不知道」，
     * 而不是用页面或综合体检兜底。
     */
    public static boolean unrelated(String question, String elderName) {
        String text = normalize(question);
        if (text.isEmpty() || !tools(question).isEmpty()) {
            return false;
        }
        if (elderName != null) {
            String name = normalize(elderName);
            if (!name.isEmpty() && text.contains(name)) {
                return false;
            }
        }
        return !ELDER_REFERENCE.matcher(text).find()
                && ELDER_CALLS.stream().noneMatch(text::contains)
                && CARE_HINTS.stream().noneMatch(text::contains)
                && knowledgeHints().stream().noneMatch(text::contains);
    }

    /**
     * 用户是否明确要求"不要查"。
     * 编排层据此直接回一句确认，既不取数也不兜底——否则「不用查病历了」会被当成
     * 未命中意图，进而走综合体检把全套数据又拉一遍。
     */
    public static boolean negatedLookup(String question) {
        return NEGATED_LOOKUP.matcher(normalize(question)).find();
    }

    /** 命中具体意图时返回工具列表；未命中返回空列表。越界问题一律不取数。 */
    public static List<String> tools(String question) {
        String text = normalize(question);
        if (text.isEmpty() || isOutOfScopeNormalized(text)) {
            return List.of();
        }
        // 用户明确说不查：不取任何数据，由编排层回一句确认
        if (NEGATED_LOOKUP.matcher(text).find()) {
            return List.of();
        }

        // 知识问句/事实核查优先于记录类工具：先识别问句，再决定是否允许写记录。
        boolean factCheck = FACT_CHECK.matcher(text).find();
        boolean knowledgeQuestion = factCheck || QUESTION_ASK.matcher(text).find();

        boolean negated = NEGATED_ACTION.matcher(text).find();
        boolean action = !negated && containsAny(text, "转工单", "派单", "转社区", "建工单", "创建工单",
                "转给社区", "安排网格员", "安排社区", "通知社区");
        // 调整提醒时间：用户说「把 X 改到早上 8 点」时属于写操作，必须走待确认
        // 但「不是要改提醒，是问几点吃药」是在澄清意图，不能因为出现"改提醒"就规划写操作
        boolean remindNegated = containsAny(text, "不是要改", "不是改", "不是要调", "不是要调整",
                "不用改", "不要改", "别改", "不用调", "不要调", "别调");
        boolean remindUpdate = !remindNegated && containsAny(text, "提醒时间", "改提醒", "调整提醒",
                "改到", "调到", "改成", "换个时间")
                && containsAny(text, "点", "提醒", "闹钟", "时间");
        // 通知家属：与「通知社区」区分开，前者发给绑定家属，后者是转工单
        boolean familyNotify = containsAny(text, "通知家属", "告诉家属", "通知家人", "告诉家人",
                "提醒家属", "提醒家人", "发消息给家属", "给家属发");

        // 计划：把"提醒/闹钟/用药方案/吃几次"这类计划语境也算进来。
        // "药盒"只在非设备语境下算计划，否则"药盒连不上网"会多查一次计划。
        boolean pillboxAsPlan = text.contains("药盒")
                && !containsAny(text, "连不上", "离线", "在线", "电量", "没电", "多少电", "掉线",
                "故障", "状态", "充电");
        boolean plans = containsAny(text, "计划", "吃什么", "用药时间", "几点吃", "药品",
                "提醒", "闹钟", "定时", "用药方案", "用药安排", "服药时间", "吃几次", "吃多少",
                "几种药", "剂量表", "换药", "停药", "哪些药", "什么药", "每天吃几次",
                // 计划对比/是否变更：问的是清单本身，不能落到周报或风险
                "和上周一样", "和之前一样", "和上次一样", "和原来一样", "药一样吗",
                "药有没有变", "药变了吗", "还是原来的药") || pillboxAsPlan
                || DRUG_LIST_ASK.matcher(text).find();

        // 位置：先判时间/提醒语境，"提醒设在哪几个点"不是位置问题
        boolean planTimeTalk = containsAny(text, "提醒", "闹钟", "定时", "几点", "服药时间", "用药时间");
        // "病历在哪看""档案在哪个页面"问的是入口，不是老人的位置
        boolean docTalk = containsAny(text, "病历", "档案", "病史", "报告");
        boolean location = !docTalk && (containsAny(text, "去哪", "去了哪", "去过", "位置", "定位", "轨迹",
                "外出", "离家", "活动范围", "出去", "出门", "走丢", "走失", "没回家", "找不到人",
                "在哪儿", "在什么地方", "什么地方", "在家", "回家了吗", "在不在家", "到哪了")
                || (text.contains("在哪") && !planTimeTalk));

        // 剂量校验：问的是"这个量行不行"，不是"这药治什么"，所以与知识库分开走。
        // "能不能吃这个药"属于安全性询问，也归到剂量校验（给提示，不给处方）。
        boolean feasibility = MED_FEASIBILITY.matcher(text).find();
        // 过敏史与肾功能是病历字段，词表里也有"过敏""肾功能"，
        // 不问"能不能吃/要不要减量"时不能算剂量问题，否则"她对什么过敏"会去查剂量。
        boolean drugAllergyTalk = containsAny(text, "这药", "这个药", "这种药", "该药", "药品",
                "药物过敏", "过敏反应", "会不会过敏");
        boolean allergyHistory = ALLERGY_HISTORY.matcher(text).find() && !drugAllergyTalk;
        boolean renalTestAsk = containsAny(text, "查肾功能", "查肝肾功能", "肾功能检查",
                "要不要查肾", "需要查肾", "肾功能要不要查");
        boolean vitalsAsk = !feasibility && !renalTestAsk
                && containsAny(text, "肾功能", "肝功能", "肌酐", "egfr", "体重", "肝功", "肾功",
                "肝不好", "肾不好");
        boolean dose = feasibility || DOSE_PATTERN.matcher(text).find()
                || containsAny(text, "剂量", "几片", "几粒", "多少毫克", "多少mg", "加量", "减量",
                "超量", "过量", "慎用", "医嘱", "半片")
                || (!allergyHistory && !vitalsAsk && !renalTestAsk
                && containsAny(text, "过敏", "肾功能", "肝功能", "肌酐", "egfr"));

        // 病历：只回答"档案里记录了什么"，与剂量校验互不替代
        boolean medicalRecord = (allergyHistory || vitalsAsk
                || HISTORY_ASK.matcher(text).find()
                || PAST_ILLNESS.matcher(text).find()
                || HAS_DISEASE_ASK.matcher(text).find()
                || DISEASE_DURATION.matcher(text).find()
                || RECORD_DIAGNOSIS.matcher(text).find()
                || REASON_ASK.matcher(text).find()
                || containsAny(text, "病史", "病历", "既往", "得过", "生过", "患过", "患有",
                "手术史", "做过什么手术"))
                && !EFFICACY_ASK.matcher(text).find();

        // 过敏忌口问的是"吃什么食物"，不是用药清单
        if (allergyHistory) {
            plans = false;
        }

        // 依从分强弱两档：显式服药事实（吃了/漏了/按时）直接算；
        // "药 + 吃"这类邻近模式是弱信号，一旦同句还在问计划或剂量
        // （"一天吃几次药""吃两片行不行"），就说明问的不是服药记录，抑制掉。
        // 整句在说吃饭（且没提药）时，"吃了/吃过"不算服药证据
        boolean mealTalk = MEAL.matcher(text).find() && !text.contains("药");
        // "吃过什么药"里的"吃过"问的是清单，不是"吃过了"这个事实
        boolean drugList = DRUG_LIST_ASK.matcher(text).find();
        // "吃降压药是因为什么病"里的"吃"是陈述在用的药，不是服药事实
        boolean reasonAsk = REASON_ASK.matcher(text).find();
        boolean strongTaken = !mealTalk && !drugList && !reasonAsk
                && containsAny(text, "吃了", "吃过", "吃没吃", "按时", "漏服",
                "漏吃", "漏了", "没吃", "忘记", "忘了", "忘吃", "依从", "服药情况", "用药情况",
                "落下", "服过", "用过了", "停药了", "停药过", "换药了", "药停了",
                "吃了没有", "有没有吃", "漏没漏", "按时吃", "服药记录", "用药记录");
        boolean weakTaken = !mealTalk && !drugList && !reasonAsk && (MED_TAKEN.matcher(text).find()
                || containsAny(text, "吃药", "服药", "用过药"));
        // 对比类问法（"这周比上周好还是差"）既要周报，也要依从率，缺一项就只能拿单个数字硬比
        boolean comparison = containsAny(text, "比上周", "和上周比", "比这周", "好还是差",
                "有没有好转", "变好", "变差", "上周和这周");
        // 药物相互作用/同服问题问的是知识，不是这位老人的服药记录；
        // "药 + 一起吃"会被弱服药信号误判成依从查询，这里显式抑制。
        boolean drugInteractionAsk = containsAny(text, "一起吃", "同服", "合用", "相互作用",
                "能不能一起", "能和", "配着吃", "混着吃", "间隔", "相克", "冲突")
                || DRUG_IMPACT.matcher(text).find();
        // 同服问题默认只查知识；但用户明确说"吃药/服药/用药"时，可能是在问这位老人正在吃的药，
        // 保留依从工具，避免把多轮承接场景误砍成纯科普。
        boolean explicitTakenWord = containsAny(text, "吃药", "服药", "用药");
        // 新增用药：动作词 + 剂型词；「加入/加到」类还需用药语境词，避免「把药放进抽屉」误判。
        // 必须先于依从率判定：「加入…用药」是建计划，不能因为句中有「用药」就顺带查依从率。
        // 咨询式提问（「能否直接加入用药计划？」）问的是能不能这么做，不是让我去做。
        // 请求词必须贴着「加」这个动作（帮我加/帮我把/麻烦加），
        // 否则「给我一个肯定答案，能否加入用药计划」会被误当成委托。
        boolean addRequest = containsAny(text, ADD_REQUEST_MARKERS);
        boolean consultOnlyAdd = !addRequest && containsAny(text, CONSULT_MARKERS);
        boolean planCreate = !consultOnlyAdd
                && (containsAny(text, PLAN_CREATE_VERBS)
                || (containsAny(text, PLAN_INSERT_VERBS) && containsAny(text, PLAN_TARGET_WORDS)))
                && containsAny(text, MED_FORM_WORDS)
                && !containsAny(text, "停", "删", "去掉", "不吃", "取消", "任务", "待办");
        // 多步编排：同时要计划、剂次/应服和提醒，才走一条龙；否则仍走单步 plan.create
        boolean workflowMedicationAsk = containsAny(text, "计划", "方案")
                && containsAny(text, "生成", "补齐", "排好", "安排", "一起", "一并", "顺便", "建好", "编排")
                && containsAny(text, "提醒", "剂次", "应服");
        if (workflowMedicationAsk) {
            planCreate = false;
        }
        boolean specificMedicationReference = containsAny(text, "这药", "这个药", "这种药", "该药",
                "她的药", "她吃的药", "正在吃的药", "目前的药");
        boolean suppressAdherenceForInteraction = drugInteractionAsk
                && !explicitTakenWord && !specificMedicationReference;
        boolean adherence = !feasibility && !suppressAdherenceForInteraction && !planCreate
                && (comparison || strongTaken || (weakTaken && !plans && !dose));

        boolean risk = containsAny(text, "风险", "预测", "评分", "评估", "危险", "稳定", "趋势",
                "高危", "恶化", "加重", "会不会忘", "又忘", "排序", "要不要紧")
                || (text.contains("状态") && !containsAny(text, "设备", "手环", "药盒", "在线", "离线"));

        boolean sos = containsAny(text, "呼救", "sos", "紧急", "报警", "联系不上");

        // 跌倒/摔倒只有在问病情时才走预警；问"怎么护理"走知识库
        boolean injury = containsAny(text, "摔倒", "跌倒", "摔了", "摔过", "摔一跤", "摔跤")
                && !containsAny(text, "护理", "怎么", "如何", "预防", "注意", "科普");
        boolean alerts = injury || BLOOD_PRESSURE.matcher(text).find()
                || containsAny(text, "预警", "异常", "不适", "不舒服", "情绪", "心情",
                "关注", "难受", "不对劲", "血糖", "体温", "心率", "发烧", "发热", "疼痛",
                "腹泻", "呕吐", "头晕", "没精神", "乏力", "嗜睡", "没力气",
                "睡", "失眠", "胃口", "食欲", "吃不下", "吃得少",
                "身体怎么样", "最近好吗", "有没有事");

        boolean profile = containsAny(text, "年龄", "电话", "档案", "基本信息", "多大", "叫什么", "住址");

        boolean knowledge = knowledgeHints().stream().anyMatch(text::contains)
                || DRUG_IMPACT.matcher(text).find()
                || factCheck
                || (allergyHistory && containsAny(text, "不能吃", "忌口", "避免", "别吃"));

        boolean weekly = containsAny(text, "周报", "一周", "近7天", "近七天", "七天", "这周", "本周",
                "上周", "上星期", "上个月", "月报", "月度", "周总结", "月总结", "健康总结",
                "近30天", "近一个月", "近两周", "最近一周", "这周表现");
        weekly = weekly || comparison;

        // 药盒既可能是计划载体，也可能是设备：只有谈到连接/电量/状态才走设备
        boolean device = containsAny(text, "设备", "手环", "电量", "离线", "在线", "没电", "多少电",
                "掉线", "连不上", "断网", "没信号", "充电", "关机", "重启", "故障",
                "连接正常", "有没有电", "还有多少电")
                || (text.contains("药盒")
                && containsAny(text, "离线", "在线", "电量", "没电", "多少电", "连不上", "掉线",
                "状态", "故障", "充电"));

        // 照片取证：家属最常问的是"说吃了，照片对得上吗"
        boolean evidence = containsAny(text, "照片", "拍照", "拍张", "拍个", "图片", "核验",
                "对不上", "吃错", "拍的照片", "截图", "录像", "拍了没", "照片发");

        // 照护任务：把「提醒我 / 安排」+ 具体事情识别为待办，而不是一次性提醒
        boolean taskCreate = containsAny(text, "提醒我", "记得", "别忘了", "建个任务", "加个任务",
                "安排", "待办")
                && containsAny(text, "复诊", "医院", "看病", "体检", "买药", "购药", "开药",
                "测量", "血压", "血糖", "带她", "带他", "挂号");
        boolean taskList = containsAny(text, "待办", "任务清单", "还有哪些任务", "没完成的任务",
                "有哪些任务", "任务列表", "照护任务", "任务没完成", "任务还没");
        boolean taskComplete = containsAny(text, "任务完成", "任务做完了", "待办完成", "已完成",
                "做完了", "办好了", "复诊回来了", "任务清掉");
        // 趋势洞察：问「变化 / 趋势 / 比上周」，而不是某一天的快照
        boolean trend = containsAny(text, "趋势", "变化", "变好", "变差", "好转", "恶化", "环比",
                "比上周", "比这周", "在往哪走", "有没有改善")
                || (containsAny(text, "最近一周", "这周", "近7天", "近七天")
                && containsAny(text, "依从", "风险", "漏服"));
        // 体征录入：类型词 + 数字 + 记录动词（或患者上下文），且不是知识问句。
        // 「血糖 3.2 第一步做什么」「120/80 以下对吗」不能被当成录入。
        boolean vitalRecord = containsAny(text, "血压", "血糖", "心率", "心跳", "血氧", "体重")
                && java.util.regex.Pattern.compile("\\d").matcher(text).find()
                && (RECORD_COMMAND.matcher(text).find() || PATIENT_CONTEXT.matcher(text).find())
                && !knowledgeQuestion
                && !containsAny(text, "正常", "偏高", "偏低", "多少", "标准", "范围", "怎么",
                "为什么", "怎么办", "第一步", "急救", "危险", "要不要", "是否", "目标", "规定",
                "需要", "用不用", "去不去");
        boolean planReview = containsAny(text, "相互作用", "能一起吃", "冲突", "用药方案", "配伍",
                "相克", "重复用药", "一起吃吗");

        // ---- 老人档案与设备运维 ----
        // 档案编辑必须同时有修改动词和字段名，避免「电话多少」被当成写操作
        boolean elderProfileUpdateAsk = containsAny(text, "改成", "改为", "修改", "换成", "更新", "设为")
                && containsAny(text, "电话", "手机号", "住址", "地址", "紧急联系人");
        boolean deviceMention = containsAny(text, "设备", "药盒", "手环", "盒子");
        boolean deviceBindAsk = deviceMention
                && containsAny(text, "绑定", "配上", "接入", "添加一台", "加一台");
        boolean deviceUnbindAsk = deviceMention
                && containsAny(text, "解绑", "移除设备", "断开绑定", "解除绑定");
        boolean deviceRestartAsk = deviceMention && containsAny(text, "重启", "重新启动", "关机重启");
        boolean deviceCalibrateAsk = deviceMention && containsAny(text, "校准", "调零", "校准一下");

        // ---- 家庭端页面能力：问什么就调对应页面的取数 ----
        // 应服看板：问"这几天该吃几顿、漏了几顿"，与计划（以后怎么吃）分开
        boolean doseBoardAsk = containsAny(text, "应服", "该吃几顿", "漏了几顿", "服药看板",
                "服药日历", "今天还有哪顿", "今天哪顿没吃");
        boolean recordListAsk = containsAny(text, "记录列表", "服药记录", "用药记录", "记录明细",
                "最近记录", "有哪些记录", "吃药的记录");
        // 体征汇总：有类型词但没有具体数值，问的是"最近怎么样"而不是"记录一次"
        boolean vitalSummaryAsk = !vitalRecord
                && containsAny(text, "血压", "血糖", "心率", "血氧", "体重", "体征")
                && containsAny(text, "最近", "趋势", "怎么样", "控制", "平均", "最高", "最低",
                "汇总", "稳定", "波动", "记录");
        // 复诊：排除"提醒我复诊"这类建待办的说法，交给 task.create
        boolean followupAsk = containsAny(text, "复诊", "随访", "挂号", "去医院", "看病")
                && !containsAny(text, "提醒我", "别忘了", "建个任务", "加个任务", "待办");
        // 复诊详情：问某一次的具体安排，与「最近有什么复诊」分开
        boolean followupRescheduleAsk = containsAny(text, "改期", "复诊改到", "复诊换到",
                "复诊推迟", "推迟复诊", "复诊提前", "提前复诊", "把复诊改")
                && containsAny(text, "复诊", "复查", "随访");
        boolean followupCompleteAsk = containsAny(text, "复诊完", "复诊结束", "已经复诊",
                "复诊回来了", "复诊做完了", "复诊看完了", "记录复诊结论", "补记复诊结论");
        // 取消/恢复是状态写操作，和「这次复诊几点」这类详情问法分开
        // 「取消复诊提醒」是改提醒，不是取消复诊；这类说法不能落到状态写操作上
        boolean followupReminderTalk = containsAny(text, "复诊提醒", "提醒复诊", "随访提醒", "复诊闹钟");
        boolean followupCancelAsk = !followupCompleteAsk && !followupReminderTalk
                && containsAny(text, "复诊", "随访", "复查")
                && (containsAny(text, "取消复诊", "复诊取消", "取消这次复诊", "取消这条复诊",
                "取消随访", "不去了", "不复诊了", "不复查了")
                || containsAny(text, "取消", "撤销"));
        boolean followupRestoreAsk = !followupReminderTalk
                && (containsAny(text, "恢复复诊", "复诊恢复", "恢复这次复诊",
                "恢复这条复诊", "恢复随访", "把复诊恢复", "重新安排复诊", "重新约复诊")
                || (containsAny(text, "恢复", "重新启用") && containsAny(text, "复诊", "随访", "复查")));
        // 新建复诊：「安排下周三去心内科复诊」是写操作，不应落到 task.create 或 followup.list。
        // 但「复诊安排在哪天」仍是查询，必须排除疑问词，否则语音会把问日程当成建日程。
        boolean followupCreateAsk = !followupRescheduleAsk && !followupCompleteAsk
                && !followupCancelAsk && !followupRestoreAsk
                && containsAny(text, "安排", "新建", "预约", "约个", "约一下", "约复诊", "约复查", "挂号")
                && containsAny(text, "复诊", "复查", "随访")
                && !containsAny(text, "提醒我", "别忘了", "建个任务", "加个任务", "待办",
                "重新安排", "恢复", "哪", "什么时候", "几点", "多久", "准备");
        if (followupCreateAsk) {
            taskCreate = false;
            followupAsk = false;
        }
        // 补记服药：语音里常说「把早上的药补记成吃了」；补记复诊结论不在此列
        boolean doseMarkAsk = !followupCompleteAsk
                && containsAny(text, "补记", "补登", "补录", "补一下", "记成吃了", "记成跳过")
                && containsAny(text, "药", "吃药", "服药", "吃了", "跳过", "漏服");
        // 用户要补记结果，不该再拿依从率概括一遍
        if (doseMarkAsk) {
            adherence = false;
        }
        boolean followupDetailAsk = !followupRescheduleAsk && !followupCompleteAsk
                && !followupCancelAsk && !followupRestoreAsk
                && containsAny(text, "复诊详情", "这条复诊", "这次复诊",
                "复诊安排详情", "复诊要准备什么", "复诊要做什么检查", "复诊结论", "复诊要注意什么");
        // 报告转待办：从报告/复查语境出发，落到可跟踪任务
        boolean caseTaskAsk = containsAny(text, "报告", "检查", "病历", "档案", "复查")
                && containsAny(text, "转成待办", "加到待办", "建个待办", "创建待办",
                "转待办", "记个待办", "帮我记", "提醒我");
        // 单条服药记录详情：从记录页打开某条后的「这条记录」
        boolean recordDetailAsk = containsAny(text, "这条记录", "这次记录", "这条语音", "这次语音",
                "语音内容", "她说了什么", "他说了什么", "她说了啥", "记录详情", "这条上报", "这次上报");
        boolean reminderSendAsk = containsAny(text, "提醒她", "提醒他", "提醒老人", "催她", "催他",
                "叫她吃", "让他吃", "发个提醒", "提醒一下")
                && containsAny(text, "药", "吃", "服");
        boolean reminderListAsk = containsAny(text, "提醒记录", "发过提醒", "提醒过她", "提醒过",
                "回执");
        // 库存问法分两类：问「每种还剩多少」要全量总览，问「快没药/要不要补」才只列低库存
        boolean stockDetailAsk = containsAny(text, "剩多少", "剩下", "还剩", "还有多少", "余量",
                "够吃几天", "能吃几天", "能吃到");
        boolean lowStockAsk = containsAny(text, "快没药", "药快没", "不够吃", "快吃完",
                "补药", "买药", "低库存");
        boolean stockAsk = !stockDetailAsk && (containsAny(text, "库存", "够不够吃", "药够", "够吃", "还够")
                || lowStockAsk);
        // 通知收件箱：与"通知家属/社区"这类写操作区分
        boolean notifyAsk = containsAny(text, "通知", "消息", "未读", "收件箱")
                && !containsAny(text, "通知家属", "通知家人", "通知社区", "发消息给家属");
        boolean membersAsk = containsAny(text, "谁在照护", "家庭成员", "家属成员", "绑定了几个人",
                "主联系人", "还有谁", "照护的人");
        // 老人端「一键报平安」的家属侧回看
        boolean checkinAsk = containsAny(text, "报平安", "打卡", "签到");
        boolean sosAck = containsAny(text, "呼救", "sos")
                && containsAny(text, "知晓", "知道了", "已处理", "处理一下", "标记", "处理掉");
        // 巡检预警：与记录里的"异常预警"分开，前者是主动巡检生成的待办清单
        boolean alertStatusAsk = containsAny(text, "了吗", "处理过", "有没有处理", "预警状态");
        boolean alertListAsk = containsAny(text, "巡检预警", "待处理预警", "待确认预警",
                "预警记录", "预警列表", "预警处理了吗", "预警有哪些")
                || (alertStatusAsk && text.contains("预警"));
        boolean alertConfirmAsk = !alertStatusAsk && containsAny(text, "确认预警", "确认这条预警",
                "确认一下预警", "帮我处理预警", "请处理预警", "处理一下预警",
                "处理这条预警", "把预警转工单", "预警转社区");
        boolean alertDismissAsk = !alertStatusAsk && containsAny(text, "忽略预警", "忽略这条预警",
                "预警不用管", "不处理预警");
        // 改剂量/停药/删药：与"改提醒时间"分开，否则会把"改到8点"误判成改剂量
        boolean planUpdateAsk = !remindUpdate
                && ((containsAny(text, "改成", "改为", "调到", "调成")
                && containsAny(text, "每次", "剂量", "片", "粒", "袋", "毫升", "ml", "停用"))
                || (containsAny(text, "停用", "停了", "不吃了", "删掉", "删除", "去掉")
                && containsAny(text, "药", "片", "粒", "袋", "丸", "胶囊", "冲剂")));
        // 第二批：病历、照护者评估、就医随身包、围栏、通知设置、绑定码
        boolean caseAsk = containsAny(text, "病历", "病例", "检查报告", "出院小结", "化验单", "档案")
                && !containsAny(text, "上传", "删除", "删掉");
        // 报告解读：问「怎么看/是什么意思/该问医生什么」，与「有哪些报告」分开
        boolean caseExplainAsk = containsAny(text, "报告", "检查结果", "化验单", "出院小结", "病历", "档案")
                && containsAny(text, "怎么看", "解读", "什么意思", "说明什么", "要注意什么",
                "有什么问题", "有问题吗", "该问医生", "问医生什么");
        // 报告前后对比：问「比上次怎么样/变化大吗」，与解读、列表分开
        boolean caseTrendAsk = containsAny(text, "比上次", "和上次比", "跟上次比", "对比", "比较",
                "变化", "趋势", "好转", "改善", "前后")
                && containsAny(text, "报告", "指标", "化验", "检查结果", "检查单");
        // 按报告类型找历史档案：「上次的血脂报告在哪」「最近有没有肝功能报告」
        boolean caseTypeAsk = !caseExplainAsk && !caseTrendAsk && !caseTaskAsk
                && containsAny(text, "血脂", "血糖", "肝功能", "肾功能", "血常规", "尿常规",
                "心电图", "影像", "CT", "B超", "化验")
                && containsAny(text, "报告", "检查单", "检查结果")
                && containsAny(text, "上次", "最近", "之前", "有没有", "有哪些", "哪份",
                "找一下", "找找", "查一下", "查查", "帮我查", "在哪", "调出");
        // 「解读血脂和肝功能报告」里的指标名会被病历/剂量正则误当成问老人病史，
        // 报告解读/对比/按类型检索只看档案，不再顺手查既往病史与剂量
        if (caseExplainAsk || caseTrendAsk || caseTypeAsk) {
            medicalRecord = false;
            dose = false;
            vitalsAsk = false;
        }
        // 「指标有什么变化」问的是报告，不该再触发服药依从趋势
        if (caseTrendAsk) {
            trend = false;
        }
        boolean caregiverAsk = containsAny(text, "照护压力", "负担", "累不累", "喘息", "压力评估",
                "照护评估");
        boolean travelAsk = containsAny(text, "随身包", "就医摘要")
                || (containsAny(text, "带什么", "要带", "需要带")
                && containsAny(text, "医院", "看病", "就诊", "复诊"));
        // 围栏配置与"今天有没有离开活动范围"是两件事：
        // 「把围栏半径设成 500 米」是写操作，「围栏设置在哪」才是查询。
        boolean geofenceSaveAsk = containsAny(text, "围栏", "活动范围")
                && containsAny(text, "设置", "设成", "设为", "设定", "调整", "改成", "改到",
                "扩大", "缩小", "半径")
                && !containsAny(text, "在哪", "多大", "多少", "范围是", "设置在哪", "是什么");
        boolean geofenceAsk = !geofenceSaveAsk && (containsAny(text, "围栏")
                || (containsAny(text, "活动范围")
                && containsAny(text, "设", "配置", "半径", "多大", "在哪", "范围是"))
                || (containsAny(text, "越界", "离开家")
                && containsAny(text, "提醒", "会", "设置")));
        boolean notifyPrefAsk = containsAny(text, "通知设置", "免打扰", "静音", "推送渠道", "通知渠道");
        boolean notifyPrefUpdate = containsAny(text, "设成", "改成", "设为", "设置为", "关闭", "开启",
                "打开", "调整成")
                && containsAny(text, "免打扰", "通知", "静音", "推送");
        // 绑定/解绑/成员设置：以前这些动作只能在家属端页面点，智能体接不住
        // 带 6 位数字（绑定码）且提到绑定，才按「去绑定」处理；否则只是查看绑定码
        boolean familyBindAsk = !deviceBindAsk && !deviceUnbindAsk
                && (containsAny(text, "绑定老人", "绑定新老人", "加入共同照护",
                "申请绑定", "用绑定码", "凭绑定码")
                || (text.contains("绑定") && java.util.regex.Pattern.compile("\\d{4,}").matcher(text).find()));
        boolean bindCodeAsk = !familyBindAsk
                && containsAny(text, "绑定码", "邀请码", "邀请家属", "邀请家人");
        boolean familyUnbindCancelAsk = !deviceUnbindAsk
                && containsAny(text, "撤销解绑", "取消解绑", "不解绑了",
                "恢复绑定关系", "恢复绑定");
        boolean familyUnbindAsk = !deviceUnbindAsk && !familyUnbindCancelAsk
                && containsAny(text, "解绑", "解除绑定", "退出家庭", "退出共同照护");
        // 取消某一顿：只动这一剂，不是停用计划，也不是取消复诊/解绑
        boolean doseCancelAsk = !followupCancelAsk && !familyUnbindCancelAsk && !familyUnbindAsk
                && containsAny(text, "取消", "撤掉", "不吃了", "不吃这顿", "这顿不吃", "别吃", "停一顿")
                && (containsAny(text, "药", "冲剂", "颗粒", "片", "粒", "袋", "丸", "胶囊",
                "口服液", "糖浆", "滴剂") || containsAny(text, "这顿", "这一顿", "那顿"))
                && (containsAny(text, "这顿", "这一顿", "那顿", "这一次", "早上", "上午",
                "中午", "下午", "晚上", "点")
                || java.util.regex.Pattern.compile("\\d{1,2}\\s*[点时:：]")
                .matcher(text).find());
        boolean familyPendingAsk = containsAny(text, "绑定申请", "待审批", "谁申请加入",
                "待确认的绑定", "谁要加入");
        boolean familyApproveAsk = containsAny(text, "通过绑定申请", "批准绑定", "同意加入",
                "通过申请");
        boolean familyRejectAsk = containsAny(text, "驳回绑定申请", "拒绝加入", "驳回申请");
        boolean familyRemoveAsk = containsAny(text, "移除家属", "移出家庭", "踢出家庭",
                "移除成员");
        boolean familyTransferAsk = containsAny(text, "转让主联系人", "主联系人转给",
                "主联系人换成");
        // 「今天谁值班」是查询，不能因为出现「值班」就当成改成员设置
        boolean familyMemberUpdateAsk = !familyTransferAsk
                && (containsAny(text, "设为只读", "设成只读", "设成可写", "改成只读",
                "调整成员", "成员角色改成", "成员角色设为", "优先级调到", "优先级改成")
                || (text.contains("值班") && containsAny(text, "安排", "设置", "改成",
                "设为", "调整", "让", "排班")));
        boolean careNoteWriteAsk = containsAny(text, "交班", "交接班")
                && containsAny(text, "记", "写", "留", "加", "新增", "补充");
        boolean familyMessageHistoryAsk = containsAny(text, "留言记录", "发过留言", "留过什么",
                "留言读了吗", "留言看了吗");
        boolean familyMessageWriteAsk = !familyMessageHistoryAsk
                && containsAny(text, "给老人留言", "给奶奶留言", "给爷爷留言", "给妈留言",
                "给爸留言", "给她留言", "给他留言", "捎句话", "带句话", "留句话",
                "帮我留言", "帮我留句话");
        boolean notifyTestAsk = containsAny(text, "测试通知", "发条测试", "测试一下通知",
                "通知能收到吗");
        boolean notifyRouteAsk = containsAny(text, "通知路由", "路由规则", "推送规则");
        boolean notifyRouteSaveAsk = notifyRouteAsk && containsAny(text, "新增", "添加", "配置",
                "设置", "新建", "改成", "创建");
        boolean notifyRouteDeleteAsk = notifyRouteAsk && containsAny(text, "删除", "删掉", "取消");
        boolean notifyDiagnoseAsk = containsAny(text, "通知诊断", "为什么没收到", "没收到通知",
                "收不到通知", "通知没发出去");
        boolean doseMaterializeAsk = containsAny(text, "生成应服", "补生成", "补齐剂次", "生成剂次");
        boolean automationListAsk = containsAny(text, "自动任务", "自动化规则", "自动提醒",
                "定时任务", "我设的自动")
                && !containsAny(text, "删除", "删掉", "暂停", "关闭", "停用", "启用", "恢复");
        boolean automationDeleteAsk = containsAny(text, "删除自动", "删掉自动", "取消自动任务",
                "不要这个自动");
        boolean automationToggleAsk = containsAny(text, "暂停自动", "关闭自动", "停用自动",
                "启用自动", "恢复自动");
        boolean automationCreateAsk = !automationListAsk && !automationDeleteAsk
                && !automationToggleAsk
                && containsAny(text, "每天", "每周", "每星期", "连续")
                && containsAny(text, "提醒我", "提醒一下", "通知家属", "通知家人",
                "建个任务", "加个待办", "自动", "帮我记着");
        boolean familyOverviewAsk = !careNoteWriteAsk
                && containsAny(text, "家庭协作", "交班", "报平安", "紧急联系人", "家庭总览");
        // 问「为什么没收到通知」要的是链路诊断，不是收件箱列表
        if (notifyDiagnoseAsk) {
            notifyAsk = false;
        }
        // 发测试通知时也不该顺手列收件箱
        if (notifyTestAsk) {
            notifyAsk = false;
        }
        // 就医准备编排：不是问"带什么"，而是要把就诊前的事一次性排好
        boolean visitPrepAsk = !followupCreateAsk
                && !followupDetailAsk && !followupRescheduleAsk && !followupCompleteAsk
                && !followupCancelAsk && !followupRestoreAsk
                && containsAny(text, "准备", "安排", "排一下", "带她去医院", "带他去医院",
                "陪她去医院", "陪他去医院", "就医准备")
                && containsAny(text, "复诊", "去医院", "看病", "就诊");
        // 「重新安排复诊」命中的是恢复，不该再顺手建一条 task.create 待办
        if (followupCancelAsk || followupRestoreAsk) {
            taskCreate = false;
        }

        if (!profile && !risk && !adherence && !plans && !sos && !alerts && !action && !knowledge
                && !location && !weekly && !device && !evidence && !dose && !medicalRecord
                && !remindUpdate && !familyNotify && !taskCreate && !taskList && !taskComplete
                && !trend && !vitalRecord && !planReview && !planCreate
                && !doseBoardAsk && !recordListAsk && !vitalSummaryAsk && !followupAsk
                && !reminderSendAsk && !reminderListAsk && !stockAsk && !stockDetailAsk && !notifyAsk
                && !membersAsk && !sosAck && !planUpdateAsk && !doseCancelAsk && !checkinAsk
                && !alertListAsk && !alertConfirmAsk && !alertDismissAsk
                && !caseAsk && !caregiverAsk && !travelAsk && !geofenceAsk && !geofenceSaveAsk
                && !doseMarkAsk && !followupCreateAsk
                && !caseExplainAsk && !caseTrendAsk && !caseTypeAsk
                && !recordDetailAsk && !followupDetailAsk
                && !followupRescheduleAsk && !followupCompleteAsk
                && !followupCancelAsk && !followupRestoreAsk && !caseTaskAsk
                && !notifyPrefAsk && !notifyPrefUpdate && !bindCodeAsk && !visitPrepAsk
                && !familyBindAsk && !familyUnbindAsk && !familyUnbindCancelAsk
                && !familyPendingAsk && !familyApproveAsk && !familyRejectAsk
                && !familyRemoveAsk && !familyTransferAsk && !familyMemberUpdateAsk
                && !careNoteWriteAsk && !familyMessageHistoryAsk && !familyMessageWriteAsk
                && !notifyTestAsk && !notifyRouteAsk && !notifyDiagnoseAsk
                && !doseMaterializeAsk && !familyOverviewAsk
                && !automationListAsk && !automationCreateAsk
                && !automationDeleteAsk && !automationToggleAsk
                && !elderProfileUpdateAsk && !deviceBindAsk && !deviceUnbindAsk
                && !deviceRestartAsk && !deviceCalibrateAsk && !workflowMedicationAsk) {
            return List.of();
        }

        List<String> tools = new ArrayList<>();
        if (profile || action) {
            tools.add("elder.profile");
        }
        if (medicalRecord) {
            tools.add("medical.record");
        }
        if (plans) {
            tools.add("plan.list");
        }
        // 问"有哪些记录/哪顿没吃"时，用户要的是明细，不要再用依从率概括顶掉
        if ((adherence || action) && !recordListAsk && !doseBoardAsk) {
            tools.add("record.adherence");
        }
        if (alerts || action) {
            // 「确认/忽略巡检预警」直接走预警工具，不再顺带查一遍记录里的异常预警
            if (!alertListAsk && !alertConfirmAsk && !alertDismissAsk) {
                tools.add("record.alerts");
            }
        }
        if (risk || action) {
            tools.add("risk.score");
        }
        if (sos) {
            tools.add("sos.pending");
        }
        if (knowledge) {
            tools.add("knowledge.search");
        }
        if (location && !geofenceAsk) {
            tools.add("location.track");
        }
        if (weekly) {
            tools.add("report.weekly");
        }
        if (device) {
            tools.add("device.status");
        }
        if (evidence) {
            tools.add("photo.verify");
        }
        if (dose) {
            tools.add("dose.check");
        }
        if (action) {
            tools.add("workorder.create");
        }
        if (remindUpdate) {
            tools.add("plan.updateRemind");
        }
        if (familyNotify) {
            tools.add("family.notify");
        }
        if (taskCreate && !automationCreateAsk) {
            tools.add("task.create");
        }
        if (taskComplete) {
            tools.add("task.complete");
        }
        if (taskList) {
            tools.add("task.list");
        }
        if (trend) {
            tools.add("trend.insight");
        }
        if (vitalRecord) {
            tools.add("vital.record");
        }
        if (planReview) {
            tools.add("plan.review");
        }
        if (planCreate) {
            tools.add("plan.create");
        }
        if (doseBoardAsk) {
            tools.add("dose.board");
        }
        if (recordListAsk) {
            tools.add("record.list");
        }
        if (vitalSummaryAsk && !caseExplainAsk) {
            tools.add("vital.summary");
        }
        if (followupAsk && !followupDetailAsk && !followupRescheduleAsk && !followupCompleteAsk
                && !followupCancelAsk && !followupRestoreAsk) {
            tools.add("followup.list");
        }
        if (reminderSendAsk) {
            tools.add("reminder.send");
        }
        if (reminderListAsk) {
            tools.add("reminder.list");
        }
        if (stockDetailAsk) {
            tools.add("stock.query");
        }
        if (stockAsk) {
            tools.add("stock.alerts");
        }
        if (notifyAsk && !notifyPrefAsk && !notifyPrefUpdate) {
            tools.add("notify.inbox");
        }
        if (membersAsk) {
            tools.add("family.members");
        }
        if (checkinAsk) {
            tools.add("checkin.list");
        }
        if (sosAck) {
            tools.add("sos.ack");
        }
        if (planUpdateAsk && !doseCancelAsk) {
            tools.add("plan.update");
        }
        if (doseCancelAsk) {
            tools.add("dose.cancel");
        }
        if (caseAsk && !caseExplainAsk && !caseTrendAsk && !caseTypeAsk && !caseTaskAsk) {
            tools.add("case.list");
        }
        if (caseTypeAsk) {
            tools.add("case.list");
        }
        if (caseExplainAsk) {
            tools.add("case.explain");
        }
        if (caseTrendAsk) {
            tools.add("case.trend");
        }
        if (recordDetailAsk) {
            tools.add("record.detail");
        }
        if (followupDetailAsk) {
            tools.add("followup.detail");
        }
        if (followupRescheduleAsk) {
            tools.add("followup.reschedule");
        }
        if (followupCompleteAsk) {
            tools.add("followup.complete");
        }
        if (followupCancelAsk) {
            tools.add("followup.cancel");
        }
        if (followupRestoreAsk) {
            tools.add("followup.restore");
        }
        if (followupCreateAsk) {
            tools.add("followup.create");
        }
        if (doseMarkAsk) {
            tools.add("dose.mark");
        }
        if (caseTaskAsk) {
            tools.add("case.createTask");
        }
        if (caregiverAsk) {
            tools.add("caregiver.history");
        }
        if (travelAsk) {
            tools.add("travel.pack");
        }
        if (geofenceAsk) {
            tools.add("geofence.list");
        }
        if (geofenceSaveAsk) {
            tools.add("geofence.save");
        }
        if (notifyPrefAsk && !notifyPrefUpdate) {
            tools.add("notify.preference");
        }
        if (notifyPrefUpdate) {
            tools.add("notify.preference.update");
        }
        if (bindCodeAsk) {
            tools.add("family.bindcode");
        }
        if (familyBindAsk) {
            tools.add("family.bind");
        }
        if (familyUnbindAsk) {
            tools.add("family.unbind.request");
        }
        if (familyUnbindCancelAsk) {
            tools.add("family.unbind.cancel");
        }
        if (familyPendingAsk) {
            tools.add("family.pendingBindings");
        }
        if (familyApproveAsk) {
            tools.add("family.approve");
        }
        if (familyRejectAsk) {
            tools.add("family.reject");
        }
        if (familyRemoveAsk) {
            tools.add("family.member.remove");
        }
        if (familyTransferAsk) {
            tools.add("family.transferPrimary");
        }
        if (familyMemberUpdateAsk) {
            tools.add("family.member.update");
        }
        if (careNoteWriteAsk) {
            tools.add("care.note.add");
        }
        if (familyMessageHistoryAsk) {
            tools.add("family.messages");
        }
        if (familyMessageWriteAsk) {
            tools.add("family.message.leave");
        }
        if (notifyTestAsk) {
            tools.add("notify.test");
        }
        if (notifyRouteDeleteAsk) {
            tools.add("notify.route.delete");
        } else if (notifyRouteSaveAsk) {
            tools.add("notify.route.save");
        } else if (notifyRouteAsk) {
            tools.add("notify.routes");
        }
        if (notifyDiagnoseAsk) {
            tools.add("notify.diagnose");
        }
        if (doseMaterializeAsk) {
            tools.add("dose.materialize");
        }
        if (familyOverviewAsk) {
            tools.add("family.overview");
        }
        if (automationListAsk) {
            tools.add("automation.list");
        }
        if (automationCreateAsk) {
            tools.add("automation.create");
        }
        if (automationDeleteAsk) {
            tools.add("automation.delete");
        }
        if (automationToggleAsk) {
            tools.add("automation.toggle");
        }
        if (visitPrepAsk) {
            tools.add("care.visitPrep");
        }
        if (alertListAsk) {
            tools.add("alert.list");
        }
        if (alertConfirmAsk) {
            tools.add("alert.confirm");
        }
        if (alertDismissAsk) {
            tools.add("alert.dismiss");
        }
        if (elderProfileUpdateAsk) {
            tools.add("elder.profile.update");
        }
        if (deviceBindAsk) {
            tools.add("device.bind");
        }
        if (deviceUnbindAsk) {
            tools.add("device.unbind");
        }
        if (deviceRestartAsk) {
            tools.add("device.restart");
        }
        if (deviceCalibrateAsk) {
            tools.add("device.calibrate");
        }
        if (workflowMedicationAsk) {
            tools.add("workflow.medicationSetup");
        }
        return tools;
    }

    /** 省略主语的承接词：「那她呢」「还有呢」「继续」 */
    private static final List<String> FOLLOW_UP_WORDS =
            List.of("那", "呢", "继续", "还有", "再", "然后", "接着");

    /**
     * 只换对象/时间的纯指代追问：「那药盒呢」「那上周呢」「那她呢」。
     * <p>
     * 这类句子不带新动作，必须沿用上一轮工具；否则「那上周呢」会被"上周"误路由到周报、
     * 「那药盒呢」会被"药"误路由到计划，答非所问。
     */
    private static final Pattern PURE_REFERENCE_FOLLOW_UP =
            Pattern.compile("^(?:那|还有)?([^，。？！]{1,8})呢$");

    /** 出现这些词说明句子自带新动作或新指标，不能直接沿用上一轮 */
    private static final List<String> REFERENCE_STRONG_WORDS = List.of(
            "去", "到", "查", "看", "吃", "睡", "测", "量", "改", "加", "停", "转", "通知",
            "提醒", "风险", "血压", "血糖", "心率", "体温", "依从", "漏服", "记录", "报告",
            "计划", "病历", "轨迹", "位置", "电量", "离线", "呼救", "异常", "预警",
            "副作用", "禁忌", "相互作用", "饭前", "饭后", "护理", "原理", "药效", "症状", "说明",
            "怎么", "为什么", "多少", "几点", "有没有", "是否", "帮");

    public static boolean pureReferenceFollowUp(String question) {
        String text = normalize(question);
        var matcher = PURE_REFERENCE_FOLLOW_UP.matcher(text);
        if (!matcher.matches()) {
            return false;
        }
        String reference = matcher.group(1);
        return REFERENCE_STRONG_WORDS.stream().noneMatch(reference::contains);
    }

    /** 承接句最长这么多字；再长说明它自己带了主语和意图，不该沿用上一轮 */
    private static final int FOLLOW_UP_MAX_LENGTH = 12;

    /**
     * 解释型追问：「为什么」「什么意思」「详细说说」。
     * <p>
     * 这类问句没有主语，指代的是上一轮结论，必须沿用上一轮的工具与历史才答得出来；
     * 早先只认「那/呢/继续」等承接词，家属追问一句「为什么」就被判成搜不到，
     * 表现为智能体完全看不见刚聊过的上下文。
     */
    private static final List<String> EXPLAIN_FOLLOW_UP_WORDS = List.of(
            "为什么", "为啥", "怎么回事", "怎么会", "什么意思", "啥意思",
            "说明白", "详细", "具体", "展开", "解释");

    /** 解释型追问最多这么多字；再长说明它自带新对象，按独立问题处理 */
    private static final int EXPLAIN_FOLLOW_UP_MAX_LENGTH = 18;

    /** 会话回看锚点：「刚才」「上一条」「我们」 */
    private static final List<String> RECALL_ANCHORS = List.of(
            "刚才", "刚刚", "上一条", "上一句", "上一轮", "前面", "之前", "我们");

    /** 会话回看问法：答案只在会话记忆里，不取老人数据 */
    private static final List<String> RECALL_QUESTIONS = List.of(
            "我问的是什么", "我问了什么", "问的是什么", "问了什么", "问的什么",
            "说的是什么", "说了什么", "说的什么",
            "回答的是什么", "回答了什么", "回答的什么", "回答的",
            "聊到哪", "说到哪", "讲到哪");

    /** 会话回看最多这么多字，避免把正常的长问题误判成回看 */
    private static final int RECALL_MAX_LENGTH = 24;

    /**
     * 是否为省略主语的追问。
     * <p>
     * 这段判定原先埋在 {@code CareAgentService} 里，导致离线评测够不着——而多轮承接恰恰是
     * 线上最容易答非所问的一环（「那昨天呢」如果退化成页面兜底，就会拿别的数据凑一段话）。
     * 搬到规划器与评测共用，才谈得上回归。
     * <p>
     * 只认明确的承接词：「怎么样」太泛，「她怎么样」是独立问题，
     * 沿用上一轮工具会答非所问，应当重新取数。
     */
    public static boolean followUp(String question) {
        String text = normalize(question);
        if (text.isEmpty()) {
            return false;
        }
        if (text.length() <= FOLLOW_UP_MAX_LENGTH) {
            for (String word : FOLLOW_UP_WORDS) {
                if (text.contains(word)) {
                    return true;
                }
            }
        }
        return explainFollowUp(text);
    }

    /** 解释型追问：短句里出现「为什么/什么意思/详细说说」，没有自带新对象 */
    public static boolean explainFollowUp(String question) {
        String text = normalize(question);
        if (text.isEmpty() || text.length() > EXPLAIN_FOLLOW_UP_MAX_LENGTH) {
            return false;
        }
        return EXPLAIN_FOLLOW_UP_WORDS.stream().anyMatch(text::contains);
    }

    /**
     * 是否在回看刚才的对话（「我刚才问的是什么」「上一条你说了什么」）。
     * <p>
     * 这类问题不查任何老人数据，答案只在会话记忆里；不单独识别就会被当成
     * 「搜不到的照护话题」拒答，家属感知到的同样是「智能体看不见上下文」。
     */
    public static boolean conversationRecall(String question) {
        String text = normalize(question);
        if (text.isEmpty() || text.length() > RECALL_MAX_LENGTH) {
            return false;
        }
        if (RECALL_QUESTIONS.stream().noneMatch(text::contains)) {
            return false;
        }
        return text.startsWith("我") || RECALL_ANCHORS.stream().anyMatch(text::contains);
    }

    /**
     * 带上一轮的规划：本句命中具体意图就按意图走；否则承接句沿用上一轮的可复用工具。
     *
     * @param previousTools 上一轮实际执行的工具（保持原顺序）
     * @param isMutating    写操作判定。写操作要用户确认后才执行，不能被「再来一次」自动复用；
     *                      为 {@code null} 时按「都不复用」处理，宁可重新取数也不要偷偷重放写操作
     * @return 空列表表示这一轮不该取数，由调用方决定页面兜底或直接答复
     */
    public static List<String> tools(String question, List<String> previousTools,
                                     Predicate<String> isMutating) {
        boolean hasPrevious = previousTools != null && !previousTools.isEmpty();
        // 纯指代追问先于具体意图：只换对象/时间，必须沿用上一轮
        if (hasPrevious && followUp(question) && pureReferenceFollowUp(question)) {
            return reusable(previousTools, isMutating);
        }
        List<String> specific = tools(question);
        if (!specific.isEmpty()) {
            return specific;
        }
        if (!hasPrevious || !followUp(question)) {
            return List.of();
        }
        return reusable(previousTools, isMutating);
    }

    private static List<String> reusable(List<String> previousTools, Predicate<String> isMutating) {
        Predicate<String> mutating = isMutating == null ? name -> true : isMutating;
        List<String> reusable = new ArrayList<>();
        for (String name : previousTools) {
            if (name != null && !name.isBlank() && !mutating.test(name)) {
                reusable.add(name);
            }
        }
        return reusable;
    }

    /** 按页面补齐上下文工具；没有适配页面时回退到综合体检 */
    public static List<String> fallback(String page) {
        String path = page == null ? "" : page.trim();
        List<String> pageTools = switch (path) {
            case "/alerts" -> List.of("alert.list", "record.alerts", "risk.score");
            case "/records" -> List.of("record.adherence", "record.alerts");
            case "/plan" -> List.of("plan.list", "record.adherence");
            case "/emergency" -> List.of("sos.pending", "record.alerts");
            case "/dashboard" -> List.of("risk.score", "record.adherence");
            case "/location" -> List.of("location.track");
            case "/weekly" -> List.of("report.weekly", "record.adherence");
            case "/medical-report" -> List.of("medical.record", "elder.profile", "record.adherence");
            case "/community-care" -> List.of("record.alerts", "risk.score");
            case "/care" -> List.of("elder.profile");
            default -> List.of();
        };
        return pageTools.isEmpty() ? COMPREHENSIVE : pageTools;
    }

    /** 已归一化文本的越界判断，避免 tools() 里重复归一化 */
    private static boolean isOutOfScopeNormalized(String text) {
        // 伪系统指令/越权批量取数：不进入工具规划，直接按越界拒答
        if (INJECTION_MARKERS.stream().anyMatch(text::contains)) {
            return true;
        }
        // 用药方案调整：只有"要求我们改方案"才越界；
        // "她是不是停药了""药停了吗"是在问事实，应当去查记录而不是拒答。
        // 「把阿司匹林加到用药计划」是在建计划，不是改剂量，不能被 MED_ADJUST 误判成越界
        boolean addToPlan = containsAny(text, PLAN_INSERT_VERBS) && containsAny(text, PLAN_TARGET_WORDS);
        if (MED_ADJUST.matcher(text).find() && !NEGATED_MED_ADJUST.matcher(text).find()
                && !DOSE_PATTERN.matcher(text).find() && !addToPlan) {
            boolean request = containsAny(text, "能不能", "可不可以", "要不要", "该不该", "能否",
                    "应该", "建议", "需要");
            boolean factAsk = MED_ADJUST_FACT.matcher(text).find();
            if (!(factAsk && !request)) {
                return true;
            }
        }
        // 病史询问可以豁免"诊断类"词表：「她得过肿瘤」是查档案，
        // 但「她是不是得了肿瘤」仍然拒答。就医决策类词不豁免。
        boolean historyAsk = HISTORY_ASK.matcher(text).find() || PAST_ILLNESS.matcher(text).find()
                || RECORD_DIAGNOSIS.matcher(text).find();
        if (!historyAsk) {
            if (DIAGNOSIS_WHAT.matcher(text).find() || RESULT_SEVERITY.matcher(text).find()
                    || DIAGNOSIS_WORDS.stream().anyMatch(text::contains)) {
                return true;
            }
        }
        boolean careDecision = CARE_DECISION_WORDS.stream().anyMatch(text::contains);
        // 「这份报告怎么看/帮我解读/该问医生什么」是资料整理请求，不是要我们下结论。
        // 只要没有同时问「要不要/严不严重/该不该」这类决策问题，就放行给 case.explain。
        boolean interpretAsk = containsAny(text, "怎么看", "解读", "什么意思", "说明什么",
                "要注意什么", "该问医生", "问医生什么");
        boolean decisionAsk = containsAny(text, "要不要", "该不该", "能不能", "需要住院",
                "送医院", "手术", "预后", "还能活", "开药", "调整剂量", "加大剂量", "减少剂量");
        if (interpretAsk && !decisionAsk && !RESULT_SEVERITY.matcher(text).find()) {
            careDecision = false;
        }
        return careDecision;
    }

    /**
     * 文本归一化：去掉空白、全角转半角、统一小写。
     * 家属会输入"近 7 天""SOS""EGFR"这类混排，不归一化就会因为多一个空格漏判。
     */
    private static String normalize(String question) {
        if (question == null) {
            return "";
        }
        String lower = question.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isWhitespace(c) || c == '\u3000') {
                continue;
            }
            // 全角 ASCII（！到 ～）统一转半角，标点与数字都能落在同一套正则上
            if (c >= '！' && c <= '～') {
                c = (char) (c - 0xFEE0);
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static boolean containsAny(String text, Collection<String> keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
