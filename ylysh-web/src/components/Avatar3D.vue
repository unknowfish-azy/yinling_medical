<script setup>
/**
 * 3D 立体形象（实验档，只给陪练页用，默认关）。
 *
 * 为什么不是 GMTalker 那套：它的 UE5 客户端要单独下载工程 + 2GB 显存，
 * 而且 CC BY-NC 禁止商用。这里换的是渲染器、不换思路：几何体用 WebGL 画，
 * 口型仍读 useLipSync 的张嘴量——和 2D 形象是同一张嘴。
 *
 * 这个文件只负责「渲染 + 动画」；造型全在 `three/agentAvatar3d.js` 里，
 * 那边能单独截图比对，改脸不要改到这里来。
 *
 * 几条硬约束：
 * 1. 拿不到 WebGL 立刻 emit `unsupported`，父级退回 2D，不能留白板；
 * 2. 光源强度按 three r155+ 的物理单位给，白皮肤过曝会把五官糊掉；
 * 3. `prefers-reduced-motion` 下只保留口型，不晃头不眨眼；
 * 4. 不在视口内就停掉 rAF，别让陪练页一直空转。
 */
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  ACESFilmicToneMapping,
  AmbientLight,
  DirectionalLight,
  HemisphereLight,
  PerspectiveCamera,
  Scene,
  WebGLRenderer
} from 'three'
import { lipLevel, lipWide } from '../composables/useLipSync'
import { buildAvatar, poseAvatar } from '../three/agentAvatar3d'

const props = defineProps({
  /** 画布边长（正方形） */
  size: { type: Number, default: 176 },
  /** idle | thinking | listening | speaking */
  state: { type: String, default: 'idle' },
  /** 与 AgentRole 对齐：只影响衣领、前襟与内搭的点缀色 */
  role: { type: String, default: 'communicate' }
})

const emit = defineEmits(['unsupported'])

const host = ref(null)
const failed = ref(false)

let renderer = null
let scene = null
let camera = null
let model = null
let raf = 0
let observer = null
let resizeObserver = null
let reduced = false
let startTs = 0
let lastTs = 0

try {
  const mq = window.matchMedia?.('(prefers-reduced-motion: reduce)')
  reduced = Boolean(mq?.matches)
  mq?.addEventListener?.('change', (e) => {
    reduced = e.matches
  })
} catch {
  reduced = false
}

function resize() {
  if (!renderer || !camera) return
  renderer.setSize(props.size, props.size, false)
  camera.aspect = 1
  camera.updateProjectionMatrix()
}

/** 眨眼：随机间隔，一次 0.16s（先闭后开）。定频眨眼会读出机器感 */
let nextBlinkAt = 2.2
let blinkStart = -1
function blinkAmount(t) {
  if (blinkStart < 0 && t > nextBlinkAt) blinkStart = t
  if (blinkStart < 0) return 0
  const phase = (t - blinkStart) / 0.16
  if (phase >= 1) {
    blinkStart = -1
    nextBlinkAt = t + 2.8 + Math.random() * 3.4
    return 0
  }
  return phase < 0.5 ? phase * 2 : (1 - phase) * 2
}

function tick(ts) {
  raf = requestAnimationFrame(tick)
  if (!startTs) {
    startTs = ts
    lastTs = ts
  }
  const t = (ts - startTs) / 1000
  const dt = Math.min(0.05, (ts - lastTs) / 1000)
  lastTs = ts

  const speaking = props.state === 'speaking'
  const level = speaking ? lipLevel.value : 0
  const wide = speaking ? lipWide.value : 0

  const blink = reduced ? 0 : blinkAmount(t)

  // 听和想的时候低头一点、抬眉一点；说话时跟着音量轻点头。都在 poseAvatar 里落
  const lean = props.state === 'listening' ? 0.03 : props.state === 'thinking' ? 0.06 : 0
  const browLift = props.state === 'listening' ? 0.014 : props.state === 'thinking' ? 0.026 : 0
  poseAvatar(model, { level, wide, blink, speak: speaking, browLift, lean })

  if (model) {
    if (!reduced) {
      model.group.rotation.y = Math.sin(t * 0.42) * 0.055
      model.group.rotation.z = Math.sin(t * 0.31) * 0.012
      model.group.position.y = Math.sin(t * 0.9) * 0.008
      model.head.rotation.y = Math.sin(t * 0.27) * 0.03
    } else {
      model.group.rotation.set(0, 0, 0)
      model.group.position.y = 0
      model.head.rotation.y = 0
    }
  }

  renderer?.render(scene, camera)
}

function start() {
  if (raf || !renderer) return
  raf = requestAnimationFrame(tick)
}

function stop() {
  cancelAnimationFrame(raf)
  raf = 0
}

onMounted(() => {
  try {
    renderer = new WebGLRenderer({ antialias: true, alpha: true, powerPreference: 'low-power' })
    if (!renderer.getContext()) throw new Error('no webgl context')
    renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2))
    renderer.toneMapping = ACESFilmicToneMapping
    renderer.toneMappingExposure = 1.05
    renderer.domElement.style.display = 'block'
    renderer.domElement.style.width = '100%'
    renderer.domElement.style.height = '100%'
    host.value?.appendChild(renderer.domElement)

    scene = new Scene()
    camera = new PerspectiveCamera(30, 1, 0.1, 100)
    camera.position.set(0, -0.42, 6.2)
    camera.lookAt(0, -0.42, 0)

    // 强度按物理单位给：环境光一大，白大褂和白皮肤一起过曝，五官全糊。
    // 这一版把环境光压到 0.1：发丝、法令纹、颧骨的起伏全靠主光的明暗差，
    // 环境光一高就全被抹平成「塑料人」（对照截图里最明显）
    scene.add(new HemisphereLight(0xf2fbff, 0xbfcbd3, 0.5))
    scene.add(new AmbientLight(0xffffff, 0.1))
    const key = new DirectionalLight(0xfff2e6, 2.2)
    key.position.set(2.4, 3.0, 4.2)
    scene.add(key)
    const fill = new DirectionalLight(0xdcebf8, 0.45)
    fill.position.set(-3.2, 0.2, 1.6)
    scene.add(fill)
    const rim = new DirectionalLight(0xffffff, 1.0)
    rim.position.set(-0.8, 1.6, -4.2)
    scene.add(rim)

    model = buildAvatar(props.role)
    scene.add(model.group)
    resize()

    resizeObserver = typeof ResizeObserver === 'function' ? new ResizeObserver(() => resize()) : null
    if (resizeObserver && host.value) resizeObserver.observe(host.value)

    // 滚出视口就停，陪练页别在后台一直跑 60fps
    observer =
      typeof IntersectionObserver === 'function'
        ? new IntersectionObserver(
            (entries) => {
              const shown = entries.some((entry) => entry.isIntersecting)
              if (shown) start()
              else stop()
            },
            { threshold: 0.01 }
          )
        : null
    if (observer && host.value) observer.observe(host.value)
    else start()
  } catch (error) {
    failed.value = true
    emit('unsupported', error?.message || 'WebGL 不可用')
  }
})

watch(
  () => props.size,
  () => resize()
)

onBeforeUnmount(() => {
  stop()
  observer?.disconnect()
  observer = null
  resizeObserver?.disconnect()
  resizeObserver = null
  scene?.traverse((item) => {
    item.geometry?.dispose?.()
    const material = item.material
    const list = Array.isArray(material) ? material : material ? [material] : []
    list.forEach((m) => {
      m.map?.dispose?.()
      m.dispose?.()
    })
  })
  // 只 dispose 不会释放 WebGL 上下文：反复开关这个实验开关，浏览器会给到上下文上限，
  // 之后连别的 canvas 都建不起来。顺序要先是 forceContextLoss，再 dispose
  renderer?.forceContextLoss?.()
  renderer?.dispose?.()
  renderer?.domElement?.remove?.()
  renderer = null
  scene = null
  camera = null
  model = null
})
</script>

<template>
  <span class="avatar3d" :class="{ 'is-failed': failed }" :style="{ width: `${size}px`, height: `${size}px` }">
    <span ref="host" class="avatar3d-stage" />
  </span>
</template>

<style scoped>
.avatar3d {
  position: relative;
  display: inline-block;
  flex: none;
  line-height: 0;
}

.avatar3d-stage {
  display: block;
  width: 100%;
  height: 100%;
  border-radius: 20px;
  background: radial-gradient(circle at 50% 30%, #f2faf8 0%, #dff0ec 100%);
  overflow: hidden;
}

.avatar3d.is-failed .avatar3d-stage {
  background: none;
}
</style>
