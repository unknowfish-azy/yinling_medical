package com.example.ylysh.config;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 阶段 2：配置变更事件发布器。
 * <p>
 * 监听 Spring Cloud 在配置刷新时发布的 {@link EnvironmentChangeEvent}，
 * 转换为项目内的 {@link ConfigChangeEvent} 并：
 * <ul>
 *   <li>作为应用事件发布，供 {@code @EventListener} 消费；</li>
 *   <li>回调所有 {@link ConfigChangeListener} Bean，单个监听器异常被隔离。</li>
 * </ul>
 * 只做事件转换与分发，不重复执行字段重注入（由
 * {@link RefreshableValueBeanPostProcessor} 负责）。
 */
@Component
@RequiredArgsConstructor
public class ConfigChangePublisher implements Ordered {

    private static final Logger log = LoggerFactory.getLogger(ConfigChangePublisher.class);

    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<ConfigChangeListener> listeners;

    @EventListener(EnvironmentChangeEvent.class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public void onEnvironmentChange(EnvironmentChangeEvent event) {
        ConfigChangeEvent changeEvent = new ConfigChangeEvent(event.getKeys());
        eventPublisher.publishEvent(changeEvent);
        listeners.orderedStream().forEach(listener -> {
            try {
                listener.onChange(changeEvent);
            } catch (Exception ex) {
                log.warn("配置变更监听器执行失败，已忽略：{}", listener.getClass().getName(), ex);
            }
        });
    }

    /**
     * 与 {@link RefreshableValueBeanPostProcessor} 同为最高优先级，
     * 保证在 {@code ConfigurationPropertiesRebinder} 之前发布变更事件。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
