<script setup>
import { computed } from 'vue'
import { entryState } from '../composables/entryTransition'

const greeting = computed(() => (entryState.name ? `欢迎回来，${entryState.name}` : '欢迎回来'))
</script>

<template>
  <Teleport to="body">
    <div
      v-if="entryState.visible && entryState.variant === 'simple'"
      class="simple-entry"
      :class="{ entered: entryState.entered, leaving: entryState.leaving }"
      role="status"
      aria-live="polite"
      aria-label="登录成功，正在进入界面"
    >
      <div class="simple-content">
        <svg class="simple-check" viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <circle cx="24" cy="24" r="24" fill="#e6f4f2" />
          <path d="m14 24 7 7 14-14" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" />
        </svg>
        <p>登录成功</p>
      </div>
    </div>
    <div
      v-else-if="entryState.visible"
      class="entry-mask"
      :class="[
        `tone-${entryState.accent}`,
        { entered: entryState.entered, leaving: entryState.leaving }
      ]"
      role="status"
      aria-live="polite"
    >
      <!-- 底色单层：离场时不收形状，整层柔和渐隐 -->
      <span class="veil"></span>

      <!-- 网格 / 光斑单独一层，离场时先于底色淡出 -->
      <span class="deco"></span>

      <div class="stage">
        <span class="halo halo-1"></span>
        <span class="halo halo-2"></span>

        <div class="badge-wrap">
          <span class="wave"></span>
          <span class="ring ring-1"></span>
          <span class="ring ring-2"></span>
          <div class="badge">铃</div>
        </div>

        <div class="brand-line">
          银铃药守<span class="portal">{{ entryState.portal }}</span>
        </div>

        <p class="greeting">{{ greeting }}</p>

        <div class="bar"><span class="trail"></span><i></i></div>
        <p class="hint">{{ entryState.hint }}</p>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.simple-entry {
  position: fixed;
  inset: 0;
  z-index: 3600;
  display: grid;
  place-items: center;
  padding: 24px;
  background: #f6faf9;
  opacity: 0;
  transition: opacity 160ms ease;
}

.simple-entry.entered {
  opacity: 1;
}

.simple-content {
  display: grid;
  justify-items: center;
  gap: 14px;
  opacity: 0;
  transform: translateY(6px);
  transition: opacity 180ms ease, transform 220ms cubic-bezier(0.22, 0.61, 0.36, 1);
}

.entered .simple-content {
  opacity: 1;
  transform: translateY(0);
}

.simple-check {
  width: 48px;
  height: 48px;
  color: #0d9488;
}

.simple-check path {
  stroke-dasharray: 32;
  stroke-dashoffset: 32;
  transition: stroke-dashoffset 220ms 80ms ease;
}

.entered .simple-check path {
  stroke-dashoffset: 0;
}

.simple-content p {
  margin: 0;
  color: #52616a;
  font-size: 15px;
  font-weight: 500;
}

.simple-entry.leaving {
  opacity: 0;
  transition: opacity 300ms cubic-bezier(0.4, 0, 0.2, 1);
}

.leaving .simple-content {
  opacity: 0;
  transform: translateY(-4px);
  transition: opacity 140ms ease, transform 180ms ease;
}

@media (prefers-reduced-motion: reduce) {
  .simple-entry,
  .simple-entry * {
    transition: none !important;
    transform: none !important;
  }
}

.entry-mask {
  --mask-accent: #5eead4;
  --mask-badge: linear-gradient(140deg, #9df7e8, #5eead4 60%, #34d399);
  --mask-badge-text: #043c37;
  --mask-bg: radial-gradient(125% 130% at 50% -8%, #17706a 0%, #0a4a44 42%, #04211f 100%);
  --mask-glow-1: rgba(94, 234, 212, 0.2);
  --mask-glow-2: rgba(251, 191, 36, 0.11);
  --mask-aura: rgba(94, 234, 212, 0.2);

  position: fixed;
  inset: 0;
  z-index: 3600;
  display: grid;
  place-items: center;
  overflow: hidden;
  opacity: 0;
  /* 容器只负责定位与裁切，底色交给 .veil 那一层；离场时容器不参与淡出，
     由各层错峰渐隐，才不会所有东西同步变灰 */
  background: transparent;
  transition: opacity 0.45s ease;
}

.entry-mask.entered {
  opacity: 1;
}

.entry-mask.leaving {
  pointer-events: none;
}

.veil {
  position: absolute;
  inset: 0;
  z-index: 0;
  background: var(--mask-bg);
  will-change: opacity, transform;
}

/*
 * 离场的总节奏（1.25s）：
 *   0 ─ 0.60s  文字带轻微模糊化开（此时底色仍有 ≥95%，看不出底下页面）
 *   0.25 ─ 1.25s  底色匀速淡出（与上一段重叠 0.35s，中间没有静止的接缝）
 *
 * 为什么要重叠：早先的版本是「文字 0.2s 先没、纯色再慢慢退 0.68s」，
 * 文字瞬间消失后有 0.5s 画面只剩一片纯色在变淡，眼睛会读成"卡住了"。
 * 现在两段首尾叠着走，任何一帧都有东西在变。
 *
 * 曲线几乎线性（两端只微微收）：S 形中段过得太快、两端又几乎不动，
 * 头尾都会有"停住"的感觉；ease-out 尾巴拖长同样是"最后赖着不走"。
 */
.entry-mask.leaving .veil {
  opacity: 0;
  transform: scale(1.05);
  transition:
    opacity 1s cubic-bezier(0.42, 0.16, 0.58, 0.86) 0.25s,
    transform 1.15s cubic-bezier(0.42, 0.16, 0.58, 0.86) 0.25s;
}

/* 装饰层：中心光 + 两处侧光，全屏一张，离场时先于底色淡出 */
.deco {
  position: absolute;
  inset: 0;
  z-index: 1;
  pointer-events: none;
  will-change: opacity, transform;
  background:
    radial-gradient(34% 30% at 50% 44%, var(--mask-aura), transparent 72%),
    radial-gradient(46% 40% at 74% 10%, var(--mask-glow-1), transparent 72%),
    radial-gradient(42% 36% at 10% 92%, var(--mask-glow-2), transparent 72%);
}

/*
 * 装饰层与底色同速同缩放：网格、光斑跟着底色一起退。
 * 缩放必须一致，否则纹理和底色会错位，淡到一半看着像两层贴着走。
 */
.entry-mask.leaving .deco {
  opacity: 0;
  transform: scale(1.05);
  transition:
    opacity 1s cubic-bezier(0.42, 0.16, 0.58, 0.86) 0.25s,
    transform 1.15s cubic-bezier(0.42, 0.16, 0.58, 0.86) 0.25s;
}

/* 网格纹理，与登录页左侧品牌区同一套视觉语言 */
.deco::before {
  content: '';
  position: absolute;
  inset: 0;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.06) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.06) 1px, transparent 1px);
  background-size: 42px 42px;
  -webkit-mask-image: radial-gradient(72% 62% at 50% 46%, #000 8%, transparent 72%);
  mask-image: radial-gradient(72% 62% at 50% 46%, #000 8%, transparent 72%);
}

.stage {
  position: relative;
  z-index: 2;
  display: flex;
  flex-direction: column;
  align-items: center;
  /* 居中会显得重心偏低，往回提一点 */
  margin-top: -4vh;
  padding: 0 26px;
  text-align: center;
  transition: opacity 0.3s ease, transform 0.4s cubic-bezier(0.4, 0, 0.2, 1);
}

/*
 * 文字淡出的同时加一点模糊（4px，范围小、不吃性能）。
 * 不是为了好看，是为了消重影：遮罩渐透时，底下的主界面已经渲染好了，
 * 两层的「王女士（大女儿）」会叠在一起互相透视，糊成一团反而更像"卡住"。
 * 先把文字糊开再淡掉，肉眼就不会去对那两层字。
 */
.entry-mask.leaving .stage {
  opacity: 0;
  filter: blur(4px);
  transform: translateY(-12px) scale(1.015);
  transition:
    opacity 0.6s cubic-bezier(0.42, 0.16, 0.58, 0.86),
    filter 0.6s cubic-bezier(0.42, 0.16, 0.58, 0.86),
    transform 0.95s cubic-bezier(0.42, 0.16, 0.58, 0.86);
}

/*
 * 同心细环：纯色大背景没有图形锚点会显得空。
 * 挂在 stage 里、圆心对齐徽章中心，换任何视口都不会跟内容错位。
 */
.halo {
  position: absolute;
  left: 50%;
  /* badge-wrap 高 132，取一半即徽章中心，环心钉在这里 */
  top: 66px;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.11);
  transform: translate(-50%, -50%);
  opacity: 0;
  transition: opacity 0.7s ease;
}

.halo-1 {
  width: 380px;
  height: 380px;
}

.halo-2 {
  width: 580px;
  height: 580px;
  border-color: rgba(255, 255, 255, 0.07);
}

.entered .halo {
  opacity: 1;
  transition-delay: 0.3s;
}

/* 徽章：弹入 + 光环外扩 */
.badge-wrap {
  position: relative;
  display: grid;
  place-items: center;
  width: 132px;
  height: 132px;
  opacity: 0;
  transform: scale(0.68) translateY(8px);
  transition: opacity 0.62s ease, transform 0.82s cubic-bezier(0.2, 0.9, 0.24, 1.06);
}

.entered .badge-wrap {
  opacity: 1;
  transform: scale(1) translateY(0);
}

.badge {
  position: relative;
  z-index: 1;
  display: grid;
  place-items: center;
  width: 88px;
  height: 88px;
  overflow: hidden;
  border-radius: 26px;
  font-size: 36px;
  font-weight: 700;
  color: var(--mask-badge-text);
  background: var(--mask-badge);
  box-shadow:
    0 18px 38px -14px rgba(0, 0, 0, 0.6),
    inset 0 1px 0 rgba(255, 255, 255, 0.62);
  animation: badgeBreath 2.6s ease-in-out infinite;
}

/* 一次性斜切高光扫过，让徽章有"材质"而不是一块纯色 */
.badge::after {
  content: '';
  position: absolute;
  inset: 0;
  border-radius: inherit;
  background: linear-gradient(105deg, transparent 32%, rgba(255, 255, 255, 0.6) 48%, transparent 64%);
  opacity: 0;
}

.entered .badge::after {
  animation: sheen 1.1s cubic-bezier(0.3, 0, 0.4, 1) 0.5s 1 both;
}

@keyframes sheen {
  0% { opacity: 0; transform: translateX(-130%); }
  35% { opacity: 0.9; }
  100% { opacity: 0; transform: translateX(130%); }
}

@keyframes badgeBreath {
  0%, 100% { box-shadow: 0 18px 38px -14px rgba(0, 0, 0, 0.6), 0 0 0 0 rgba(94, 234, 212, 0.28), inset 0 1px 0 rgba(255, 255, 255, 0.62); }
  50% { box-shadow: 0 18px 38px -14px rgba(0, 0, 0, 0.6), 0 0 0 12px rgba(94, 234, 212, 0), inset 0 1px 0 rgba(255, 255, 255, 0.62); }
}

/* 一次性扩散光波：把「进来了」这个动作演出来，不是无限循环的氛围光 */
.wave {
  position: absolute;
  width: 88px;
  height: 88px;
  border-radius: 27px;
  background: radial-gradient(circle, rgba(94, 234, 212, 0.42), transparent 72%);
  opacity: 0;
}

.entered .wave {
  animation: waveOut 1.25s cubic-bezier(0.2, 0.7, 0.3, 1) 0.14s 1 both;
}

@keyframes waveOut {
  0% { opacity: 0.72; transform: scale(0.62); }
  100% { opacity: 0; transform: scale(3.1); }
}

/* 光环只在遮罩进入后开始扩散，避免首帧就有一圈残留 */
.ring {
  position: absolute;
  inset: 0;
  border: 1px solid var(--mask-accent);
  border-radius: 36px;
  opacity: 0;
}

.entered .ring {
  animation: ringOut 2.4s cubic-bezier(0.2, 0.7, 0.3, 1) infinite;
}

.entered .ring-2 {
  animation-delay: 1.2s;
}

@keyframes ringOut {
  0% { opacity: 0.55; transform: scale(0.86); }
  70% { opacity: 0; transform: scale(1.42); }
  100% { opacity: 0; transform: scale(1.42); }
}

/* 品牌名 + 角色胶囊 */
.brand-line {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-top: 24px;
  font-size: 26px;
  font-weight: 650;
  letter-spacing: 0.18em;
  color: #eafffb;
  opacity: 0;
  transform: translateY(9px);
  transition: opacity 0.56s ease, transform 0.64s ease;
}

.entered .brand-line {
  opacity: 1;
  transform: none;
  transition-delay: 0.22s;
}

.portal {
  padding: 3px 9px;
  font-size: 11.5px;
  font-weight: 500;
  letter-spacing: 0.06em;
  color: var(--mask-accent);
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: 999px;
}

.greeting {
  max-width: 78vw;
  margin: 16px 0 0;
  font-size: 16px;
  letter-spacing: 0.02em;
  color: rgba(234, 255, 251, 0.82);
  opacity: 0;
  transform: translateY(8px);
  transition: opacity 0.56s ease, transform 0.64s ease;
}

.entered .greeting {
  opacity: 1;
  transform: none;
  transition-delay: 0.36s;
}

/*
 * 不确定进度：一个光点在细线上匀速跑，拖尾跟随。
 * 不知道真实加载进度，就不要画一条看起来像 70% 的实心条。
 */
.bar {
  --bar-w: 220px;
  position: relative;
  width: var(--bar-w);
  height: 2px;
  margin-top: 32px;
  background: rgba(255, 255, 255, 0.14);
  border-radius: 999px;
  opacity: 0;
  transition: opacity 0.4s ease;
}

.entered .bar {
  opacity: 1;
  transition-delay: 0.44s;
}

.trail {
  position: absolute;
  top: -1px;
  left: 0;
  width: 58px;
  height: 4px;
  border-radius: 999px;
  background: linear-gradient(90deg, transparent, var(--mask-accent));
  opacity: 0.55;
  animation: dotRun 1.5s cubic-bezier(0.5, 0, 0.5, 1) infinite;
}

.bar i {
  position: absolute;
  top: -3px;
  left: 0;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #ffffff;
  box-shadow: 0 0 12px 2px var(--mask-accent);
  animation: dotRun 1.5s cubic-bezier(0.5, 0, 0.5, 1) infinite;
}

@keyframes dotRun {
  0% { left: -8px; opacity: 0; }
  18% { opacity: 1; }
  82% { opacity: 1; }
  100% { left: var(--bar-w); opacity: 0; }
}

.hint {
  margin: 14px 0 0;
  font-size: 12.5px;
  letter-spacing: 0.08em;
  color: rgba(234, 255, 251, 0.4);
  opacity: 0;
  transition: opacity 0.5s ease;
}

.entered .hint {
  opacity: 1;
  transition-delay: 0.54s;
}

/* 各端角色色调：版式一致，只换底色、强调色与徽章 */
.tone-blue {
  --mask-accent: #93c5fd;
  --mask-badge: linear-gradient(140deg, #dbeafe, #93c5fd 62%, #60a5fa);
  --mask-badge-text: #0a2a5a;
  --mask-bg: radial-gradient(125% 130% at 50% -8%, #1f4b8c 0%, #14305c 44%, #071426 100%);
  --mask-glow-1: rgba(147, 197, 253, 0.2);
  --mask-glow-2: rgba(96, 165, 250, 0.12);
  --mask-aura: rgba(147, 197, 253, 0.2);
}

.tone-slate {
  --mask-accent: #cbd5e1;
  --mask-badge: linear-gradient(140deg, #f1f5f9, #cbd5e1 62%, #94a3b8);
  --mask-badge-text: #1f2937;
  --mask-bg: radial-gradient(125% 130% at 50% -8%, #3b4c60 0%, #23303f 44%, #0b1319 100%);
  --mask-glow-1: rgba(203, 213, 225, 0.16);
  --mask-glow-2: rgba(148, 163, 184, 0.1);
  --mask-aura: rgba(203, 213, 225, 0.17);
}

.tone-amber {
  --mask-accent: #fcd34d;
  --mask-badge: linear-gradient(140deg, #fef3c7, #fbbf24 62%, #f59e0b);
  --mask-badge-text: #5b3a06;
  --mask-bg: radial-gradient(125% 130% at 50% -8%, #1f6357 0%, #114740 44%, #08241f 100%);
  --mask-glow-1: rgba(252, 211, 77, 0.18);
  --mask-glow-2: rgba(94, 234, 212, 0.12);
  --mask-aura: rgba(252, 211, 77, 0.18);
}

@media (max-width: 560px) {
  .badge-wrap {
    width: 108px;
    height: 108px;
  }

  .badge {
    width: 80px;
    height: 80px;
    border-radius: 24px;
    font-size: 33px;
  }

  .brand-line {
    margin-top: 20px;
    font-size: 22px;
    letter-spacing: 0.12em;
  }

  .bar {
    --bar-w: 184px;
  }

  .halo {
    top: 54px;
  }

  .halo-1 {
    width: 240px;
    height: 240px;
  }

  /* 外环必须收在 390 宽的屏内，否则两侧会被裁成断弧 */
  .halo-2 {
    width: 340px;
    height: 340px;
  }
}

/* 系统设置里关了动效就只留一次淡入淡出，别硬放动画 */
@media (prefers-reduced-motion: reduce) {
  .entry-mask,
  .entry-mask :deep(*) {
    animation: none !important;
    transition-duration: 0.01ms !important;
    transition-delay: 0s !important;
  }
}
</style>
