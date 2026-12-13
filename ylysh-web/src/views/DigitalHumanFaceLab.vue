<script setup>
/**
 * Face Lab：面部动画专项调试页（/digital-human/face-lab）。
 *
 * 只在测试页使用，不接入老人端业务流程；所有操作都作用于本页独立的 3D 实例，
 * 不会污染 /guardian 的生产状态。
 *
 * 提供四块能力：
 * 1. 模型检查：形态键数量 / 名称 / 实时权重 / 缺失能力；
 * 2. 表情测试：Neutral、Smile、Listening、Thinking、Speaking、Reassure、Concerned、Blink；
 * 3. 口型测试：四个嘴部通道手动推子 + 音频文件播放 + TTS 实时测试；
 * 4. 可视化：RMS、静音门限、当前 Viseme、最终 Morph 权重、表情与 TTS 会话状态。
 */
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import GuardianTwinScene from '../components/GuardianTwinScene.vue'
import {
  lipActive,
  lipFloor,
  lipLevel,
  lipRms,
  lipSession,
  lipSilent,
  lipState,
  lipViseme,
  realignLipSync,
  simulateLipSync,
  startLipSync,
  stopLipSync
} from '../composables/useLipSync'

const twinRef = ref(null)
const ready = ref(false)
const errorText = ref('')
const modelUrl = ref('/digital-human/guardian-b/guardian-b.min.glb')

/** 面部快照（10Hz 轮询，避免每帧触发 Vue 更新） */
const face = reactive({
  frames: 0,
  slots: 0,
  available: [],
  missing: [],
  weights: {},
  expression: 'neutral',
  viseme: 'REST',
  visemeWeight: 0,
  speaking: false,
  blink: 0,
  autoBlink: true
})

/** 手动嘴部通道（Face Lab 覆盖模式） */
const manual = reactive({ Jaw_Open: 0, Mouth_O: 0, Mouth_Wide: 0, Mouth_Close: 0 })
const manualOn = ref(false)

/** 表情测试项：state 与 expression 二选一 */
const EXPRESSION_TESTS = [
  { key: 'neutral', label: 'Neutral', expression: 'neutral', state: 'idle' },
  { key: 'smile', label: 'Smile', expression: 'smile', state: 'idle' },
  { key: 'listening', label: 'Listening', expression: 'neutral', state: 'listening' },
  { key: 'thinking', label: 'Thinking', expression: 'concerned', state: 'thinking' },
  { key: 'speaking', label: 'Speaking', expression: 'neutral', state: 'speaking' },
  { key: 'reassure', label: 'Reassure', expression: 'smile', state: 'listening' },
  { key: 'concerned', label: 'Concerned', expression: 'concerned', state: 'idle' },
  { key: 'blink', label: 'Blink', expression: 'blink', state: 'idle', hold: 600 }
]

const activeTest = ref('neutral')
const ttsText = ref('您好，我是灵犀守护的数字伙伴，现在为您播报今天的用药提醒。')
const audio = ref(null)
const audioName = ref('')
let audioEl = null
let objectUrl = ''
let pollTimer = 0
let blinkTimer = 0

const visemes = computed(() => face.viseme)

function controller() {
  return twinRef.value?.getFaceController?.() || null
}

function onReady(payload) {
  ready.value = true
  errorText.value = ''
  // 首帧对齐一次形态键清单
  const ctl = controller()
  if (ctl) {
    face.available = [...ctl.available]
    face.missing = [...ctl.missing]
  }
  poll()
}

function onUnsupported(message) {
  ready.value = false
  errorText.value = String(message || '3D 模型加载失败')
}

function poll() {
  const state = twinRef.value?.getFaceState?.()
  if (state) {
    face.frames = state.frames
    face.slots = state.slots
    face.available = state.available
    face.missing = state.missing
    face.weights = state.weights
    face.expression = state.expression
    face.viseme = state.viseme
    face.visemeWeight = state.visemeWeight
    face.speaking = state.speaking
    face.blink = state.blink
    face.autoBlink = state.autoBlink
  }
}

/** 表情测试：先交还口型控制权，再切表情与状态 */
function applyTest(item) {
  activeTest.value = item.key
  manualOn.value = false
  controller()?.setManualWeights(null)
  stopLipSync()
  twinRef.value?.clearLipSync?.()
  twinRef.value?.setState?.({ character: { state: item.state || 'idle' } })
  twinRef.value?.setExpression?.(item.expression || 'neutral')
  if (item.hold) {
    clearTimeout(blinkTimer)
    blinkTimer = setTimeout(() => {
      twinRef.value?.setExpression?.('neutral')
      activeTest.value = 'neutral'
    }, item.hold)
  }
}

/** 手动通道：开启覆盖并写入当前推子值 */
function applyManual() {
  manualOn.value = true
  stopLipSync()
  twinRef.value?.clearLipSync?.()
  twinRef.value?.setState?.({ character: { state: 'idle' } })
  const ctl = controller()
  if (!ctl) return
  ctl.setAutoBlink(false)
  ctl.setManualWeights({ ...manual })
}

function clearManual() {
  manualOn.value = false
  controller()?.setManualWeights(null)
  controller()?.setAutoBlink(true)
}

function onFile(event) {
  const file = event.target.files?.[0]
  if (!file) return
  if (objectUrl) URL.revokeObjectURL(objectUrl)
  objectUrl = URL.createObjectURL(file)
  audioName.value = file.name
  if (audioEl) {
    audioEl.pause()
    audioEl.src = objectUrl
    audio.value = audioEl
  }
}

/** 播放音频并驱动口型：与生产一致，state 置 speaking 后由 tick 接管 */
async function playAudio() {
  if (!audioEl || !audioName.value) return
  clearManual()
  twinRef.value?.setState?.({ character: { state: 'speaking' } })
  try {
    await audioEl.play()
    startLipSync(audioEl, audioName.value)
  } catch (error) {
    errorText.value = `音频播放失败：${error?.message || error}`
  }
}

function stopAudio() {
  if (audioEl) {
    audioEl.pause()
    audioEl.currentTime = 0
  }
  stopLipSync()
  twinRef.value?.clearLipSync?.()
  twinRef.value?.setState?.({ character: { state: 'idle' } })
}

/** TTS 实时测试：浏览器 speechSynthesis 拿不到音频流，走音节包络兜底 */
function speakTTS() {
  if (typeof window === 'undefined' || !window.speechSynthesis) {
    errorText.value = '当前浏览器不支持 speechSynthesis'
    return
  }
  clearManual()
  window.speechSynthesis.cancel()
  twinRef.value?.setState?.({ character: { state: 'speaking' } })
  const utterance = new SpeechSynthesisUtterance(ttsText.value)
  utterance.lang = 'zh-CN'
  utterance.rate = 1
  utterance.onstart = () => simulateLipSync(ttsText.value, { rate: utterance.rate })
  // 调试页同样接字符级对时，便于直接观察漂移是否被拉回
  utterance.onboundary = (event) => {
    const index = Number(event?.charIndex)
    if (Number.isFinite(index)) realignLipSync(ttsText.value, index)
  }
  utterance.onend = () => {
    stopLipSync()
    twinRef.value?.clearLipSync?.()
    twinRef.value?.setState?.({ character: { state: 'idle' } })
  }
  utterance.onerror = () => {
    stopLipSync()
    twinRef.value?.clearLipSync?.()
  }
  window.speechSynthesis.speak(utterance)
}

function stopTTS() {
  window.speechSynthesis?.cancel()
  stopLipSync()
  twinRef.value?.clearLipSync?.()
}

function resetAll() {
  stopAudio()
  stopTTS()
  clearManual()
  controller()?.resetFace(false)
  twinRef.value?.setExpression?.('neutral')
  activeTest.value = 'neutral'
}

onMounted(() => {
  audioEl = new Audio()
  audioEl.preload = 'auto'
  pollTimer = setInterval(poll, 100)
})

onBeforeUnmount(() => {
  clearInterval(pollTimer)
  clearTimeout(blinkTimer)
  stopAudio()
  stopTTS()
  if (objectUrl) URL.revokeObjectURL(objectUrl)
})
</script>

<template>
  <div class="face-lab">
    <header class="lab-head">
      <div>
        <h1>Face Lab · 面部动画调试</h1>
        <p class="lab-sub">仅用于面部专项验收，不接入业务流程</p>
      </div>
      <div class="lab-actions">
        <button class="btn" @click="resetAll">全部复位</button>
        <router-link class="btn btn-ghost" to="/guardian-twin-showcase">返回展示页</router-link>
      </div>
    </header>

    <p v-if="errorText" class="lab-error">{{ errorText }}</p>

    <div class="lab-grid">
      <section class="lab-stage">
        <GuardianTwinScene
          ref="twinRef"
          :model-url="modelUrl"
          scene="home"
          @ready="onReady"
          @unsupported="onUnsupported"
        />
      </section>

      <section class="lab-panel">
        <h2>模型检查</h2>
        <dl class="kv">
          <dt>模型</dt>
          <dd>{{ modelUrl }}</dd>
          <dt>加载状态</dt>
          <dd>{{ ready ? '已就绪' : '加载中 / 失败' }}</dd>
          <dt>Morph Target 数量</dt>
          <dd>{{ face.available.length }}</dd>
          <dt>合成帧数 / 网格槽位</dt>
          <dd>{{ face.frames }} / {{ face.slots }}</dd>
          <dt>缺失能力</dt>
          <dd>{{ face.missing.join('、') || '无' }}</dd>
        </dl>
        <ul class="weights">
          <li v-for="name in face.available" :key="name">
            <span class="w-name">{{ name }}</span>
            <span class="w-bar"><i :style="{ width: (face.weights[name] || 0) * 100 + '%' }" /></span>
            <span class="w-val">{{ (face.weights[name] || 0).toFixed(2) }}</span>
          </li>
        </ul>
      </section>
    </div>

    <div class="lab-grid">
      <section class="lab-panel">
        <h2>表情测试</h2>
        <div class="chips">
          <button
            v-for="item in EXPRESSION_TESTS"
            :key="item.key"
            class="chip"
            :class="{ on: activeTest === item.key }"
            @click="applyTest(item)"
          >
            {{ item.label }}
          </button>
        </div>
        <p class="hint">当前表情：<b>{{ face.expression }}</b> ｜ 3D 状态：{{ face.speaking ? 'speaking' : 'idle' }}</p>
      </section>

      <section class="lab-panel">
        <h2>口型通道（手动）</h2>
        <div v-for="name in ['Jaw_Open', 'Mouth_O', 'Mouth_Wide', 'Mouth_Close']" :key="name" class="slider">
          <label>{{ name }}</label>
          <input
            v-model.number="manual[name]"
            type="range"
            min="0"
            max="0.35"
            step="0.01"
            @input="applyManual"
          />
          <span>{{ Number(manual[name]).toFixed(2) }}</span>
        </div>
        <div class="row">
          <button class="btn" @click="applyManual">应用</button>
          <button class="btn btn-ghost" :disabled="!manualOn" @click="clearManual">取消覆盖</button>
        </div>
      </section>
    </div>

    <div class="lab-grid">
      <section class="lab-panel">
        <h2>音频 / TTS 测试</h2>
        <div class="row">
          <input type="file" accept="audio/*" @change="onFile" />
          <span class="file-name">{{ audioName || '未选择音频' }}</span>
        </div>
        <div class="row">
          <button class="btn" :disabled="!audioName" @click="playAudio">播放并驱动口型</button>
          <button class="btn btn-ghost" @click="stopAudio">停止</button>
        </div>
        <label class="field">
          <span>TTS 文本</span>
          <textarea v-model="ttsText" rows="2" />
        </label>
        <div class="row">
          <button class="btn" @click="speakTTS">TTS 实时测试</button>
          <button class="btn btn-ghost" @click="stopTTS">停止</button>
        </div>
      </section>

      <section class="lab-panel">
        <h2>可视化</h2>
        <dl class="kv">
          <dt>音频 RMS</dt>
          <dd>{{ Number(lipRms).toFixed(3) }}</dd>
          <dt>静音门限</dt>
          <dd>{{ Number(lipFloor).toFixed(3) }}</dd>
          <dt>静音判定</dt>
          <dd>{{ lipSilent ? '静音' : '有声' }}</dd>
          <dt>当前 Viseme</dt>
          <dd>{{ lipViseme }}（强度 {{ Number(lipLevel).toFixed(2) }}）</dd>
          <dt>TTS 状态</dt>
          <dd>{{ lipState }} ｜ 会话 #{{ lipSession }}</dd>
          <dt>口型接管</dt>
          <dd>{{ lipActive ? '是' : '否' }}</dd>
          <dt>表情</dt>
          <dd>{{ face.expression }}</dd>
          <dt>眨眼</dt>
          <dd>{{ face.blink.toFixed(2) }}（{{ face.autoBlink ? '自动' : '手动' }}）</dd>
        </dl>
        <p class="hint">最终 Morph 权重见「模型检查」列表，数值为 FaceController 合成后实际写回值。</p>
      </section>
    </div>
  </div>
</template>

<style scoped>
.face-lab {
  min-height: 100vh;
  padding: 20px clamp(12px, 3vw, 36px) 48px;
  background: #0d1b2a;
  color: #e9f1f7;
}

.lab-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}

.lab-head h1 {
  margin: 0;
  font-size: 22px;
}

.lab-sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: #8ea9bd;
}

.lab-actions,
.row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.lab-error {
  margin: 0 0 12px;
  padding: 8px 12px;
  border-radius: 8px;
  background: rgba(214, 78, 74, 0.18);
  color: #ffb4ae;
  font-size: 13px;
}

.lab-grid {
  display: grid;
  grid-template-columns: minmax(280px, 1fr) minmax(320px, 1fr);
  gap: 16px;
  margin-bottom: 16px;
}

@media (max-width: 900px) {
  .lab-grid {
    grid-template-columns: 1fr;
  }
}

.lab-stage {
  position: relative;
  min-height: 420px;
  border-radius: 14px;
  overflow: hidden;
  background: radial-gradient(circle at 50% 30%, #17324a, #0a1622 70%);
}

.lab-panel {
  padding: 14px 16px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.04);
  border: 1px solid rgba(255, 255, 255, 0.08);
}

.lab-panel h2 {
  margin: 0 0 10px;
  font-size: 15px;
  color: #9fd0ee;
}

.kv {
  display: grid;
  grid-template-columns: 120px 1fr;
  gap: 6px 10px;
  margin: 0 0 12px;
  font-size: 13px;
}

.kv dt {
  color: #8ea9bd;
}

.kv dd {
  margin: 0;
  word-break: break-all;
}

.weights {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 4px;
}

.weights li {
  display: grid;
  grid-template-columns: 108px 1fr 40px;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}

.w-bar {
  display: block;
  height: 6px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.12);
  overflow: hidden;
}

.w-bar i {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #4ecdc4, #7bd3ff);
}

.w-val {
  text-align: right;
  font-variant-numeric: tabular-nums;
  color: #9fd0ee;
}

.chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.chip {
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: transparent;
  color: inherit;
  font-size: 13px;
  cursor: pointer;
}

.chip.on {
  background: #2f7fbf;
  border-color: #2f7fbf;
}

.slider {
  display: grid;
  grid-template-columns: 96px 1fr 40px;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
  font-size: 13px;
}

.slider input {
  width: 100%;
}

.field {
  display: grid;
  gap: 4px;
  margin: 10px 0;
  font-size: 13px;
  color: #8ea9bd;
}

.field textarea {
  width: 100%;
  border-radius: 8px;
  border: 1px solid rgba(255, 255, 255, 0.16);
  background: rgba(0, 0, 0, 0.25);
  color: inherit;
  padding: 8px;
  font: inherit;
  resize: vertical;
}

.btn {
  padding: 7px 14px;
  border-radius: 8px;
  border: 1px solid transparent;
  background: #2f7fbf;
  color: #fff;
  font-size: 13px;
  cursor: pointer;
  text-decoration: none;
}

.btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.btn-ghost {
  background: transparent;
  border-color: rgba(255, 255, 255, 0.22);
  color: #d7e7f3;
}

.hint {
  margin: 10px 0 0;
  font-size: 12px;
  color: #8ea9bd;
}

.file-name {
  font-size: 12px;
  color: #8ea9bd;
}
</style>