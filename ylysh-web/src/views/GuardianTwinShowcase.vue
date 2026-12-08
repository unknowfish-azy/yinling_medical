<script setup>
/**
 * 数字伙伴独立展示页（阶段二）。
 *
 * 用途：验收 3D 场景的旋转/缩放、动作切换、表情、双环境与降级，
 * 通过后再进入老人端接入（阶段三）。
 */
import { ref } from 'vue'
import GuardianTwinScene from '../components/GuardianTwinScene.vue'
import TwinControls from '../components/guardian-twin/TwinControls.vue'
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

function onReady() {
  ready.value = true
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
</script>

<template>
  <main class="page">
    <header class="top">
      <div>
        <h1>数字伙伴展示</h1>
        <p class="sub">《数字人设计与实施 V1.0》阶段二：3D 场景与动作验收</p>
      </div>
      <TwinStatusBadge :online="ready && !unsupported && !loading" :scene="env" />
    </header>

    <p v-if="loading" class="loading">
      正在加载 3D 模型… {{ progress }}%<template v-if="attempt > 1">（第 {{ attempt }} 次重试）</template>
    </p>
    <p v-else-if="unsupported" class="warn">3D 场景不可用：{{ unsupported }}（已降级为 2D 形象）</p>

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
    </div>
  </main>
</template>

<style scoped>
.page {
  max-width: 1200px;
  margin: 0 auto;
  padding: 20px 18px 40px;
}

.top {
  display: flex;
  align-items: flex-start;

  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.top h1 {
  margin: 0;
  font-size: 26px;
}

.sub {
  margin: 6px 0 0;
  color: #5b6b66;
}

.warn {
  margin: 14px 0 0;
  padding: 10px 14px;
  color: #8a3b12;
  background: #fdf1e7;
  border-radius: 12px;
}

.loading {
  margin: 14px 0 0;
  padding: 10px 14px;
  color: #0f5c55;
  background: #e8f4f1;
  border-radius: 12px;
  font-variant-numeric: tabular-nums;
}

.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 16px;
  margin-top: 16px;
  align-items: start;
}

.stage {
  min-height: 560px;
}

@media (max-width: 900px) {
  .layout {
    grid-template-columns: 1fr;
  }

  .stage {
    min-height: 420px;
  }
}
</style>
