<script setup>
import { computed } from 'vue'

const props = defineProps({
  eyebrow: { type: String, default: '' },
  dateText: { type: String, default: '' },
  title: { type: String, default: '' },
  subtitle: { type: String, default: '' },
  // [{ text, tone: '' | 'warn' | 'danger' | 'ok' }]
  chips: { type: Array, default: () => [] },
  // [{ label, value, suffix, tone: '' | 'warn' | 'danger' }]
  metrics: { type: Array, default: () => [] },
  // { value, label, meta, unit, color }
  ring: { type: Object, default: null },
  tone: { type: String, default: 'dark' },
  compact: { type: Boolean, default: false }
})

const ringStyle = computed(() => {
  if (!props.ring) return {}
  const percent = Math.min(100, Math.max(0, Number(props.ring.value) || 0))
  const color = props.ring.color || (props.tone === 'light' ? '#0d9488' : '#5eead4')
  const track = props.tone === 'light' ? 'rgba(13, 148, 136, 0.14)' : 'rgba(255, 255, 255, 0.14)'
  return {
    background: `conic-gradient(${color} 0 ${percent}%, ${track} ${percent}% 100%)`
  }
})
</script>

<template>
  <section class="app-hero" :class="[`tone-${tone}`, { compact }]">
    <div class="hero-orb orb-a"></div>
    <div class="hero-orb orb-b"></div>

    <div class="hero-main">
      <div class="hero-left">
        <div class="hero-eyebrow">
          <span class="live-dot"></span>
          {{ eyebrow }}
          <span v-if="dateText" class="hero-date">{{ dateText }}</span>
        </div>
        <h1 class="hero-title">{{ title }}</h1>
        <p v-if="subtitle" class="hero-sub">{{ subtitle }}</p>
        <div v-if="chips.length" class="hero-chips">
          <span v-for="(chip, index) in chips" :key="index" class="hero-chip" :class="chip.tone">
            {{ chip.text }}
          </span>
        </div>
      </div>

      <div v-if="ring || $slots.aside" class="hero-right">
        <slot name="aside">
          <div class="hero-ring" :style="ringStyle">
            <div class="hero-ring-hole">
              <div class="hero-rate">
                {{ ring.value }}<span>{{ ring.unit || '%' }}</span>
              </div>
              <div class="hero-ring-label">{{ ring.label }}</div>
            </div>
          </div>
          <div v-if="ring.meta" class="hero-ring-meta">{{ ring.meta }}</div>
        </slot>
      </div>
    </div>

    <div v-if="metrics.length || $slots.actions" class="hero-foot">
      <div v-for="(metric, index) in metrics" :key="index" class="hero-metric">
        <span>{{ metric.label }}</span>
        <b :class="metric.tone">{{ metric.value }}</b>
        <em v-if="metric.suffix">{{ metric.suffix }}</em>
      </div>
      <div v-if="$slots.actions" class="hero-actions">
        <slot name="actions"></slot>
      </div>
    </div>
  </section>
</template>

<style scoped>
.app-hero {
  position: relative;
  overflow: hidden;
  margin-bottom: 18px;
  padding: 28px 32px 0;
  border-radius: 28px;
  color: #eafffb;
  background: radial-gradient(120% 165% at 88% -20%, #1a7d72 0%, #0c4a45 48%, #062e2b 100%);
  box-shadow: 0 26px 60px -18px rgba(6, 46, 43, 0.55),
    inset 0 1px 0 rgba(255, 255, 255, 0.08);
  animation: heroIn 0.5s cubic-bezier(0.22, 0.61, 0.36, 1) both;
}

.app-hero.compact {
  padding: 22px 26px 0;
  border-radius: 24px;
}

@keyframes heroIn {
  from {
    opacity: 0;
    transform: translateY(10px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.app-hero::after {
  content: '';
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.045) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.045) 1px, transparent 1px);
  background-size: 36px 36px;
  -webkit-mask-image: radial-gradient(80% 80% at 72% 8%, #000 20%, transparent 76%);
  mask-image: radial-gradient(80% 80% at 72% 8%, #000 20%, transparent 76%);
}

.tone-light {
  color: #10302c;
  background: radial-gradient(120% 165% at 88% -20%, #e6faf6 0%, #f4fdfb 55%, #ffffff 100%);
  box-shadow: 0 18px 44px -22px rgba(13, 94, 86, 0.35),
    inset 0 0 0 1px rgba(13, 148, 136, 0.12);
}

.tone-light::after {
  background-image:
    linear-gradient(rgba(13, 148, 136, 0.06) 1px, transparent 1px),
    linear-gradient(90deg, rgba(13, 148, 136, 0.06) 1px, transparent 1px);
}

.hero-orb {
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
}

.orb-a {
  width: 340px;
  height: 340px;
  right: -90px;
  top: -150px;
  background: radial-gradient(circle, rgba(45, 212, 191, 0.3), transparent 65%);
}

.orb-b {
  width: 280px;
  height: 280px;
  left: -110px;
  bottom: -170px;
  background: radial-gradient(circle, rgba(245, 158, 11, 0.16), transparent 65%);
}

.tone-light .orb-a {
  background: radial-gradient(circle, rgba(45, 212, 191, 0.22), transparent 65%);
}

.tone-light .orb-b {
  background: radial-gradient(circle, rgba(245, 158, 11, 0.1), transparent 65%);
}

.hero-main {
  position: relative;
  z-index: 1;
  display: flex;
  justify-content: space-between;
  gap: 30px;
  padding-bottom: 24px;
}

.compact .hero-main {
  padding-bottom: 18px;
}

.hero-eyebrow {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11.5px;
  letter-spacing: 0.14em;
  color: rgba(234, 255, 251, 0.68);
}

.tone-light .hero-eyebrow {
  color: rgba(16, 48, 44, 0.58);
}

.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #5eead4;
  animation: livePulse 2.2s ease-in-out infinite;
}

.tone-light .live-dot {
  background: #0d9488;
}

@keyframes livePulse {
  0%,
  100% {
    box-shadow: 0 0 0 3px rgba(94, 234, 212, 0.2);
  }
  50% {
    box-shadow: 0 0 0 7px rgba(94, 234, 212, 0.04);
  }
}

.hero-date {
  padding-left: 10px;
  border-left: 1px solid rgba(255, 255, 255, 0.18);
  letter-spacing: 0.04em;
  color: rgba(234, 255, 251, 0.52);
}

.tone-light .hero-date {
  border-left-color: rgba(16, 48, 44, 0.16);
  color: rgba(16, 48, 44, 0.5);
}

.hero-title {
  margin: 15px 0 8px;
  font-size: clamp(24px, 2.3vw, 33px);
  font-weight: 680;
  line-height: 1.28;
  letter-spacing: -0.6px;
}

.compact .hero-title {
  margin: 12px 0 6px;
  font-size: clamp(21px, 1.9vw, 27px);
}

.hero-sub {
  margin: 0;
  font-size: 13.5px;
  color: rgba(234, 255, 251, 0.6);
}

.tone-light .hero-sub {
  color: rgba(16, 48, 44, 0.62);
}

.hero-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 18px;
}

.compact .hero-chips {
  margin-top: 14px;
}

.hero-chip {
  padding: 5px 11px;
  font-size: 12px;
  color: rgba(234, 255, 251, 0.82);
  background: rgba(255, 255, 255, 0.075);
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 999px;
  backdrop-filter: blur(6px);
}

.tone-light .hero-chip {
  color: rgba(16, 48, 44, 0.78);
  background: rgba(255, 255, 255, 0.75);
  border-color: rgba(13, 148, 136, 0.16);
}

.hero-chip.warn {
  color: #fde68a;
  background: rgba(245, 158, 11, 0.14);
  border-color: rgba(245, 158, 11, 0.3);
}

.hero-chip.danger {
  color: #fecaca;
  background: rgba(239, 68, 68, 0.16);
  border-color: rgba(239, 68, 68, 0.32);
}

.hero-chip.ok {
  color: #a7f3d0;
  background: rgba(16, 185, 129, 0.14);
  border-color: rgba(16, 185, 129, 0.3);
}

.tone-light .hero-chip.warn {
  color: #b45309;
  background: #fef3c7;
  border-color: #fcd34d;
}

.tone-light .hero-chip.danger {
  color: #b91c1c;
  background: #fee2e2;
  border-color: #fca5a5;
}

.tone-light .hero-chip.ok {
  color: #0f766e;
  background: #d1fae5;
  border-color: #6ee7b7;
}

.hero-right {
  flex: none;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding-top: 4px;
}

.hero-ring {
  width: 150px;
  height: 150px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: background 0.6s ease;
  filter: drop-shadow(0 18px 28px rgba(0, 0, 0, 0.28));
}

.compact .hero-ring {
  width: 126px;
  height: 126px;
}

.tone-light .hero-ring {
  filter: drop-shadow(0 14px 24px rgba(13, 94, 86, 0.16));
}

.hero-ring-hole {
  width: 116px;
  height: 116px;
  border-radius: 50%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  background: linear-gradient(160deg, #0b3b37, #072b29);
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.08);
}

.compact .hero-ring-hole {
  width: 96px;
  height: 96px;
}

.tone-light .hero-ring-hole {
  background: #ffffff;
  box-shadow: inset 0 0 0 1px rgba(13, 148, 136, 0.14);
}

.hero-rate {
  font-size: 32px;
  font-weight: 700;
  letter-spacing: -1px;
  font-variant-numeric: tabular-nums;
  color: #f0fffc;
}

.compact .hero-rate {
  font-size: 26px;
}

.tone-light .hero-rate {
  color: #0f766e;
}

.hero-rate span {
  margin-left: 2px;
  font-size: 14px;
  color: rgba(234, 255, 251, 0.6);
}

.tone-light .hero-rate span {
  color: rgba(15, 118, 110, 0.6);
}

.hero-ring-label {
  margin-top: 2px;
  font-size: 11px;
  letter-spacing: 0.08em;
  color: rgba(234, 255, 251, 0.5);
}

.tone-light .hero-ring-label {
  color: rgba(16, 48, 44, 0.52);
}

.hero-ring-meta {
  font-size: 12px;
  color: rgba(234, 255, 251, 0.55);
}

.tone-light .hero-ring-meta {
  color: rgba(16, 48, 44, 0.55);
}

.hero-foot {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 34px;
  padding: 16px 0 18px;
  border-top: 1px solid rgba(255, 255, 255, 0.1);
}

.tone-light .hero-foot {
  border-top-color: rgba(13, 148, 136, 0.12);
}

.hero-metric {
  display: flex;
  align-items: baseline;
  gap: 5px;
}

.hero-metric span {
  font-size: 12px;
  color: rgba(234, 255, 251, 0.55);
}

.tone-light .hero-metric span {
  color: rgba(16, 48, 44, 0.55);
}

.hero-metric b {
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.5px;
  font-variant-numeric: tabular-nums;
}

.compact .hero-metric b {
  font-size: 20px;
}

.hero-metric b.warn {
  color: #fbbf24;
}

.hero-metric b.danger {
  color: #f87171;
}

.tone-light .hero-metric b.warn {
  color: #b45309;
}

.tone-light .hero-metric b.danger {
  color: #dc2626;
}

.hero-metric em {
  font-style: normal;
  font-size: 11px;
  color: rgba(234, 255, 251, 0.45);
}

.tone-light .hero-metric em {
  color: rgba(16, 48, 44, 0.45);
}

.hero-actions {
  margin-left: auto;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.hero-actions :deep(.el-button) {
  color: rgba(240, 255, 252, 0.9);
  background: rgba(255, 255, 255, 0.07);
  border-color: rgba(255, 255, 255, 0.16);
  box-shadow: none;
}

.hero-actions :deep(.el-button:hover) {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(255, 255, 255, 0.28);
}

.hero-actions :deep(.el-button.solid) {
  color: #053b36;
  font-weight: 600;
  background: #5eead4;
  border-color: #5eead4;
}

.tone-light .hero-actions :deep(.el-button) {
  color: #0f766e;
  background: rgba(255, 255, 255, 0.8);
  border-color: rgba(13, 148, 136, 0.2);
}

@media (max-width: 1100px) {
  .hero-main {
    flex-direction: column;
  }

  .hero-right {
    flex-direction: row;
    justify-content: flex-start;
    gap: 16px;
  }

  .hero-ring {
    width: 116px;
    height: 116px;
  }

  .hero-ring-hole {
    width: 90px;
    height: 90px;
  }

  .hero-rate {
    font-size: 24px;
  }

  .hero-foot {
    flex-wrap: wrap;
    gap: 20px;
  }

  .hero-actions {
    width: 100%;
    margin-left: 0;
  }
}
</style>
