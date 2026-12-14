package com.example.ylysh.config;

import java.util.Set;

import org.springframework.context.ApplicationEvent;

/**
 * 阶段 2：配置变更事件。
 * <p>
 * 配置中心（Nacos）推送变更并触发 Spring 上下文刷新后，由
 * {@link ConfigChangePublisher} 发布本事件，供业务侧感知「哪些配置键发生了变化」。
 * 事件只携带键名，不携带新值；新值统一从 {@code Environment} 或配置 Bean 读取，
 * 避免事件与实际生效值不一致。
 * <p>
 * 继承 {@link ApplicationEvent}，因此既可以直接 {@code publishEvent} 供
 * {@code @EventListener} 消费，也可以通过 {@link ConfigChangeListener} 回调。
 */
public final class ConfigChangeEvent extends ApplicationEvent {

    /** 发生变化的配置键集合 */
    private final Set<String> keys;

    public ConfigChangeEvent(Set<String> keys) {
        super(keys);
        this.keys = Set.copyOf(keys);
    }

    public Set<String> getKeys() {
        return keys;
    }

    /** 是否包含指定配置键。 */
    public boolean contains(String key) {
        return keys.contains(key);
    }
}
