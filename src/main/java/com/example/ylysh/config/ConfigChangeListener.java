package com.example.ylysh.config;

/**
 * 阶段 2：配置变更监听器。
 * <p>
 * 实现该接口并注册为 Spring Bean，即可在配置中心推送变更后收到回调，
 * 用于清理本地缓存、重建客户端等需要「感知变更」的场景。
 * 监听器抛出异常不会影响配置刷新主流程，也不会影响其他监听器。
 */
@FunctionalInterface
public interface ConfigChangeListener {

    /**
     * 配置变更回调。
     *
     * @param event 变更事件，包含发生变化的配置键
     */
    void onChange(ConfigChangeEvent event);
}
