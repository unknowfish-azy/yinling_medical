<script setup>
/**
 * DigitalHumanSwitcher：数字人形象方案的一键切换。
 *
 * 两套方案输出规格完全一致，切换只换图不换布局；
 * 选择写入 localStorage，全站所有页面同步生效，不需要重复配置参数。
 */
import { useDigitalHuman } from '../composables/useDigitalHuman'

const { selected, solutions, setSolution } = useDigitalHuman()
</script>

<template>
  <div class="dh-switch" role="group" aria-label="数字人形象方案">
    <span class="dh-switch-label">形象方案</span>
    <button
      v-for="item in solutions"
      :key="item.id"
      type="button"
      class="dh-switch-btn"
      :class="{ active: item.id === selected }"
      :aria-pressed="item.id === selected"
      :title="item.desc"
      @click="setSolution(item.id)"
    >
      <b>{{ item.name }}</b>
      <i>{{ item.label }}</i>
    </button>
  </div>
</template>

<style scoped>
.dh-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 6px;
  border-radius: 999px;
  background: rgba(8, 32, 28, 0.62);
  border: 1px solid rgba(126, 231, 214, 0.28);
  backdrop-filter: blur(6px);
  pointer-events: auto;
}

.dh-switch-label {
  padding: 0 4px 0 8px;
  font-size: 12px;
  letter-spacing: 0.06em;
  color: rgba(196, 255, 245, 0.72);
  white-space: nowrap;
}

.dh-switch-btn {
  display: inline-flex;
  align-items: baseline;
  gap: 5px;
  /* 适老化：热区不低于 44px */
  min-height: 44px;
  padding: 0 14px;
  border: 1px solid transparent;
  border-radius: 999px;
  background: transparent;
  color: rgba(226, 255, 250, 0.82);
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
  transition: background 0.18s ease, color 0.18s ease, border-color 0.18s ease;
}

.dh-switch-btn b {
  font-weight: 700;
}

.dh-switch-btn i {
  font-style: normal;
  font-size: 12px;
  opacity: 0.72;
}

.dh-switch-btn:hover {
  background: rgba(45, 212, 191, 0.16);
}

.dh-switch-btn.active {
  background: linear-gradient(135deg, rgba(45, 212, 191, 0.9), rgba(56, 189, 248, 0.85));
  border-color: rgba(214, 255, 248, 0.6);
  color: #04231f;
}

.dh-switch-btn.active i {
  opacity: 0.85;
}

.dh-switch-btn:focus-visible {
  outline: 2px solid rgba(196, 255, 245, 0.9);
  outline-offset: 2px;
}

/* 浅色舞台（老人端卡片）用的配色 */
:global(.nurse-card) .dh-switch {
  background: rgba(240, 253, 250, 0.92);
  border-color: rgba(15, 118, 110, 0.18);
}

:global(.nurse-card) .dh-switch-label {
  color: rgba(15, 118, 110, 0.72);
}

:global(.nurse-card) .dh-switch-btn {
  color: #0f766e;
}

:global(.nurse-card) .dh-switch-btn.active {
  color: #04231f;
}

@media (max-width: 720px) {
  .dh-switch-label {
    display: none;
  }

  .dh-switch-btn {
    padding: 0 12px;
  }
}
</style>