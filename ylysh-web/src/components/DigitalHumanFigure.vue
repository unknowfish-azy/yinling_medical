<script setup>
/**
 * DigitalHumanFigure：数字人形象统一入口。
 *
 * 按当前方案渲染 4K 透明背景成品（方案 A / 方案 B 规格一致，切换无视觉差异）；
 * SVG 形象始终留在树上做兜底：图片没加载出来时立刻可见，表情与口型联动也由它承担。
 * 对外 props 与 LuxoAvatar 完全一致，页面替换组件不用改其他代码。
 *
 * 立体感来自两处：跟随指针的轻微透视转动（像看立体摆件），以及脚下的接触投影。
 * 指针视差在 prefers-reduced-motion 下自动关闭。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import LuxoAvatar from './LuxoAvatar.vue'
import { useDigitalHuman } from '../composables/useDigitalHuman'

const props = defineProps({
  // 表情：resting/neutral/smile/smileTeeth/happy/wink/blink/surprise/alert/sadness/concerned/frown
  expression: { type: String, default: 'resting' },
  // 业务状态：idle/listening/thinking/speaking/comfort/alert
  status: { type: String, default: 'idle' },
  speaking: { type: Boolean, default: false },
  // 形象尺寸（px）；传 0 表示由外部 CSS 决定
  size: { type: Number, default: 0 },
  label: { type: String, default: '灵犀守护照护助手' }
})

const { imageSrc, imageSrcSet, masterSrc, selected } = useDigitalHuman()

// 图片加载失败时回退到 SVG，不让舞台空着
const broken = ref(false)
watch(selected, () => {
  broken.value = false
})

const showImage = computed(() => !broken.value)

// ---- 立体视差：角度很小，只做出「有厚度」的感觉，不夸张 ----
const root = ref(null)
const tiltX = ref(0)
const tiltY = ref(0)
let frame = 0

const motionOff = () =>
  typeof window !== 'undefined' &&
  typeof window.matchMedia === 'function' &&
  window.matchMedia('(prefers-reduced-motion: reduce)').matches

function onPointerMove(event) {
  if (!showImage.value || motionOff() || !root.value) return
  const rect = root.value.getBoundingClientRect()
  if (!rect.width || !rect.height) return
  const dx = (event.clientX - rect.left) / rect.width - 0.5
  const dy = (event.clientY - rect.top) / rect.height - 0.5
  // 指针离开舞台一定范围就回正，别一直歪着
  if (Math.abs(dx) > 1.1 || Math.abs(dy) > 1.1) {
    resetTilt()
    return
  }
  if (frame) cancelAnimationFrame(frame)
  frame = requestAnimationFrame(() => {
    tiltY.value = Math.max(-1, Math.min(1, dx)) * 9
    tiltX.value = Math.max(-1, Math.min(1, dy)) * -6
  })
}

function resetTilt() {
  if (frame) cancelAnimationFrame(frame)
  frame = 0
  tiltX.value = 0
  tiltY.value = 0
}

// 舞台父级是 pointer-events: none 的纯视觉层，所以监听窗口而不是自身节点
onMounted(() => window.addEventListener('pointermove', onPointerMove, { passive: true }))
onBeforeUnmount(() => {
  window.removeEventListener('pointermove', onPointerMove)
  resetTilt()
})

const stageStyle = computed(() => ({
  transform: `perspective(900px) rotateX(${tiltX.value.toFixed(2)}deg) rotateY(${tiltY.value.toFixed(2)}deg)`
}))
</script>

<template>
  <div
    ref="root"
    class="dh-figure"
    :class="[`is-${status}`, { 'is-image': showImage, 'is-speaking': speaking }]"
    :style="size > 0 ? { width: size + 'px', height: size + 'px' } : {}"
  >
    <div class="dh-figure-stage" :style="showImage ? stageStyle : null">
      <LuxoAvatar
        class="dh-figure-svg"
        :expression="expression"
        :status="status"
        :speaking="speaking"
        :label="label"
        :aria-hidden="showImage"
      />
      <img
        v-if="showImage"
        class="dh-figure-img"
        :src="imageSrc"
        :srcset="imageSrcSet"
        sizes="(max-width: 900px) 90vw, 560px"
        width="1024"
        height="1024"
        :alt="label"
        :data-master="masterSrc"
        decoding="async"
        draggable="false"
        @error="broken = true"
      />
    </div>
    <!-- 接触投影：脚底与舞台之间的一层软影，人物不会「飘」 -->
    <span v-if="showImage" class="dh-figure-contact"></span>
  </div>
</template>

<style scoped>
/* 舞台给的是 1:1 的容器，4K 成品也是 1:1 且人物居中，直接铺满即可 */
.dh-figure {
  position: relative;
  display: block;
  width: 100%;
  height: 100%;
}

.dh-figure-stage {
  position: absolute;
  inset: 0;
  transform-style: preserve-3d;
  transition: transform 0.42s cubic-bezier(0.22, 0.61, 0.36, 1);
  will-change: transform;
}

.dh-figure-svg,
.dh-figure-img {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.dh-figure-img {
  user-select: none;
  -webkit-user-drag: none;
  /* 冷色轮廓光，让平面图在暗舞台上也有立体边缘 */
  filter: drop-shadow(0 10px 24px rgba(2, 20, 18, 0.55));
}

/* 图片生效时把 SVG 隐藏（仍留在树上做兜底与表情联动） */
.is-image .dh-figure-svg {
  visibility: hidden;
}

.dh-figure-contact {
  position: absolute;
  left: 50%;
  bottom: 3.2%;
  width: 42%;
  height: 5%;
  transform: translateX(-50%);
  border-radius: 50%;
  background: radial-gradient(ellipse at 50% 50%, rgba(2, 24, 20, 0.62), transparent 72%);
  filter: blur(2px);
  pointer-events: none;
}

/* 状态光效：与 SVG 形象保持同一套观感 */
.is-alert .dh-figure-img {
  filter: drop-shadow(0 0 22px rgba(239, 108, 126, 0.85));
}

.is-listening .dh-figure-img {
  filter: drop-shadow(0 0 18px rgba(45, 212, 191, 0.55));
}

@media (prefers-reduced-motion: reduce) {
  .dh-figure-stage {
    transition: none;
  }
}
</style>