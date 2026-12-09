package com.example.ylysh.service;

import com.example.ylysh.entity.IotEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 数字孪生来源字段（V45）的纯单元测试：来源列优先、入参别名与 dedupe_note 前缀兜底。
 */
class IotEventProvenanceTest {

    @Test
    @DisplayName("持久化 source=demo 判定为演示来源")
    void persistedDemoSourceIsDemo() {
        IotEvent event = new IotEvent();
        event.setSource(IotEvent.SOURCE_DEMO);
        assertThat(event.isDemoSource()).isTrue();
    }

    @Test
    @DisplayName("持久化 source=simulated 判定为演示来源")
    void persistedSimulatedSourceIsDemo() {
        IotEvent event = new IotEvent();
        event.setSource(IotEvent.SOURCE_SIMULATED);
        assertThat(event.isDemoSource()).isTrue();
    }

    @Test
    @DisplayName("持久化 source=real 不是演示来源")
    void persistedRealSourceIsNotDemo() {
        IotEvent event = new IotEvent();
        event.setSource(IotEvent.SOURCE_REAL);
        assertThat(event.isDemoSource()).isFalse();
    }

    @Test
    @DisplayName("仅入参别名 sourceType=demo 仍判定为演示来源（兼容旧调用）")
    void legacySourceTypeIsDemo() {
        IotEvent event = new IotEvent();
        event.setSourceType(IotEvent.SOURCE_DEMO);
        assertThat(event.isDemoSource()).isTrue();
    }

    @Test
    @DisplayName("旧数据靠 dedupe_note=[demo] 前缀判定为演示来源")
    void legacyDedupeNotePrefixIsDemo() {
        IotEvent event = new IotEvent();
        event.setDedupeNote(IotEvent.DEMO_NOTE_PREFIX + " DUP");
        assertThat(event.isDemoSource()).isTrue();
    }

    @Test
    @DisplayName("归一化来源：source 优先于 sourceType，缺省回退 real")
    void resolvedSourcePrefersPersistedColumn() {
        IotEvent event = new IotEvent();
        event.setSource(IotEvent.SOURCE_DEMO);
        event.setSourceType(IotEvent.SOURCE_REAL);
        assertThat(event.resolvedSource()).isEqualTo(IotEvent.SOURCE_DEMO);

        IotEvent legacy = new IotEvent();
        legacy.setSourceType(IotEvent.SOURCE_DEMO);
        assertThat(legacy.resolvedSource()).isEqualTo(IotEvent.SOURCE_DEMO);

        assertThat(new IotEvent().resolvedSource()).isEqualTo(IotEvent.SOURCE_REAL);
    }
}
