package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.agent.ElderNursePrompt;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderFamilyMessage;
import com.example.ylysh.entity.ElderNurseInteraction;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.nurse.NurseIntent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 老人端数字护士：把"念稿播报"升级为可对话、可感知情境、可升级求助的照护入口。
 * <p>
 * 设计原则：
 * <ul>
 *   <li>全部意图走本地规则与本人真实数据，不依赖大模型，断网/未配置云服务仍可用；</li>
 *   <li>医疗信息只复述本人用药计划，超出范围统一引导问医生或家属，不编造；</li>
 *   <li>不适、跌倒、找家人等动作会真实通知家属并按需生成社区工单，且写审计留痕。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ElderNurseService {

    private static final int MAX_MESSAGE_LENGTH = 300;
    private static final int DEFAULT_SNOOZE_MINUTES = 10;
    private static final long ESCALATE_DEDUPE_MINUTES = 30;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final Pattern NICKNAME_PATTERN =
            Pattern.compile("(?:以后|今后|从今天起)?(?:请)?叫我([\\u4e00-\\u9fa5A-Za-z0-9]{1,6})");

    private final ElderService elderService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final DoseTaskService doseTaskService;
    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final NotificationService notificationService;
    private final EventStreamService eventStreamService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final EmergencyEventService emergencyEventService;
    private final ElderNurseMemoryService memoryService;
    private final ElderNurseInteractionService interactionService;
    private final ElderFamilyMessageService familyMessageService;
    private final AuditLogService auditLogService;
    /** 开放问题兜底用：只在规则没命中时调用，失败不影响任何取数与动作 */
    private final LlmClientService llmClient;

    /**
     * 老人端首屏情境：问候、今日进度、下一顿、连续坚持天数、未读留言与快捷指令。
     */
    public Map<String, Object> context() {
        Long elderId = UserContext.getUserId();
        Elder elder = elderService.getById(elderId);
        String nickname = memoryService.get(elderId, ElderNurseMemoryService.KEY_NICKNAME)
                .orElseGet(() -> elder == null || !StringUtils.hasText(elder.getName())
                        ? "您" : elder.getName());

        LocalDateTime now = LocalDateTime.now();
        List<VoiceRecord> todayRecords = todayRecords(elderId);
        List<MedicationPlan> plans = enabledPlans(elderId);
        long taken = todayRecords.stream().filter(r -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(r.getStatus())).count();
        long pending = todayRecords.stream().filter(r -> Integer.valueOf(VoiceRecord.STATUS_PENDING).equals(r.getStatus())).count();
        Set<Long> takenPlanIds = todayRecords.stream()
                .filter(r -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(r.getStatus()))
                .map(VoiceRecord::getPlanId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<String, Object> nextDose = null;
        MedicationPlan next = plans.stream()
                .filter(plan -> plan.getRemindTime() != null && plan.getRemindTime().isAfter(now.toLocalTime()))
                .filter(plan -> !takenPlanIds.contains(plan.getId()))
                .findFirst()
                .orElse(null);
        if (next != null) {
            nextDose = new LinkedHashMap<>();
            nextDose.put("planId", next.getId());
            nextDose.put("time", next.getRemindTime().format(TIME_FORMATTER));
            nextDose.put("medicineName", next.getMedicineName());
            nextDose.put("dosage", next.getDosage());
            nextDose.put("minutesLeft", Duration.between(now.toLocalTime(), next.getRemindTime()).toMinutes());
        }

        // 到点但还没确认的那一顿，优先提醒
        Map<String, Object> overdue = null;
        MedicationPlan missedPlan = plans.stream()
                .filter(plan -> plan.getRemindTime() != null && plan.getRemindTime().isBefore(now.toLocalTime()))
                .filter(plan -> !takenPlanIds.contains(plan.getId()))
                .reduce((first, second) -> second)
                .orElse(null);
        if (missedPlan != null && pending > 0) {
            overdue = new LinkedHashMap<>();
            overdue.put("planId", missedPlan.getId());
            overdue.put("time", missedPlan.getRemindTime().format(TIME_FORMATTER));
            overdue.put("medicineName", missedPlan.getMedicineName());
            overdue.put("dosage", missedPlan.getDosage());
        }

        int streak = streakDays(elderId);
        long unread = familyMessageService.lambdaQuery()
                .eq(ElderFamilyMessage::getElderId, elderId)
                .eq(ElderFamilyMessage::getReadFlag, 0)
                .count();

        // 今日应服/已服走台账，不能数计划条数：一个计划一天可能多次，
        // 计划条数既不含"今天已到点才计"，也不认台账里的取消与人工补记。
        Map<String, Object> todayBoard = doseTaskService.board(elderId, plans, 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> todayItems = (List<Map<String, Object>>) todayBoard.getOrDefault("items", List.of());
        Map<String, Object> todayItem = todayItems.isEmpty() ? Map.of() : todayItems.get(0);
        int totalToday = number(todayItem.get("due"), plans.size());
        int takenToday = number(todayItem.get("taken"), (int) taken);

        Map<String, Object> today = new LinkedHashMap<>();
        today.put("total", totalToday);
        today.put("taken", takenToday);
        today.put("pending", pending);
        today.put("remaining", Math.max(0, totalToday - takenToday));

        List<Map<String, Object>> suggestions = List.of(
                suggestion("我吃药了吗", "我吃药了吗"),
                suggestion("下一顿什么时候", "下一顿什么时候"),
                suggestion("我不舒服", "我有点不舒服"),
                suggestion("帮我叫家人", "帮我叫家人"));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("nickname", nickname);
        data.put("greeting", greeting(nickname, now.toLocalTime()) + contextSentence(today, nextDose, overdue));
        data.put("today", today);
        data.put("nextDose", nextDose);
        data.put("overdue", overdue);
        data.put("streakDays", streak);
        data.put("streakText", streak <= 0 ? "从今天开始记录" : "已连续 " + streak + " 天按时服药");
        data.put("unreadMessages", unread);
        data.put("suggestions", suggestions);
        data.put("mood", overdue != null ? "caring" : "idle");
        return data;
    }

    /**
     * 一次对话：识别意图、查真实数据后回答，必要时升级通知并写入交互记录。
     */
    public Map<String, Object> chat(String message, String sessionId) {
        long startedAt = System.currentTimeMillis();
        Long elderId = UserContext.getUserId();
        Elder elder = elderService.getById(elderId);
        String text = message == null ? "" : message.trim();
        if (text.length() > MAX_MESSAGE_LENGTH) {
            text = text.substring(0, MAX_MESSAGE_LENGTH);
        }

        // 称呼偏好："以后叫我王奶奶"，直接记住并回应
        Matcher nicknameMatcher = NICKNAME_PATTERN.matcher(text);
        if (nicknameMatcher.find()) {
            String nickname = nicknameMatcher.group(1);
            memoryService.remember(elderId, ElderNurseMemoryService.KEY_NICKNAME, nickname);
            Map<String, Object> result = reply("NICKNAME", "好的，以后我就叫您" + nickname + "。", "none");
            persist(elderId, sessionId, text, "NICKNAME", result, startedAt, null);
            return result;
        }

        NurseIntent intent = NurseIntent.match(text);
        String escalate = "none";
        String reply;
        List<Map<String, Object>> actions = new ArrayList<>();
        String nickname = memoryService.get(elderId, ElderNurseMemoryService.KEY_NICKNAME)
                .orElseGet(() -> elder == null || !StringUtils.hasText(elder.getName())
                        ? "您" : elder.getName());

        switch (intent) {
            case FALL -> {
                escalate = "critical";
                triggerFall(elder);
                reply = "别动，我马上帮您呼叫家人和社区。请先慢慢呼吸，如果能动，按一下红色 SOS 按钮。";
                actions.add(action("emergency", "已呼叫家属与社区"));
            }
            case DISCOMFORT -> {
                boolean critical = isCritical(text);
                escalate = critical ? "critical" : "warning";
                escalateDiscomfort(elder, text, critical);
                reply = critical
                        ? "我马上帮您告诉家人和社区，请先坐下或躺下，不要走动。如果家里有人请大声呼救，或按红色 SOS 按钮。"
                        : "我已经帮您告诉家人了。请先慢慢坐下，深呼吸，喝一点温水。如果越来越难受，请按红色 SOS 按钮。";
                actions.add(action("family", "已通知家属"));
            }
            case CALL_FAMILY -> {
                callFamily(elder, text);
                reply = "已经帮您给家人发了消息，他们会尽快联系您。您先坐着休息，别着急。";
                actions.add(action("family", "已通知家属"));
            }
            case SNOOZE -> {
                Optional<VoiceRecord> pending = latestPending(elderId);
                if (pending.isEmpty()) {
                    reply = "现在没有等您确认的用药提醒，不需要延后。";
                } else {
                    snoozeRecord(pending.get(), DEFAULT_SNOOZE_MINUTES);
                    reply = "好的，" + DEFAULT_SNOOZE_MINUTES + " 分钟后再提醒您。";
                    actions.add(action("snooze", "延后 " + DEFAULT_SNOOZE_MINUTES + " 分钟"));
                }
            }
            case SKIP -> {
                Optional<VoiceRecord> pending = latestPending(elderId);
                if (pending.isEmpty()) {
                    reply = "现在没有待确认的用药提醒，不用跳过。";
                } else {
                    skipRecord(pending.get(), "老人主动说：" + text, elder);
                    reply = "好的，这一顿先帮您记下，也会告诉家人。如果不舒服不想吃，请跟我说「我不舒服」。";
                    actions.add(action("skip", "已记录跳过"));
                }
            }
            case NOT_TAKEN -> {
                Optional<VoiceRecord> pending = latestPending(elderId);
                if (pending.isEmpty()) {
                    reply = "好的，我记下了：您说还没吃药。现在没有等您确认的提醒，下一次提醒时请按时服药。";
                } else {
                    alertNotTaken(pending.get(), text, elder);
                    escalate = "warning";
                    reply = "好的，我记下了：您还没吃药。已经告诉家人了，现在就吃，吃完按一下大按钮。";
                    actions.add(action("family", "已通知家属"));
                }
            }
            case NEXT_DOSE -> reply = nextDoseReply(elderId);
            case MED_INFO -> reply = medInfoReply(elderId);
            case TAKEN_TODAY -> reply = takenTodayReply(elderId, nickname);
            case GREETING -> reply = context().get("greeting") + "您可以直接问我：吃药了吗、下一顿什么时候。";
            case HELP -> reply = "我可以帮您：查今天吃没吃药、说下一顿时间、讲药品用法、"
                    + "联系家人、记录不舒服。您直接说就行。";
            // 规则没命中的开放问题（"我这两天腿有点肿"）：交给大模型按老人口径回答。
            // 这条兜底不取数、不触发通知、不建工单，答不出来退回帮助话术，不会误伤
            case UNKNOWN -> reply = freeformReply(nickname, text, elderId);
            default -> reply = "我在听，您慢慢说。";
        }

        memoryService.remember(elderId, ElderNurseMemoryService.KEY_LAST_TOPIC, intent.getLabel());
        Map<String, Object> result = reply(intent.name(), reply, escalate);
        result.put("actions", actions);
        result.put("suggestions", context().get("suggestions"));
        persist(elderId, sessionId, text, intent.name(), result, startedAt, escalate);
        auditLogService.record("elder.nurse.chat", "elder_nurse", null,
                "数字护士对话：" + intent.getLabel(), elderId);
        return result;
    }

    /** 延后提醒：重置超时计时起点，避免 15 分钟规则立刻把记录判成漏服 */
    public Map<String, Object> snooze(Long recordId, Integer minutes) {
        Long elderId = UserContext.getUserId();
        VoiceRecord record = ownedRecord(elderId, recordId);
        if (record == null) {
            throw new IllegalStateException("提醒不存在或不属于当前老人");
        }
        if (!Integer.valueOf(VoiceRecord.STATUS_PENDING).equals(record.getStatus())) {
            throw new IllegalStateException("该提醒已处理，无需延后");
        }
        int delay = minutes == null ? DEFAULT_SNOOZE_MINUTES : Math.min(Math.max(minutes, 5), 60);
        snoozeRecord(record, delay);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recordId", record.getId());
        data.put("snoozedUntil", record.getSnoozedUntil());
        data.put("minutes", delay);
        data.put("message", "好的，" + delay + " 分钟后再提醒您");
        auditLogService.record("elder.nurse.snooze", "voice_record", recordId,
                "延后提醒 " + delay + " 分钟", elderId);
        return data;
    }

    /** 主动跳过：标记本次不服，并告知家属，不按漏服升级 */
    public Map<String, Object> skip(Long recordId, String reason) {
        Long elderId = UserContext.getUserId();
        VoiceRecord record = ownedRecord(elderId, recordId);
        if (record == null) {
            throw new IllegalStateException("提醒不存在或不属于当前老人");
        }
        String finalReason = StringUtils.hasText(reason) ? reason.trim() : "老人主动跳过";
        if (Integer.valueOf(VoiceRecord.STATUS_SKIPPED).equals(record.getStatus())) {
            // 重复提交（双击/断网重试）回到同一结果，不再二次通知家属
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("recordId", record.getId());
            data.put("status", VoiceRecord.STATUS_SKIPPED);
            data.put("message", "已记录跳过，家属会看到");
            data.put("idempotent", true);
            return data;
        }
        if (!Integer.valueOf(VoiceRecord.STATUS_PENDING).equals(record.getStatus())) {
            throw new IllegalStateException("该提醒已处理，无需跳过");
        }
        Elder elder = elderService.getById(elderId);
        skipRecord(record, finalReason, elder);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recordId", record.getId());
        data.put("status", VoiceRecord.STATUS_SKIPPED);
        data.put("message", "已记录跳过，家属会看到");
        auditLogService.record("elder.nurse.skip", "voice_record", recordId,
                "主动跳过本次用药：" + finalReason, elderId);
        return data;
    }

    /** 用药后随访：不舒服则走与对话相同的升级链路 */
    public Map<String, Object> followUp(Long recordId, Boolean uncomfortable, String feeling) {
        Long elderId = UserContext.getUserId();
        Elder elder = elderService.getById(elderId);
        if (Boolean.TRUE.equals(uncomfortable)) {
            String detail = StringUtils.hasText(feeling) ? feeling.trim() : "服药后不舒服";
            escalateDiscomfort(elder, detail, isCritical(detail));
            auditLogService.record("elder.nurse.followup", "voice_record", recordId,
                    "服药后反馈不适：" + detail, elderId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("escalated", true);
            data.put("reply", "我已经帮您告诉家人了。请先坐下休息，如果越来越难受，请按红色 SOS 按钮。");
            return data;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("escalated", false);
        data.put("reply", "好的，那就好。多喝一点温水，有不舒服随时叫我。");
        return data;
    }

    /** 交互满意度：1 不满意 / 2 一般 / 3 满意 */
    public void feedback(Long interactionId, Integer rating) {
        Long elderId = UserContext.getUserId();
        ElderNurseInteraction interaction = interactionService.getById(interactionId);
        if (interaction == null || !elderId.equals(interaction.getElderId())) {
            throw new IllegalStateException("交互记录不存在");
        }
        int score = rating == null ? 2 : Math.min(Math.max(rating, 1), 3);
        interaction.setSatisfaction(score);
        interactionService.updateById(interaction);
    }

    /** 亲情留言：返回未读与最近留言，并把未读标记为已读 */
    public Map<String, Object> messages() {
        Long elderId = UserContext.getUserId();
        List<ElderFamilyMessage> list = familyMessageService.lambdaQuery()
                .eq(ElderFamilyMessage::getElderId, elderId)
                .orderByDesc(ElderFamilyMessage::getCreatedAt)
                .last("LIMIT 5")
                .list();
        List<Map<String, Object>> items = new ArrayList<>();
        for (ElderFamilyMessage message : list) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", message.getId());
            item.put("content", message.getContent());
            item.put("createdAt", message.getCreatedAt() == null ? null
                    : message.getCreatedAt().format(DATE_TIME_FORMATTER));
            item.put("unread", Integer.valueOf(0).equals(message.getReadFlag()));
            item.put("familyName", familyName(message.getFamilyUserId()));
            items.add(item);
            if (Integer.valueOf(0).equals(message.getReadFlag())) {
                message.setReadFlag(1);
                message.setReadAt(LocalDateTime.now());
                familyMessageService.updateById(message);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", items);
        data.put("count", items.size());
        return data;
    }

    /**
     * 数字护士服务数据：给家属端效果评估使用，证明"真的有人在用、真的有用"。
     */
    public Map<String, Object> stats(List<Long> elderIds, int days) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", days);
        if (elderIds == null || elderIds.isEmpty()) {
            data.put("interactions", 0);
            data.put("satisfactionAvg", null);
            return data;
        }
        LocalDateTime from = LocalDateTime.now().minusDays(days);
        List<ElderNurseInteraction> interactions = interactionService.lambdaQuery()
                .in(ElderNurseInteraction::getElderId, elderIds)
                .ge(ElderNurseInteraction::getCreatedAt, from)
                .list();
        Map<String, Long> byIntent = interactions.stream()
                .filter(item -> StringUtils.hasText(item.getIntent()))
                .collect(Collectors.groupingBy(ElderNurseInteraction::getIntent, Collectors.counting()));
        long escalated = interactions.stream()
                .filter(item -> StringUtils.hasText(item.getEscalateLevel())
                        && !"none".equals(item.getEscalateLevel()))
                .count();
        List<Integer> ratings = interactions.stream()
                .map(ElderNurseInteraction::getSatisfaction)
                .filter(Objects::nonNull)
                .toList();
        double avgLatency = interactions.stream()
                .map(ElderNurseInteraction::getLatencyMs)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .average().orElse(0);

        long snoozed = voiceRecordService.lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .ge(VoiceRecord::getCreatedAt, from)
                .isNotNull(VoiceRecord::getSnoozedUntil)
                .count();
        long skipped = voiceRecordService.lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .ge(VoiceRecord::getCreatedAt, from)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_SKIPPED)
                .count();
        long unread = familyMessageService.lambdaQuery()
                .in(ElderFamilyMessage::getElderId, elderIds)
                .ge(ElderFamilyMessage::getCreatedAt, from)
                .count();

        data.put("interactions", interactions.size());
        data.put("byIntent", byIntent);
        data.put("escalated", escalated);
        data.put("satisfactionAvg", ratings.isEmpty() ? null
                : Math.round(ratings.stream().mapToInt(Integer::intValue).average().orElse(0) * 10) / 10.0);
        data.put("satisfactionCount", ratings.size());
        data.put("avgLatencyMs", Math.round(avgLatency));
        data.put("snoozed", snoozed);
        data.put("skipped", skipped);
        data.put("familyMessages", unread);
        return data;
    }

    // ---------------------------------------------------------------- 内部实现

    private void persist(Long elderId, String sessionId, String input, String intent,
                         Map<String, Object> result, long startedAt, String escalate) {
        try {
            ElderNurseInteraction interaction = new ElderNurseInteraction();
            interaction.setElderId(elderId);
            interaction.setSessionId(sessionId);
            interaction.setInputText(input);
            interaction.setIntent(intent);
            interaction.setReplyText(String.valueOf(result.get("reply")));
            interaction.setEscalateLevel(escalate);
            interaction.setLatencyMs((int) (System.currentTimeMillis() - startedAt));
            interaction.setCreatedAt(LocalDateTime.now());
            interactionService.save(interaction);
            result.put("interactionId", interaction.getId());
        } catch (Exception e) {
            // 留痕失败不影响对话
            log.warn("数字护士交互记录写入失败 elderId={}: {}", elderId, e.getMessage());
        }
    }

    /**
     * 开放问题的兜底答复。
     * <p>
     * 只读、只对话：不取数、不触发通知、不产生工单。模型不可用或返回空时退回固定帮助话术，
     * 因此断网与未配置云服务的场景与改造前完全一致。
     */
    private String freeformReply(String nickname, String text, Long elderId) {
        String fallback = "我可以帮您：查今天吃没吃药、说下一顿时间、讲药品用法、"
                + "联系家人、记录不舒服。您直接说就行。";
        if (llmClient == null || !llmClient.isAvailable()) {
            return fallback;
        }
        try {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system",
                    "content", ElderNursePrompt.system(nickname, sceneLine(elderId))));
            messages.add(Map.of("role", "user", "content", text));
            String content = llmClient.chat(messages, List.of(), 0.4).content();
            if (content == null || content.isBlank()) {
                return fallback;
            }
            String trimmed = content.trim();
            // 提示词要求 60 字，但模型不一定听话：语音播报太长老人听不完，这里硬截
            return trimmed.length() > ElderNursePrompt.REPLY_LIMIT
                    ? trimmed.substring(0, ElderNursePrompt.REPLY_LIMIT) + "…" : trimmed;
        } catch (Exception e) {
            log.warn("老人端开放问答降级为固定话术：{}", e.getMessage());
            return fallback;
        }
    }

    /** 给模型一句情境，避免它反问「您今天吃了吗」这种它自己就能查到的事 */
    private String sceneLine(Long elderId) {
        try {
            long taken = todayRecords(elderId).stream()
                    .filter(record -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(record.getStatus()))
                    .count();
            return "今天已确认 " + taken + " 次用药";
        } catch (Exception e) {
            return "";
        }
    }

    private Map<String, Object> reply(String intent, String reply, String escalate) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("intent", intent);
        data.put("reply", reply);
        data.put("escalateLevel", escalate);
        data.put("source", "rule");
        return data;
    }

    private Map<String, Object> action(String type, String text) {
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", type);
        action.put("text", text);
        return action;
    }

    private Map<String, Object> suggestion(String label, String command) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("label", label);
        item.put("command", command);
        return item;
    }

    private List<VoiceRecord> todayRecords(Long elderId) {
        return voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, LocalDate.now().atStartOfDay())
                .orderByAsc(VoiceRecord::getCreatedAt));
    }

    private List<MedicationPlan> enabledPlans(Long elderId) {
        return medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                .eq(MedicationPlan::getElderId, elderId)
                .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED)
                .orderByAsc(MedicationPlan::getRemindTime));
    }

    private Optional<VoiceRecord> latestPending(Long elderId) {
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_PENDING)
                .orderByDesc(VoiceRecord::getCreatedAt)
                .last("LIMIT 1"));
        return records.isEmpty() ? Optional.empty() : Optional.of(records.get(0));
    }

    private VoiceRecord ownedRecord(Long elderId, Long recordId) {
        if (recordId == null) {
            return null;
        }
        VoiceRecord record = voiceRecordService.getById(recordId);
        return record != null && elderId.equals(record.getElderId()) ? record : null;
    }

    private void snoozeRecord(VoiceRecord record, int minutes) {
        LocalDateTime until = LocalDateTime.now().plusMinutes(minutes);
        voiceRecordService.update(Wrappers.<VoiceRecord>lambdaUpdate()
                .eq(VoiceRecord::getId, record.getId())
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_PENDING)
                .set(VoiceRecord::getSnoozedUntil, until));
        record.setSnoozedUntil(until);
    }

    private void alertNotTaken(VoiceRecord record, String reason, Elder elder) {
        VoiceRecord.assertCanTransit(record.getStatus(), VoiceRecord.STATUS_ALERT);
        boolean updated = voiceRecordService.update(Wrappers.<VoiceRecord>lambdaUpdate()
                .eq(VoiceRecord::getId, record.getId())
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_PENDING)
                .set(VoiceRecord::getStatus, VoiceRecord.STATUS_ALERT)
                .set(VoiceRecord::getModerationResult, 1)
                .set(VoiceRecord::getModerationLabel, "negation")
                .set(VoiceRecord::getErrorMsg, "老人表示尚未服药：" + reason));
        if (!updated) {
            return;
        }
        record.setStatus(VoiceRecord.STATUS_ALERT);
        record.setModerationResult(1);
        record.setModerationLabel("negation");
        record.setErrorMsg("老人表示尚未服药：" + reason);
        doseTaskService.settle(record);
        String name = elder == null || !StringUtils.hasText(elder.getName()) ? "老人" : elder.getName();
        notificationService.notifyElderFamily(record.getElderId(), NotificationService.SEVERITY_WARNING,
                "not-taken:" + record.getId(), "老人表示还没吃药",
                name + " 告诉数字护士：「" + reason + "」。请尽快电话确认并提醒按时服药。");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "record-update");
        payload.put("elderId", record.getElderId());
        payload.put("recordId", record.getId());
        payload.put("status", VoiceRecord.STATUS_ALERT);
        eventStreamService.publishToUsers(
                familyElderService.userIdsOfElder(record.getElderId()), "record", payload);
    }

    private void skipRecord(VoiceRecord record, String reason, Elder elder) {
        VoiceRecord.assertCanTransit(record.getStatus(), VoiceRecord.STATUS_SKIPPED);
        boolean updated = voiceRecordService.update(Wrappers.<VoiceRecord>lambdaUpdate()
                .eq(VoiceRecord::getId, record.getId())
                .eq(VoiceRecord::getStatus, VoiceRecord.STATUS_PENDING)
                .set(VoiceRecord::getStatus, VoiceRecord.STATUS_SKIPPED)
                .set(VoiceRecord::getSkipReason, reason));
        if (!updated) {
            return;
        }
        record.setStatus(VoiceRecord.STATUS_SKIPPED);
        record.setSkipReason(reason);
        // 跳过是老人真实决策，必须同步结算剂次台账，否则台账仍显示「待服」并进入漏服升级
        doseTaskService.settle(record);
        String name = elder == null || !StringUtils.hasText(elder.getName()) ? "老人" : elder.getName();
        notificationService.notifyElderFamily(record.getElderId(), NotificationService.SEVERITY_INFO,
                "skip:" + record.getId(), "老人主动跳过用药",
                name + " 选择跳过本次用药提醒，原因：" + reason + "，请关注老人状态。");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "record-update");
        payload.put("elderId", record.getElderId());
        payload.put("recordId", record.getId());
        payload.put("status", VoiceRecord.STATUS_SKIPPED);
        eventStreamService.publishToUsers(
                familyElderService.userIdsOfElder(record.getElderId()), "record", payload);
    }

    private String takenTodayReply(Long elderId, String nickname) {
        List<VoiceRecord> records = todayRecords(elderId);
        long taken = records.stream().filter(r -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(r.getStatus())).count();
        long pending = records.stream().filter(r -> Integer.valueOf(VoiceRecord.STATUS_PENDING).equals(r.getStatus())).count();
        if (pending > 0) {
            return nickname + "，今天已经确认 " + taken + " 次，还有 " + pending
                    + " 次没有确认。您吃完以后，按一下大按钮跟我说一声。";
        }
        if (taken > 0) {
            return nickname + "，今天 " + taken + " 次药都确认啦，真棒！继续保持。";
        }
        return nickname + "，今天还没有确认记录。到点我会叫您，吃完记得按大按钮。";
    }

    private String nextDoseReply(Long elderId) {
        LocalDateTime now = LocalDateTime.now();
        List<MedicationPlan> plans = enabledPlans(elderId);
        List<VoiceRecord> todayRecords = todayRecords(elderId);
        Set<Long> takenPlanIds = todayRecords.stream()
                .filter(r -> Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(r.getStatus()))
                .map(VoiceRecord::getPlanId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Optional<MedicationPlan> next = plans.stream()
                .filter(plan -> plan.getRemindTime() != null && plan.getRemindTime().isAfter(now.toLocalTime()))
                .filter(plan -> !takenPlanIds.contains(plan.getId()))
                .findFirst();
        if (next.isEmpty()) {
            return "今天没有更多用药安排了。记得多喝水，好好休息。";
        }
        MedicationPlan plan = next.get();
        long minutes = Duration.between(now.toLocalTime(), plan.getRemindTime()).toMinutes();
        return "下一次是 " + plan.getRemindTime().format(TIME_FORMATTER) + " 吃《" + plan.getMedicineName()
                + "》" + (StringUtils.hasText(plan.getDosage()) ? "，一次 " + plan.getDosage() : "")
                + "，还有 " + Math.max(1, minutes) + " 分钟。到点我会叫您。";
    }

    private String medInfoReply(Long elderId) {
        MedicationPlan plan = latestPending(elderId)
                .map(record -> record.getPlanId() == null ? null : medicationPlanService.getById(record.getPlanId()))
                .orElseGet(() -> enabledPlans(elderId).stream().findFirst().orElse(null));
        if (plan == null) {
            return "现在还没有查到您的用药计划。请让家属或社区帮您添加，具体怎么吃要听医生的。";
        }
        StringBuilder text = new StringBuilder("您现在要吃的是《").append(plan.getMedicineName()).append("》");
        if (StringUtils.hasText(plan.getDosage())) {
            text.append("，一次 ").append(plan.getDosage());
        }
        if (StringUtils.hasText(plan.getRemark())) {
            text.append("。注意事项：").append(plan.getRemark());
        }
        return text.append("。具体用法请以医生嘱咐和药品说明书为准，不确定就问家属或医生。").toString();
    }

    private void callFamily(Elder elder, String message) {
        Long elderId = UserContext.getUserId();
        String name = elder == null || !StringUtils.hasText(elder.getName()) ? "老人" : elder.getName();
        notificationService.notifyElderFamily(elderId, NotificationService.SEVERITY_WARNING,
                "call:" + elderId + ":" + LocalDate.now() + ":" + LocalTime.now().getHour(),
                "老人想联系家人",
                name + " 通过数字护士说：" + message + "，请尽快回电或联系确认。");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "nurse-call");
        payload.put("elderId", elderId);
        payload.put("elderName", name);
        payload.put("message", message);
        eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "nurse", payload);
    }

    /**
     * 不适升级：通知家属 + 必要时生成社区工单，30 分钟内同一老人不重复建单。
     */
    private void escalateDiscomfort(Elder elder, String message, boolean critical) {
        Long elderId = UserContext.getUserId();
        String name = elder == null || !StringUtils.hasText(elder.getName()) ? "老人" : elder.getName();
        String bizKey = "nurse-discomfort:" + elderId + ":" + LocalDate.now() + ":"
                + LocalTime.now().getHour() + ":" + (critical ? "c" : "w");
        notificationService.notifyElderFamily(elderId,
                critical ? NotificationService.SEVERITY_CRITICAL : NotificationService.SEVERITY_WARNING,
                bizKey, critical ? "紧急：老人身体不适" : "老人身体不适",
                name + " 告诉数字护士：" + message + "。请尽快电话确认，必要时上门查看。");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "nurse-alert");
        payload.put("elderId", elderId);
        payload.put("elderName", name);
        payload.put("level", critical ? "critical" : "warning");
        payload.put("message", message);
        eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "nurse", payload);

        boolean exists = communityWorkOrderService.count(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .eq(CommunityWorkOrder::getElderId, elderId)
                .eq(CommunityWorkOrder::getSource, "nurse")
                .ne(CommunityWorkOrder::getStatus, 2)
                .ge(CommunityWorkOrder::getCreateTime, LocalDateTime.now().minusMinutes(ESCALATE_DEDUPE_MINUTES))) > 0;
        if (exists) {
            return;
        }
        communityWorkOrderService.createOrder(elderId, name, elder == null ? null : elder.getPhone(),
                "nurse", "数字护士上报：" + name + "身体不适",
                "老人通过数字护士反馈：" + message + "，请电话核实并视情况上门。",
                critical ? "high" : "medium");
    }

    /** 摔倒：与 SOS 按钮同等级，写紧急事件、通知家属、转社区高优工单 */
    private void triggerFall(Elder elder) {
        Long elderId = UserContext.getUserId();
        String name = elder == null || !StringUtils.hasText(elder.getName()) ? "老人" : elder.getName();

        EmergencyEvent event = new EmergencyEvent();
        event.setElderId(elderId);
        event.setElderlyName(name);
        event.setEventType("FALL");
        event.setStatus(0);
        event.setNotifyLevel(1);
        event.setCreateTime(LocalDateTime.now());
        emergencyEventService.save(event);

        notificationService.notifyElderFamily(elderId, NotificationService.SEVERITY_CRITICAL,
                "sos:" + event.getId(), "紧急呼救：老人摔倒",
                name + " 通过数字护士报告摔倒/起不来，请立即联系确认安全。");
        communityWorkOrderService.createOrder(elderId, name, elder == null ? null : elder.getPhone(),
                "sos", "老人摔倒紧急求助",
                "数字护士识别到老人说「摔倒/起不来」，请立即电话核实并安排上门。", "high");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "sos");
        payload.put("id", event.getId());
        payload.put("elderId", elderId);
        payload.put("elderlyName", name);
        payload.put("status", 0);
        eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "sos", payload);
    }

    private boolean isCritical(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        return text.contains("胸痛") || text.contains("呼吸困难") || text.contains("喘不上")
                || text.contains("晕倒") || text.contains("昏倒") || text.contains("说不出话")
                || text.contains("大出血") || text.contains("疼得厉害");
    }

    /** 台账字段取值：缺失时回退，避免首屏因为某天没有台账而显示 0 */
    private static int number(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private int streakDays(Long elderId) {
        LocalDate today = LocalDate.now();
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elderId)
                .ge(VoiceRecord::getCreatedAt, today.minusDays(13).atStartOfDay())
                .orderByDesc(VoiceRecord::getCreatedAt));
        Map<LocalDate, List<VoiceRecord>> byDay = records.stream()
                .filter(record -> record.getCreatedAt() != null)
                .collect(Collectors.groupingBy(record -> record.getCreatedAt().toLocalDate()));
        int streak = 0;
        for (int offset = 0; offset < 14; offset++) {
            LocalDate day = today.minusDays(offset);
            List<VoiceRecord> dayRecords = byDay.get(day);
            if (dayRecords == null || dayRecords.isEmpty()) {
                if (offset == 0) {
                    continue;
                }
                break;
            }
            boolean hasIssue = dayRecords.stream().anyMatch(record ->
                    Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(record.getStatus())
                            || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(record.getStatus()));
            boolean hasConfirmed = dayRecords.stream().anyMatch(record ->
                    Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(record.getStatus()));
            if (hasIssue) {
                break;
            }
            if (!hasConfirmed) {
                if (offset == 0) {
                    continue;
                }
                break;
            }
            streak++;
        }
        return streak;
    }

    private String greeting(String nickname, LocalTime time) {
        int hour = time.getHour();
        String prefix = hour < 6 ? "夜深了" : hour < 9 ? "早上好" : hour < 12 ? "上午好"
                : hour < 14 ? "中午好" : hour < 18 ? "下午好" : "晚上好";
        return prefix + "，" + nickname + "。";
    }

    private String contextSentence(Map<String, Object> today, Map<String, Object> nextDose,
                                   Map<String, Object> overdue) {
        if (overdue != null) {
            return "到点了，该吃《" + overdue.get("medicineName") + "》了，吃完记得按大按钮。";
        }
        int remaining = today.get("remaining") == null ? 0
                : ((Number) today.get("remaining")).intValue();
        if (remaining <= 0) {
            return "今天的药都安排好了，有不舒服随时叫我。";
        }
        if (nextDose != null) {
            return "下一次是 " + nextDose.get("time") + " 吃《" + nextDose.get("medicineName") + "》。";
        }
        return "今天还有 " + remaining + " 次药，记得按时吃。";
    }

    private String familyName(Long familyUserId) {
        if (familyUserId == null) {
            return "家人";
        }
        FamilyUser user = familyUserService.getById(familyUserId);
        if (user == null) {
            return "家人";
        }
        return StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getUsername();
    }
}
