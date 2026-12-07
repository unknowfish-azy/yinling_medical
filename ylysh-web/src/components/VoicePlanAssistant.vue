<script setup>
/**
 * 「新增用药计划」弹窗里的语音数字人。
 *
 * 交互链路：点一次「开始语音」（浏览器要求用户手势才能开麦）→ 常驻监听 →
 * 喊「小犀」唤醒（同音写法也会认）→ 说「帮我添加阿司匹林，早上八点，一次一片」→
 * 自动解析并回填表单（不自动提交，用户核对后自己点「提交」）。
 *
 * 识别器静默一段时间会自己结束，这里在 onend 里自动重启，保证随时能喊醒。
 */
import { computed, onBeforeUnmount, ref } from 'vue'
import AgentAvatar from './AgentAvatar.vue'
import { speak, speaking as voiceSpeaking } from '../composables/useSpeech'
import { extractAfterWake, WAKE_WORDS } from '../utils/wakeWord'
import { describeDraft, parseVoicePlan } from '../utils/voicePlan'

const props = defineProps({
  /** 老人列表，用来识别「给王秀兰添加」里的姓名 */
  elders: { type: Array, default: () => [] }
})
const emit = defineEmits(['apply'])

const RecognitionCtor = typeof window === 'undefined'
  ? null
  : window.SpeechRecognition || window.webkitSpeechRecognition
const supported = Boolean(RecognitionCtor)

const active = ref(false)
const awake = ref(false)
const subtitle = ref('')
const errorHint = ref('')
const lastDraft = ref(null)
const hint = ref('点「开始语音」，喊“小犀”，再说“帮我添加阿司匹林，早上八点，一次一片”')

const avatarState = computed(() => {
  if (voiceSpeaking.value) return 'speaking'
  if (active.value && awake.value) return 'listening'
  return 'idle'
})

const statusText = computed(() => {
  if (!supported) return '浏览器不支持'
  if (!active.value) return '待开启'
  return awake.value ? '已唤醒 · 正在听' : '监听中 · 喊“小犀”唤醒'
})

const chips = computed(() => {
  const draft = lastDraft.value
  if (!draft) return []
  const list = []
  if (draft.elderName) list.push({ label: '老人', value: draft.elderName })
  if (draft.medicineName) list.push({ label: '药品', value: draft.medicineName })
  if (draft.dosage) list.push({ label: '剂量', value: draft.dosage })
  if (draft.mealRelation) list.push({ label: '用法', value: draft.mealRelation })
  if (draft.times && draft.times.length > 1) {
    list.push({
      label: '频次',
      value: `每天 ${draft.times.length} 次（${draft.times.map((time) => time.slice(0, 5)).join('、')}）`
    })
  } else if (draft.remindTime) {
    list.push({ label: '时间', value: draft.remindTime.slice(0, 5) })
  }
  if (draft.courseDays) list.push({ label: '疗程', value: `${draft.courseDays} 天` })
  if (draft.stockQuantity != null) list.push({ label: '库存', value: String(draft.stockQuantity) })
  if (draft.unitsPerDose != null) list.push({ label: '每次', value: String(draft.unitsPerDose) })
  return list
})

let recognition = null
let generation = 0
let restartTimer = null
let paused = false

function clearRestart() {
  if (restartTimer) {
    clearTimeout(restartTimer)
    restartTimer = null
  }
}

/** 新建一个识别实例；旧实例通过 generation 作废，避免重启时两个实例抢麦克风 */
function openRecognition() {
  if (!active.value) return
  clearRestart()
  const myGen = ++generation
  const rec = new RecognitionCtor()
  recognition = rec
  rec.lang = 'zh-CN'
  rec.continuous = true
  rec.interimResults = true
  rec.onresult = (event) => onResult(event)
  rec.onerror = (event) => {
    const error = event?.error || ''
    if (error === 'not-allowed' || error === 'service-not-allowed') {
      active.value = false
      awake.value = false
      errorHint.value = '麦克风权限被拒绝，请在地址栏允许麦克风后重试'
      return
    }
    if (error === 'no-speech' || error === 'aborted') return
    errorHint.value = `语音识别异常：${error || '未知原因'}`
  }
  rec.onend = () => {
    if (!active.value || paused || myGen !== generation) return
    // 静默后浏览器会主动断开，300ms 后重新拉起，保证唤醒词一直有效
    restartTimer = setTimeout(() => {
      restartTimer = null
      if (active.value && myGen === generation) openRecognition()
    }, 300)
  }
  try {
    rec.start()
  } catch {
    active.value = false
    errorHint.value = '麦克风启动失败，请稍后重试'
  }
}

function stopRecognition() {
  clearRestart()
  generation += 1
  if (recognition) {
    recognition.onend = null
    recognition.onresult = null
    recognition.onerror = null
    try {
      recognition.abort()
    } catch {
      // 已经结束的实例 abort 会抛错，忽略即可
    }
    recognition = null
  }
}

function onResult(event) {
  let interim = ''
  let finalText = ''
  for (let index = event.resultIndex; index < event.results.length; index += 1) {
    const result = event.results[index]
    const chunk = result[0]?.transcript || ''
    if (result.isFinal) finalText += chunk
    else interim += chunk
  }
  const preview = `${finalText}${interim}`.trim()
  subtitle.value = preview || subtitle.value
  if (!finalText.trim()) return
  handleSentence(finalText.trim())
}

function handleSentence(sentence) {
  const { hit, rest, wakeOnly } = extractAfterWake(sentence, WAKE_WORDS)
  if (hit && wakeOnly) {
    awake.value = true
    errorHint.value = ''
    hint.value = '我在，请说要添加的药，比如“阿司匹林，早上八点，一次一片”'
    say('我在，请说要添加的药品')
    return
  }
  // 没喊唤醒词前，路过的环境人声一律不处理，避免误填
  if (!awake.value && !hit) return
  const text = hit ? rest : sentence
  if (!text) return
  handleCommand(text)
}

function handleCommand(text) {
  if (/(取消|算了|不用了|停止|退出)/.test(text)) {
    awake.value = false
    hint.value = '已退出语音添加，需要时再喊“小犀”'
    say('好的，已退出语音添加')
    return
  }
  const draft = parseVoicePlan(text, { elders: props.elders })
  lastDraft.value = draft
  if (!draft.fields.length || (!draft.medicineName && (draft.nameCandidates || []).length)) {
    const guess = (draft.nameCandidates || [])[0]
    if (guess) {
      hint.value = `没听清，是不是「${guess}」？可以直接点下面的候选，或再说一次`
      say(`没听清，是不是${guess}，请再说一次`)
    } else {
      hint.value = '这次没听清药名，请再说一次，比如“阿司匹林，早上八点”'
      say('没听清药名，请再说一次')
    }
    return
  }
  emit('apply', draft)
  const summary = describeDraft(draft)
  hint.value = `已为你填好：${summary}。核对无误后点“提交”`
  say(`好的，${summary}，请核对后提交`)
}

/** 点选近音候选：只回填药名，时间和剂量继续用语音补 */
function pickCandidate(name) {
  if (!name) return
  const draft = {
    text: '',
    elderName: '',
    medicineName: name,
    nameCandidates: [],
    dosage: '',
    remindTime: '',
    times: [],
    frequency: null,
    courseDays: null,
    mealRelation: '',
    stockQuantity: null,
    unitsPerDose: null,
    fields: ['药品名称']
  }
  lastDraft.value = draft
  emit('apply', draft)
  hint.value = `已填入「${name}」，请继续补充时间与剂量`
  say(`好的，${name}`)
}

/** 播报期间先收麦，避免把自己的回复当成下一句指令 */
async function say(text) {
  if (!supported || !text) return
  paused = true
  try {
    recognition?.stop()
  } catch {
    // 未启动的实例 stop 可能抛错，忽略
  }
  speak(text)
  await waitSpeakingDone(text.length * 260 + 1200)
  paused = false
  if (active.value) openRecognition()
}

function waitSpeakingDone(timeout) {
  return new Promise((resolve) => {
    const started = Date.now()
    const tick = () => {
      if (!voiceSpeaking.value || Date.now() - started >= timeout) {
        resolve()
        return
      }
      setTimeout(tick, 120)
    }
    tick()
  })
}

/** 告知全局数字人暂停/恢复常驻唤醒，避免两个识别实例抢麦克风 */
function broadcastVoiceBusy(busy) {
  try {
    window.dispatchEvent(new CustomEvent('yinling-voice-busy', { detail: { busy } }))
  } catch {
    // 不支持 CustomEvent 的环境忽略
  }
}

function toggle() {
  if (!supported) {
    errorHint.value = '当前浏览器不支持语音识别，建议使用 Chrome 或 Edge'
    return
  }
  if (active.value) {
    active.value = false
    awake.value = false
    paused = false
    stopRecognition()
    broadcastVoiceBusy(false)
    hint.value = '语音已关闭，点「开始语音」可再次唤醒'
    return
  }
  errorHint.value = ''
  awake.value = false
  subtitle.value = ''
  active.value = true
  broadcastVoiceBusy(true)
  hint.value = '监听中，请先喊“小犀”唤醒我'
  openRecognition()
}

onBeforeUnmount(() => {
  active.value = false
  stopRecognition()
  broadcastVoiceBusy(false)
})
</script>

<template>
  <div class="voice-plan" :class="{ active, awake }">
    <div class="voice-avatar">
      <AgentAvatar role="safety" :state="avatarState" :size="54" />
      <span v-if="active" class="voice-ring" aria-hidden="true"></span>
    </div>

    <div class="voice-copy">
      <div class="voice-head">
        <span class="voice-title">小犀 · 语音添加用药</span>
        <span class="voice-status" :class="{ on: active }">{{ statusText }}</span>
      </div>
      <p class="voice-hint">{{ hint }}</p>
      <p v-if="subtitle" class="voice-subtitle">“{{ subtitle }}”</p>
      <p v-if="errorHint" class="voice-error">{{ errorHint }}</p>
      <div v-if="chips.length" class="voice-chips">
        <span v-for="chip in chips" :key="chip.label" class="voice-chip">
          <em>{{ chip.label }}</em>{{ chip.value }}
        </span>
      </div>
      <div
        v-if="lastDraft && lastDraft.nameCandidates && lastDraft.nameCandidates.length"
        class="voice-candidates"
      >
        <span class="voice-candidates-label">是不是：</span>
        <button
          v-for="name in lastDraft.nameCandidates"
          :key="name"
          type="button"
          class="voice-candidate"
          @click="pickCandidate(name)"
        >{{ name }}</button>
      </div>
    </div>

    <el-button
      class="voice-toggle"
      :type="active ? 'warning' : 'primary'"
      plain
      @click="toggle"
    >
      {{ active ? '停止语音' : '开始语音' }}
    </el-button>
  </div>
</template>

<style scoped>
.voice-plan {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  margin-bottom: 18px;
  padding: 14px 16px;
  border-radius: 16px;
  border: 1px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background:
    radial-gradient(240px 120px at 0% 0%, var(--page-glow-a, rgba(15, 118, 110, 0.13)), transparent 70%),
    var(--app-surface-2, #faf7ef);
  transition: box-shadow 0.24s ease, border-color 0.24s ease;
}

.voice-plan.active {
  border-color: var(--page-accent, #0f766e);
  box-shadow: 0 10px 30px -22px rgba(10, 47, 43, 0.55);
}

.voice-avatar {
  position: relative;
  flex-shrink: 0;
  width: 54px;
  height: 54px;
}

.voice-ring {
  position: absolute;
  inset: -6px;
  border-radius: 50%;
  border: 2px solid var(--page-accent, #0f766e);
  opacity: 0.4;
  animation: voice-pulse 1.8s ease-out infinite;
  pointer-events: none;
}

@keyframes voice-pulse {
  0% {
    transform: scale(0.92);
    opacity: 0.45;
  }
  100% {
    transform: scale(1.25);
    opacity: 0;
  }
}

.voice-copy {
  flex: 1;
  min-width: 0;
}

.voice-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.voice-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text, #102724);
}

.voice-status {
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 18px;
  color: var(--app-text-muted, #5f6f69);
  background: rgba(16, 39, 36, 0.06);
}

.voice-status.on {
  color: var(--page-primary, #0f766e);
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
}

.voice-hint {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.55;
  color: var(--app-text-sub, #4d605b);
}

.voice-subtitle {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--page-primary, #0f766e);
  word-break: break-all;
}

.voice-error {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--app-danger, #d95563);
}

.voice-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.voice-candidates {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
}

.voice-candidates-label {
  font-size: 12px;
  color: var(--app-text-muted, #5f6f69);
}

.voice-candidate {
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  color: var(--page-primary, #0f766e);
  background: #ffffff;
  border: 1px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  cursor: pointer;
}

.voice-candidate:hover {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
}

.voice-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 12px;
  color: var(--app-text, #102724);
  background: #ffffff;
  border: 1px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

.voice-chip em {
  font-style: normal;
  font-size: 11px;
  color: var(--app-text-muted, #5f6f69);
}

.voice-toggle {
  flex-shrink: 0;
  align-self: center;
}

@media (max-width: 640px) {
  .voice-plan {
    flex-wrap: wrap;
  }

  .voice-toggle {
    width: 100%;
  }
}

@media (prefers-reduced-motion: reduce) {
  .voice-ring {
    animation: none;
  }
}
</style>
