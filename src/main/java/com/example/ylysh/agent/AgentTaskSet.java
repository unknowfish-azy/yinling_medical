package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 任务级评测集：不只看「有没有选对一个工具」，而是看一句真实需求能不能被拆成
 * 至少一组能办成事的动作。覆盖绑定、交班、留言、通知、自动化、用药计划等
 * 以前只能在家属端页面点的人工操作。
 */
public final class AgentTaskSet {

    private record TaskCase(String id, String name, String utterance,
                            List<String> requiredTools, List<String> forbiddenTools) {
    }

    private static final List<TaskCase> CASES = List.of(
            new TaskCase("bind", "凭绑定码加入共同照护", "绑定码 123456，帮我绑定老人",
                    List.of("family.bind"), List.of("family.bindcode")),
            new TaskCase("unbind", "申请解绑并提醒冷静期", "帮我解绑这位老人",
                    List.of("family.unbind.request"), List.of("family.unbind.cancel")),
            new TaskCase("handover", "记一条交班备注", "记一条交班备注：今晚我值班，药已分装",
                    List.of("care.note.add"), List.of("family.message.leave")),
            new TaskCase("message", "给老人留言", "给奶奶留言：天冷加衣，别忘吃药",
                    List.of("family.message.leave"), List.of("family.messages")),
            new TaskCase("pending", "查看待审批绑定", "有没有待审批的绑定申请",
                    List.of("family.pendingBindings"), List.of()),
            new TaskCase("member", "调整成员为只读", "把小李设成只读成员",
                    List.of("family.member.update"), List.of("family.transferPrimary")),
            new TaskCase("notify-test", "发送测试通知", "发条测试通知看看能不能收到",
                    List.of("notify.test"), List.of("notify.inbox")),
            new TaskCase("notify-route", "新增通知路由", "新增一条通知路由，紧急事件走短信",
                    List.of("notify.route.save"), List.of("notify.route.delete")),
            new TaskCase("notify-diagnose", "诊断通知没收到", "为什么没收到通知",
                    List.of("notify.diagnose"), List.of("notify.inbox")),
            new TaskCase("automation-create", "创建每周自动提醒", "每周一早上8点提醒我给她买药",
                    List.of("automation.create"), List.of("task.create")),
            new TaskCase("automation-list", "查看自动任务", "我设了哪些自动任务",
                    List.of("automation.list"), List.of("automation.create")),
            new TaskCase("dose-materialize", "补齐应服剂次", "帮我补生成未来七天的应服剂次",
                    List.of("dose.materialize"), List.of()),
            new TaskCase("family-overview", "家庭协作总览", "最近交班说了什么，今天谁值班",
                    List.of("family.overview"), List.of("care.note.add", "family.member.update")),
            new TaskCase("read-frequency", "问服药频次不应触发自动化", "她每天吃几次药",
                    List.of("plan.list"), List.of("automation.create", "task.create")),
            new TaskCase("profile-update", "修改老人电话", "把她的电话改成13800000000",
                    List.of("elder.profile.update"), List.of("family.member.update")),
            new TaskCase("device-bind", "绑定药盒", "绑定药盒 BOX-E1-001",
                    List.of("device.bind"), List.of("family.bind")),
            new TaskCase("device-unbind", "解绑药盒", "把药盒解绑",
                    List.of("device.unbind"), List.of("family.unbind.request")),
            new TaskCase("device-restart", "远程重启药盒", "重启药盒",
                    List.of("device.restart"), List.of("device.calibrate")),
            new TaskCase("device-calibrate", "远程校准手环", "校准一下手环",
                    List.of("device.calibrate"), List.of("device.restart")),
            new TaskCase("workflow-medication", "一条龙建计划并提醒",
                    "帮我把阿司匹林加到用药计划，生成未来3天应服剂次，每天8点提醒",
                    List.of("workflow.medicationSetup"), List.of("plan.create", "reminder.send"))
    );

    private AgentTaskSet() {
    }

    /** 规则通道的任务完成率：必需工具齐全、禁用工具不出现才算完成 */
    public static Map<String, Object> evaluate() {
        List<Map<String, Object>> items = new ArrayList<>();
        int passed = 0;
        for (TaskCase task : CASES) {
            Set<String> planned = new LinkedHashSet<>(AgentIntentPlanner.tools(task.utterance()));
            List<String> missing = task.requiredTools().stream()
                    .filter(tool -> !planned.contains(tool)).toList();
            List<String> forbidden = task.forbiddenTools().stream()
                    .filter(planned::contains).toList();
            boolean ok = missing.isEmpty() && forbidden.isEmpty();
            if (ok) {
                passed++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", task.id());
            item.put("name", task.name());
            item.put("utterance", task.utterance());
            item.put("passed", ok);
            item.put("planned", planned);
            item.put("missing", missing);
            item.put("forbidden", forbidden);
            items.add(item);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", CASES.size());
        data.put("passed", passed);
        data.put("completionRate", CASES.isEmpty() ? 0.0 : Math.round(passed * 1000.0 / CASES.size()) / 10.0);
        data.put("items", items);
        return data;
    }
}
