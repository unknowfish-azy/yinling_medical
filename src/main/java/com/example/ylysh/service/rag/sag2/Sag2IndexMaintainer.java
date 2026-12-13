package com.example.ylysh.service.rag.sag2;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 启动期索引维护：应用就绪后异步检查本地 SAG2 索引，缺失则自动建库。
 * <p>
 * 只在 SAG2 启用或通道被切到 SAG2 时执行，默认 {@code enabled=false} 的纯向量部署不受影响，
 * 也不阻塞启动线程。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Sag2IndexMaintainer {

    private final Sag2Properties properties;
    private final Sag2IndexBuilder builder;

    @EventListener(ApplicationReadyEvent.class)
    public void ensureIndexAsync() {
        if (!shouldMaintain()) {
            return;
        }
        Thread thread = new Thread(this::ensureIndex, "sag2-index-maintainer");
        thread.setDaemon(true);
        thread.start();
    }

    private boolean shouldMaintain() {
        if (properties.isEnabled()) {
            return true;
        }
        String channel = properties.getChannel() == null ? "" : properties.getChannel();
        return "sag2".equalsIgnoreCase(channel) || "auto".equalsIgnoreCase(channel);
    }

    private void ensureIndex() {
        try {
            boolean built = builder.ensureIndexed();
            if (built) {
                log.info("SAG2 索引首次建库完成：{}", properties.getIndexPath());
            } else {
                log.info("SAG2 索引已存在，跳过建库：{}", properties.getIndexPath());
            }
        } catch (Exception e) {
            log.warn("SAG2 启动期建库失败（不阻塞启动）：{}", e.getMessage());
        }
    }
}
