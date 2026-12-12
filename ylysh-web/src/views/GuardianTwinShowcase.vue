<script setup>
/**
 * 数字伙伴独立展示页（阶段二）。
 *
 * 用途：验收 3D 场景的旋转/缩放、动作切换、表情、双环境与降级，
 * 通过后再进入老人端接入（阶段三）。
 */
import { computed, ref } from 'vue'
import GuardianTwinScene from '../components/GuardianTwinScene.vue'
import TwinControls from '../components/guardian-twin/TwinControls.vue'
import TwinPlaybackControls from '../components/guardian-twin/TwinPlaybackControls.vue'
import TwinStatusBadge from '../components/guardian-twin/TwinStatusBadge.vue'

const sceneRef = ref(null)
const unsupported = ref('')
const ready = ref(false)
const autoRotate = ref(false)
const loading = ref(false)
const progress = ref(0)
const attempt = ref(0)

const state = ref('idle')
const expression = ref('neutral')
const env = ref('home')
/** 模型自带的 clip 名列表（播放控制条下拉用） */
const clips = ref([])
/** 播放状态：由场景组件每 120ms 同步，控制条只读 */
const playback = computed(() => sceneRef.value?.state?.playback || {})

function onReady(payload) {
  ready.value = true
  clips.value = payload?.clips || []
}

function onLoading(value) {
  loading.value = value
  if (value) unsupported.value = ''
}

function onProgress(value) {
  progress.value = value
}

function onAttempt(value) {
  attempt.value = value
}

function onUnsupported(message) {
  unsupported.value = message || '3D 场景不可用'
}

function applyState(key) {
  state.value = key
  sceneRef.value?.setState({ character: { state: key } })
}

function applyExpression(key) {
  expression.value = key
  sceneRef.value?.setExpression(key)
}

function setScene(mode) {
  env.value = mode
  sceneRef.value?.setScene(mode)
}

function toggleRotate() {
  sceneRef.value?.toggleRotate()
  autoRotate.value = sceneRef.value?.state.autoRotate ?? !autoRotate.value
}

function resetView() {
  sceneRef.value?.resetView()
}

/* ---------------- 播放控制：只转发意图，状态由场景回传 ---------------- */
function playClip(name) {
  sceneRef.value?.playAnimation(name)
}

function togglePlay() {
  sceneRef.value?.toggleAnimation()
}

function seekClip(ratio) {
  sceneRef.value?.seekAnimationRatio(ratio)
}

function setSpeed(value) {
  sceneRef.value?.setAnimationSpeed(value)
}

function setLoop(mode) {
  sceneRef.value?.setAnimationLoopMode(mode)
}

function playSequence(list) {
  sceneRef.value?.playAnimationSequence(list)
}
</script>

<template>
  <main class="page">
    <header class="top">
      <div class="head-main">
        <p class="eyebrow">3D 数字伙伴 · 阶段二验收</p>
        <h1>数字伙伴展示</h1>
        <p class="sub">《数字人设计与实施 V1.0》阶段二：3D 场景与动作验收</p>
      </div>
      <TwinStatusBadge :online="ready && !unsupported && !loading" :scene="env" />
    </header>

    <p v-if="loading" class="loading" role="status">
      <span class="dot" aria-hidden="true" />
      正在加载 3D 模型… {{ progress }}%<template v-if="attempt > 1">（第 {{ attempt }} 次重试）</template>
    </p>
    <p v-else-if="unsupported" class="warn" role="alert">
      <span class="dot" aria-hidden="true" />
      3D 场景不可用：{{ unsupported }}（已降级为 2D 形象）
    </p>

    <div class="layout">
      <GuardianTwinScene
        ref="sceneRef"
        class="stage"
        :scene="env"
        @ready="onReady"
        @unsupported="onUnsupported"
        @loading="onLoading"
        @progress="onProgress"
        @attempt="onAttempt"
      />
      <div class="side">
        <TwinControls
          :state="state"
          :expression="expression"
          :scene="env"
          :auto-rotate="autoRotate"
          :disabled="loading || !!unsupported"
          @state="applyState"
          @expression="applyExpression"
          @scene="setScene"
          @toggle-rotate="toggleRotate"
          @reset-view="resetView"
        />
        <TwinPlaybackControls
          :playback="playback"
          :clips="clips"
          :disabled="loading || !!unsupported || !ready"
          @play="playClip"
          @toggle="togglePlay"
          @seek="seekClip"
          @speed="setSpeed"
          @loop="setLoop"
          @sequence="playSequence"
        />
      </div>
    </div>
  </main>
</template>

<style scoped>
/* 与全站设计系统统一：暖纸面 + 青绿主色 + 大圆角柔影 */
.page {
  max-width: 1240px;
  margin: 0 auto;
  padding: 24px 26px 44px;
}

.top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding-bottom: 18px;
  border-bottom: 1px solid var(--app-border);
}

.eyebrow {
  margin: 0 0 8px;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.14em;
  color: var(--app-primary);
}

.top h1 {
  margin: 0;
  font-size: clamp(24px, 2.3vw, 30px);
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text);
}

.sub {
  margin: 7px 0 0;
  font-size: 14px;
  line-height: 1.6;
  color: var(--app-text-muted);
}

/* 状态条：左侧一点主色，加载/降级一眼可辨 */
.loading,
.warn {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 16px 0 0;
  padding: 12px 16px;
  font-size: 14px;
  line-height: 1.5;
  border-radius: var(--app-radius-md);
  border: 1px solid transparent;
}

.loading {
  color: var(--app-primary-dark);
  background: var(--app-primary-soft);
  border-color: rgba(15, 118, 110, 0.18);
  font-variant-numeric: tabular-nums;
}

.warn {
  color: #8a4b12;
  background: var(--app-accent-soft);
  border-color: rgba(217, 154, 78, 0.3);
}

.loading .dot,
.warn .dot {
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}

.loading .dot {
  background: var(--app-primary);
  box-shadow: 0 0 0 4px var(--app-primary-soft);
}

.warn .dot {
  background: var(--app-accent);
  box-shadow: 0 0 0 4px rgba(217, 154, 78, 0.18);
}

.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 18px;
  margin-top: 18px;
  align-items: start;
}

/* 右侧控制栏：动作面板 + 播放控制面板纵向排列 */
.side {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

/* 3D 舞台作为一张浮在纸面上的卡片，与右侧控制卡组对齐 */
.stage {
  min-height: 560px;
  overflow: hidden;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-md);
}

@media (max-width: 900px) {
  .page {
    padding: 20px 16px 36px;
  }

  .layout {
    grid-template-columns: 1fr;
  }

  .stage {
    min-height: 420px;
  }
}
</style>
