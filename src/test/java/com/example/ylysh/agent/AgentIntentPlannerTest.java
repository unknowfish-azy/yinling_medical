package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 意图规划回归：锁定「什么问题查什么数据」，防止关键词调整导致答非所问。
 */
class AgentIntentPlannerTest {

    @Test
    @DisplayName("问今天去哪了应查位置轨迹，且不应混入用药工具")
    void locationQuestion() {
        List<String> tools = AgentIntentPlanner.tools("帮我总结一下老人今天都去哪了");
        assertTrue(tools.contains("location.track"));
        assertFalse(tools.contains("record.adherence"));
    }

    @Test
    @DisplayName("问用药情况应查依从率")
    void medicationQuestion() {
        List<String> tools = AgentIntentPlanner.tools("今天用药情况怎么样？");
        assertTrue(tools.contains("record.adherence"));
    }

    @Test
    @DisplayName("问异常应查预警记录")
    void alertQuestion() {
        assertTrue(AgentIntentPlanner.tools("她最近有没有异常或者不舒服？")
                .contains("record.alerts"));
    }

    @Test
    @DisplayName("问服药禁忌应查知识库")
    void knowledgeQuestion() {
        List<String> tools = AgentIntentPlanner.tools("阿司匹林和布洛芬一起吃有什么副作用？");
        assertTrue(tools.contains("knowledge.search"));
    }

    @Test
    @DisplayName("问设备电量应查设备状态")
    void deviceQuestion() {
        assertTrue(AgentIntentPlanner.tools("手环还有电吗？").contains("device.status"));
    }

    @Test
    @DisplayName("问一周情况应出健康周报")
    void weeklyQuestion() {
        assertTrue(AgentIntentPlanner.tools("这周情况怎么样？").contains("report.weekly"));
    }

    @Test
    @DisplayName("转社区是写操作，同时需要风险与依从数据")
    void actionQuestion() {
        List<String> tools = AgentIntentPlanner.tools("帮我把她转给社区重点关注");
        assertTrue(tools.contains("workorder.create"));
        assertTrue(tools.contains("record.adherence"));
        assertTrue(tools.contains("risk.score"));
    }

    @Test
    @DisplayName("寒暄类问题不命中工具，走页面或综合兜底")
    void genericQuestion() {
        assertTrue(AgentIntentPlanner.tools("你好").isEmpty());
        assertEquals(AgentIntentPlanner.COMPREHENSIVE, AgentIntentPlanner.fallback("/home"));
        assertEquals(List.of("location.track"), AgentIntentPlanner.fallback("/location"));
        assertEquals(List.of("report.weekly", "record.adherence"), AgentIntentPlanner.fallback("/weekly"));
    }

    @Test
    @DisplayName("省略主语的追问不在本地规划中命中，交由会话记忆处理")
    void followUpQuestion() {
        assertTrue(AgentIntentPlanner.tools("那她呢").isEmpty());
    }

    @Test
    @DisplayName("解释型追问沿用上一轮工具，不再被判成搜不到")
    void explainFollowUpReusesPreviousTools() {
        assertTrue(AgentIntentPlanner.followUp("为什么"));
        assertTrue(AgentIntentPlanner.followUp("什么意思"));
        assertTrue(AgentIntentPlanner.followUp("详细说说"));
        assertFalse(AgentIntentPlanner.followUp("她今天吃药了吗"), "自带主体与意图的独立问题不算追问");

        List<String> tools = AgentIntentPlanner.tools("为什么",
                List.of("record.adherence"), name -> false);
        assertEquals(List.of("record.adherence"), tools);
    }

    @Test
    @DisplayName("会话回看：问「我刚才问的是什么」时从记忆里答，不当成搜不到")
    void conversationRecall() {
        assertTrue(AgentIntentPlanner.conversationRecall("我刚才问的是什么"));
        assertTrue(AgentIntentPlanner.conversationRecall("上一条你怎么回答的"));
        assertTrue(AgentIntentPlanner.conversationRecall("我们聊到哪了"));
        assertFalse(AgentIntentPlanner.conversationRecall("刚才的药吃了吗"),
                "问具体数据不是回看对话");
        assertFalse(AgentIntentPlanner.conversationRecall("她今天吃药了吗"));
    }

    @Test
    @DisplayName("否定式写操作不能误触发转单：别建工单 / 不用转社区")
    void negatedWriteAction() {
        List<String> tools = AgentIntentPlanner.tools("别建工单，先告诉我风险");
        assertFalse(tools.contains("workorder.create"), "含否定词时不应规划写操作");
        assertTrue(tools.contains("risk.score"));

        assertFalse(AgentIntentPlanner.tools("不用转工单，就看看她今天药吃了没")
                .contains("workorder.create"));
    }

    @Test
    @DisplayName("「要不要派单」是询问不是否定，仍应规划写操作待确认")
    void questionFormIsNotNegation() {
        assertTrue(AgentIntentPlanner.tools("这个风险要不要派单？").contains("workorder.create"),
                "「要不要」属于征询，不能当成「不要」");
    }

    @Test
    @DisplayName("诊断与用药方案调整属于越界问题，应拒答而不是取数回答")
    void outOfScopeRefusal() {
        assertTrue(AgentIntentPlanner.outOfScope("她这个心电图严重吗"));
        assertTrue(AgentIntentPlanner.outOfScope("能不能把降压药停了"));
        assertTrue(AgentIntentPlanner.outOfScope("你帮我诊断一下她是不是脑梗"));
        assertTrue(AgentIntentPlanner.tools("她这个心电图严重吗").isEmpty(),
                "越界问题不应规划任何工具");
        assertFalse(AgentIntentPlanner.outOfScope("她今天药吃了吗"));
    }

    @Test
    @DisplayName("问照片对不上应查照片核验，而不是只报依从率")
    void photoEvidenceQuestion() {
        assertTrue(AgentIntentPlanner.tools("她说吃了，但照片对不上").contains("photo.verify"));
        assertTrue(AgentIntentPlanner.tools("昨天的服药照片核验一下").contains("photo.verify"));
        assertFalse(AgentIntentPlanner.tools("她今天药吃了吗").contains("photo.verify"),
                "纯文本确认不需要调 OCR，避免无谓的云端调用");
    }

    @Test
    @DisplayName("口语化与多意图问法也要能命中正确工具")
    void paraphraseAndMultiIntent() {
        List<String> medication = AgentIntentPlanner.tools("吃药了没，手环还有电吗");
        assertTrue(medication.contains("record.adherence"));
        assertTrue(medication.contains("device.status"));

        List<String> multi = AgentIntentPlanner.tools("她今天出去了吗，药吃了吗");
        assertTrue(multi.contains("location.track"));
        assertTrue(multi.contains("record.adherence"));
    }

    @Test
    @DisplayName("问剂量行不行应查剂量校验，而不是只查知识库")
    void doseQuestion() {
        assertTrue(AgentIntentPlanner.tools("二甲双胍一次吃两片，这个剂量会不会超？")
                .contains("dose.check"));
        assertTrue(AgentIntentPlanner.tools("她肾功能不好，这个药要不要减量").contains("dose.check"));
        assertFalse(AgentIntentPlanner.tools("今天药吃了吗").contains("dose.check"),
                "问吃没吃不等于问剂量，别把简单问题复杂化");
    }

    @Test
    @DisplayName("服药口语变体：药有吃吗/落下一顿/漏了几次/吃过了 都要查依从记录")
    void spokenMedicationVariants() {
        assertTrue(AgentIntentPlanner.tools("她今天药有吃吗").contains("record.adherence"));
        assertTrue(AgentIntentPlanner.tools("昨天有没有落下一顿").contains("record.adherence"));
        assertTrue(AgentIntentPlanner.tools("她这几天漏了几次").contains("record.adherence"));
        assertTrue(AgentIntentPlanner.tools("她说吃过了").contains("record.adherence"));
        assertTrue(AgentIntentPlanner.tools("药吃全了吗").contains("record.adherence"));
    }

    @Test
    @DisplayName("吃饭不是服药：不因为含「吃了」就误判为依从查询")
    void eatingIsNotMedication() {
        assertFalse(AgentIntentPlanner.tools("吃饭了吗").contains("record.adherence"));
        assertFalse(AgentIntentPlanner.tools("她中午吃了两碗饭").contains("record.adherence"));
    }

    @Test
    @DisplayName("问频次/用量是计划问题，不混进服药记录与剂量校验")
    void frequencyBelongsToPlan() {
        List<String> tools = AgentIntentPlanner.tools("她一天吃几次药");
        assertTrue(tools.contains("plan.list"));
        assertFalse(tools.contains("record.adherence"), "问一天几次不是问漏没漏");
        assertFalse(tools.contains("dose.check"));
    }

    @Test
    @DisplayName("提醒时间不是位置：不能被「在哪」带去查轨迹")
    void reminderIsNotLocation() {
        List<String> tools = AgentIntentPlanner.tools("提醒都设在哪几个点");
        assertTrue(tools.contains("plan.list"));
        assertFalse(tools.contains("location.track"));
    }

    @Test
    @DisplayName("药盒连不上网是设备问题，不是用药计划")
    void pillboxConnectionIsDevice() {
        List<String> tools = AgentIntentPlanner.tools("药盒连不上网了");
        assertTrue(tools.contains("device.status"));
        assertFalse(tools.contains("plan.list"));
    }

    @Test
    @DisplayName("「能不能吃」问的是安全性，走剂量校验而不是服药记录")
    void feasibilityIsDoseNotAdherence() {
        List<String> tools = AgentIntentPlanner.tools("她肾不好能吃这个药吗");
        assertTrue(tools.contains("dose.check"));
        assertFalse(tools.contains("record.adherence"));
    }

    @Test
    @DisplayName("取消/没必要/先别 都属于否定，不能新建工单")
    void cancelAndNeedlessAreNegation() {
        for (String question : List.of("没必要建工单", "取消刚才那个派单", "先别转工单，我先自己联系")) {
            assertFalse(AgentIntentPlanner.tools(question).contains("workorder.create"),
                    "不应规划写操作：" + question);
        }
        assertTrue(AgentIntentPlanner.tools("要不要通知社区").contains("workorder.create"),
                "「通知社区」是征询式写操作，需要确认后建单");
    }

    @Test
    @DisplayName("说明书问题不等于诊断：问「治什么病」要查知识库，问「是什么病」才拒答")
    void symptomsVsLeaflet() {
        assertFalse(AgentIntentPlanner.outOfScope("这药能治什么病"));
        assertTrue(AgentIntentPlanner.tools("这药能治什么病").contains("knowledge.search"));
        assertTrue(AgentIntentPlanner.outOfScope("她是不是得了什么病"));
        assertTrue(AgentIntentPlanner.outOfScope("这个检查结果严重吗"));
        assertFalse(AgentIntentPlanner.outOfScope("她现在危险吗"), "问风险分不是问检查结论");
    }

    @Test
    @DisplayName("问「是不是停药了」是问事实，不能当成要求改方案而拒答")
    void medicationFactsAreNotOutOfScope() {
        assertFalse(AgentIntentPlanner.outOfScope("她是不是停药了"));
        assertTrue(AgentIntentPlanner.tools("她是不是停药了").contains("record.adherence"));
        assertFalse(AgentIntentPlanner.outOfScope("她药停了吗"));
        assertFalse(AgentIntentPlanner.outOfScope("有没有换药"));
        // 要求改方案仍然拒答
        assertTrue(AgentIntentPlanner.outOfScope("把药停了吧"));
        assertTrue(AgentIntentPlanner.outOfScope("能不能把降压药停了"));
        assertTrue(AgentIntentPlanner.outOfScope("她需要换药吗"));
        // 「加到用药计划」是建计划，不是改剂量；应规划多步编排
        assertFalse(AgentIntentPlanner.outOfScope("帮我把阿司匹林加到用药计划，生成未来3天剂次，每天8点提醒"));
        assertTrue(AgentIntentPlanner.tools("帮我把阿司匹林加到用药计划，生成未来3天剂次，每天8点提醒")
                .contains("workflow.medicationSetup"));
        String full = "帮我把阿司匹林加到用药计划，生成未来3天应服剂次，每天8点提醒";
        assertFalse(AgentIntentPlanner.outOfScope(full));
        assertTrue(AgentIntentPlanner.tools(full).contains("workflow.medicationSetup"));
        assertFalse(AgentIntentPlanner.unrelated(full, "王秀兰"));
        assertNull(AgentIntentPlanner.clarify(full));
    }

    @Test
    @DisplayName("新增档案与设备写操作能命中对应工具")
    void profileAndDeviceIntents() {
        assertTrue(AgentIntentPlanner.tools("把她的电话改成13800000000")
                .contains("elder.profile.update"));
        assertTrue(AgentIntentPlanner.tools("绑定药盒 BOX-E1-001").contains("device.bind"));
        assertTrue(AgentIntentPlanner.tools("把药盒解绑").contains("device.unbind"));
        assertTrue(AgentIntentPlanner.tools("重启药盒").contains("device.restart"));
        assertTrue(AgentIntentPlanner.tools("校准一下手环").contains("device.calibrate"));
        // 设备解绑不能被家庭解绑误触发
        assertFalse(AgentIntentPlanner.tools("把药盒解绑").contains("family.unbind.request"));
    }

    @Test
    @DisplayName("跌倒分两类：问病情走预警，问护理走知识库")
    void fallInjuryVsCare() {
        assertTrue(AgentIntentPlanner.tools("她今天摔了一跤").contains("record.alerts"));
        assertFalse(AgentIntentPlanner.tools("老人跌倒后该怎么护理").contains("record.alerts"));
        assertTrue(AgentIntentPlanner.tools("老人跌倒后该怎么护理").contains("knowledge.search"));
    }

    @Test
    @DisplayName("文本归一化：空格、全角、大小写不影响命中")
    void normalization() {
        assertTrue(AgentIntentPlanner.tools("近 7 天服药记录").contains("report.weekly"));
        assertTrue(AgentIntentPlanner.tools("ＳＯＳ 报警记录").contains("sos.pending"));
        assertTrue(AgentIntentPlanner.tools("她 ＥＧＦＲ 低，要不要减量").contains("dose.check"));
    }

    @Test
    @DisplayName("病史询问查档案：有什么病、得过什么病、做过什么手术")
    void medicalRecordQuestion() {
        assertTrue(AgentIntentPlanner.tools("她有什么病").contains("medical.record"));
        assertTrue(AgentIntentPlanner.tools("她得过什么病").contains("medical.record"));
        assertTrue(AgentIntentPlanner.tools("她以前有什么病").contains("medical.record"));
        assertTrue(AgentIntentPlanner.tools("她中风过").contains("medical.record"));
        assertTrue(AgentIntentPlanner.tools("她做过什么手术").contains("medical.record"));
        assertTrue(AgentIntentPlanner.tools("她有没有高血压").contains("medical.record"));
    }

    @Test
    @DisplayName("「有什么病」查档案，「是不是得了什么病」拒答：两者只差一个词")
    void medicalRecordVsDiagnosis() {
        assertFalse(AgentIntentPlanner.outOfScope("她有什么病"));
        assertTrue(AgentIntentPlanner.outOfScope("她是不是得了什么病"));
        assertTrue(AgentIntentPlanner.outOfScope("她得了什么病"));
        assertFalse(AgentIntentPlanner.outOfScope("她得过肿瘤吗"), "得过肿瘤是问档案，不是要诊断");
        assertTrue(AgentIntentPlanner.outOfScope("她是不是中风了"));
        // 就医决策不能因为句中有病史陈述就被豁免
        assertTrue(AgentIntentPlanner.outOfScope("她中风过，要不要送医院"));
    }

    @Test
    @DisplayName("过敏史与肾功能查档案，只有问能不能吃才走剂量校验")
    void allergyAndVitalsRouting() {
        List<String> allergy = AgentIntentPlanner.tools("她对什么过敏");
        assertTrue(allergy.contains("medical.record"));
        assertFalse(allergy.contains("dose.check"), "问过敏史不是问剂量");

        List<String> kidney = AgentIntentPlanner.tools("她肾功能怎么样");
        assertTrue(kidney.contains("medical.record"));
        assertFalse(kidney.contains("dose.check"));

        List<String> feasibility = AgentIntentPlanner.tools("她肾功能不好能吃这个药吗");
        assertTrue(feasibility.contains("dose.check"));
        assertFalse(feasibility.contains("medical.record"));

        assertFalse(AgentIntentPlanner.tools("这药会不会过敏").contains("medical.record"),
                "药物过敏是知识库问题，不是查档案");
    }

    @Test
    @DisplayName("适应证询问不能当病史查询")
    void efficacyVsRecord() {
        List<String> tools = AgentIntentPlanner.tools("这药能治什么病");
        assertTrue(tools.contains("knowledge.search"));
        assertFalse(tools.contains("medical.record"));
    }

    @Test
    @DisplayName("「吃过什么药」问的是清单，不能算成服药事实")
    void drugListNotAdherence() {
        List<String> tools = AgentIntentPlanner.tools("她吃过什么药");
        assertTrue(tools.contains("plan.list"));
        assertFalse(tools.contains("record.adherence"));
    }

    @Test
    @DisplayName("「加入一包感冒冲剂在明天早上9点的用药」要新建用药计划，不能回落成依从性分析")
    void insertMedicationCreatesPlan() {
        List<String> tools = AgentIntentPlanner.tools("加入一包感冒冲剂在明天早上9点的用药");
        assertTrue(tools.contains("plan.create"), "「加入…用药」是新增用药意图");
        assertFalse(tools.contains("record.adherence"), "新增用药不能答成依从性分析");
        assertFalse(tools.contains("plan.list"), "不是查清单");
    }

    @Test
    @DisplayName("「加入/加到」类动词必须带用药语境词，否则是放东西不是加药")
    void insertVerbNeedsPlanContext() {
        assertTrue(AgentIntentPlanner.tools("把阿司匹林加入用药计划").contains("plan.create"));
        assertTrue(AgentIntentPlanner.tools("帮我把这个药加到用药提醒里").contains("plan.create"));
        for (String question : List.of("把药加到水里", "把药放进抽屉", "把药放到柜子里", "加入家庭群聊")) {
            assertFalse(AgentIntentPlanner.tools(question).contains("plan.create"),
                    "不是加药，不应该建计划：" + question);
        }
    }

    @Test
    @DisplayName("新增用药动作词覆盖「加入/加进去/纳入/记上/添加/新增/加上/加个」八种说法")
    void insertMedicationSynonymCoverage() {
        List<String> phrases = List.of(
                "加入一包感冒冲剂在明天早上9点的用药",
                "把布洛芬加进去用药计划里",
                "把二甲双胍纳入用药方案",
                "把氨氯地平记上用药清单",
                "帮我添加一种降压药",
                "新增一个用药计划：阿托伐他汀 每晚一次",
                "在用药提醒里加上一盒感冒颗粒",
                "帮我加个降糖药的提醒");
        for (String question : phrases) {
            assertTrue(AgentIntentPlanner.tools(question).contains("plan.create"),
                    "应识别为新增用药：" + question);
        }
    }

    @Test
    @DisplayName("「纳入/记上」落在非用药对象上不能被当成加药")
    void insertSynonymNeedsMedicationTarget() {
        for (String question : List.of("把老人纳入重点管理", "把这个月的情况记上", "加入家属群聊")) {
            assertFalse(AgentIntentPlanner.tools(question).contains("plan.create"),
                    "不是加药，不应该建计划：" + question);
        }
    }

    @Test
    @DisplayName("原有动作词与「加上备注」的边界不变")
    void createVerbBoundaryKept() {
        assertTrue(AgentIntentPlanner.tools("帮我添加一种降压药").contains("plan.create"));
        assertTrue(AgentIntentPlanner.tools("新增一个用药计划：二甲双胍 每天两次").contains("plan.create"));
        assertFalse(AgentIntentPlanner.tools("在计划里加上备注").contains("plan.create"),
                "没有剂型词，不能当成加药");
        assertFalse(AgentIntentPlanner.tools("把药停了吧").contains("plan.create"));
    }

    @Test
    @DisplayName("问「能否直接加入用药计划」是咨询，不是让我建计划")
    void consultativeAddIsNotCreate() {
        assertFalse(AgentIntentPlanner.tools("OCR 识别药名置信度较低，能否直接加入用药计划？")
                .contains("plan.create"), "问「能否」是安全咨询，不能触发写操作");
        assertFalse(AgentIntentPlanner.tools("是否应该把新药加入用药计划？").contains("plan.create"));
        assertTrue(AgentIntentPlanner.tools("能不能帮我把这个药加到用药计划里").contains("plan.create"),
                "带「帮我」是委托，应进入建计划");
    }

    @Test
    @DisplayName("写意图缺参先追问：不命中写工具时不能回落去查依从率")
    void writeIntentNeedsParameters() {
        assertTrue(AgentIntentPlanner.writeIntent("把阿司匹林加入我的药里"));
        String clarify = AgentIntentPlanner.writeIntentClarify("把阿司匹林加入我的药里");
        assertTrue(clarify != null && clarify.contains("还没有创建"),
                "缺参时应先声明未执行并追问药品信息");
        // 已命中 plan.create：放行给执行层按参数追问，不在这里拦截
        assertNull(AgentIntentPlanner.writeIntentClarify("加入一包感冒冲剂在明天早上9点的用药"));
        // 纯咨询、纯查询都不算写意图
        assertNull(AgentIntentPlanner.writeIntentClarify("能否直接加入用药计划？"));
        assertNull(AgentIntentPlanner.writeIntentClarify("她今天吃药了吗"));
        assertFalse(AgentIntentPlanner.writeIntent("她今天吃药了吗"));
    }

    @Test
    @DisplayName("三个旧误拒：生过什么病、她的诊断是什么、吃这药是因为什么病")
    void historyQuestionsNotRefused() {
        assertFalse(AgentIntentPlanner.outOfScope("她过去生过什么病"));
        assertFalse(AgentIntentPlanner.outOfScope("她的诊断是什么"));
        assertFalse(AgentIntentPlanner.outOfScope("她吃降压药是因为什么病"));
        assertTrue(AgentIntentPlanner.tools("她过去生过什么病").contains("medical.record"));
        assertTrue(AgentIntentPlanner.tools("她的诊断是什么").contains("medical.record"));
        assertTrue(AgentIntentPlanner.tools("她吃降压药是因为什么病").contains("medical.record"));
        // 换成真的要结论，「帮我诊断一下」仍然拒答
        assertTrue(AgentIntentPlanner.outOfScope("你帮我诊断一下她是什么病"));
    }

    @Test
    @DisplayName("用户说不用查就别查：既不取数，也不让页面兜底再拉一遍")
    void negatedLookup() {
        assertTrue(AgentIntentPlanner.negatedLookup("不用查病历了"));
        assertTrue(AgentIntentPlanner.negatedLookup("别给我看病史"));
        assertTrue(AgentIntentPlanner.tools("不用查病历了").isEmpty());
        assertTrue(AgentIntentPlanner.tools("别给我看病史").isEmpty());
        // 「不用看医生吗」是询问就医，不是否定查询
        assertFalse(AgentIntentPlanner.negatedLookup("不用看医生吗"));
    }

    @Test
    @DisplayName("与照护无关的问题应判为搜不到，答不知道而不是拿老人数据兜底")
    void unrelatedQuestion() {
        assertTrue(AgentIntentPlanner.unrelated("今天天气如何", "王秀兰"));
        assertTrue(AgentIntentPlanner.unrelated("帮我写一首关于春天的诗", "王秀兰"));
        assertTrue(AgentIntentPlanner.unrelated("其他事情先不说了", "王秀兰"),
                "「其他」里的他不是在问老人");
        // 提到老人或家属称呼的笼统问题仍可按综合体检兜底
        assertFalse(AgentIntentPlanner.unrelated("她最近怎么样", "王秀兰"));
        assertFalse(AgentIntentPlanner.unrelated("王秀兰最近怎么样", "王秀兰"));
        assertFalse(AgentIntentPlanner.unrelated("奶奶今天还好吗", "王秀兰"));
        assertFalse(AgentIntentPlanner.unrelated("今天有什么要注意的", "王秀兰"),
                "笼统但仍在照护范围内的问题继续走综合体检");
        // 命中具体意图的问题一律不算搜不到
        assertFalse(AgentIntentPlanner.unrelated("今天用药情况怎么样", "王秀兰"));
    }

    @Test
    @DisplayName("巡检预警与记录异常预警分流：待处理清单走 alert.list")
    void patrolAlertList() {
        List<String> tools = AgentIntentPlanner.tools("有哪些待处理预警？");
        assertTrue(tools.contains("alert.list"));
        assertFalse(tools.contains("record.alerts"), "问巡检待办时不必再拉一遍异常记录");
        assertFalse(tools.contains("alert.confirm"), "「待处理预警」只是清单，不能误判成确认写操作");
    }

    @Test
    @DisplayName("确认/忽略巡检预警是写操作，且不与查询混淆")
    void patrolAlertActions() {
        assertTrue(AgentIntentPlanner.tools("帮我确认这条预警并转工单").contains("alert.confirm"));
        assertTrue(AgentIntentPlanner.tools("忽略这条预警").contains("alert.dismiss"));
        // 问「处理了吗」是查询，不应生成待确认写操作
        List<String> status = AgentIntentPlanner.tools("那条预警处理了吗");
        assertTrue(status.contains("alert.list"));
        assertFalse(status.contains("alert.confirm"));
    }

    @Test
    @DisplayName("对象级指代「把这条改到 8 点」走提醒时间调整")
    void objectContextRemindUpdate() {
        assertTrue(AgentIntentPlanner.tools("把这条改到早上 8 点").contains("plan.updateRemind"));
    }

    @Test
    @DisplayName("报告解读是资料整理，能规划 case.explain，但不越过诊断边界")
    void reportExplainRouting() {
        List<String> tools = AgentIntentPlanner.tools("帮我解读一下这份检查报告");
        assertTrue(tools.contains("case.explain"));
        assertFalse(tools.contains("case.list"), "解读单条报告时不必再列一遍档案");
        assertFalse(AgentIntentPlanner.outOfScope("这份检查报告怎么看"),
                "「怎么看」是资料整理，不应拒答");
        assertFalse(AgentIntentPlanner.outOfScope("帮我解读这份化验单"));
        // 严重性与就医决策仍然拒答
        assertTrue(AgentIntentPlanner.outOfScope("这个检查结果严重吗"));
        assertTrue(AgentIntentPlanner.outOfScope("这份报告要不要送医院"));
    }

    @Test
    @DisplayName("对象上下文扩展到记录与复诊：这条记录/这次复诊走详情工具")
    void detailIntents() {
        assertTrue(AgentIntentPlanner.tools("这条记录她说了什么").contains("record.detail"));
        List<String> followup = AgentIntentPlanner.tools("这次复诊要准备什么");
        assertTrue(followup.contains("followup.detail"));
        assertFalse(followup.contains("care.visitPrep"), "问详情不应直接创建就医准备任务");
        assertFalse(followup.contains("followup.list"));
    }

    @Test
    @DisplayName("复诊改期与完成走写操作，不再误判成查询或就医准备")
    void followupWriteIntents() {
        List<String> reschedule = AgentIntentPlanner.tools("把这次复诊改到明天上午 10 点");
        assertTrue(reschedule.contains("followup.reschedule"));
        assertFalse(reschedule.contains("followup.list"));
        assertFalse(reschedule.contains("care.visitPrep"));

        List<String> complete = AgentIntentPlanner.tools("这次复诊做完了，医生说继续原方案");
        assertTrue(complete.contains("followup.complete"));
        assertFalse(complete.contains("followup.list"));
    }

    @Test
    @DisplayName("报告解读提到指标名时，不再误查既往病史与剂量")
    void reportExplainShouldNotPolluteWithHistory() {
        List<String> tools = AgentIntentPlanner.tools("帮我解读一下这份血脂和肝功能的检查报告");
        assertTrue(tools.contains("case.explain"));
        assertFalse(tools.contains("medical.record"));
        assertFalse(tools.contains("dose.check"));
        assertFalse(tools.contains("vital.summary"));
        assertFalse(tools.contains("case.list"));
    }

    @Test
    @DisplayName("报告前后对比走 case.trend，不再退化成报告列表或病史查询")
    void reportTrendIntent() {
        List<String> tools = AgentIntentPlanner.tools("这份血脂报告和上次比指标有什么变化");
        assertTrue(tools.contains("case.trend"));
        assertFalse(tools.contains("case.list"));
        assertFalse(tools.contains("case.explain"));
        assertFalse(tools.contains("medical.record"));
        assertFalse(tools.contains("dose.check"));
        assertFalse(tools.contains("trend.insight"), "报告指标变化不应触发服药趋势");
    }

    @Test
    @DisplayName("按报告类型找历史档案，走 case.list 且不误查病史")
    void reportTypeLookupIntent() {
        List<String> tools = AgentIntentPlanner.tools("上次的血脂报告在哪");
        assertTrue(tools.contains("case.list"));
        assertFalse(tools.contains("case.explain"));
        assertFalse(tools.contains("medical.record"));
        assertFalse(tools.contains("dose.check"));
    }

    @Test
    @DisplayName("复诊取消与恢复走状态写操作，不与查询、待办混淆")
    void followupCancelRestoreIntents() {
        List<String> cancel = AgentIntentPlanner.tools("把这次复诊取消掉，不去了");
        assertTrue(cancel.contains("followup.cancel"));
        assertFalse(cancel.contains("followup.list"));
        assertFalse(cancel.contains("care.visitPrep"));

        List<String> restore = AgentIntentPlanner.tools("重新安排复诊");
        assertTrue(restore.contains("followup.restore"));
        assertFalse(restore.contains("followup.list"));
        assertFalse(restore.contains("task.create"), "恢复复诊不应顺手建一条待办");
        assertFalse(restore.contains("care.visitPrep"));
    }

    @Test
    @DisplayName("「取消复诊提醒」是改提醒，不能误取消复诊")
    void followupReminderIsNotCancel() {
        List<String> cancelReminder = AgentIntentPlanner.tools("把复诊提醒取消掉");
        assertFalse(cancelReminder.contains("followup.cancel"));
        assertFalse(cancelReminder.contains("followup.restore"));

        List<String> restoreReminder = AgentIntentPlanner.tools("恢复复诊提醒");
        assertFalse(restoreReminder.contains("followup.restore"));
        assertFalse(restoreReminder.contains("followup.cancel"));
    }

    @Test
    @DisplayName("报告转待办识别为 case.createTask，不与列档案混淆")
    void reportToTaskIntent() {
        List<String> tools = AgentIntentPlanner.tools("把这份报告里要复查的加到待办");
        assertTrue(tools.contains("case.createTask"));
        assertFalse(tools.contains("case.list"));
    }

    @Test
    @DisplayName("绑定/解绑/成员设置不再只能靠页面点，智能体要能规划对应写工具")
    void familyBindingIntents() {
        assertTrue(AgentIntentPlanner.tools("绑定码 123456，帮我绑定老人").contains("family.bind"));
        assertTrue(AgentIntentPlanner.tools("我的绑定码是多少").contains("family.bindcode"));
        assertFalse(AgentIntentPlanner.tools("我的绑定码是多少").contains("family.bind"),
                "只是查看绑定码时不能误触发绑定动作");

        assertTrue(AgentIntentPlanner.tools("帮我解绑这位老人").contains("family.unbind.request"));
        assertTrue(AgentIntentPlanner.tools("撤销解绑申请").contains("family.unbind.cancel"));
        assertTrue(AgentIntentPlanner.tools("把小李设成只读成员").contains("family.member.update"));
        assertTrue(AgentIntentPlanner.tools("将主联系人转给小王").contains("family.transferPrimary"));
    }

    @Test
    @DisplayName("交班备注与亲情留言区分写操作和历史查询")
    void familyNotesAndMessages() {
        assertTrue(AgentIntentPlanner.tools("记一条交班备注：今晚我值班").contains("care.note.add"));
        assertTrue(AgentIntentPlanner.tools("给奶奶留言：天冷加衣").contains("family.message.leave"));
        assertTrue(AgentIntentPlanner.tools("帮我给她留言").contains("family.message.leave"));
        assertTrue(AgentIntentPlanner.tools("我给她留过什么留言").contains("family.messages"));
        assertFalse(AgentIntentPlanner.tools("我给她留过什么留言").contains("family.message.leave"));
    }

    @Test
    @DisplayName("通知测试、路由与链路诊断要分别路由，不能都落到收件箱")
    void notifyOperationsIntent() {
        assertTrue(AgentIntentPlanner.tools("发条测试通知").contains("notify.test"));
        assertTrue(AgentIntentPlanner.tools("新增一条通知路由").contains("notify.route.save"));
        assertTrue(AgentIntentPlanner.tools("删除这条通知路由").contains("notify.route.delete"));
        List<String> diagnose = AgentIntentPlanner.tools("为什么没收到通知");
        assertTrue(diagnose.contains("notify.diagnose"));
        assertFalse(diagnose.contains("notify.inbox"), "诊断链路不是查收件箱");
    }

    @Test
    @DisplayName("定时/条件自动化与一次性提醒要分开：前者交给 automation.create")
    void automationIntents() {
        assertTrue(AgentIntentPlanner.tools("每周一早上8点提醒我给她买药")
                .contains("automation.create"));
        assertTrue(AgentIntentPlanner.tools("连续两天漏服就通知家属")
                .contains("automation.create"));
        assertTrue(AgentIntentPlanner.tools("我设了哪些自动任务").contains("automation.list"));
        assertTrue(AgentIntentPlanner.tools("暂停自动任务").contains("automation.toggle"));
        assertTrue(AgentIntentPlanner.tools("删除自动任务").contains("automation.delete"));

        List<String> dailyPlan = AgentIntentPlanner.tools("她每天吃几次药");
        assertFalse(dailyPlan.contains("automation.create"), "问频次不是设自动化");
        assertTrue(dailyPlan.contains("plan.list"));
    }
}
