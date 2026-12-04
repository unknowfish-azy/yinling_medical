<script setup>
/**
 * 写实数字人口型特写。
 *
 * 全身立绘的脸只有几十像素，看不清嘴型；说话时在旁边放大一张写实头像，
 * 用 useLipSync 从真实 TTS 音频里取到的张嘴量驱动下颌与口腔：
 * 下颌层是同一张图裁到下巴区域，向下平移后露出暗色口腔和牙齿。
 *
 * 这不是生成式 talking-head（Wav2Lip/LivePortrait），而是 2D 分层驱动，
 * 优点是完全前端、实时、和真实音量同步，不需要额外模型或云服务。
 */
import { computed } from 'vue'
import { lipLevel, lipWide } from '../composables/useLipSync'
import headUrl from '../assets/digital-human/nurse-head.webp'

const props = defineProps({
  size: { type: Number, default: 132 },
  speaking: { type: Boolean, default: true }
})

/** 张嘴量：音频起音那几帧也要有一点开合，不能等音量完全起来才动 */
const open = computed(() => {
  if (!props.speaking) return 0
  const level = Number(lipLevel.value) || 0
  return Math.min(1, Math.max(level * 1.45, 0.1))
})

const styleVars = computed(() => ({
  width: `${props.size}px`,
  height: `${props.size}px`,
  '--mouth-open': open.value.toFixed(3),
  '--mouth-wide': Math.min(1, Number(lipWide.value) || 0).toFixed(3)
}))

const jawStyle = computed(() => ({ backgroundImage: `url("${headUrl}")` }))
</script>

<template>
  <span class="real-talking-head" :style="styleVars" aria-hidden="true">
    <span class="rth-body">
      <img class="rth-base" :src="headUrl" alt="" draggable="false" />
      <!-- 口腔暗部：从上门牙下方张开，随音量变高变宽 -->
      <span class="rth-mouth">
        <i class="rth-teeth"></i>
        <i class="rth-tongue"></i>
      </span>
      <!-- 下颌层：同一张脸裁到下巴，向下平移，露出上面的口腔 -->
      <span class="rth-jaw" :style="jawStyle"></span>
      <!-- 下唇高光：跟着下颌一起下移，让开口读起来是嘴唇而不是暗斑 -->
      <span class="rth-lower-lip"></span>
    </span>
  </span>
</template>

<style scoped>
.real-talking-head {
  position: relative;
  display: block;
  flex: none;
  border-radius: 50%;
  overflow: hidden;
  background: #eef6f0;
  box-shadow:
    0 18px 38px rgba(22, 58, 39, 0.26),
    0 0 0 3px rgba(255, 255, 255, 0.92);
  isolation: isolate;
}

.rth-body {
  position: absolute;
  inset: 0;
  transform: translateY(calc(var(--mouth-open) * -1px)) rotate(calc(var(--mouth-open) * -0.35deg));
  transform-origin: 50% 70%;
  transition: transform 0.05s linear;
  will-change: transform;
}

.rth-base {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
  object-position: 50% 18%;
  -webkit-user-drag: none;
  user-select: none;
}

.rth-mouth {
  position: absolute;
  left: 54%;
  top: 78.4%;
  width: calc(18% + var(--mouth-wide) * 3%);
  height: calc(var(--mouth-open) * 7.2%);
  transform: translateX(-50%);
  border-radius: 22% 22% 50% 50% / 20% 20% 80% 80%;
  background: radial-gradient(ellipse at 50% 18%, #7a3436 0%, #4a1c1f 62%, #2a0f11 100%);
  box-shadow: inset 0 2px 3px rgba(0, 0, 0, 0.45);
  opacity: calc(0.15 + var(--mouth-open) * 0.85);
  overflow: hidden;
  z-index: 2;
}

.rth-teeth {
  position: absolute;
  left: 9%;
  right: 9%;
  top: 0;
  height: calc(var(--mouth-open) * 1.8%);
  min-height: 0.5px;
  border-radius: 0 0 46% 46%;
  background: linear-gradient(#ffffff, #f3ece5);
  box-shadow: 0 1px 1px rgba(0, 0, 0, 0.18);
}

.rth-tongue {
  position: absolute;
  left: 20%;
  right: 20%;
  bottom: 3%;
  height: 38%;
  border-radius: 50%;
  background: radial-gradient(ellipse at 50% 30%, #c46a6c, #8c3a3e);
  opacity: 0.8;
}

.rth-jaw {
  position: absolute;
  inset: 0;
  background-size: cover;
  background-position: 50% 18%;
  transform: translateY(calc(var(--mouth-open) * 3.6%));
  -webkit-mask-image: radial-gradient(ellipse 27% 15% at 54% 89%, #000 70%, transparent 88%);
  mask-image: radial-gradient(ellipse 27% 15% at 54% 89%, #000 70%, transparent 88%);
  will-change: transform;
  pointer-events: none;
  z-index: 3;
}

.rth-lower-lip {
  position: absolute;
  left: 54%;
  top: calc(78.4% + var(--mouth-open) * 3.6%);
  width: calc(15% + var(--mouth-wide) * 2%);
  height: 2.4%;
  transform: translateX(-50%);
  border-radius: 50%;
  background: linear-gradient(#e3a09e, #c06a6b);
  opacity: calc(var(--mouth-open) * 0.85);
  pointer-events: none;
  z-index: 4;
}
</style>
