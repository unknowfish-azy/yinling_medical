package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 答复后的「去页面看看」快捷入口。
 * <p>
 * 智能体回答完「她这周漏了哪几次」之后，用户接下来通常是要去记录页核对；
 * 让用户自己找菜单既慢又容易找错页。这里按本轮真正执行过的工具映射到前端路由，
 * 由前端渲染成一排按钮，点一下就到对应页面。
 * <p>
 * 三条约束：
 * <ul>
 *   <li>只映射<b>确定存在</b>的页面，路由写错会把用户带到空白页，宁可少给；</li>
 *   <li>同一页面只出现一次（依从率与记录明细都指向「用药记录」），保持按钮可读；</li>
 *   <li>顺序即优先级：呼救、预警这类需要马上处理的排在最前，知识库、周报排后。</li>
 * </ul>
 */
public final class AgentQuickLinks {

    /** 一次最多给几个入口：多了用户反而不知道该点哪个 */
    private static final int MAX_LINKS = 4;

    /**
     * @param tool        触发这个入口的工具名，前端可据此做埋点
     * @param label       按钮文案，面向家属的短句
     * @param path        前端路由
     * @param description 一句话说明去那儿能看什么
     */
    public record QuickLink(String tool, String label, String path, String description) {
    }

    /** 顺序即展示优先级 */
    private static final Map<String, QuickLink> CATALOG = new LinkedHashMap<>();

    static {
        // 需要马上处理的：呼救与预警
        register("sos.pending", "去处理呼救", "/emergency", "查看未处理的 SOS 事件");
        register("record.alerts", "查看异常预警", "/alerts", "回看需要跟进的异常记录");
        register("alert.list", "查看异常预警", "/alerts", "回看巡检查出的预警");
        register("alert.confirm", "查看异常预警", "/alerts", "确认后的预警都在这里");
        register("alert.dismiss", "查看异常预警", "/alerts", "已处理的预警都在这里");
        register("risk.score", "查看风险详情", "/dashboard", "风险分构成与可解释依据");

        // 用药主线
        register("plan.list", "打开用药计划", "/plan", "剂量、时间与餐前餐后");
        register("plan.create", "打开用药计划", "/plan", "新增的计划都在这里");
        register("plan.update", "打开用药计划", "/plan", "核对刚调整的剂量与时间");
        register("plan.updateRemind", "打开用药计划", "/plan", "核对刚调整的提醒时间");
        register("plan.review", "在服用药安全", "/plan/safety", "相互作用与剂量合理性");
        register("dose.check", "在服用药安全", "/plan/safety", "剂量依据与冲突结论");
        register("stock.alerts", "查看药品库存", "/plan", "低库存药品与补药入口");
        register("stock.query", "查看药品库存", "/plan", "每种药的余量与可用天数");
        register("stock.refill", "查看药品库存", "/plan", "补药工单进度");
        register("workflow.medicationSetup", "打开用药计划", "/plan", "按流程补齐用药方案");

        // 记录与体征
        register("record.adherence", "查看用药记录", "/records", "每一次服药与漏服的明细");
        register("record.list", "查看用药记录", "/records", "逐条核对服药记录");
        register("record.detail", "查看用药记录", "/records", "单次服药的完整记录");
        register("photo.verify", "查看服药记录", "/records", "服药照片与核验结论");
        register("dose.board", "查看应服看板", "/records", "今天该吃哪几次、吃了没有");
        register("dose.mark", "查看用药记录", "/records", "补记结果已写入记录");
        register("dose.cancel", "查看应服看板", "/records", "已取消的那一顿不再计入应服");
        register("vital.summary", "查看健康跟踪", "/health-track", "体征趋势与复诊安排");
        register("vital.record", "查看健康跟踪", "/health-track", "新记录的体征");
        register("followup.list", "查看复诊日程", "/health-track", "下次复诊与要带的东西");
        register("followup.detail", "查看复诊日程", "/health-track", "复诊详情与准备事项");
        register("followup.create", "查看复诊日程", "/health-track", "新建的复诊日程");
        register("followup.reschedule", "查看复诊日程", "/health-track", "改期后的安排");
        register("followup.complete", "查看复诊日程", "/health-track", "已完成的复诊");
        register("followup.cancel", "查看复诊日程", "/health-track", "已取消的复诊");
        register("followup.restore", "查看复诊日程", "/health-track", "恢复后的复诊");
        register("report.weekly", "查看健康周报", "/weekly", "本周用药与异常汇总");

        // 安全与位置
        register("location.track", "查看位置轨迹", "/location", "外出路线、停留与越界");
        register("geofence.list", "查看电子围栏", "/location", "围栏范围与越界提醒");
        register("geofence.save", "查看电子围栏", "/location", "刚设置的围栏");
        register("geofence.delete", "查看电子围栏", "/location", "当前生效的围栏");
        register("device.status", "查看设备状态", "/device", "药盒与手环的在线、电量");
        register("device.bind", "查看设备状态", "/device", "已绑定的智能设备");
        register("device.unbind", "查看设备状态", "/device", "设备绑定关系");
        register("device.restart", "查看设备状态", "/device", "重启后的上报情况");
        register("device.calibrate", "查看设备状态", "/device", "校准后的读数");

        // 家庭协作与提醒
        register("family.notify", "查看提醒与关怀", "/remind", "已发出的提醒与回执");
        register("reminder.list", "查看提醒记录", "/remind", "提醒是否送达、是否回应");
        register("reminder.send", "查看提醒与关怀", "/remind", "刚发出的提醒");
        register("family.members", "家庭协作", "/care", "成员分工与联系方式");
        register("checkin.list", "查看报平安记录", "/home", "老人一键报平安与心情备注");
        register("family.overview", "家庭协作", "/care", "家庭协作总览");
        register("family.pendingBindings", "家庭协作", "/care", "待审批的绑定申请");
        register("family.approve", "家庭协作", "/care", "审批结果与成员列表");
        register("family.reject", "家庭协作", "/care", "审批结果与成员列表");
        register("family.member.remove", "家庭协作", "/care", "当前家庭成员");
        register("family.transferPrimary", "家庭协作", "/care", "主联系人变更结果");
        register("family.messages", "亲情留言", "/care", "家人之间的留言");
        register("family.message.leave", "亲情留言", "/care", "刚留下的留言");
        register("family.bindcode", "家庭协作", "/care", "邀请家人绑定的绑定码");
        register("family.bind", "家庭协作", "/care", "已绑定的老人");
        register("family.member.update", "家庭协作", "/care", "成员信息");
        register("elder.profile", "家庭协作", "/care", "老人档案与照护关系");
        register("elder.profile.update", "家庭协作", "/care", "刚更新的老人档案");
        register("care.note.add", "家庭协作", "/care", "交班备注");
        register("notify.inbox", "通知设置", "/notify-settings", "已收到的通知");
        register("notify.preference", "通知设置", "/notify-settings", "谁在什么情况下收到通知");
        register("notify.preference.update", "通知设置", "/notify-settings", "刚调整的通知偏好");
        register("notify.routes", "通知设置", "/notify-settings", "通知路由");
        register("notify.diagnose", "通知设置", "/notify-settings", "通知链路诊断结果");
        register("notify.ack", "通知设置", "/notify-settings", "已读状态");
        register("notify.test", "通知设置", "/notify-settings", "测试通知的送达情况");
        register("notify.route.save", "通知设置", "/notify-settings", "通知路由");
        register("notify.route.delete", "通知设置", "/notify-settings", "通知路由");

        // 档案、知识与社区
        register("medical.record", "病例档案", "/cases", "病历原件与检查报告");
        register("case.list", "病例档案", "/cases", "已上传的病历");
        register("case.detail", "病例档案", "/cases", "这份病历的完整内容");
        register("case.explain", "病例档案", "/cases", "报告解读与复查建议");
        register("case.trend", "病例档案", "/cases", "指标前后对比");
        register("case.delete", "病例档案", "/cases", "档案列表");
        register("case.createTask", "查看任务中心", "/tasks", "从报告生成的待办");
        register("knowledge.search", "打开用药知识库", "/kg/library", "药物用法与护理科普");
        register("workorder.create", "社区工单", "/community-care", "转社区后的工单进度");
        register("care.visitPrep", "就医随身包", "/travel-pack", "就医要带的资料");
        register("travel.pack", "就医随身包", "/travel-pack", "一页式就医摘要");
        register("caregiver.history", "照护者支持", "/caregiver", "负担评估与分工建议");
        register("caregiver.submit", "照护者支持", "/caregiver", "刚提交的负担评估");
        register("trend.insight", "照护效果", "/effect", "依从率与风险的趋势变化");
        register("task.list", "查看任务中心", "/tasks", "待办与已完成任务");
        register("task.create", "查看任务中心", "/tasks", "刚创建的照护任务");
        register("task.complete", "查看任务中心", "/tasks", "任务完成情况");
    }

    private AgentQuickLinks() {
    }

    private static void register(String tool, String label, String path, String description) {
        CATALOG.put(tool, new QuickLink(tool, label, path, description));
    }

    /**
     * 按本轮执行过的工具给出快捷入口。
     *
     * @param executedTools 本轮成功执行（或计划执行）的工具名；null / 空返回空列表
     * @return 按优先级排序、同页面去重后最多 {@value #MAX_LINKS} 个入口
     */
    public static List<QuickLink> resolve(Collection<String> executedTools) {
        if (executedTools == null || executedTools.isEmpty()) {
            return List.of();
        }
        Set<String> used = new LinkedHashSet<>(executedTools);
        List<QuickLink> links = new ArrayList<>();
        Set<String> visitedPaths = new LinkedHashSet<>();
        // 遍历目录而不是遍历入参：这样输出顺序稳定，测试与前端排布都可预期
        for (Map.Entry<String, QuickLink> entry : CATALOG.entrySet()) {
            if (!used.contains(entry.getKey())) {
                continue;
            }
            QuickLink link = entry.getValue();
            if (!visitedPaths.add(link.path())) {
                continue;
            }
            links.add(link);
            if (links.size() >= MAX_LINKS) {
                break;
            }
        }
        return links;
    }

    /** 转成直接可放进响应体的结构，字段名与前端约定一致 */
    public static List<Map<String, Object>> toMaps(Collection<String> executedTools) {
        List<Map<String, Object>> data = new ArrayList<>();
        for (QuickLink link : resolve(executedTools)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("tool", link.tool());
            item.put("label", link.label());
            item.put("path", link.path());
            item.put("description", link.description());
            data.add(item);
        }
        return data;
    }
}
