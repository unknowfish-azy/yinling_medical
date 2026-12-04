package com.example.ylysh.agent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 只读工具结果的短时缓存。
 * <p>
 * 存在的理由：ReAct 多轮里模型经常把同一工具问两遍（先查依从率、再查周报），
 * 每次都重新查库既慢，又可能因为两次查询落在不同的时间点而给出互相矛盾的数字。
 * <p>
 * 设计约束：
 * <ul>
 *   <li>键由「工具名 + 老人 + 入参」组成，入参按参数名排序，保证同样的问法命中同一条；</li>
 *   <li>只缓存成功结果：失败多半是瞬时故障，下次应该重试而不是复用错误；</li>
 *   <li>写操作成功后整体失效，避免"刚转完工单，查询还说没转"；</li>
 *   <li>容量上限触发整体清空，实现简单且足够——缓存是加速手段，丢一批不会影响正确性。</li>
 * </ul>
 * 独立成类是为了能脱离 Spring 上下文做单元测试。
 */
public class ToolResultCache {

    /** 一条缓存：结果快照 + 写入时间 */
    public record Entry(Map<String, Object> result, long at) {
    }

    private final int maxEntries;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public ToolResultCache(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
    }

    /**
     * 构造缓存键：工具名 | 参数名=值;...（参数按名称排序，与 Map 实现无关）
     */
    public String key(String toolName, Map<String, Object> context) {
        StringBuilder key = new StringBuilder(toolName).append('|');
        if (context != null) {
            new TreeMap<>(context).forEach((name, value) -> {
                if (value != null) {
                    key.append(name).append('=').append(value).append(';');
                }
            });
        }
        return key.toString();
    }

    /**
     * 取缓存副本。
     *
     * @param ttlSeconds 有效期，小于等于 0 视为不启用缓存
     * @param now        当前毫秒时间戳
     * @return 命中时返回结果副本（调用方可以自由修改），否则返回 null
     */
    public synchronized Map<String, Object> get(String key, int ttlSeconds, long now) {
        if (key == null || ttlSeconds <= 0) {
            return null;
        }
        Entry entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (now - entry.at() > ttlSeconds * 1000L) {
            entries.remove(key);
            return null;
        }
        return new LinkedHashMap<>(entry.result());
    }

    /** 写入缓存；达到容量上限时整体清空后重建 */
    public synchronized void put(String key, Map<String, Object> result, long now) {
        if (key == null || result == null) {
            return;
        }
        if (entries.size() >= maxEntries && !entries.containsKey(key)) {
            entries.clear();
        }
        entries.put(key, new Entry(new LinkedHashMap<>(result), now));
    }

    /** 写操作或数据变更后清空，宁可多查一次也不返回过期结果 */
    public synchronized void clear() {
        entries.clear();
    }

    public synchronized int size() {
        return entries.size();
    }
}
