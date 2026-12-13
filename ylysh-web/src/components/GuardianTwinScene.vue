<script setup>
/**
 * 数字伙伴 3D 场景容器。
 *
 * three 的渲染细节在 useGuardianTwin 里，这里只负责：
 * 1. 把组件挂到页面并暴露动作方法；
 * 2. 渲染期间给出明确进度，加载失败时降级为头像占位，避免白屏；
 * 3. 对外暴露 retry，便于验收时反复触发加载。
 */
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useGuardianTwin } from '../composables/useGuardianTwin'
import TwinFallback from './guardian-twin/TwinFallback.vue'
import GuardianAvatar from './GuardianAvatar.vue'

const props = defineProps({
  subjectId: { type: [String, Number], default: '' },
  scene: { type: String, default: 'home' },
  modelUrl: { type: String, default: '' }
})

const emit = defineEmits(['ready', 'unsupported', 'loading', 'progress', 'attempt'])

const host = ref(null)
const twin = useGuardianTwin()
const state = twin.state

watch(
  () => props.scene,
  (value) => {
    if (value) twin.setScene(value)
  }
)

async function mount() {
  const modelUrl = props.modelUrl || undefined
  // 每次加载都重新走一遍：进度、重试、降级都随之复位
  state.attempt = 0
  const result = await twin.init(host.value, {
    modelUrl,
    maxAttempts: 3,
    subjectId: props.subjectId,
    // 初始场景必须随 init 一起传入，否则相机与道具会先按 home 建好再切换
    scene: props.scene
  })
  if (result) {
    // 场景可能在 boot 前就被改动（如外观模式切换），此时 env 尚未创建会丢失；
    // 加载完成后按当前 prop 再对齐一次，保证主题与页面一致
    twin.setScene(props.scene)
    emit('ready', {
      clips: Object.keys(result.clips),
      morphs: result.morphs,
      manifest: result.manifest,
      meta: result.meta
    })
    emit('loading', false)
  } else {
    emit('unsupported', state.error)
    emit('loading', false)
  }
}

function retry() {
  emit('loading', true)
  return mount()
}

watch(
  () => state.loading,
  (loading) => emit('loading', loading)
)

watch(
  () => state.progress,
  (progress) => emit('progress', progress)
)

watch(
  () => state.attempt,
  (attempt) => emit('attempt', attempt)
)

onMounted(mount)
onBeforeUnmount(() => twin.destroy())

defineExpose({
  state,
  setState: twin.setState,
  setScene: twin.setScene,
  setExpression: twin.setExpression,
  toggleRotate: twin.toggleRotate,
  resetView: twin.resetView,
  // 无骨架形态键的手指 / 关节控制（供展示页与业务侧按需调用）
  setFinger: twin.setFinger,
  setJoint: twin.setJoint,
  setHandPose: twin.setHandPose,
  resetJoints: twin.resetJoints,
  // 面部控制（口型 / 眨眼 / 诊断），供 Face Lab 与业务侧按需调用
  setLipSync: (viseme, level, speaking) => twin.setLipSync?.(viseme, level, speaking),
  clearLipSync: () => twin.clearLipSync?.(),
  setBlink: (value) => twin.setBlink?.(value),
  setAutoBlink: (value) => twin.setAutoBlink?.(value),
  getFaceController: () => twin.getFaceController?.(),
  getFaceState: () => twin.getFaceState?.(),
  // 外观定制（肤色 / 发色 / 服装 / 发型 / 身高体型）与画面截图
  setAppearance: (patch) => twin.setAppearance?.(patch),
  getAppearance: () => twin.getAppearance?.(),
  resetAppearance: () => twin.resetAppearance?.(),
  captureFrame: () => twin.captureFrame?.(),
  // 播放控制：播放 / 暂停 / 进度 / 速度 / 循环模式 / 多动作序列
  playAnimation: (...args) => twin.playAnimation?.(...args),
  pauseAnimation: () => twin.pauseAnimation?.(),
  resumeAnimation: () => twin.resumeAnimation?.(),
  toggleAnimation: () => twin.toggleAnimation?.(),
  seekAnimation: (seconds) => twin.seekAnimation?.(seconds),
  seekAnimationRatio: (ratio) => twin.seekAnimationRatio?.(ratio),
  setAnimationSpeed: (speed) => twin.setAnimationSpeed?.(speed),
  setAnimationLoopMode: (mode) => twin.setAnimationLoopMode?.(mode),
  playAnimationSequence: (list, options) => twin.playAnimationSequence?.(list, options),
  getPlaybackState: () => twin.getPlaybackState?.(),
  // 骨骼实时驱动（骨架就绪时才生效）
  setRigPose: (pose) => twin.setRigPose?.(pose),
  resetRigPose: () => twin.resetRigPose?.(),
  setJawOpen: (value) => twin.setJawOpen?.(value),
  getRigInfo: () => twin.getRigInfo?.(),
  retry
})
</script>

<template>
  <div ref="host" class="twin-scene">
    <div v-if="state.loading" class="twin-loading" role="status" aria-live="polite">
      <GuardianAvatar class="twin-loading-avatar" />
      <div class="twin-loading-text">
        <strong>正在加载 3D 形象</strong>
        <span>{{ state.progress }}%</span>
        <small v-if="state.attempt > 1">网络较慢，第 {{ state.attempt }} 次重试…</small>
        <small v-else>首次加载需要下载模型，请稍候</small>
      </div>
      <div class="twin-progress" aria-hidden="true">
        <i :style="{ width: state.progress + '%' }" />
      </div>
    </div>

    <TwinFallback
      v-if="state.degraded"
      :message="state.error"
      @retry="retry"
    />
  </div>
</template>

<style scoped>
.twin-scene {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  border-radius: var(--radius-lg, 20px);
}

.twin-loading {
  position: absolute;
  inset: 0;
  z-index: 5;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 14px;
  background: linear-gradient(135deg, rgba(18, 34, 29, 0.94), rgba(31, 52, 46, 0.9));
  color: #f4efe6;
  text-align: center;
  padding: 20px;
}

.twin-loading-avatar {
  width: 92px;
  height: 92px;
}

.twin-loading-text {
  display: flex;
  flex-direction: column;
  gap: 4px;
  align-items: center;
}

.twin-loading-text strong {
  font-size: 16px;
}

.twin-loading-text span {
  font-size: 13px;
  opacity: 0.85;
  font-variant-numeric: tabular-nums;
}

.twin-loading-text small {
  font-size: 12px;
  opacity: 0.7;
}

.twin-progress {
  width: min(240px, 62%);
  height: 4px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.18);
  overflow: hidden;
}

.twin-progress i {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, #e6b873, #d18b5c);
  transition: width 0.2s ease-out;
}
</style>
