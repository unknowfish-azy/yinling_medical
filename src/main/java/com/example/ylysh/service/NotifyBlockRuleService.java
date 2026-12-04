package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.NotifyBlockRule;
import com.example.ylysh.mapper.NotifyBlockRuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 统一屏蔽规则服务。
 * <p>
 * 同一套规则同时服务三个环节：
 * <ol>
 *   <li>IoT 事件入库前：命中后不触发联动、不生成工单、不通知家属，只留一条事件流水；</li>
 *   <li>通知发送前：命中后写入跳过日志，保留“为什么没发”的审计证据；</li>
 *   <li>失败重试与免打扰聚合前：规则变更后，排队中的消息也会被重新拦截。</li>
 * </ol>
 * SOS / 跌倒属于安全事件，规则一律不生效，避免误配置阻断呼救。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotifyBlockRuleService {

    private static final int MAX_PATTERN_LENGTH = 80;
    private static final int MAX_TEXT_LENGTH = 2048;
    /** 启用规则短缓存：事件入库与通知发送都会读规则，10 秒足以避免同一次事件反复查库。 */
    private static final long CACHE_TTL_MILLIS = 10_000L;
    /** 安全事件：屏蔽规则永远不生效 */
    private static final Set<String> SAFETY_EVENT_TYPES = Set.of("sos", "fall");

    private final NotifyBlockRuleMapper mapper;

    private volatile List<NotifyBlockRule> activeCache;
    private volatile long activeCachedAt;

    public List<NotifyBlockRule> listAll() {
        return mapper.selectList(Wrappers.<NotifyBlockRule>lambdaQuery()
                .orderByDesc(NotifyBlockRule::getEnabled)
                .orderByDesc(NotifyBlockRule::getId));
    }

    public List<NotifyBlockRule> activeRules() {
        long now = System.currentTimeMillis();
        List<NotifyBlockRule> cached = activeCache;
        if (cached != null && now - activeCachedAt < CACHE_TTL_MILLIS) {
            return cached;
        }
        List<NotifyBlockRule> rules = mapper.selectList(Wrappers.<NotifyBlockRule>lambdaQuery()
                .eq(NotifyBlockRule::getEnabled, 1)
                .orderByAsc(NotifyBlockRule::getId));
        activeCache = rules;
        activeCachedAt = now;
        return rules;
    }

    private void invalidateActiveCache() {
        activeCache = null;
        activeCachedAt = 0L;
    }

    public NotifyBlockRule save(NotifyBlockRule body) {
        if (body == null) {
            throw new IllegalArgumentException("规则内容不能为空");
        }
        String pattern = body.getPattern() == null ? "" : body.getPattern().trim();
        if (pattern.isEmpty()) {
            throw new IllegalArgumentException("请填写关键词或正则表达式");
        }
        if (pattern.length() > MAX_PATTERN_LENGTH) {
            throw new IllegalArgumentException("规则长度不能超过 " + MAX_PATTERN_LENGTH + " 个字符");
        }
        String mode = NotifyBlockRule.MODE_REGEX.equalsIgnoreCase(body.getMode())
                ? NotifyBlockRule.MODE_REGEX : NotifyBlockRule.MODE_KEYWORD;
        if (NotifyBlockRule.MODE_REGEX.equals(mode) && !safeRegex(pattern)) {
            throw new IllegalArgumentException("正则表达式不安全或无法编译，请改用普通关键词");
        }
        String scope = normalizeScope(body.getScope());
        String note = body.getNote() == null ? null : body.getNote().trim();
        if (note != null && note.length() > 255) {
            note = note.substring(0, 255);
        }

        NotifyBlockRule saved = body.getId() == null ? new NotifyBlockRule() : mapper.selectById(body.getId());
        if (saved == null) {
            throw new IllegalArgumentException("规则不存在或已被删除");
        }
        saved.setPattern(pattern);
        saved.setMode(mode);
        saved.setScope(scope);
        saved.setNote(note);
        saved.setEnabled(body.getEnabled() == null ? 1 : (body.getEnabled() == 0 ? 0 : 1));
        if (saved.getId() == null) {
            mapper.insert(saved);
        } else {
            mapper.updateById(saved);
        }
        invalidateActiveCache();
        return saved;
    }

    public void delete(Long id) {
        if (id != null) {
            mapper.deleteById(id);
            invalidateActiveCache();
        }
    }

    /** 通知链路匹配：命中返回规则本身，未命中返回 null。 */
    public NotifyBlockRule match(String eventType, String deviceSn, Long elderId, String text) {
        return matchInternal(eventType, deviceSn, elderId, text, true);
    }

    /** 预览匹配：不增加命中计数，避免诊断操作污染真实统计。 */
    public NotifyBlockRule previewMatch(String eventType, String deviceSn, Long elderId, String text) {
        return matchInternal(eventType, deviceSn, elderId, text, false);
    }

    private NotifyBlockRule matchInternal(String eventType, String deviceSn, Long elderId,
                                          String text, boolean countHit) {
        if (isSafetyEvent(eventType)) {
            return null;
        }
        String haystack = text == null ? "" : text;
        if (haystack.length() > MAX_TEXT_LENGTH) {
            haystack = haystack.substring(0, MAX_TEXT_LENGTH);
        }
        for (NotifyBlockRule rule : activeRules()) {
            if (!scopeMatches(rule.getScope(), eventType, deviceSn, elderId)) {
                continue;
            }
            if (textMatches(rule, haystack)) {
                if (countHit) {
                    bumpHit(rule);
                }
                return rule;
            }
        }
        return null;
    }

    /** 事件入库匹配：与通知链路共用规则，但调用方仍需自行保护 SOS / 跌倒。 */
    public NotifyBlockRule matchIngest(String eventType, String deviceSn, Long elderId, String text) {
        return match(eventType, deviceSn, elderId, text);
    }

    public boolean isSafetyEvent(String eventType) {
        return eventType != null && SAFETY_EVENT_TYPES.contains(eventType.toLowerCase(Locale.ROOT));
    }

    /** 常用规则模板：管理端一键导入，避免现场手写正则。 */
    public List<Map<String, Object>> presets() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(preset("测试", "all", "联调 / 测试消息，不进入业务闭环"));
        list.add(preset("心跳", "all", "设备心跳或链路探测噪声"));
        list.add(preset("系统公告", "all", "平台公告，不属于老人事件"));
        list.add(preset("演示", "all", "演示专用文案"));
        list.add(preset("重复上报", "all", "设备重复上报，交由去重链路处理"));
        list.add(preset("设备抖动", "all", "疑似设备抖动产生的无效事件"));
        list.add(preset("无需处理", "all", "明确标注无需处理的事件"));
        return list;
    }

    public int importPresets() {
        int created = 0;
        for (Map<String, Object> preset : presets()) {
            String pattern = String.valueOf(preset.get("pattern"));
            String scope = String.valueOf(preset.get("scope"));
            Long exists = mapper.selectCount(Wrappers.<NotifyBlockRule>lambdaQuery()
                    .eq(NotifyBlockRule::getPattern, pattern)
                    .eq(NotifyBlockRule::getScope, scope));
            if (exists != null && exists > 0) {
                continue;
            }
            NotifyBlockRule rule = new NotifyBlockRule();
            rule.setPattern(pattern);
            rule.setMode(NotifyBlockRule.MODE_KEYWORD);
            rule.setScope(scope);
            rule.setNote(String.valueOf(preset.get("note")));
            rule.setEnabled(1);
            mapper.insert(rule);
            created++;
        }
        if (created > 0) {
            invalidateActiveCache();
        }
        return created;
    }

    /**
     * 保守的正则安全校验：限制长度、禁止反向引用/前后顾/内联标志与嵌套量词，
     * 并把量词数量限制在 3 个以内，避免管理端配置出灾难性回溯。
     */
    public static boolean safeRegex(String pattern) {
        if (!StringUtils.hasText(pattern) || pattern.length() > MAX_PATTERN_LENGTH) {
            return false;
        }
        if (pattern.contains("(?") || pattern.matches(".*\\\\[1-9].*")) {
            return false;
        }
        String tokens = pattern.replaceAll("\\\\.", "_")
                .replaceAll("\\[(?:\\\\.|[^\\]\\\\])*\\]", "_");
        if (tokens.matches(".*\\)[*+?{].*")) {
            return false;
        }
        long quantifiers = tokens.chars().filter(c -> c == '*' || c == '+' || c == '?').count()
                + tokens.chars().filter(c -> c == '{').count();
        if (quantifiers > 3) {
            return false;
        }
        try {
            Pattern.compile(pattern, Pattern.CASE_INSENSITIVE);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean scopeMatches(String scope, String eventType, String deviceSn, Long elderId) {
        if (!StringUtils.hasText(scope) || "all".equalsIgnoreCase(scope)) {
            return true;
        }
        String value = scope.trim();
        if (value.startsWith("event:")) {
            return eventType != null && eventType.equalsIgnoreCase(value.substring("event:".length()));
        }
        if (value.startsWith("device:")) {
            return deviceSn != null && deviceSn.equalsIgnoreCase(value.substring("device:".length()));
        }
        if (value.startsWith("elder:")) {
            if (elderId == null) {
                return false;
            }
            try {
                return elderId.equals(Long.parseLong(value.substring("elder:".length())));
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return false;
    }

    private boolean textMatches(NotifyBlockRule rule, String text) {
        if (!StringUtils.hasText(rule.getPattern())) {
            return false;
        }
        if (NotifyBlockRule.MODE_REGEX.equals(rule.getMode())) {
            if (!safeRegex(rule.getPattern())) {
                return false;
            }
            try {
                return Pattern.compile(rule.getPattern(), Pattern.CASE_INSENSITIVE).matcher(text).find();
            } catch (Exception e) {
                return false;
            }
        }
        return text.toLowerCase(Locale.ROOT).contains(rule.getPattern().toLowerCase(Locale.ROOT));
    }

    private void bumpHit(NotifyBlockRule rule) {
        try {
            mapper.update(null, Wrappers.<NotifyBlockRule>lambdaUpdate()
                    .eq(NotifyBlockRule::getId, rule.getId())
                    .setSql("hit_count = hit_count + 1")
                    .set(NotifyBlockRule::getLastHitAt, LocalDateTime.now()));
        } catch (Exception e) {
            // 统计失败不影响拦截本身
            log.debug("屏蔽规则命中计数失败 ruleId={}: {}", rule.getId(), e.getMessage());
        }
    }

    private String normalizeScope(String scope) {
        String value = scope == null ? "all" : scope.trim();
        if (value.isEmpty()) {
            return "all";
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if ("all".equals(lower)) {
            return "all";
        }
        if (lower.startsWith("event:") && value.length() > "event:".length()) {
            return "event:" + value.substring("event:".length()).trim();
        }
        if (lower.startsWith("device:") && value.length() > "device:".length()) {
            return "device:" + value.substring("device:".length()).trim();
        }
        if (lower.startsWith("elder:") && value.length() > "elder:".length()) {
            return "elder:" + value.substring("elder:".length()).trim();
        }
        throw new IllegalArgumentException("生效范围只支持 all / event:xxx / device:xxx / elder:123");
    }

    private Map<String, Object> preset(String pattern, String scope, String note) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("pattern", pattern);
        map.put("scope", scope);
        map.put("note", note);
        return map;
    }
}
