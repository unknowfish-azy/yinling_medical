package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderCheckin;
import com.example.ylysh.entity.FamilyCareNote;
import com.example.ylysh.entity.FamilyElder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.mapper.ElderCheckinMapper;
import com.example.ylysh.mapper.FamilyCareNoteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 家庭协作：成员、待确认申请、交班备注、老人报平安。
 */
@Service
@RequiredArgsConstructor
public class FamilyCareService {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final int MAX_NOTE_LENGTH = 300;

    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final ElderService elderService;
    private final FamilyCareNoteMapper noteMapper;
    private final ElderCheckinMapper checkinMapper;
    private final NotificationService notificationService;
    private final EventStreamService eventStreamService;

    /** 家庭协作总览 */
    public Map<String, Object> overview(Long userId, Long elderId) {
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return null;
        }
        FamilyElder mine = familyElderService.bindingOf(userId, elderId);
        boolean primary = familyElderService.isPrimary(userId, elderId);
        List<Map<String, Object>> members = familyElderService.memberViews(elderId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elder.getId());
        data.put("elderName", elder.getName());
        data.put("elderPhone", elder.getPhone());
        data.put("elderPhoneMasked", maskPhone(elder.getPhone()));
        data.put("myRole", mine == null ? null : mine.getRole());
        data.put("myStatus", mine == null ? null : mine.getStatus());
        data.put("isPrimary", primary);
        data.put("canWrite", mine != null && !FamilyElder.ROLE_VIEWER.equals(mine.getRole()));
        data.put("members", members);
        data.put("pending", primary ? familyElderService.pendingViews(elderId) : List.of());
        data.put("contacts", members.stream()
                .filter(item -> FamilyElder.STATUS_ACTIVE.equals(item.get("status")))
                .sorted((a, b) -> Integer.compare(
                        asInt(a.get("priority"), 9), asInt(b.get("priority"), 9)))
                .toList());
        data.put("lastCheckin", toCheckinView(latestCheckin(elderId)));
        data.put("checkins", checkinViews(elderId, 7));
        data.put("notes", noteViews(elderId, 20));
        return data;
    }

    /** 新增交班备注 */
    public boolean addNote(Long userId, Long elderId, String content, String type) {
        if (!familyElderService.canWrite(userId, elderId) || !StringUtils.hasText(content)) {
            return false;
        }
        FamilyCareNote note = new FamilyCareNote();
        note.setElderId(elderId);
        note.setUserId(userId);
        note.setNoteType(StringUtils.hasText(type) ? type : FamilyCareNote.TYPE_HANDOVER);
        note.setContent(content.trim().length() > MAX_NOTE_LENGTH
                ? content.trim().substring(0, MAX_NOTE_LENGTH) : content.trim());
        note.setCreatedAt(LocalDateTime.now());
        return noteMapper.insert(note) > 0;
    }

    public List<Map<String, Object>> noteViews(Long elderId, int limit) {
        List<FamilyCareNote> notes = noteMapper.selectList(Wrappers.<FamilyCareNote>lambdaQuery()
                .eq(FamilyCareNote::getElderId, elderId)
                .orderByDesc(FamilyCareNote::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 50))));
        Map<Long, String> names = familyNames(notes.stream().map(FamilyCareNote::getUserId).distinct().toList());
        List<Map<String, Object>> items = new ArrayList<>();
        for (FamilyCareNote note : notes) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", note.getId());
            item.put("content", note.getContent());
            item.put("type", note.getNoteType());
            item.put("author", names.getOrDefault(note.getUserId(), "家属"));
            item.put("createdAt", note.getCreatedAt() == null ? null : note.getCreatedAt().format(DATE_TIME));
            items.add(item);
        }
        return items;
    }

    public List<Map<String, Object>> checkinViews(Long elderId, int days) {
        LocalDateTime start = LocalDateTime.now().minusDays(Math.max(1, days));
        List<ElderCheckin> list = checkinMapper.selectList(Wrappers.<ElderCheckin>lambdaQuery()
                .eq(ElderCheckin::getElderId, elderId)
                .ge(ElderCheckin::getCreatedAt, start)
                .orderByDesc(ElderCheckin::getCreatedAt)
                .last("LIMIT 30"));
        return list.stream().map(this::toCheckinView).toList();
    }

    public ElderCheckin latestCheckin(Long elderId) {
        return checkinMapper.selectOne(Wrappers.<ElderCheckin>lambdaQuery()
                .eq(ElderCheckin::getElderId, elderId)
                .orderByDesc(ElderCheckin::getCreatedAt)
                .last("LIMIT 1"));
    }

    /**
     * 老人报平安：落库并实时推送给家属；状态为「不舒服」时按紧急级别通知。
     */
    public Map<String, Object> checkin(Long elderId, String mood, String note) {
        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return null;
        }
        String safeMood = switch (mood == null ? "" : mood) {
            case ElderCheckin.MOOD_UNWELL -> ElderCheckin.MOOD_UNWELL;
            case ElderCheckin.MOOD_NORMAL -> ElderCheckin.MOOD_NORMAL;
            default -> ElderCheckin.MOOD_GOOD;
        };
        ElderCheckin checkin = new ElderCheckin();
        checkin.setElderId(elderId);
        checkin.setMood(safeMood);
        checkin.setNote(StringUtils.hasText(note) ? note.trim() : null);
        checkin.setSource("elder");
        checkin.setCreatedAt(LocalDateTime.now());
        checkinMapper.insert(checkin);

        String moodText = moodText(safeMood);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "checkin");
        payload.put("elderId", elderId);
        payload.put("elderName", elder.getName());
        payload.put("mood", safeMood);
        payload.put("moodText", moodText);
        payload.put("createdAt", checkin.getCreatedAt().format(DATE_TIME));
        eventStreamService.publishToUsers(familyElderService.userIdsOfElder(elderId), "care", payload);

        String severity = ElderCheckin.MOOD_UNWELL.equals(safeMood)
                ? NotificationService.SEVERITY_CRITICAL : NotificationService.SEVERITY_INFO;
        notificationService.notifyElderFamily(elderId, severity,
                "checkin:" + checkin.getId(), "老人报平安",
                elder.getName() + " 报平安：" + moodText
                        + (checkin.getNote() == null ? "" : "（" + checkin.getNote() + "）"));
        return toCheckinView(checkin);
    }

    private Map<String, Object> toCheckinView(ElderCheckin checkin) {
        if (checkin == null) {
            return null;
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", checkin.getId());
        item.put("mood", checkin.getMood());
        item.put("moodText", moodText(checkin.getMood()));
        item.put("note", checkin.getNote());
        item.put("source", checkin.getSource());
        item.put("createdAt", checkin.getCreatedAt() == null ? null : checkin.getCreatedAt().format(DATE_TIME));
        return item;
    }

    private String moodText(String mood) {
        return switch (mood == null ? "" : mood) {
            case ElderCheckin.MOOD_UNWELL -> "身体不舒服";
            case ElderCheckin.MOOD_NORMAL -> "一切都还好";
            default -> "状态很好";
        };
    }

    private Map<Long, String> familyNames(List<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return familyUserService.listByIds(userIds).stream()
                .collect(Collectors.toMap(FamilyUser::getId,
                        user -> StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getUsername(),
                        (a, b) -> a));
    }

    private int asInt(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private String maskPhone(String phone) {
        if (!StringUtils.hasText(phone) || phone.length() < 7) {
            return phone == null ? "" : phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    /** 供其他模块判断是否同一位老人 */
    public boolean accessible(Long userId, Long elderId) {
        return familyElderService.elderIdsOf(userId).contains(elderId);
    }
}
