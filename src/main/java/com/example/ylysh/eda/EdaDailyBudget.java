package com.example.ylysh.eda;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单实例日配额：防止脚本或前端轮询把任务表打爆。
 * <p>
 * 这是**每实例**的近似配额，多副本时实际上限是「副本数 × 配额」。
 * 需要全局精确配额时应改为查库计数；当前选择内存计数，是因为它发生在创建入口，
 * 宁可多放几条，也不要在入口处对同一张表再加一次写放大。
 */
@Component
public class EdaDailyBudget {

    private final EdaProperties edaProperties;
    private final AtomicInteger used = new AtomicInteger();
    private volatile LocalDate day = LocalDate.now();

    public EdaDailyBudget(EdaProperties edaProperties) {
        this.edaProperties = edaProperties;
    }

    private int maxTasksPerDay() {
        return Math.max(1, edaProperties.getBudget().getMaxTasksPerDay());
    }

    /** 占一个任务名额；配额用完返回 false */
    public synchronized boolean tryAcquire() {
        rollIfNeeded();
        if (used.get() >= maxTasksPerDay()) {
            return false;
        }
        used.incrementAndGet();
        return true;
    }

    public synchronized Map<String, Object> snapshot() {
        rollIfNeeded();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("day", day.toString());
        view.put("used", used.get());
        view.put("limit", maxTasksPerDay());
        return view;
    }

    private void rollIfNeeded() {
        LocalDate today = LocalDate.now();
        if (!today.equals(day)) {
            day = today;
            used.set(0);
        }
    }
}
