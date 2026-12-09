<script setup>
/**
 * GLB 数字人（实验档，先给独立预览页验收，未接入老人端）。
 *
 * 与 Avatar3D 的关系：这个是「外部模型优先」，Avatar3D 是程序化兜底。
 * GLB 加载失败 → emit `unsupported`，父级可以退回 Avatar3D，不能留白板。
 *
 * 动画来源是模型自带的 9 个 clip（Idle_Breathing/Blink/Listen/Think/Speak/
 * Greet/Gentle_Smile/Concerned/Nod），这里只把外部语义状态映射过去；
 * 口型不靠 clip，靠 `useLipSync` 的张嘴量直接驱动 Mouth_Open 形态键——
 * 和 2D 形象读同一份音量，避免「两套嘴」。
 *
 * 硬约束：
 * 1. 拿不到 WebGL / 模型加载失败立刻 emit `unsupported`；
 * 2. `prefers-reduced-motion` 下不播 clip，只保留口型（A-11）；
 * 3. 滚出视口停 rAF，卸载时 forceContextLoss，避免上下文耗尽。
 */
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  ACESFilmicToneMapping,
  AmbientLight,
  AnimationMixer,
  Box3,
  DirectionalLight,
  HemisphereLight,
  LoopRepeat,
  PerspectiveCamera,
  Scene,
  Vector3,
  WebGLRenderer
} from 'three'
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js'
import { lipLevel } from '../composables/useLipSync'
import { MorphController } from '../three/guardianTwin/morphController.js'

const props = defineProps({
  /** GLB 地址（本地 public 下的模型，不引外部模型服务） */
  src: { type: String, required: true },
  /** idle | listening | speaking | thinking | alert */
  state: { type: String, default: 'idle' }
})

const emit = defineEmits(['unsupported', 'ready', 'clip'])

/** 语义状态 → 模型 clip 名（与 animationController.STATE_CLIP 保持一致） */
const STATE_CLIP = {
  idle: 'Idle_Breathing',
  listening: 'Listen',
  speaking: 'Speak',
  thinking: 'Think',
  alert: 'Concerned'
}

const host = ref(null)
const failed = ref(false)

const MORPH = {
  mouthOpen: 'Mouth_Open',
  mouthSmile: 'Smile',
  blink: 'Blink_Both'
}

let renderer = null
let scene = null
let camera = null
let mixer = null
let model = null
let clips = {}
let current = null
let raf = 0
let observer = null
let resizeObserver = null
let lastTs = 0
let pending = null
let reduced = false
/** 关节 / 手指形态键控制器（无骨架方案） */
let morphCtl = null
/** 上一帧实际写入的张嘴量，避免无变化时重复写权重 */
let mouthApplied = -1

try {
  const mq = window.matchMedia?.('(prefers-reduced-motion: reduce)')
  reduced = Boolean(mq?.matches)
  mq?.addEventListener?.('change', (e) => {
    reduced = e.matches
    applyState(props.state)
  })
} catch {
  reduced = false
}

function resize() {
  if (!renderer || !camera || !host.value) return
  const w = host.value.clientWidth || 1
  const h = host.value.clientHeight || 1
  renderer.setSize(w, h, false)
  camera.aspect = w / h
  camera.updateProjectionMatrix()
}

/**
 * 形态键写入：字典只构建一次，避免每帧遍历场景。
 * 兼容多 primitive（同一形态键会写到每条网格）。
 */
let morphDict = []
function buildMorphDict() {
  morphDict = []
  if (!model) return
  model.traverse((item) => {
    if (item.morphTargetDictionary && item.morphTargetInfluences) {
      morphDict.push({ influences: item.morphTargetInfluences, dict: item.morphTargetDictionary })
    }
  })
}

function setMorph(name, value) {
  for (const slot of morphDict) {
    const index = slot.dict[name]
    if (index !== undefined) slot.influences[index] = value
  }
}

function clearMorphs() {
  Object.values(MORPH).forEach((name) => setMorph(name, 0))
}

function play(name) {
  const next = clips[name]
  if (!mixer || !next) return
  if (current === next) return
  if (current) current.fadeOut(0.25).stop()
  next.reset().fadeIn(0.25).play()
  next.setLoop(LoopRepeat, Infinity)
  current = next
  emit('clip', name)
}

/** reduced-motion 下不播 clip，只保留口型；其余状态交给模型自带 clip */
function applyState(state) {
  if (!mixer) {
    pending = state
    return
  }
  if (reduced) {
    if (current) current.stop()
    current = null
    clearMorphs()
    morphCtl?.reset()
    return
  }
  play(STATE_CLIP[state] || STATE_CLIP.idle)
}

function tick(ts) {
  raf = requestAnimationFrame(tick)
  const dt = lastTs ? Math.min(0.05, (ts - lastTs) / 1000) : 0
  lastTs = ts

  if (mixer) mixer.update(dt)

  // 口型只由 lip sync 驱动：无变化时不重复写权重，避免覆盖模型自带 clip 的嘴部动画
  const mouthTarget = props.state === 'speaking' ? lipLevel.value : 0
  if (Math.abs(mouthTarget - mouthApplied) > 1e-3) {
    setMorph(MORPH.mouthOpen, mouthTarget)
    mouthApplied = mouthTarget
  }

  // 关节 / 手指形态键平滑逼近目标值
  morphCtl?.update(dt)

  renderer?.render(scene, camera)
}

function start() {
  if (raf) return
  lastTs = 0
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
    camera = new PerspectiveCamera(32, 1, 0.1, 100)

    // 与 Avatar3D 同一套光：环境光压低，白皮肤才不会过曝糊掉五官
    scene.add(new HemisphereLight(0xf2fbff, 0xbfcbd3, 0.6))
    scene.add(new AmbientLight(0xffffff, 0.15))
    const key = new DirectionalLight(0xfff2e6, 2.0)
    key.position.set(2.4, 3.0, 4.2)
    scene.add(key)
    const fill = new DirectionalLight(0xdcebf8, 0.4)
    fill.position.set(-3.2, 0.2, 1.6)
    scene.add(fill)

    new GLTFLoader().load(
      props.src,
      (gltf) => {
        model = gltf.scene
        scene.add(model)

        // 模型原点在脚底（建模时把原点设到世界原点），按包围盒自动取景
        model.updateMatrixWorld(true)
        const box = new Box3().setFromObject(model)
        const center = box.getCenter(new Vector3())
        const height = box.getSize(new Vector3()).y || 1.7
        camera.position.set(center.x, center.y + height * 0.05, height * 1.9)
        camera.lookAt(center.x, center.y, center.z)

        mixer = new AnimationMixer(model)
        clips = {}
        gltf.animations.forEach((clip) => {
          clips[clip.name] = mixer.clipAction(clip)
        })
        buildMorphDict()
        morphCtl = new MorphController(model)

        resize()
        emit('ready', { clips: Object.keys(clips), morphs: morphCtl.available })
        applyState(props.state)
        start()
      },
      undefined,
      (error) => {
        failed.value = true
        emit('unsupported', error?.message || '模型加载失败')
      }
    )

    resizeObserver = typeof ResizeObserver === 'function' ? new ResizeObserver(() => resize()) : null
    if (resizeObserver && host.value) resizeObserver.observe(host.value)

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
  () => props.state,
  (state) => applyState(state)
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
  mixer?.stopAllAction()
  renderer?.forceContextLoss?.()
  renderer?.dispose?.()
  renderer?.domElement?.remove?.()
  renderer = null
  scene = null
  camera = null
  mixer = null
  model = null
  clips = {}
  current = null
  pending = null
  morphCtl?.snapToZero()
  morphCtl = null
  morphDict = []
  mouthApplied = -1
})

/**
 * 对外暴露关节 / 手指形态键控制（无骨架方案）：
 * 父组件可通过 ref 调用，参数与 AnimationController 保持一致。
 */
defineExpose({
  setFinger: (side, finger, curl = 0, extend = 0) => morphCtl?.setFinger(side, finger, curl, extend),
  setJoint: (side, joint, value) => morphCtl?.setJoint(side, joint, value),
  setHandPose: (pose) => morphCtl?.setPose(pose),
  resetJoints: () => morphCtl?.reset(),
  morphNames: () => morphCtl?.available || []
})
</script>

<template>
  <span class="dh-glb" :class="{ 'is-failed': failed }">
    <span ref="host" class="dh-glb-stage" />
  </span>
</template>

<style scoped>
.dh-glb {
  position: relative;
  display: block;
  width: 100%;
  /* 填满父容器（预览页舞台固定高度），避免画布只占一块、下方留白 */
  height: 100%;
  line-height: 0;
}

.dh-glb-stage {
  display: block;
  width: 100%;
  height: 100%;
  min-height: 320px;
  border-radius: 20px;
  background: radial-gradient(circle at 50% 28%, #f4faf8 0%, #dceeeb 100%);
  overflow: hidden;
}

.dh-glb.is-failed .dh-glb-stage {
  background: none;
}
</style>
