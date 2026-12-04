package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.ElderAgentPreference;
import com.example.ylysh.mapper.ElderAgentPreferenceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 长期沟通偏好：称呼与忌讳话题。
 * <p>
 * 与 {@link com.example.ylysh.agent.AgentMemoryStore} 的分工：
 * 会话记忆管「这几轮聊了什么」（30 分钟、6 轮，过期即丢）；
 * 这里管「这个人希望被怎么称呼、哪些话别当面说」（跨天、跨会话，直到用户自己撤销）。
 * <p>
 * <b>只记沟通方式，不记医学事实。</b>过敏史、诊断、剂量必须走
 * {@link MedicalRecordService} 与用药计划；从对话里沉淀这类"事实"，
 * 等于给了模型一条不用查档案就能编病史的通道。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ElderPreferenceService {

    /** 注入提示词时最多带几条，避免偏好越攒越多把提示词撑爆 */
    private static final int MAX_PROMPT_ITEMS = 3;

    /** "以后叫我王奶奶" */
    private static final Pattern NICKNAME_EXPLICIT =
            Pattern.compile("以后(?:请)?(?:就)?叫我([\\u4e00-\\u9fa5A-Za-z0-9]{1,6})");

    /** "叫我老李就行" */
    private static final Pattern NICKNAME_SOFT =
            Pattern.compile("叫我([\\u4e00-\\u9fa5]{2,4})(?:就行|就好|吧)");

    /** "别跟我提住院""以后不要说抢救" */
    private static final Pattern AVOID =
            Pattern.compile("(?:以后)?(?:别|不要|不用)(?:再)?(?:跟我|和我|对我)?(?:说|提|讲)"
                    + "([^，。？！!?]{2,12})");

    /**
     * 否定式查询与写操作指令不是"忌讳话题"
     * （"别跟我说不用查病历"是让我们别取数，不是不喜欢听病历）。
     */
    private static final List<String> AVOID_STOP_WORDS = List.of(
            "查", "看", "翻", "转", "工单", "派单", "医生", "随便", "废话");

    private final ElderAgentPreferenceMapper mapper;

    /** 从一句话里抽到的一条偏好 */
    public record Entry(String key, String value) {
    }

    /**
     * 从一句话里抽取偏好。
     *
     * @return 抽到的偏好；没有明确表达时返回空列表（不猜、不推断）
     */
    public static List<Entry> extract(String text) {
        List<Entry> entries = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return entries;
        }
        String nickname = firstGroup(NICKNAME_EXPLICIT, text);
        if (nickname == null) {
            nickname = firstGroup(NICKNAME_SOFT, text);
        }
        if (nickname != null) {
            entries.add(new Entry(ElderAgentPreference.KEY_NICKNAME, nickname));
        }
        Matcher avoid = AVOID.matcher(text);
        if (avoid.find()) {
            String value = avoid.group(1).trim();
            boolean stop = value.length() < 2
                    || AVOID_STOP_WORDS.stream().anyMatch(value::contains);
            if (!stop) {
                entries.add(new Entry(ElderAgentPreference.KEY_AVOID, value));
            }
        }
        return entries;
    }

    private static String firstGroup(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    /** 记一条偏好；同一老人同一类偏好只保留最新一次 */
    public void remember(Long elderId, String key, String value, String source) {
        if (elderId == null || key == null || value == null || value.isBlank()) {
            return;
        }
        try {
            ElderAgentPreference existing = mapper.selectOne(Wrappers.<ElderAgentPreference>lambdaQuery()
                    .eq(ElderAgentPreference::getElderId, elderId)
                    .eq(ElderAgentPreference::getPrefKey, key));
            if (existing == null) {
                ElderAgentPreference preference = new ElderAgentPreference();
                preference.setElderId(elderId);
                preference.setPrefKey(key);
                preference.setPrefValue(value);
                preference.setSource(source);
                preference.setCreatedAt(LocalDateTime.now());
                preference.setUpdatedAt(LocalDateTime.now());
                mapper.insert(preference);
                return;
            }
            if (value.equals(existing.getPrefValue())) {
                return;
            }
            // 只 set 本次变化的字段，避免把整实体写回去覆盖掉并发修改
            ElderAgentPreference update = new ElderAgentPreference();
            update.setId(existing.getId());
            update.setPrefValue(value);
            update.setSource(source);
            update.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(update);
        } catch (Exception e) {
            log.warn("偏好记忆写入失败，不影响本次问答：{}", e.getMessage());
        }
    }

    /** 读取全部偏好 */
    public Map<String, String> load(Long elderId) {
        Map<String, String> preferences = new LinkedHashMap<>();
        if (elderId == null) {
            return preferences;
        }
        try {
            List<ElderAgentPreference> rows = mapper.selectList(Wrappers.<ElderAgentPreference>lambdaQuery()
                    .eq(ElderAgentPreference::getElderId, elderId)
                    .orderByAsc(ElderAgentPreference::getUpdatedAt));
            for (ElderAgentPreference row : rows) {
                preferences.put(row.getPrefKey(), row.getPrefValue());
            }
        } catch (Exception e) {
            log.warn("偏好记忆读取失败，按无偏好处理：{}", e.getMessage());
        }
        return preferences;
    }

    /** 撤销一条偏好（"以后别叫我王奶奶了"这类可以走这里） */
    public boolean forget(Long elderId, String key) {
        if (elderId == null || key == null) {
            return false;
        }
        return mapper.delete(Wrappers.<ElderAgentPreference>lambdaQuery()
                .eq(ElderAgentPreference::getElderId, elderId)
                .eq(ElderAgentPreference::getPrefKey, key)) > 0;
    }

    /**
     * 拼成一行提示词。返回空串表示没有偏好，调用方不要往提示里加空行。
     * <p>
     * 只带最近的几条：偏好是辅助信息，不能挤占取数与安全规则的位置。
     */
    public String promptLine(Long elderId) {
        Map<String, String> preferences = load(elderId);
        if (preferences.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        String nickname = preferences.get(ElderAgentPreference.KEY_NICKNAME);
        if (nickname != null && !nickname.isBlank()) {
            parts.add("称呼用「" + nickname + "」");
        }
        String avoid = preferences.get(ElderAgentPreference.KEY_AVOID);
        if (avoid != null && !avoid.isBlank()) {
            parts.add("回答里不要提「" + avoid + "」");
        }
        // 其它键按插入顺序补足，保留扩展位（将来可能加"称呼长辈为妈/奶奶"之类的软偏好）
        for (Map.Entry<String, String> entry : preferences.entrySet()) {
            if (parts.size() >= MAX_PROMPT_ITEMS) {
                break;
            }
            if (ElderAgentPreference.KEY_NICKNAME.equals(entry.getKey())
                    || ElderAgentPreference.KEY_AVOID.equals(entry.getKey())) {
                continue;
            }
            parts.add(entry.getValue());
        }
        if (parts.isEmpty()) {
            return "";
        }
        return "用户已明确表达的沟通偏好（必须遵守）：" + String.join("；", parts) + "。";
    }
}
