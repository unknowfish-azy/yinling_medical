<script setup>
/**
 * HoloStage：数字伙伴的全息舞台
 *
 * 只做视觉：光晕、同心环、扫描弧、粒子与地面光台，数字人本体通过默认插槽放进来。
 * 不用 canvas / WebGL，全部 CSS 绘制，任何机器都能跑；
 * 状态只改变光色与节奏，动画在 prefers-reduced-motion 下全部关闭。
 */
defineProps({
  // idle/listening/thinking/speaking/comfort/alert
  status: { type: String, default: 'idle' },
  // dark：深色沉浸舞台；light：浅色卡片内的全息舱
  tone: { type: String, default: 'dark' }
})

// 固定角度散点：每次渲染位置一致，不闪烁
const STARS = Array.from({ length: 18 }, (_, index) => {
  const angle = ((index * 137.508) % 360) * (Math.PI / 180)
  const radius = 30 + ((index * 47) % 46)
  return {
    left: `${50 + Math.cos(angle) * radius * 0.92}%`,
    top: `${46 + Math.sin(angle) * radius * 0.82}%`,
    delay: `${((index * 0.37) % 3.2).toFixed(2)}s`,
    scale: 0.7 + ((index * 13) % 10) / 12,
    core: index % 5 === 0
  }
})
</script>

<template>
  <div class="holo" :class="[`tone-${tone}`, `is-${status}`]" aria-hidden="true">
    <span class="holo-space"></span>
    <span class="holo-horizon"></span>
    <span class="holo-aura"></span>
    <span class="holo-beam"></span>
    <span class="holo-grid"></span>
    <span class="holo-ring ring-1"></span>
    <span class="holo-ring ring-2"></span>
    <span class="holo-ring ring-3"></span>
    <span class="holo-ticks"></span>
    <span class="holo-sweep"></span>
    <span class="holo-stars">
      <i
        v-for="(star, index) in STARS"
        :key="index"
        :class="{ core: star.core }"
        :style="{ left: star.left, top: star.top, animationDelay: star.delay, '--star-scale': star.scale }"
      ></i>
    </span>
    <!-- 立体舞台：透视地面网格 + 脚下光环，人物踩在台上，不是一个平面贴片 -->
    <span class="holo-pedestal"></span>
    <span class="holo-pedestal inner"></span>
    <span class="holo-floor"><b></b></span>
    <div class="holo-slot"><slot /></div>
  </div>
</template>

<style scoped>
.holo {
  --holo-glow: rgba(45, 212, 191, 0.4);
  --holo-ring: rgba(150, 255, 235, 0.38);
  --holo-ring-soft: rgba(150, 255, 235, 0.18);
  --holo-sweep: rgba(168, 255, 240, 0.6);
  --holo-floor: rgba(45, 212, 191, 0.55);
  --holo-star: rgba(196, 255, 245, 0.9);
  --holo-beam: rgba(120, 255, 235, 0.2);
  position: relative;
  width: 100%;
  height: 100%;
  display: grid;
  place-items: center;
  isolation: isolate;
  pointer-events: none;
}

.holo.tone-light {
  --holo-glow: rgba(13, 148, 136, 0.18);
  --holo-ring: rgba(15, 118, 110, 0.2);
  --holo-ring-soft: rgba(15, 118, 110, 0.1);
  --holo-sweep: rgba(45, 212, 191, 0.35);
  --holo-floor: rgba(13, 148, 136, 0.26);
  --holo-star: rgba(15, 118, 110, 0.4);
  --holo-beam: rgba(13, 148, 136, 0.12);
}

.holo.is-alert {
  --holo-glow: rgba(239, 108, 126, 0.32);
  --holo-ring: rgba(255, 186, 198, 0.34);
  --holo-ring-soft: rgba(255, 186, 198, 0.16);
  --holo-sweep: rgba(255, 196, 208, 0.5);
  --holo-floor: rgba(239, 108, 126, 0.42);
  --holo-star: rgba(255, 206, 214, 0.9);
  --holo-beam: rgba(255, 170, 186, 0.2);
}

.holo-aura {
  position: absolute;
  inset: 4%;
  border-radius: 50%;
  background: radial-gradient(circle at 50% 46%, var(--holo-glow), transparent 68%);
  filter: blur(10px);
  animation: holo-breathe 5.6s ease-in-out infinite;
}

/* 透视地面：越远越淡的网格，给平面舞台做出空间纵深 */
.holo-space {
  position: absolute;
  left: 50%;
  bottom: 1%;
  width: 190%;
  height: 44%;
  transform: translateX(-50%) perspective(320px) rotateX(64deg);
  transform-origin: 50% 100%;
  background-image:
    linear-gradient(to right, var(--holo-ring-soft) 1px, transparent 1px),
    linear-gradient(to bottom, var(--holo-ring-soft) 1px, transparent 1px);
  background-size: 30px 30px;
  mask: linear-gradient(to top, #000 0%, rgba(0, 0, 0, 0.5) 45%, transparent 88%);
  -webkit-mask: linear-gradient(to top, #000 0%, rgba(0, 0, 0, 0.5) 45%, transparent 88%);
  opacity: 0.55;
}

/* 地平线：地面与背景的交界光带 */
.holo-horizon {
  position: absolute;
  left: 8%;
  right: 8%;
  bottom: 33%;
  height: 2px;
  border-radius: 2px;
  background: linear-gradient(90deg, transparent, var(--holo-ring), transparent);
  filter: blur(2px);
  opacity: 0.5;
}

/* 脚下光环：舞台圆台，让人物真正「站在」场景里 */
.holo-pedestal {
  position: absolute;
  left: 50%;
  bottom: 3%;
  width: 58%;
  height: 15%;
  transform: translateX(-50%);
  border-radius: 50%;
  border: 1px solid var(--holo-ring);
  box-shadow: 0 0 26px -8px var(--holo-glow), inset 0 0 30px -18px var(--holo-ring);
  opacity: 0.9;
}

.holo-pedestal.inner {
  width: 40%;
  height: 10%;
  bottom: 5%;
  border-style: dashed;
  opacity: 0.55;
  animation: holo-pedestal-pulse 4.2s ease-in-out infinite;
}

@keyframes holo-pedestal-pulse {
  0%,
  100% {
    opacity: 0.3;
    transform: translateX(-50%) scale(0.97);
  }
  50% {
    opacity: 0.7;
    transform: translateX(-50%) scale(1.02);
  }
}

/* 全息投影光柱：从地面向上打，人物像被「投」出来 */
.holo-beam {
  position: absolute;
  left: 50%;
  bottom: 9%;
  width: 54%;
  height: 60%;
  transform: translateX(-50%);
  background: linear-gradient(180deg, transparent 0%, var(--holo-beam) 64%, transparent 100%);
  clip-path: polygon(38% 0, 62% 0, 100% 100%, 0 100%);
  filter: blur(18px);
  opacity: 0.6;
  animation: holo-breathe 7.2s ease-in-out infinite;
}

.holo-ticks {
  position: absolute;
  inset: 6%;
  border-radius: 50%;
  background: repeating-conic-gradient(from 0deg, var(--holo-ring) 0deg 1.1deg, transparent 1.1deg 11.25deg);
  mask: radial-gradient(closest-side, transparent 0 93%, #000 94% 97%, transparent 98%);
  -webkit-mask: radial-gradient(closest-side, transparent 0 93%, #000 94% 97%, transparent 98%);
  opacity: 0.55;
  animation: holo-spin 64s linear infinite;
}

.holo.is-listening .holo-aura,
.holo.is-speaking .holo-aura,
.holo.is-alert .holo-aura {
  animation-duration: 2.2s;
}

.holo-grid {
  position: absolute;
  inset: 0;
  border-radius: 50%;
  background-image: radial-gradient(circle, var(--holo-ring-soft) 1px, transparent 1.4px);
  background-size: 14px 14px;
  mask: radial-gradient(circle at 50% 50%, transparent 0 42%, #000 62%, transparent 80%);
  -webkit-mask: radial-gradient(circle at 50% 50%, transparent 0 42%, #000 62%, transparent 80%);
  opacity: 0.7;
}

.holo-ring {
  position: absolute;
  border-radius: 50%;
}

.ring-1 {
  inset: 9%;
  border: 1px solid var(--holo-ring);
  box-shadow: 0 0 24px -8px var(--holo-ring);
}

.ring-2 {
  inset: 3%;
  border: 1px dashed var(--holo-ring);
  opacity: 0.7;
  animation: holo-spin 46s linear infinite;
}

.ring-3 {
  inset: 21%;
  border: 1px solid var(--holo-ring-soft);
  animation: holo-spin 30s linear infinite reverse;
}

.holo-sweep {
  position: absolute;
  inset: 2%;
  border-radius: 50%;
  background: conic-gradient(
    from 0deg,
    transparent 0deg,
    transparent 258deg,
    var(--holo-sweep) 342deg,
    transparent 360deg
  );
  mask: radial-gradient(closest-side, transparent 0 79%, #000 81% 97%, transparent 99%);
  -webkit-mask: radial-gradient(closest-side, transparent 0 79%, #000 81% 97%, transparent 99%);
  animation: holo-spin 11s linear infinite;
  mix-blend-mode: screen;
  opacity: 0.85;
}

.holo.is-thinking .holo-sweep,
.holo.is-alert .holo-sweep {
  animation-duration: 4.6s;
}

.holo-stars {
  position: absolute;
  inset: 0;
}

.holo-stars i {
  position: absolute;
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: var(--holo-star);
  opacity: 0.35;
  transform: scale(var(--star-scale, 1));
  animation: holo-twinkle 3.6s ease-in-out infinite;
}

.holo-stars i.core {
  width: 5px;
  height: 5px;
  box-shadow: 0 0 10px 1px var(--holo-star);
  opacity: 0.6;
}

.holo-floor {
  position: absolute;
  left: 50%;
  bottom: 5%;
  width: 62%;
  height: 14%;
  transform: translateX(-50%);
  border-radius: 50%;
  background: radial-gradient(ellipse at 50% 50%, var(--holo-floor), transparent 72%);
  filter: blur(5px);
  opacity: 0.7;
}

.holo-floor b {
  position: absolute;
  left: 50%;
  top: 46%;
  width: 58%;
  height: 2px;
  transform: translateX(-50%);
  border-radius: 2px;
  background: linear-gradient(90deg, transparent, var(--holo-star), transparent);
  opacity: 0.5;
  animation: holo-floor-scan 4.8s ease-in-out infinite;
}

.holo-slot {
  position: absolute;
  inset: 9% 5% 5%;
  display: grid;
  place-items: end center;
}

@keyframes holo-spin {
  to {
    transform: rotate(360deg);
  }
}

@keyframes holo-breathe {
  0%,
  100% {
    opacity: 0.75;
    transform: scale(1);
  }
  50% {
    opacity: 1;
    transform: scale(1.04);
  }
}

@keyframes holo-twinkle {
  0%,
  100% {
    opacity: 0.18;
    transform: scale(calc(var(--star-scale, 1) * 0.8));
  }
  50% {
    opacity: 0.85;
    transform: scale(var(--star-scale, 1));
  }
}

@keyframes holo-floor-scan {
  0%,
  100% {
    opacity: 0.2;
    width: 40%;
  }
  50% {
    opacity: 0.7;
    width: 66%;
  }
}

@media (prefers-reduced-motion: reduce) {
  .holo-aura,
  .holo-beam,
  .ring-2,
  .ring-3,
  .holo-ticks,
  .holo-sweep,
  .holo-stars i,
  .holo-pedestal.inner,
  .holo-floor b {
    animation: none;
  }
}
</style>