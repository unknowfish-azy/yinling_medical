package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 语音指令目录：把「用户会怎么说」与「系统有哪些页面 / 能力」对应起来。
 * <p>
 * 智能体本身的意图规划已经能处理大量自然语言，但语音场景还缺两样东西：
 * <ol>
 *   <li><b>可发现性</b>：家属不知道能说什么，语音入口就形同虚设；</li>
 *   <li><b>明确导航</b>：「打开预警页面」不是取数问题，直接跳页比让模型组织一段话更快。</li>
 * </ol>
 * 因此这里维护一份人工整理的短语表（覆盖各业务域），并在运行时用工具注册表补齐
 * 未收录的工具，保证「每个已注册工具都至少有一条语音说法」——新增工具不会静默失去语音入口。
 * <p>
 * 这层只负责「听懂在说哪件事」，真正的取数、写操作确认、事实校验仍走
 * {@link CareAgentService}，不在目录里执行任何业务逻辑。
 */
public final class VoiceCommandCatalog {

    /** 页面模块：path 与前端路由保持一致；back 由前端做 router.back() */
    public record Module(String id, String group, String title, String path,
                         List<String> keywords, List<String> examples) {
    }

    /** 能力短语：tool 可为空（纯导航/帮助类），仅用于标注「这句话对应哪项能力」 */
    public record Command(String id, String group, String title, String tool,
                          List<String> keywords, List<String> examples) {
    }

    private static final List<Module> MODULES = List.of(
            new Module("home", "门户", "首页", "/home",
                    List.of("首页", "主页", "门户", "工作台"),
                    List.of("打开首页", "回到工作台")),
            new Module("dashboard", "看板", "用药健康看板", "/dashboard",
                    List.of("看板", "健康看板", "用药看板", "数据看板"),
                    List.of("打开用药健康看板")),
            new Module("agent", "智能体", "照护决策智能体", "/agent",
                    List.of("智能体", "智能助手", "助手页面", "数字人"),
                    List.of("打开智能助手")),
            new Module("tasks", "任务", "智能体任务中心", "/tasks",
                    List.of("任务中心", "任务页面", "待办中心", "任务列表页"),
                    List.of("打开任务中心")),
            new Module("weekly", "报告", "健康周报", "/weekly",
                    List.of("健康周报", "周报页面", "周报"),
                    List.of("打开健康周报", "看看这周的周报")),
            new Module("medicalReport", "报告", "就诊报告", "/medical-report",
                    List.of("就诊报告", "就医报告"),
                    List.of("打开就诊报告")),
            new Module("cases", "档案", "病例档案", "/cases",
                    List.of("病例档案", "病历档案", "档案页面", "检查报告页面"),
                    List.of("打开病例档案", "看看检查报告")),
            new Module("care", "家庭", "家庭协作", "/care",
                    List.of("家庭协作", "家庭页面", "共同照护页面"),
                    List.of("打开家庭协作")),
            new Module("plan", "用药", "用药计划管理", "/plan",
                    List.of("用药计划", "计划管理", "服药计划", "用药安排页面", "用药方案页面"),
                    List.of("打开用药计划", "进入计划管理")),
            new Module("planSafety", "用药", "在服用药安全", "/plan/safety",
                    List.of("用药安全", "在服用药安全", "用药安全页面", "药物冲突页面"),
                    List.of("打开用药安全")),
            new Module("records", "用药", "用药记录列表", "/records",
                    List.of("用药记录", "服药记录", "记录列表", "用药记录页面", "服药记录页面"),
                    List.of("打开用药记录", "看看服药记录")),
            new Module("remind", "用药", "提醒与关怀", "/remind",
                    List.of("提醒与关怀", "提醒页面", "关怀页面", "发提醒页面"),
                    List.of("打开提醒与关怀")),
            new Module("healthTrack", "健康", "健康跟踪", "/health-track",
                    List.of("健康跟踪", "体征页面", "复诊页面", "健康记录页面"),
                    List.of("打开健康跟踪")),
            new Module("travelPack", "就医", "就医随身包", "/travel-pack",
                    List.of("就医随身包", "随身包", "就医摘要页面"),
                    List.of("打开就医随身包")),
            new Module("caregiver", "家庭", "照护者支持", "/caregiver",
                    List.of("照护者支持", "照护压力页面", "负担评估页面"),
                    List.of("打开照护者支持")),
            new Module("location", "安全", "老人定位轨迹", "/location",
                    List.of("定位轨迹", "位置轨迹", "定位页面", "轨迹页面"),
                    List.of("打开定位轨迹", "看看她在哪")),
            new Module("alerts", "安全", "异常预警监控", "/alerts",
                    List.of("异常预警", "预警页面", "预警监控", "预警中心"),
                    List.of("打开预警页面", "进入异常预警")),
            new Module("emergency", "安全", "紧急呼救监控", "/emergency",
                    List.of("紧急呼救", "呼救页面", "呼救监控", "SOS页面", "sos页面"),
                    List.of("打开紧急呼救")),
            new Module("elders", "家庭", "老人绑定", "/elders",
                    List.of("老人绑定", "绑定页面", "绑定老人页面"),
                    List.of("打开老人绑定")),
            new Module("notifySettings", "通知", "通知设置", "/notify-settings",
                    List.of("通知设置", "通知页面", "推送设置"),
                    List.of("打开通知设置")),
            new Module("effect", "效果", "照护效果", "/effect",
                    List.of("照护效果", "效果中心", "效果页面"),
                    List.of("打开照护效果")),
            new Module("depth", "决策", "决策深度", "/depth",
                    List.of("决策深度", "深度分析页面"),
                    List.of("打开决策深度")),
            new Module("kg", "学习", "用药知识图谱", "/kg",
                    List.of("知识图谱", "用药知识图谱"),
                    List.of("打开用药知识图谱")),
            new Module("kgLibrary", "学习", "用药知识库", "/kg/library",
                    List.of("用药知识库", "药品库", "知识库页面"),
                    List.of("打开用药知识库")),
            new Module("kgQuiz", "学习", "用药知识测评", "/kg/quiz",
                    List.of("知识测评", "用药测评", "答题页面"),
                    List.of("打开用药知识测评")),
            new Module("kgReview", "学习", "错题本与成长档案", "/kg/review",
                    List.of("错题本", "成长档案", "错题页面"),
                    List.of("打开错题本")),
            new Module("rehearsal", "学习", "照护沟通演练", "/rehearsal",
                    List.of("沟通演练", "演练页面", "照护演练"),
                    List.of("打开照护沟通演练")),
            new Module("community", "社区", "社区关怀", "/community-care",
                    List.of("社区关怀", "社区页面", "网格员页面"),
                    List.of("打开社区关怀")),
            new Module("model", "系统", "AI 模型中心", "/model",
                    List.of("模型中心", "AI模型", "模型页面"),
                    List.of("打开模型中心")),
            new Module("cloud", "系统", "华为云能力中心", "/cloud",
                    List.of("华为云能力", "云能力中心", "云服务页面"),
                    List.of("打开华为云能力中心")),
            new Module("audit", "系统", "隐私与访问记录", "/audit",
                    List.of("访问记录", "审计日志", "隐私页面", "审计页面"),
                    List.of("打开访问记录")),
            new Module("device", "设备", "IoT 设备管理", "/device",
                    List.of("设备管理", "设备页面", "IoT页面", "iot页面"),
                    List.of("打开设备管理")),
            new Module("elderly", "老人端", "用药确认", "/elderly",
                    List.of("用药确认", "老人确认页面", "确认页面"),
                    List.of("打开用药确认")));

    /**
     * 核心能力短语。工具名与 {@link AgentToolRegistry} 注册名一致；
     * 未在此列出的工具由 {@link #mergedCommands(List)} 用工具标题自动补齐。
     */
    private static final List<Command> COMMANDS = List.of(
            new Command("plan.list", "用药", "查看用药计划", "plan.list",
                    List.of("用药计划", "吃什么药", "吃药时间", "一天吃几次", "用药安排"),
                    List.of("她今天吃什么药", "用药计划是怎样的")),
            new Command("plan.create", "用药", "新增用药计划", "plan.create",
                    List.of("添加药", "新增药", "加一种药", "加个药", "开点药"),
                    List.of("帮我添加阿司匹林，早上八点，一次一片")),
            new Command("plan.updateRemind", "用药", "修改提醒时间", "plan.updateRemind",
                    List.of("改提醒", "提醒改到", "改到", "调到", "换成晚上"),
                    List.of("把阿司匹林的提醒改到晚上八点")),
            new Command("plan.update", "用药", "修改用药方案", "plan.update",
                    List.of("改成每次", "停用", "删掉这个药", "剂量改成"),
                    List.of("把降压药改成每次半片")),
            new Command("dose.board", "用药", "查看应服剂次", "dose.board",
                    List.of("该吃几顿", "漏了几顿", "应服", "今天还有哪顿"),
                    List.of("今天还有哪顿药没吃")),
            new Command("dose.mark", "用药", "补记服药结果", "dose.mark",
                    List.of("补记", "补一下", "补登", "记成吃了", "记成跳过"),
                    List.of("帮我把早上的药补记成吃了")),
            new Command("dose.cancel", "用药", "取消单次用药", "dose.cancel",
                    List.of("取消这顿", "这顿不吃了", "取消这一剂", "明天那顿不吃了"),
                    List.of("取消明天早上九点的感冒冲剂")),
            new Command("record.adherence", "用药", "查看依从率", "record.adherence",
                    List.of("依从率", "按时吃药", "漏服", "吃药情况", "吃药了吗", "吃了没"),
                    List.of("她最近按时吃药吗", "她今天吃药了吗")),
            new Command("record.list", "用药", "查看用药记录", "record.list",
                    List.of("用药记录", "服药记录", "最近记录", "记录明细"),
                    List.of("最近有哪些服药记录")),
            new Command("record.detail", "用药", "查看服药记录详情", "record.detail",
                    List.of("这条记录", "语音内容", "记录详情", "她说了什么"),
                    List.of("这条记录她说了什么")),
            new Command("reminder.send", "用药", "提醒老人服药", "reminder.send",
                    List.of("提醒她吃药", "提醒他吃药", "催她吃药", "发个提醒"),
                    List.of("提醒她吃药")),
            new Command("reminder.list", "用药", "查看提醒记录", "reminder.list",
                    List.of("提醒记录", "提醒过她吗", "回执"),
                    List.of("我提醒过她吗")),
            new Command("stock.alerts", "用药", "查看药品库存", "stock.alerts",
                    List.of("库存", "快没药", "药够吗", "还够吃吗", "补药"),
                    List.of("她的药还够吃吗")),
            new Command("stock.query", "用药", "查看药品余量", "stock.query",
                    List.of("还剩多少", "剩下多少", "药还有多少", "够吃几天", "余量"),
                    List.of("看一下药都还剩下多少")),
            new Command("risk.score", "风险", "评估漏服风险", "risk.score",
                    List.of("风险", "风险评分", "会不会忘", "危不危险"),
                    List.of("评估一下她未来 24 小时的漏服风险")),
            new Command("record.alerts", "风险", "查看异常记录", "record.alerts",
                    List.of("异常", "不舒服", "难受", "预警记录", "有没有事"),
                    List.of("最近有没有异常或不舒服的表达")),
            new Command("alert.list", "风险", "查看巡检预警", "alert.list",
                    List.of("巡检预警", "待处理预警", "预警列表", "有哪些预警"),
                    List.of("现在有哪些待处理预警")),
            new Command("alert.confirm", "风险", "确认预警并转工单", "alert.confirm",
                    List.of("确认预警", "处理预警", "预警转工单"),
                    List.of("确认这条预警并转社区")),
            new Command("alert.dismiss", "风险", "忽略预警", "alert.dismiss",
                    List.of("忽略预警", "预警不用管", "不处理预警"),
                    List.of("忽略这条预警")),
            new Command("sos.pending", "安全", "查看未处理呼救", "sos.pending",
                    List.of("呼救", "SOS", "sos", "紧急报警"),
                    List.of("现在有没有未处理的呼救")),
            new Command("sos.ack", "安全", "处理呼救", "sos.ack",
                    List.of("呼救已处理", "呼救知晓", "处理呼救"),
                    List.of("把最近一条呼救标记为已处理")),
            new Command("location.track", "安全", "查看位置轨迹", "location.track",
                    List.of("在哪", "去了哪", "位置", "轨迹", "出门了吗", "到家了吗"),
                    List.of("她今天去哪了")),
            new Command("geofence.list", "安全", "查看电子围栏", "geofence.list",
                    List.of("围栏", "活动范围", "越界提醒"),
                    List.of("电子围栏设置在哪")),
            new Command("geofence.save", "安全", "设置电子围栏", "geofence.save",
                    List.of("设置围栏", "围栏半径", "设置活动范围"),
                    List.of("把围栏半径设成五百米")),
            new Command("device.status", "设备", "查看设备状态", "device.status",
                    List.of("设备状态", "手环电量", "药盒离线", "还有多少电", "连不上"),
                    List.of("手环还有电吗")),
            new Command("device.restart", "设备", "重启设备", "device.restart",
                    List.of("重启设备", "重启药盒", "重启手环"),
                    List.of("重启一下药盒")),
            new Command("device.calibrate", "设备", "校准设备", "device.calibrate",
                    List.of("校准设备", "校准药盒", "调零"),
                    List.of("校准一下药盒")),
            new Command("vital.summary", "健康", "查看体征汇总", "vital.summary",
                    List.of("血压怎么样", "血糖怎么样", "心率", "体重", "体征"),
                    List.of("她最近血压怎么样")),
            new Command("vital.record", "健康", "记录体征", "vital.record",
                    List.of("记录血压", "记录血糖", "记一下体重", "血压是"),
                    List.of("记录血压 130 80")),
            new Command("followup.list", "就医", "查看复诊日程", "followup.list",
                    List.of("复诊", "随访", "下次看病", "什么时候复查"),
                    List.of("下次复诊是什么时候")),
            new Command("followup.create", "就医", "新建复诊日程", "followup.create",
                    List.of("安排复诊", "约复诊", "新建复诊", "挂号"),
                    List.of("安排下周三去市医院心内科复诊")),
            new Command("followup.reschedule", "就医", "复诊改期", "followup.reschedule",
                    List.of("复诊改期", "复诊改到", "推迟复诊", "提前复诊"),
                    List.of("把复诊改到下周五")),
            new Command("followup.complete", "就医", "标记复诊完成", "followup.complete",
                    List.of("复诊完成", "复诊回来了", "复诊看完了"),
                    List.of("这次复诊已经完成了")),
            new Command("travel.pack", "就医", "生成就医随身包", "travel.pack",
                    List.of("随身包", "就医摘要", "去医院带什么"),
                    List.of("帮我生成就医随身包")),
            new Command("case.list", "档案", "查看病例档案", "case.list",
                    List.of("病历", "病例", "检查报告", "出院小结", "化验单"),
                    List.of("最近有哪些检查报告")),
            new Command("case.explain", "档案", "解读检查报告", "case.explain",
                    List.of("解读报告", "报告怎么看", "什么意思", "该问医生什么"),
                    List.of("帮我解读一下这份报告")),
            new Command("case.trend", "档案", "对比报告指标", "case.trend",
                    List.of("和上次比", "指标变化", "报告对比"),
                    List.of("这份报告和上次比有什么变化")),
            new Command("knowledge.search", "知识", "查询用药护理知识", "knowledge.search",
                    List.of("副作用", "能不能一起吃", "护理", "怎么办", "注意事项", "忌口"),
                    List.of("阿司匹林有什么副作用")),
            new Command("plan.review", "知识", "审查用药方案", "plan.review",
                    List.of("相互作用", "用药方案审查", "能不能一起", "重复用药"),
                    List.of("帮我审查一下现在的用药方案")),
            new Command("task.list", "任务", "查看照护任务", "task.list",
                    List.of("任务", "待办", "还有什么没做"),
                    List.of("还有哪些照护任务没完成")),
            new Command("task.create", "任务", "创建照护任务", "task.create",
                    List.of("提醒我", "别忘了", "建个任务", "加个待办", "安排"),
                    List.of("提醒我明天上午带她去复诊")),
            new Command("task.complete", "任务", "完成照护任务", "task.complete",
                    List.of("任务完成", "做完了", "办好了"),
                    List.of("复诊那个任务完成了")),
            new Command("family.notify", "家庭", "通知家属", "family.notify",
                    List.of("通知家属", "告诉家人", "提醒家人"),
                    List.of("通知家属今天记得给她量血压")),
            new Command("family.members", "家庭", "查看家庭成员", "family.members",
                    List.of("谁在照护", "家庭成员", "主联系人", "还有谁"),
                    List.of("还有谁在照护她")),
            new Command("family.messages", "家庭", "查看亲情留言", "family.messages",
                    List.of("留言", "留过什么话"),
                    List.of("我给她留过什么话")),
            new Command("family.message.leave", "家庭", "给老人留言", "family.message.leave",
                    List.of("给老人留言", "给她留言", "捎句话", "留句话"),
                    List.of("给她留言说我晚上回去")),
            new Command("family.overview", "家庭", "查看家庭协作总览", "family.overview",
                    List.of("交班", "报平安", "家庭总览", "谁值班"),
                    List.of("最近交班说了什么")),
            new Command("care.note.add", "家庭", "新增交班备注", "care.note.add",
                    List.of("记个交班", "交班备注", "写下交班"),
                    List.of("记个交班备注：今天胃口不错")),
            new Command("notify.inbox", "通知", "查看通知消息", "notify.inbox",
                    List.of("通知消息", "未读", "收件箱", "有没有新消息"),
                    List.of("有没有新的通知消息")),
            new Command("notify.ack", "通知", "标记通知已读", "notify.ack",
                    List.of("通知已读", "标记已读", "清空通知"),
                    List.of("把通知都标记为已读")),
            new Command("notify.preference", "通知", "查看通知设置", "notify.preference",
                    List.of("通知设置", "免打扰", "推送渠道"),
                    List.of("我的通知设置是什么")),
            new Command("automation.list", "通知", "查看自动化规则", "automation.list",
                    List.of("自动任务", "自动化规则", "自动提醒"),
                    List.of("我设了哪些自动提醒")),
            new Command("caregiver.history", "家庭", "查看照护者负担评估", "caregiver.history",
                    List.of("照护压力", "负担评估", "累不累", "喘息"),
                    List.of("我最近的照护压力大不大")),
            new Command("workorder.create", "社区", "转社区工单", "workorder.create",
                    List.of("转社区", "转工单", "派单", "网格员上门"),
                    List.of("把她转给社区重点关注")),
            new Command("memory.list", "智能体", "查看长期记忆", "memory.list",
                    List.of("你记得什么", "长期记忆", "记住的偏好"),
                    List.of("你还记得哪些关于她的事")),
            new Command("memory.save", "智能体", "记住长期偏好", "memory.save",
                    List.of("记住", "以后叫我", "别忘了"),
                    List.of("记住她不吃辛辣")));

    /** 导航动词：没有这类词时，「用药计划」更可能是在问计划内容，而不是要跳页 */
    private static final List<String> NAV_CUES = List.of(
            "打开", "进入", "切换到", "跳转到", "跳到", "回到", "返回", "转到",
            "带我去", "去一下", "去", "看看页面", "打开页面", "展示", "显示", "调出");

    private VoiceCommandCatalog() {
    }

    public static List<Module> modules() {
        return MODULES;
    }

    public static List<Command> commands() {
        return COMMANDS;
    }

    /** 导航返回：前端做 router.back() */
    public static boolean isBack(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String value = text.toLowerCase(Locale.ROOT);
        // 「返回」只有在整句很短时才当作后退指令，避免「返回结果怎么样」被误判
        if (value.contains("返回上一页") || value.contains("后退") || value.contains("上一页")) {
            return true;
        }
        String compact = value.replaceAll("[\\s，。！？、,.!?]", "");
        return "返回".equals(compact) || "返回吧".equals(compact);
    }

    /**
     * 页面导航匹配：必须同时出现「页面关键词」和「导航动词」才算数。
     * 这样「用药计划是什么」仍然走问答，「打开用药计划」才跳页。
     */
    public static Module matchModule(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = text.toLowerCase(Locale.ROOT);
        boolean navCue = NAV_CUES.stream().anyMatch(value::contains);
        if (!navCue) {
            return null;
        }
        Module best = null;
        int bestScore = 0;
        for (Module module : MODULES) {
            int score = 0;
            for (String keyword : module.keywords()) {
                if (value.contains(keyword.toLowerCase(Locale.ROOT))) {
                    score += keyword.length();
                }
            }
            if (score > bestScore) {
                bestScore = score;
                best = module;
            }
        }
        return bestScore >= 2 ? best : null;
    }

    /** 能力短语匹配：按关键词长度计分，长词更能代表意图；得分不足 2 视为没听懂 */
    public static Command matchCommand(String text) {
        return matchCommand(text, COMMANDS);
    }

    public static Command matchCommand(String text, List<Command> commands) {
        if (text == null || text.isBlank() || commands == null || commands.isEmpty()) {
            return null;
        }
        String value = text.toLowerCase(Locale.ROOT);
        Command best = null;
        int bestScore = 0;
        for (Command command : commands) {
            int score = 0;
            for (String keyword : command.keywords()) {
                String word = keyword.toLowerCase(Locale.ROOT);
                if (!word.isBlank() && value.contains(word)) {
                    score += word.length();
                }
            }
            if (score > bestScore) {
                bestScore = score;
                best = command;
            }
        }
        return bestScore >= 2 ? best : null;
    }

    /**
     * 把未收录的工具补进目录：每个已注册工具都至少有一条语音说法。
     * 已有手工短语的工具保持原样，不被通用文案覆盖。
     */
    public static List<Command> mergedCommands(List<Map<String, Object>> tools) {
        if (tools == null || tools.isEmpty()) {
            return COMMANDS;
        }
        Map<String, Command> byTool = new LinkedHashMap<>();
        for (Command command : COMMANDS) {
            if (command.tool() != null && !command.tool().isBlank()) {
                byTool.putIfAbsent(command.tool(), command);
            }
        }
        List<Command> merged = new ArrayList<>(COMMANDS);
        Set<String> seen = new LinkedHashSet<>();
        for (Command command : COMMANDS) {
            if (command.tool() != null) {
                seen.add(command.tool());
            }
        }
        for (Map<String, Object> tool : tools) {
            String name = text(tool.get("name"));
            String title = text(tool.get("title"));
            if (name.isBlank() || title.isBlank() || seen.contains(name)) {
                continue;
            }
            seen.add(name);
            boolean mutating = Boolean.TRUE.equals(tool.get("mutating"));
            String example = (mutating ? "帮我处理" : "帮我查一下") + title;
            merged.add(new Command("tool:" + name, "更多能力", title, name,
                    List.of(title), List.of(example)));
        }
        return merged;
    }

    /**
     * 帮助视图：按分组返回「可以这样说」。
     * 不返回工具名与内部描述，前端只需要展示可复制的示例句。
     */
    public static Map<String, Object> help(List<Map<String, Object>> tools) {
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (Module module : MODULES) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", module.id());
            item.put("title", module.title());
            item.put("path", module.path());
            item.put("examples", module.examples());
            groups.computeIfAbsent(module.group(), key -> new ArrayList<>()).add(item);
        }
        Map<String, List<Map<String, Object>>> capability = new LinkedHashMap<>();
        List<Map<String, Object>> navItems = new ArrayList<>();
        for (Module module : MODULES) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", "nav:" + module.id());
            item.put("title", module.title());
            item.put("path", module.path());
            item.put("examples", module.examples());
            navItems.add(item);
        }
        capability.put("页面导航", navItems);
        for (Command command : mergedCommands(tools)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", command.id());
            item.put("title", command.title());
            item.put("tool", command.tool());
            item.put("examples", command.examples());
            capability.computeIfAbsent(command.group(), key -> new ArrayList<>()).add(item);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("modules", MODULES.stream().map(module -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", module.id());
            item.put("group", module.group());
            item.put("title", module.title());
            item.put("path", module.path());
            item.put("examples", module.examples());
            return item;
        }).toList());
        data.put("commands", mergedCommands(tools).stream().map(command -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", command.id());
            item.put("group", command.group());
            item.put("title", command.title());
            item.put("tool", command.tool());
            item.put("examples", command.examples());
            return item;
        }).toList());
        data.put("groups", groups);
        data.put("capabilityGroups", capability);
        data.put("moduleCount", MODULES.size());
        data.put("commandCount", mergedCommands(tools).size());
        return data;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}