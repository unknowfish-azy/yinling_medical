package com.example.ylysh.config;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.TypeConverter;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;

/**
 * 阶段 2：{@code @Value} 字段动态刷新注册器。
 * <p>
 * 背景：{@code @Value} 只在 Bean 创建时解析一次，配置中心推送变更后字段值不会更新。
 * 本注册器在 Bean 初始化后扫描其 {@code @Value} 字段并登记，收到
 * {@link EnvironmentChangeEvent} 时按原表达式重新解析、转换并写回字段，
 * 从而在不重启、不重建 Bean 的前提下完成动态刷新。
 * <p>
 * 设计约束：
 * <ul>
 *   <li>只处理单例 Bean 的非 static、非 final 字段；跳过 AOP 代理与原型 Bean，
 *       避免持有过期引用或注册累积；</li>
 *   <li>解析与类型转换复用 Spring 的 {@code EmbeddedValueResolver} 与
 *       {@link TypeConverter}，默认值语义与原生 {@code @Value} 完全一致；</li>
 *   <li>刷新时解析或转换失败（例如推送了非法值）保留旧值并记录告警，不抛出异常；</li>
 *   <li>注册阶段不主动改写字段，保持启动行为与原生注入一致。</li>
 * </ul>
 * 构造器注入的 {@code @code @Value} 无法回写，需迁移到 {@code @ConfigurationProperties}
 * 或 {@code @RefreshScope}，见阶段 2 方案文档。
 */
@Component
public final class RefreshableValueBeanPostProcessor
        implements BeanPostProcessor, ApplicationListener<EnvironmentChangeEvent>, BeanFactoryAware, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RefreshableValueBeanPostProcessor.class);

    /** 注册项列表：读多写少，刷新时顺序遍历 */
    private final List<Registration> registrations = new CopyOnWriteArrayList<>();

    /** 串行化刷新，避免并发刷新事件造成字段写入交错 */
    private final ReentrantLock refreshLock = new ReentrantLock();

    private ConfigurableListableBeanFactory beanFactory;
    private TypeConverter typeConverter;

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        this.beanFactory = (ConfigurableListableBeanFactory) beanFactory;
        this.typeConverter = this.beanFactory.getTypeConverter();
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (typeConverter == null || !beanFactory.isSingleton(beanName) || AopUtils.isAopProxy(bean)) {
            return bean;
        }
        Class<?> targetClass = ClassUtils.getUserClass(bean);
        while (targetClass != null && targetClass != Object.class) {
            String className = targetClass.getName();
            if (className.startsWith("org.springframework.") || className.startsWith("java.")) {
                break;
            }
            for (Field field : targetClass.getDeclaredFields()) {
                register(bean, targetClass, field);
            }
            targetClass = targetClass.getSuperclass();
        }
        return bean;
    }

    private void register(Object bean, Class<?> declaringClass, Field field) {
        Value annotation = field.getAnnotation(Value.class);
        if (annotation == null
                || Modifier.isStatic(field.getModifiers())
                || Modifier.isFinal(field.getModifiers())) {
            return;
        }
        if (!field.trySetAccessible()) {
            log.warn("配置字段不可访问，跳过动态刷新注册：{}#{}", declaringClass.getName(), field.getName());
            return;
        }
        registrations.add(new Registration(bean, field, annotation.value()));
    }

    @Override
    public void onApplicationEvent(EnvironmentChangeEvent event) {
        if (registrations.isEmpty()) {
            return;
        }
        refreshLock.lock();
        try {
            log.info("配置变更触发 @Value 字段重注入：变更键 {} 个，注册字段 {} 个",
                    event.getKeys().size(), registrations.size());
            for (Registration registration : registrations) {
                registration.apply(beanFactory, typeConverter);
            }
        } finally {
            refreshLock.unlock();
        }
    }

    /** 已注册字段数，供测试与运维观测。 */
    int registrationCount() {
        return registrations.size();
    }

    /**
     * 事件监听顺序取最高优先级：在 {@code ConfigurationPropertiesRebinder} 之前完成字段重注入，
     * 即使某个 {@code @ConfigurationProperties} 绑定失败，也不影响 {@code @Value} 字段刷新。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /** 注册项：目标 Bean、字段与原始 {@code @Value} 表达式。 */
    private record Registration(Object target, Field field, String expression) {

        void apply(ConfigurableListableBeanFactory beanFactory, TypeConverter typeConverter) {
            try {
                String resolved = beanFactory.resolveEmbeddedValue(expression);
                if (resolved == null) {
                    log.warn("配置项无法解析，保留原值：{}", expression);
                    return;
                }
                Object value = typeConverter.convertIfNecessary(resolved, field.getType());
                field.set(target, value);
            } catch (Exception ex) {
                log.warn("配置动态刷新失败，保留原值：{}（{}#{}），原因：{}",
                        expression, target.getClass().getName(), field.getName(), ex.getMessage());
            }
        }
    }
}
