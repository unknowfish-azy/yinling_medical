<script setup>
/**
 * 数字守护空间（老人端主入口）
 *
 * 定位：AI 多人群数字孪生主动守护平台的「极简数字守护空间」，一期只做长者守护模式。
 * 与 /elderly 的区别：这一页只做三件事——用药确认、紧急呼救、语音问答，
 * 每次只呈现一个主要任务，避免老人面对一屏功能不知所措。
 *
 * 数据全部来自既有接口（待确认记录、今日计划、数字健康助手情境），不新增后端、不动数据库；
 * 没有待确认记录时不展示任何「已服药」结论，数据来源与更新时间常驻可见。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import GuardianAvatar from '../components/GuardianAvatar.vue'
import StateBlock from '../components/StateBlock.vue'

// 数字人：3D 优先（GLB 数字人），WebGL / 模型不可用时整体回退到 2D 形象
import GuardianTwinScene from '../components/GuardianTwinScene.vue'
import {
  DEFAULT_CARE_MODE,
  getCareMode,
  normalizeCareMode,
  readCareMode
} from '../config/careModes'
import { getPendingRecord, confirmVoiceText } from '../api/record'
import { getTodayPlans } from '../api/elder'
import { getNurseContext, nurseChat } from '../api/elderNurse'
import { triggerSos } from '../api/emergency'
import { clearElderAuth } from '../utils/auth'
import { useSpeech } from '../composables/useSpeech'
import { isMedicationNegation, isMedicationQuestion } from '../utils/nurseText'
import { useCareSubject } from '../composables/useCareSubject'

const router = useRouter()
const route = useRoute()
const { subjectId, subjectLabel } = useCareSubject()
const elderId = subjectId
const elderName = computed(() => subjectLabel.value || '老人')

/* ---------------- 守护模式：地址栏预览优先，其次读家属保存的本地配置 ---------------- */
const modeKey = computed(() => {
  const raw = route.query?.mode
  if (typeof raw === 'string' && raw.trim()) return normalizeCareMode(raw)
  return readCareMode(elderId.value)
})
const mode = computed(() => getCareMode(modeKey.value))
// 带 ?mode= 进入视为体验预览：只影响当前页面，不写本地配置
const isModePreview = computed(() => {
  const raw = route.query?.mode
  return typeof raw === 'string' && raw.trim() !== ''
})
const modeNote = computed(() => {
  if (modeKey.value === DEFAULT_CARE_MODE && !isModePreview.value) return ''
  const note = mode.value.safetyNote || ''
  return isModePreview.value ? `体验预览：${note}` : note
})

/* ---------------- 适老化偏好（与 /elderly 共用同一组本地键） ---------------- */
const FONT_STEPS = [
  { key: 'normal', label: '字号 标准' },
  { key: 'large', label: '字号 大' },
  { key: 'xlarge', label: '字号 特大' }
]
const fontStep = ref(Number(localStorage.getItem('elder-font-step') || 0) || 0)
const highContrast = ref(localStorage.getItem('elder-contrast') === '1')
const voiceOn = ref(localStorage.getItem('elder-voice') !== '0')
const fontScaleClass = computed(() => FONT_STEPS[fontStep.value]?.key || 'normal')
const fontLabel = computed(() => FONT_STEPS[fontStep.value]?.label || '字号 标准')

function cycleFont() {
  fontStep.value = (fontStep.value + 1) % FONT_STEPS.length
  localStorage.setItem('elder-font-step', String(fontStep.value))
}

function toggleContrast() {
  highContrast.value = !highContrast.value
  localStorage.setItem('elder-contrast', highContrast.value ? '1' : '0')
}

function toggleVoice() {
  voiceOn.value = !voiceOn.value
  localStorage.setItem('elder-voice', voiceOn.value ? '1' : '0')
  if (!voiceOn.value) stopSpeak()
}

/* ---------------- 顶部状态：服务连接 / 数据来源 / 更新时间 ---------------- */
const online = ref(true)
const updatedAt = ref('--:--')
// 数据来源只列「这一屏真的用到了什么」，不写没有实际拉取的模块
const dataSource = ref('用药提醒 · 今日计划')
const loading = ref(true)

function markUpdated() {
  updatedAt.value = new Date().toLocaleTimeString('zh-CN', {
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  })
}

/* ---------------- 数字伙伴 ---------------- */
const bubbleText = ref(mode.value.greeting)
const { listening, interimText, speaking, speak, stopSpeak, startVoiceInput, stopVoiceInput } = useSpeech({
  onResult: (text, isFinal) => {
    if (!isFinal) {
      // 边听边显示，让老人知道系统没有走神
      bubbleText.value = `我听到的是：${text}`
      return
    }
      sendQuestion(text)
  }
})

// 形象状态：说话 > 聆听 > 思考中 > 待机
const effectiveAvatarState = computed(() => {
  if (speaking.value) return 'speaking'
  if (listening.value) return 'listening'
  if (confirmBusy.value) return 'thinking'
  return 'idle'
})

// 3D 不可用标记：GuardianTwinScene 在 WebGL / 模型不可用时 emit unsupported
const avatar3dOk = ref(true)
const twinRef = ref(null)
// 降级后重试：递增 key 强制重建 GuardianTwinScene，避免整页刷新打断老人操作
const twinRemountKey = ref(0)
function onTwinUnsupported(reason) {
  // 记录降级原因，便于验收与诊断（不阻塞业务）
  if (reason) console.warn('[guardian] 3D 不可用，回退 2D 形象：', reason)
  avatar3dOk.value = false
}

// L2 状态映射：把真实业务状态映射为数字人状态
// 离线 → idle（不做主动动作）；呼救 → speaking + 红色告警环；其余沿用语音流程状态
const avatarState = computed(() => {
  if (!online.value) return 'idle'
  if (sosArmed.value) return 'speaking'
  return effectiveAvatarState.value
})

// 状态联动：就绪后首帧即对齐，后续变化持续注入（watch 在 sosArmed 之后创建，见下）
function onTwinReady() {
  twinRef.value?.setState({ character: { state: avatarState.value } })
}

/* ---------------- 用药确认 ---------------- */
const pending = ref(null)
const confirmOpen = ref(false)
const confirmBusy = ref(false)
const confirmedText = ref('')
const confirmError = ref('')

async function loadPending(silent = true) {
  try {
    const data = await getPendingRecord(silent)
    if (data && data.id) {
      pending.value = {
        id: data.id,
        medicineName: data.medicineName || '—',
        dosage: data.dosage || '',
        remindTime: data.remindTime ? String(data.remindTime).slice(0, 5) : '--:--'
      }
    } else {
      pending.value = null
    }
    return true
  } catch (error) {
    if (error?.response) return true
    return false
  }
}

function openConfirm() {
  if (!pending.value || confirmBusy.value) {
    bubbleText.value = '现在没有待确认的用药提醒，等下一顿到了我会提醒您。'
    return
  }
  confirmError.value = ''
  confirmOpen.value = true
}

async function confirmMedicine(text) {
  if (!pending.value || confirmBusy.value) return
  const targetId = pending.value.id
  const content = (text || mode.value.actions.confirm.command).trim()
  confirmBusy.value = true
  confirmError.value = ''
  try {
    // 第三个参数是 silent（是否静默错误），幂等键必须放第四个，否则会被当成 silent
    const body = await confirmVoiceText(targetId, content, false, ensureConfirmIdempotencyKey(targetId))
    if (body?.code === 0) {
      confirmedText.value = `${pending.value.medicineName} 已确认服用`
      if (confirmedTextTimer) window.clearTimeout(confirmedTextTimer)
      confirmedTextTimer = window.setTimeout(() => {
        confirmedText.value = ''
      }, 4000)
      bubbleText.value = '好的，已经帮您记录了。有不舒服随时叫我。'
      confirmOpen.value = false
      markUpdated()
      feedbackState.value = {
        text: content,
        statusText: '用户报告已记录 · 待核实',
        source: '居民用户反馈',
        time: updatedAt.value,
        scene: '用药状态'
      }
      if (voiceOn.value) speak(bubbleText.value)
      await Promise.all([loadPending(), loadToday()])
    } else {
      confirmError.value = body?.message || '这次没有确认成功，请再按一次。'
      bubbleText.value = confirmError.value
      ElMessage.warning(confirmError.value)
    }
  } catch (error) {
    confirmError.value = error?.friendlyMessage || '网络不太顺，请再按一次。'
    if (!error?.response) online.value = false
    bubbleText.value = confirmError.value
    ElMessage.warning(confirmError.value)
  } finally {
    confirmBusy.value = false
  }
}

/* ---------------- 今日计划（顶部一行进度，不作为主要任务） ---------------- */
const todaySummary = ref({ total: 0, taken: 0, remaining: 0 })

async function loadToday() {
  try {
    const data = await getTodayPlans()
    todaySummary.value = {
      total: Number(data.total) || 0,
      taken: Number(data.taken) || 0,
      remaining: Number(data.remaining) || 0
    }
  } catch {
    todaySummary.value = { total: 0, taken: 0, remaining: 0 }
  }
}

/* ---------------- 紧急呼救：二次确认防误触 ---------------- */
const sosArmed = ref(false)

// 状态联动：把真实业务状态同步给 3D 数字人（依赖 sosArmed，故在其后创建）
watch(avatarState, (state) => {
  twinRef.value?.setState({ character: { state } })
})
const sosBusy = ref(false)
let sosTimer = null
let confirmedTextTimer = null

function requestSos() {
  if (sosBusy.value) return
  if (!sosArmed.value) {
    sosArmed.value = true
    bubbleText.value = '再按一次红色按钮，就会立刻呼叫家属。'
    if (voiceOn.value) speak(bubbleText.value)
    sosTimer = window.setTimeout(() => {
      sosArmed.value = false
      bubbleText.value = '刚才那次没有算，需要时随时按红色按钮。'
    }, 6000)
    return
  }
  window.clearTimeout(sosTimer)
  sosArmed.value = false
  sendSos()
}

async function sendSos() {
  sosBusy.value = true
  bubbleText.value = '正在呼叫家属…'
  try {
    const body = await triggerSos(elderName.value, elderId.value)
    if (body?.code === 0) {
      bubbleText.value = '呼救已发出，家属马上会收到通知。您先坐下休息，别着急。'
      if (voiceOn.value) speak(bubbleText.value)
    } else {
      bubbleText.value = body?.message || '发送失败，请直接拨打 120，或再按一次红色按钮。'
      ElMessage.warning(bubbleText.value)
    }
  } catch (error) {
    bubbleText.value = error?.response
      ? '发送失败，请直接拨打 120，或再按一次红色按钮。'
      : '网络断了，呼救没能发出去。请直接拨打 120，或用手机联系家属。'
    ElMessage.warning(bubbleText.value)
  } finally {
    sosBusy.value = false
  }
}

/* ---------------- 语音问答 ---------------- */
const chatBusy = ref(false)
const sessionId = ref(`guardian-${elderId.value || 'unknown'}-${Date.now()}`)
// 「我吃药了」优先按打卡处理，避免居民反馈被当成普通问答
const SPEECH_CONFIRM_PATTERN = /(吃|服)(药|用)?(了|过|完|啦)/
/** 居民反馈状态：前端展示层映射，不代表后端数字孪生状态 */
const feedbackState = ref({ text: '', statusText: '', source: '', time: '', scene: '' })

function newIdempotencyKey() {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `${Date.now()}-${Math.random().toString(16).slice(2, 10)}`
}

// 幂等键按「待确认记录」稳定：网络超时后重试复用同一个键，
// 后端据此识别为同一次提交，避免重复入账；换到新的一条记录才换键。
const confirmIdempotencyKey = ref('')
let confirmIdempotencyRecordId = null
function ensureConfirmIdempotencyKey(recordId) {
  if (confirmIdempotencyRecordId !== recordId || !confirmIdempotencyKey.value) {
    confirmIdempotencyRecordId = recordId
    confirmIdempotencyKey.value = newIdempotencyKey()
  }
  return confirmIdempotencyKey.value
}

function toggleVoiceChat() {
  if (chatBusy.value) return
  if (listening.value) {
    stopVoiceInput()
    return
  }
  bubbleText.value = '您请说，说完我会回答您。'
  startVoiceInput({ handsFree: false })
}

async function sendQuestion(text) {
  const content = (text || interimText.value || '').trim()
  if (!content || chatBusy.value) return
  // 居民反馈路由：有待确认记录时，明确说「我吃药了」/否定句直接走确认接口，
  // 避免居民反馈被当成普通问答，保证反馈内容与用药场景映射一致。
  const negation = isMedicationNegation(content)
  const isQuestion = isMedicationQuestion(content)
  if (pending.value && (negation || (!isQuestion && SPEECH_CONFIRM_PATTERN.test(content)))) {
    chatBusy.value = true
    try {
      await confirmMedicine(content)
    } finally {
      chatBusy.value = false
    }
    return
  }
  chatBusy.value = true
  bubbleText.value = `您问的是：${content}`
  try {
    const data = await nurseChat(content, sessionId.value)
    const reply = data?.reply || '我在听，您慢慢说。'
    bubbleText.value = reply
    if (voiceOn.value) {
      speak(reply)
    }
  } catch {
    bubbleText.value = '我没听清，您再说一次好吗？'
    ElMessage.warning('数字健康助手暂时没听清，请再说一次')
  } finally {
    chatBusy.value = false
  }
}

/* ---------------- 启动与轮询 ---------------- */
async function refreshAll() {
  const reachable = await loadPending(true)
  online.value = reachable
  await Promise.all([loadToday(), loadNurseContext()])
  dataSource.value = '用药提醒 · 今日计划 · 数字健康助手'
  markUpdated()
  loading.value = false
  // 3D 曾降级时，顺带重试 3D（仅重建组件，不整页刷新，保留老人当前状态）
  if (!avatar3dOk.value) {
    avatar3dOk.value = true
    twinRemountKey.value += 1
  }
}

let pollTimer = null

onMounted(async () => {
  await refreshAll()
  // 老人端常开：待确认记录轮询更新，弱网下比长连接稳
  pollTimer = window.setInterval(async () => {
    if (document.hidden || confirmOpen.value || confirmBusy.value) return
    const reachable = await loadPending(true)
    online.value = reachable
    markUpdated()
  }, 30000)
})

onBeforeUnmount(() => {
  if (pollTimer) window.clearInterval(pollTimer)
  if (sosTimer) window.clearTimeout(sosTimer)
  if (confirmedTextTimer) window.clearTimeout(confirmedTextTimer)
  stopVoiceInput()
  stopSpeak()
})

// 数字健康助手情境只在首屏用一次问候语，之后不再覆盖老人正在看的回复
let contextGreetingApplied = false

async function loadNurseContext() {
  try {
    const context = await getNurseContext()
    if (!contextGreetingApplied && context?.greeting && modeKey.value === DEFAULT_CARE_MODE) {
      bubbleText.value = context.greeting
      contextGreetingApplied = true
    }
  } catch {
    // 情境拉不到不影响三键主流程
  }
}

function logout() {
  clearElderAuth()
  ElMessage.success('已退出登录')
  router.replace('/elder-login')
}
</script>

<template>
  <div class="guardian-page" :class="[fontScaleClass, mode.themeClass, { contrast: highContrast }]">
    <header class="g-top">
      <div class="g-brand">
        <span class="g-logo">犀</span>
        <div>
          <h1>灵犀守护</h1>
          <p>{{ mode.eyebrow }} · {{ mode.label }}</p>
        </div>
      </div>
      <div class="g-status" :class="{ offline: !online }">
        <span class="g-dot" aria-hidden="true" />
        <strong>{{ online ? '守护服务已连接' : '网络暂时不可用' }}</strong>
        <span class="g-meta">数据来源：{{ dataSource }} · 更新于 {{ updatedAt }}</span>
      </div>
      <div class="g-summary" aria-label="今日用药进度">
        今天共 {{ todaySummary.total }} 次药，已确认 {{ todaySummary.taken }} 次，还剩 {{ todaySummary.remaining }} 次
      </div>
    </header>

    <main class="g-main">
      <section class="g-stage" :class="{ 'is-alert': sosArmed, 'is-offline': !online }">
        <!-- 数字伙伴：3D 优先（GLB 数字人），WebGL / 模型不可用时回退 2D；状态随语音流程、呼救与网络状态切换 -->
        <div v-if="avatar3dOk" class="g-stage-3d">
          <GuardianTwinScene
            :key="twinRemountKey"
            ref="twinRef"
            :subject-id="elderId"
            scene="home"
            @ready="onTwinReady"
            @unsupported="onTwinUnsupported"
          />
        </div>
        <GuardianAvatar
          v-else
          :size="216"
          :status="sosArmed ? 'alert' : effectiveAvatarState"
          label="灵犀守护照护助手"
        />
        <p class="g-state">{{ listening ? '正在聆听您说话' : speaking ? '正在为您播报' : '随时为您服务' }}</p>
      </section>

      <p class="g-bubble" role="status" aria-live="polite">{{ bubbleText }}</p>

      <div class="g-actions">
        <button type="button" class="g-key g-key-med" :disabled="confirmBusy" @click="openConfirm">
          <span class="g-key-title">{{ mode.actions.medication.title }}</span>
          <span class="g-key-sub">
            <template v-if="loading">{{ mode.actions.medication.loading }}</template>
            <template v-else-if="pending">{{ mode.actions.medication.pendingPrefix }}{{ pending.medicineName }} · {{ pending.remindTime }}</template>
            <template v-else>{{ mode.actions.medication.empty }}</template>
          </span>
        </button>

        <button
          type="button"
          class="g-key g-key-sos"
          :class="{ armed: sosArmed }"
          :disabled="sosBusy"
          @click="requestSos"
        >
          <span class="g-key-title">{{ sosArmed ? mode.actions.sos.armedTitle : mode.actions.sos.title }}</span>
          <span class="g-key-sub">{{ sosArmed ? mode.actions.sos.armedHint : mode.actions.sos.hint }}</span>
        </button>

        <button
          type="button"
          class="g-key g-key-voice"
          :class="{ listening }"
          :disabled="chatBusy"
          @click="toggleVoiceChat"
        >
          <span class="g-key-title">{{ listening ? mode.actions.voice.listeningTitle : mode.actions.voice.title }}</span>
          <span class="g-key-sub">
            <template v-if="listening">{{ interimText || '您请说…' }}</template>
            <template v-else>{{ mode.actions.voice.hint }}</template>
          </span>
        </button>
      </div>

      <section class="g-twin" aria-label="数字孪生三层视图">
        <article class="g-twin-card">
          <h2>个体状态</h2>
          <p>今日 {{ todaySummary.total }} 次 · 已确认 {{ todaySummary.taken }} 次 · 剩余 {{ todaySummary.remaining }} 次</p>
          <p v-if="feedbackState.text" class="g-twin-feedback">
            反馈：{{ feedbackState.text }} · {{ feedbackState.statusText }}
            <span class="g-twin-meta">场景：{{ feedbackState.scene }} · 来源：{{ feedbackState.source }} · {{ feedbackState.time }}</span>
          </p>
          <p v-else class="g-twin-meta">暂无居民反馈</p>
          <p class="g-twin-meta">数据来源：用药计划与确认记录 · 页面刷新 {{ updatedAt }}</p>
        </article>
        <article class="g-twin-card">
          <h2>环境与设备</h2>
          <StateBlock
            type="empty"
            title="未接入设备 · 不推断未采集数据"
            compact
          />
        </article>
        <article class="g-twin-card">
          <h2>照护关系</h2>
          <p>{{ online ? '守护服务已连接（服务可达）' : '守护服务连接中断 · 紧急情况请拨打 120' }}</p>
          <p class="g-twin-meta">状态来源：服务端连通性检测 · 页面刷新 {{ updatedAt }}</p>
        </article>
      </section>

      <p class="g-twin-note">三层视图为前端展示层：环境与设备未接入采集，居民反馈为自述状态、待核实，均不推断未采集数据。</p>

      <p v-if="modeNote" class="g-mode-note">{{ modeNote }}</p>

      <div class="g-tools">
        <button type="button" @click="cycleFont">{{ fontLabel }}</button>
        <button type="button" @click="toggleContrast">{{ highContrast ? '高对比 开' : '高对比 关' }}</button>
        <button type="button" @click="toggleVoice">{{ voiceOn ? '语音 开' : '语音 关' }}</button>
        <button type="button" @click="refreshAll">刷新</button>
        <router-link to="/elderly" class="g-tools-link">用药确认完整页</router-link>
        <button type="button" class="g-logout" @click="logout">退出登录</button>
      </div>
    </main>

    <!-- 用药确认层：只呈现一个任务，避免老人在多选项里迷路 -->
    <div v-if="confirmOpen" class="g-layer" role="dialog" aria-modal="true" aria-labelledby="g-confirm-title">
      <div class="g-layer-card">
        <h2 id="g-confirm-title">{{ mode.actions.confirm.title }}</h2>
        <p class="g-layer-med">{{ pending?.medicineName }}</p>
        <p class="g-layer-dose">{{ pending?.dosage }} · {{ pending?.remindTime }} 的提醒</p>
        <p v-if="confirmError" class="confirm-error">{{ confirmError }}</p>
        <div class="g-layer-actions">
          <button type="button" class="g-layer-primary" :disabled="confirmBusy" @click="confirmMedicine()">
            {{ confirmBusy ? '正在确认…' : mode.actions.confirm.primary }}
          </button>
          <button type="button" class="g-layer-ghost" :disabled="confirmBusy" @click="confirmOpen = false">
            {{ mode.actions.confirm.ghost }}
          </button>
        </div>
      </div>
    </div>

    <p v-if="confirmedText" class="g-toast">{{ confirmedText }}</p>
  </div>
</template>

<style scoped>
.guardian-page {
  --g-accent: #0f766e;
  --g-danger: #cf3f52;
  /* 间距令牌：4px 基准，与全局圆角令牌（--app-radius-*）同一套设计系统 */
  --g-space-2xs: 4px;
  --g-space-xs: 8px;
  --g-space-sm: 12px;
  --g-space-md: 16px;
  --g-space-lg: 20px;
  --g-space-xl: 24px;
  --g-space-2xl: 32px;
  /* 内容列宽：气泡 / 三键 / 三层视图共用，保证纵向对齐 */
  --g-content-max: 860px;
  min-height: 100vh;
  padding: var(--g-space-lg) clamp(var(--g-space-sm), 4vw, 40px) var(--g-space-2xl);
  display: flex;
  flex-direction: column;
  gap: var(--g-space-lg);
  background:
    radial-gradient(90% 46% at 50% -12%, rgba(13, 148, 136, 0.28), transparent 62%),
    linear-gradient(172deg, #062a25 0%, #041b17 62%, #031512 100%);
  color: #f2fffb;
}

.guardian-page.mode-child {
  --g-accent: #d9772f;
  background:
    radial-gradient(90% 46% at 50% -12%, rgba(255, 178, 102, 0.34), transparent 62%),
    linear-gradient(172deg, #3a2414 0%, #2a1a0f 62%, #1d120a 100%);
}

.guardian-page.mode-child .g-logo {
  color: #4a2409;
  background: linear-gradient(145deg, #ffe0b8 0%, #ffb36b 52%, #ff8f3d 100%);
}

.guardian-page.mode-youth {
  --g-accent: #5b6bd6;
  background:
    radial-gradient(90% 46% at 50% -12%, rgba(129, 140, 248, 0.32), transparent 62%),
    linear-gradient(172deg, #171a3a 0%, #11132a 62%, #0b0d1d 100%);
}

.guardian-page.mode-youth .g-logo {
  color: #1a1d47;
  background: linear-gradient(145deg, #d7dcff 0%, #a5b4fc 52%, #818cf8 100%);
}

.guardian-page.mode-support {
  --g-accent: #9a5cd6;
  background:
    radial-gradient(90% 46% at 50% -12%, rgba(196, 155, 255, 0.3), transparent 62%),
    linear-gradient(172deg, #2a1836 0%, #1f1129 62%, #140b1c 100%);
}

.guardian-page.mode-support .g-logo {
  color: #2c1546;
  background: linear-gradient(145deg, #eadcff 0%, #c9a6ff 52%, #a974f0 100%);
}

.guardian-page.contrast {
  background: #000000;
  color: #ffffff;
}

.g-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--g-space-sm) var(--g-space-xl);
}

.g-brand {
  display: flex;
  align-items: center;
  gap: var(--g-space-sm);
  margin-right: auto;
}

.g-logo {
  width: 48px;
  height: 48px;
  border-radius: var(--app-radius-md);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 24px;
  font-weight: 750;
  color: #05332d;
  background: linear-gradient(145deg, #b8ffee 0%, #6ee7d4 52%, #3dd6bf 100%);
  box-shadow: 0 12px 26px -10px rgba(61, 214, 191, 0.55);
}

.g-brand h1 {
  margin: 0;
  font-size: 24px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.g-brand p {
  margin: var(--g-space-2xs) 0 0;
  font-size: 14px;
  color: #9fc4bc;
}

.g-status {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--g-space-2xs) var(--g-space-sm);
  font-size: 15px;
  color: #c8efe7;
}

.g-status strong {
  font-size: 16px;
}

.g-status .g-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: #34d399;
  box-shadow: 0 0 0 4px rgba(52, 211, 153, 0.22);
}

.g-status.offline .g-dot {
  background: #f59e0b;
  box-shadow: 0 0 0 4px rgba(245, 158, 11, 0.22);
}

.g-meta {
  font-size: 13px;
  color: #8fb3aa;
}

.g-summary {
  width: 100%;
  font-size: 17px;
  line-height: 1.5;
  color: #e6fff8;
}

.g-main {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--g-space-md);
  flex: 1;
}

.g-stage {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--g-space-xs);
  margin-top: var(--g-space-xs);
}

/* 3D 舞台：只占舞台区域，不挤压气泡与三键；1:1 视口保证任何断点下比例一致、不拉伸 */
.g-stage-3d {
  width: min(340px, 82vw);
  aspect-ratio: 1 / 1;
  min-height: 240px;
}

/* 3D 数字人状态映射：呼救红色告警环、离线降饱和（不新增动画，遵守 prefers-reduced-motion） */
.g-stage.is-alert :deep(canvas) {
  filter: drop-shadow(0 0 16px rgba(207, 63, 82, 0.8));
}

.g-stage.is-offline :deep(canvas) {
  filter: grayscale(0.7) opacity(0.7);
}

.g-state {
  margin: 0;
  font-size: 16px;
  color: #9fc4bc;
}

.g-bubble {
  margin: 0;
  max-width: var(--g-content-max);
  min-height: 3.2em;
  padding: var(--g-space-lg) var(--g-space-xl);
  border-radius: var(--app-radius-lg);
  background: rgba(255, 253, 248, 0.96);
  color: #122b26;
  font-size: 26px;
  line-height: 1.5;
  text-align: center;
  box-shadow: 0 18px 40px -22px rgba(0, 0, 0, 0.6);
}

.guardian-page.contrast .g-bubble {
  background: #ffffff;
  color: #000000;
  outline: 3px solid #ffd54a;
}

.g-actions,
.g-twin {
  width: 100%;
  max-width: var(--g-content-max);
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--g-space-md);
}

.g-twin {
  grid-auto-rows: auto;
}

.g-twin-card {
  padding: var(--g-space-md) var(--g-space-lg);
  border-radius: var(--app-radius-lg);
  border: 1px solid rgba(233, 255, 249, 0.18);
  background: rgba(255, 255, 255, 0.06);
}

.g-twin-card h2 {
  margin: 0 0 var(--g-space-xs);
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: #9fc4bc;
}

.g-twin-card p {
  margin: 0;
  font-size: 16px;
  line-height: 1.5;
  color: #e6fff8;
  /* 与 .g-key-sub 一致：折行均衡，避免尾字独占一行 */
  text-wrap: balance;
  overflow-wrap: break-word;
}

/* StateBlock 是子组件，其内部标题需 :deep 才能命中（如「环境与设备」空态文案） */
.g-twin-card :deep(.state-title) {
  text-wrap: balance;
  overflow-wrap: break-word;
}

.g-twin-card p.g-twin-feedback {
  font-size: 14px;
}

.g-twin-card p.g-twin-meta {
  margin-top: var(--g-space-2xs);
  font-size: 12px;
  line-height: 1.5;
  color: #9fc4bc;
}

.g-twin-meta {
  display: block;
  margin-top: var(--g-space-2xs);
  font-size: 12px;
  line-height: 1.5;
  color: #9fc4bc;
}

.g-twin-note {
  width: 100%;
  max-width: var(--g-content-max);
  margin: var(--g-space-sm) 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: #9fc4bc;
}

.confirm-error {
  margin: 0 0 var(--g-space-sm);
  font-size: 13px;
  line-height: 1.5;
  color: #ffb4a3;
}

.g-mode-note {
  width: 100%;
  max-width: var(--g-content-max);
  margin: 0;
  padding: var(--g-space-sm) var(--g-space-md);
  border-radius: var(--app-radius-md);
  border: 1px solid rgba(255, 211, 133, 0.4);
  background: rgba(255, 211, 133, 0.14);
  color: #ffe6b8;
  font-size: 15px;
  line-height: 1.5;
}

.g-key {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: var(--g-space-xs);
  min-height: 148px;
  min-width: 44px;
  padding: var(--g-space-lg);
  border-radius: var(--app-radius-lg);
  border: 1px solid rgba(233, 255, 249, 0.24);
  background: rgba(255, 255, 255, 0.08);
  color: #f2fffb;
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: transform 0.12s ease, background 0.12s ease;
}

.g-key:active {
  transform: scale(0.985);
}

/* 键盘 / 读屏可达性：明显的焦点环，且热区不小于 44×44 */
.g-key:focus-visible,
.g-tools button:focus-visible,
.g-tools-link:focus-visible,
.g-layer-actions button:focus-visible {
  outline: 3px solid #ffd54a;
  outline-offset: 2px;
}

.g-key-title {
  font-size: 30px;
  font-weight: 700;
}

.g-key-sub {
  font-size: 17px;
  line-height: 1.5;
  color: #bfe3da;
  /* 折行时均衡分配，避免尾字（如「属」）独占一行的孤字 */
  text-wrap: balance;
  overflow-wrap: break-word;
}

.g-key-med {
  background: linear-gradient(150deg, #0f8a7c 0%, #0b6b60 100%);
  border-color: rgba(184, 255, 238, 0.5);
}

.g-key-sos {
  background: linear-gradient(150deg, #d9485c 0%, #a92a3c 100%);
  border-color: rgba(255, 196, 206, 0.5);
}

.g-key-sos.armed {
  animation: g-pulse 1.1s ease-in-out infinite;
}

.g-key-voice {
  background: linear-gradient(150deg, #1f6fa8 0%, #155681 100%);
  border-color: rgba(196, 228, 255, 0.5);
}

.g-key-voice.listening {
  background: linear-gradient(150deg, #2b8ec4 0%, #1b6ea3 100%);
}

.g-key:disabled {
  opacity: 0.6;
  cursor: default;
}

@keyframes g-pulse {
  0%,
  100% {
    box-shadow: 0 0 0 0 rgba(217, 72, 92, 0.55);
  }
  50% {
    box-shadow: 0 0 0 14px rgba(217, 72, 92, 0);
  }
}

@media (prefers-reduced-motion: reduce) {
  .g-key-sos.armed {
    animation: none;
  }
}

.g-tools {
  display: flex;
  flex-wrap: wrap;
  gap: var(--g-space-sm);
  margin-top: var(--g-space-xs);
}

/* 交互热区：可点击元素统一 ≥ 44×44（WCAG 2.5.8 AA / 2.5.5 AAA 参考值） */
.g-tools button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  min-width: 44px;
  padding: var(--g-space-sm) var(--g-space-lg);
  border-radius: var(--app-radius-md);
  border: 1px solid rgba(233, 255, 249, 0.24);
  background: rgba(255, 255, 255, 0.06);
  color: #e6fff8;
  font-family: inherit;
  font-size: 16px;
  cursor: pointer;
}

.g-tools button:hover {
  background: rgba(255, 255, 255, 0.14);
}

.g-tools-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  min-width: 44px;
  padding: var(--g-space-sm) var(--g-space-lg);
  border-radius: var(--app-radius-md);
  border: 1px solid rgba(233, 255, 249, 0.24);
  background: rgba(255, 255, 255, 0.06);
  color: #e6fff8;
  font-size: 16px;
  text-decoration: none;
}

.g-tools-link:hover {
  background: rgba(255, 255, 255, 0.14);
}

.g-logout {
  margin-left: auto;
}

/* 字号三档 */
.guardian-page.large .g-key-title {
  font-size: 36px;
}

.guardian-page.large .g-key-sub,
.guardian-page.large .g-summary {
  font-size: 20px;
}

.guardian-page.xlarge .g-bubble {
  font-size: 34px;
}

.guardian-page.xlarge .g-key-title {
  font-size: 44px;
}

.guardian-page.xlarge .g-key-sub,
.guardian-page.xlarge .g-summary {
  font-size: 23px;
}

.g-layer {
  position: fixed;
  inset: 0;
  z-index: 40;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(3, 21, 18, 0.82);
}

.g-layer-card {
  width: 100%;
  max-width: 620px;
  padding: var(--g-space-2xl) var(--g-space-xl);
  border-radius: var(--app-radius-xl);
  background: #fffdf8;
  color: #122b26;
  text-align: center;
  box-shadow: 0 34px 80px -30px rgba(0, 0, 0, 0.8);
}

.g-layer-card h2 {
  margin: 0 0 var(--g-space-md);
  font-size: 32px;
  font-weight: 750;
}

.g-layer-med {
  margin: 0;
  font-size: 30px;
  font-weight: 700;
  color: #0b5751;
}

.g-layer-dose {
  margin: var(--g-space-xs) 0 var(--g-space-xl);
  font-size: 20px;
  color: #4c625c;
}

.g-layer-actions {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--g-space-md);
}

.g-layer-actions button {
  min-height: 84px;
  min-width: 44px;
  border-radius: var(--app-radius-lg);
  font-family: inherit;
  font-size: 26px;
  font-weight: 700;
  cursor: pointer;
}

.g-layer-primary {
  border: none;
  color: #ffffff;
  background: linear-gradient(150deg, #0f8a7c 0%, #0b6b60 100%);
}

.g-layer-ghost {
  border: 1px solid rgba(15, 118, 110, 0.35);
  color: #0b5751;
  background: transparent;
}

.g-layer-actions button:disabled {
  opacity: 0.6;
  cursor: default;
}

.g-toast {
  position: fixed;
  left: 50%;
  bottom: var(--g-space-xl);
  transform: translateX(-50%);
  margin: 0;
  padding: var(--g-space-md) var(--g-space-xl);
  border-radius: 999px;
  background: rgba(15, 138, 124, 0.94);
  color: #ffffff;
  font-size: 19px;
}

/* 响应式断点：桌面（>1024）→ 平板横（≤1024）→ 平板竖（≤900）→ 手机（≤720）→ 小屏（≤480） */
@media (max-width: 1024px) {
  .guardian-page {
    gap: var(--g-space-md);
  }

  .g-stage-3d {
    width: min(320px, 52vw);
  }

  .g-actions,
  .g-twin {
    gap: var(--g-space-sm);
  }
}

@media (max-width: 900px) {
  /* 三层视图卡片较高，平板竖屏降为单列避免横向挤压 */
  .g-twin {
    grid-template-columns: 1fr;
  }

  .g-bubble {
    font-size: 24px;
  }

  .g-stage-3d {
    width: min(320px, 62vw);
  }
}

@media (max-width: 720px) {
  .g-actions {
    grid-template-columns: 1fr;
  }

  .g-twin {
    grid-template-columns: 1fr;
  }

  .g-bubble {
    font-size: 22px;
    padding: var(--g-space-md) var(--g-space-lg);
  }

  .g-layer-actions {
    grid-template-columns: 1fr;
  }

  .g-layer-card {
    padding: var(--g-space-xl) var(--g-space-lg);
  }
}

@media (max-width: 480px) {
  .guardian-page {
    padding: var(--g-space-md) var(--g-space-sm) var(--g-space-xl);
    gap: var(--g-space-md);
  }

  .g-top {
    gap: var(--g-space-xs) var(--g-space-md);
  }

  .g-logo {
    width: 42px;
    height: 42px;
    font-size: 21px;
  }

  .g-brand h1 {
    font-size: 21px;
  }

  .g-stage-3d {
    width: min(320px, 88vw);
    min-height: 220px;
  }

  .g-bubble {
    font-size: 20px;
    padding: var(--g-space-md) var(--g-space-md);
  }

  .g-key {
    min-height: 132px;
    padding: var(--g-space-md) var(--g-space-sm);
  }

  .g-key-title {
    font-size: 26px;
  }

  .g-tools {
    justify-content: center;
  }
}

/* 大屏：内容列与舞台同步放大，保持视觉比例 */
@media (min-width: 1600px) {
  .guardian-page {
    --g-content-max: 920px;
  }

  .g-stage-3d {
    width: min(380px, 82vw);
  }
}
</style>
