package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.AlertRule;
import com.example.ylysh.mapper.AlertRuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 可配置告警规则服务。
 * <p>
 * 规则用 SpEL 描述设备阈值（如 {@code #value > 120}），命中后返回级别与动作：
 * emergency 触发紧急呼救与社区工单，alert 只分级告警，ignore 视为正常。
 * 表达式使用 {@link SimpleEvaluationContext} 求值，不支持类型引用与 Bean 调用，避免管理端配置出越权表达式。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlertRuleService {

    public static final String ACTION_EMERGENCY = "emergency";
    public static final String ACTION_ALERT = "alert";
    public static final String ACTION_IGNORE = "ignore";

    private static final Set<String> ACTIONS = Set.of(ACTION_EMERGENCY, ACTION_ALERT, ACTION_IGNORE);
    private static final Set<String> LEVELS = Set.of("info", "warning", "danger", "normal");
    private static final int MAX_EXPRESSION_LENGTH = 500;
    private static final long CACHE_TTL_MILLIS = 10_000L;

    private final AlertRuleMapper mapper;
    private final SpelExpressionParser parser = new SpelExpressionParser();

    private volatile List<AlertRule> activeCache;
    private volatile long activeCachedAt;

    public List<AlertRule> listAll() {
        return mapper.selectList(Wrappers.<AlertRule>lambdaQuery()
                .orderByDesc(AlertRule::getEnabled)
                .orderByAsc(AlertRule::getPriority)
                .orderByAsc(AlertRule::getId));
    }

    public List<AlertRule> activeRules() {
        long now = System.currentTimeMillis();
        List<AlertRule> cached = activeCache;
        if (cached != null && now - activeCachedAt < CACHE_TTL_MILLIS) {
            return cached;
        }
        List<AlertRule> rules = mapper.selectList(Wrappers.<AlertRule>lambdaQuery()
                .eq(AlertRule::getEnabled, 1)
                .orderByAsc(AlertRule::getPriority)
                .orderByAsc(AlertRule::getId));
        activeCache = rules;
        activeCachedAt = now;
        return rules;
    }

    public AlertRule save(AlertRule body) {
        if (body == null) {
            throw new IllegalArgumentException("规则内容不能为空");
        }
        String name = trim(body.getName());
        if (!StringUtils.hasText(name)) {
            throw new IllegalArgumentException("请填写规则名称");
        }
        String eventType = trim(body.getEventType()).toLowerCase(Locale.ROOT);
        if (!StringUtils.hasText(eventType)) {
            throw new IllegalArgumentException("请填写事件类型，如 heart_rate");
        }
        String expression = trim(body.getExpression());
        if (!StringUtils.hasText(expression)) {
            throw new IllegalArgumentException("请填写条件表达式，如 #value > 120");
        }
        if (expression.length() > MAX_EXPRESSION_LENGTH) {
            throw new IllegalArgumentException("表达式不能超过 " + MAX_EXPRESSION_LENGTH + " 个字符");
        }
        try {
            parser.parseExpression(expression);
        } catch (Exception e) {
            throw new IllegalArgumentException("表达式无法解析：" + e.getMessage());
        }

        AlertRule saved = body.getId() == null ? new AlertRule() : mapper.selectById(body.getId());
        if (saved == null) {
            throw new IllegalArgumentException("规则不存在或已被删除");
        }
        saved.setName(limit(name, 64));
        saved.setEventType(limit(eventType, 32));
        saved.setExpression(expression);
        saved.setLevel(normalizeLevel(body.getLevel()));
        saved.setAction(normalizeAction(body.getAction()));
        saved.setTitle(blankToNull(limit(trim(body.getTitle()), 128)));
        saved.setContent(blankToNull(limit(trim(body.getContent()), 255)));
        saved.setDescription(blankToNull(limit(trim(body.getDescription()), 255)));
        saved.setEnabled(body.getEnabled() == null ? 1 : (body.getEnabled() == 0 ? 0 : 1));
        int priority = body.getPriority() == null ? 100 : body.getPriority();
        saved.setPriority(Math.max(1, Math.min(999, priority)));
        if (saved.getId() == null) {
            mapper.insert(saved);
        } else {
            mapper.updateById(saved);
        }
        invalidateCache();
        return saved;
    }

    public void delete(Long id) {
        if (id != null) {
            mapper.deleteById(id);
            invalidateCache();
        }
    }

    /**
     * 按优先级匹配第一条命中规则。
     *
     * @param eventType IoT 事件类型
     * @param variables 表达式变量，如 value=132、display=13.2
     * @return 命中结果；没有任何规则命中时返回 null，由调用方走兜底逻辑
     */
    public Decision evaluate(String eventType, Map<String, Object> variables) {
        if (!StringUtils.hasText(eventType)) {
            return null;
        }
        for (AlertRule rule : activeRules()) {
            if (!eventType.equalsIgnoreCase(rule.getEventType())) {
                continue;
            }
            if (!matches(rule, variables)) {
                continue;
            }
            bumpHit(rule);
            return new Decision(rule.getId(), rule.getName(), normalizeLevel(rule.getLevel()),
                    normalizeAction(rule.getAction()), rule.getTitle(), render(rule.getContent(), variables));
        }
        return null;
    }

    private boolean matches(AlertRule rule, Map<String, Object> variables) {
        try {
            Expression expression = parser.parseExpression(rule.getExpression());
            SimpleEvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().build();
            if (variables != null) {
                variables.forEach(context::setVariable);
            }
            return Boolean.TRUE.equals(expression.getValue(context, Boolean.class));
        } catch (Exception e) {
            log.debug("告警规则求值失败 ruleId={}：{}", rule.getId(), e.getMessage());
            return false;
        }
    }

    private void bumpHit(AlertRule rule) {
        try {
            mapper.update(null, Wrappers.<AlertRule>lambdaUpdate()
                    .eq(AlertRule::getId, rule.getId())
                    .setSql("hit_count = hit_count + 1")
                    .set(AlertRule::getLastHitAt, LocalDateTime.now()));
        } catch (Exception e) {
            log.debug("告警规则命中计数失败 ruleId={}：{}", rule.getId(), e.getMessage());
        }
    }

    private String render(String template, Map<String, Object> variables) {
        if (!StringUtils.hasText(template) || variables == null) {
            return template;
        }
        String result = template;
        for (Map.Entry<String, Object> entry : variables.entrySet()) {
            result = result.replace("{" + entry.getKey() + "}",
                    entry.getValue() == null ? "" : String.valueOf(entry.getValue()));
        }
        return result;
    }

    private void invalidateCache() {
        activeCache = null;
        activeCachedAt = 0L;
    }

    private String normalizeAction(String action) {
        String value = trim(action).toLowerCase(Locale.ROOT);
        return ACTIONS.contains(value) ? value : ACTION_ALERT;
    }

    private String normalizeLevel(String level) {
        String value = trim(level).toLowerCase(Locale.ROOT);
        return LEVELS.contains(value) ? value : "warning";
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private String blankToNull(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    private String limit(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    /** 命中结果：直接告诉调用方该定什么级别、要不要触发紧急联动 */
    public record Decision(Long ruleId, String ruleName, String level, String action,
                           String title, String content) {
    }
}
