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
import StateBlock from '../components/StateBlock.vue'

// 数字人：3D 优先（GLB 数字人），WebGL / 模型不可用时整体回退到 2D 形象
import GuardianTwinScene from '../components/GuardianTwinScene.vue'
import GuardianAvatar from '../components/GuardianAvatar.vue'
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
/**
 * 舞台主题：默认「温暖客厅」（符合 DESIGN-SPEC 暖米白规范）；
 * 深色外观或地址栏带 theme=tech 时切到深色科技风场景，保证整页明暗一致。
 */
const darkMode = ref(false)
const techTheme = computed(() => route.query?.theme === 'tech')
const stageScene = computed(() => (techTheme.value || darkMode.value ? 'homeTech' : 'home'))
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
// 离线 → idle（不做主动动作）；呼救 → speaking + 告警环；其余沿用语音流程状态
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
/** 外观模式监听：body 的 ios-dark 类变化时同步切换舞台主题 */
let classObserver = null

onMounted(async () => {
  // 跟随外观模式：深色下舞台同步切深色场景，避免深色页面里出现米白大色块
  darkMode.value = document.body.classList.contains('ios-dark')
  classObserver = new MutationObserver(() => {
    darkMode.value = document.body.classList.contains('ios-dark')
  })
  classObserver.observe(document.body, { attributes: true, attributeFilter: ['class'] })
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
  classObserver?.disconnect()
  classObserver = null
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
      <div class="g-hero">
        <section class="g-stage" :class="{ 'is-alert': sosArmed, 'is-offline': !online }">
          <!-- 数字伙伴：3D 优先（GLB 数字人），WebGL / 模型不可用时回退 2D；状态随语音流程、呼救与网络状态切换 -->
          <div v-if="avatar3dOk" class="g-stage-3d">
            <GuardianTwinScene
              :key="twinRemountKey"
              ref="twinRef"
              :subject-id="elderId"
              :scene="stageScene"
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

        <div class="g-actions">
          <button type="button" class="g-key g-key-med" :disabled="confirmBusy" @click="openConfirm">
            <span class="g-key-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <rect x="3" y="9" width="18" height="6" rx="3" />
                <path d="M12 9v6" />
              </svg>
            </span>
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
            <span class="g-key-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 20s-7-4.4-7-9.4A4 4 0 0 1 12 8a4 4 0 0 1 7 2.6c0 5-7 9.4-7 9.4z" />
              </svg>
            </span>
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
            <span class="g-wave" aria-hidden="true">
              <i v-for="n in 9" :key="n" :style="{ animationDelay: n * 0.09 + 's' }" />
            </span>
            <span class="g-voice-hint">{{ listening ? (interimText || '正在聆听，您请说…') : mode.actions.voice.hint }}</span>
            <span class="g-mic" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <rect x="9" y="3" width="6" height="11" rx="3" />
                <path d="M5 11a7 7 0 0 0 14 0" />
                <path d="M12 18v3" />
              </svg>
            </span>
          </button>
        </div>
      </div>

      <p class="g-bubble" role="status" aria-live="polite">{{ bubbleText }}</p>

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
  /* ---- 双主题令牌：默认浅色（暖纸底 + 深墨字），深色外观由下方
     body.ios-dark .guardian-page 一处覆盖，页面里不再出现「只有深色值」的硬编码 ---- */
  /* 文字三层：主文 / 次级 / 辅助 */
  --g-ink: #132a25;
  --g-ink-2: #3d5b54;
  --g-ink-3: #58736c;
  /* 表面三层：玻璃卡 / 强玻璃 / 弱玻璃 */
  --g-glass: rgba(255, 255, 255, 0.74);
  --g-glass-2: rgba(255, 255, 255, 0.92);
  --g-glass-3: rgba(255, 255, 255, 0.5);
  /* 描边与阴影 */
  --g-line: rgba(16, 88, 78, 0.16);
  --g-line-2: rgba(16, 88, 78, 0.26);
  --g-shadow: 0 24px 54px -32px rgba(23, 57, 50, 0.38);
  --g-shadow-strong: 0 26px 52px -28px rgba(23, 57, 50, 0.42);
  /* 背景装饰：网格线与暗角 */
  --g-grid: rgba(16, 88, 78, 0.06);
  --g-vignette: rgba(20, 60, 52, 0.12);
  --g-page-bg:
    radial-gradient(78% 44% at 50% -6%, rgba(45, 212, 191, 0.18), transparent 62%),
    radial-gradient(52% 40% at 8% 22%, rgba(56, 189, 248, 0.12), transparent 66%),
    radial-gradient(52% 40% at 94% 16%, rgba(129, 140, 248, 0.12), transparent 66%),
    radial-gradient(70% 42% at 50% 108%, rgba(13, 148, 136, 0.12), transparent 70%),
    linear-gradient(178deg, #f8f3ea 0%, #f5efe4 46%, #f1ebdf 100%);
  /* 语音气泡 */
  --g-bubble-a: rgba(255, 255, 255, 0.96);
  --g-bubble-b: rgba(255, 255, 255, 0.88);
  --g-bubble-line: rgba(16, 88, 78, 0.16);
  --g-bubble-ink: #10261f;
  --g-bubble-tail: #ffffff;
  /* 主键文字与图标块 */
  --g-key-ink: #132a25;
  --g-key-ink-2: rgba(19, 42, 37, 0.86);
  --g-icon-bg: rgba(255, 255, 255, 0.72);
  --g-icon-line: rgba(16, 88, 78, 0.14);
  --g-scrim: rgba(23, 57, 50, 0.42);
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
  position: relative;
  overflow: hidden;
  /* 阻断滚动链：避免 iOS/触控板过度滚动时露出 body 底色（深色残留） */
  overscroll-behavior-y: none;
  background: var(--g-page-bg);
  color: var(--g-ink);
}

/* 深色外观：只覆盖令牌，规则本身复用同一套，避免两份样式各改各的 */
body.ios-dark .guardian-page {
  --g-ink: #f2fffb;
  --g-ink-2: #c8efe7;
  --g-ink-3: #9fc4bc;
  --g-glass: rgba(255, 255, 255, 0.06);
  --g-glass-2: rgba(255, 255, 255, 0.14);
  --g-glass-3: rgba(255, 255, 255, 0.04);
  --g-line: rgba(233, 255, 249, 0.18);
  --g-line-2: rgba(233, 255, 249, 0.24);
  --g-shadow: 0 30px 64px -34px rgba(0, 0, 0, 0.92);
  --g-shadow-strong: 0 26px 52px -28px rgba(0, 0, 0, 0.9);
  --g-grid: rgba(148, 255, 235, 0.05);
  --g-vignette: rgba(0, 0, 0, 0.55);
  --g-page-bg:
    radial-gradient(78% 44% at 50% -6%, rgba(45, 212, 191, 0.22), transparent 62%),
    radial-gradient(52% 40% at 8% 22%, rgba(56, 189, 248, 0.14), transparent 66%),
    radial-gradient(52% 40% at 94% 16%, rgba(129, 140, 248, 0.16), transparent 66%),
    radial-gradient(70% 42% at 50% 108%, rgba(13, 148, 136, 0.16), transparent 70%),
    linear-gradient(178deg, #04120f 0%, #03100d 46%, #020a08 100%);
  --g-bubble-a: rgba(255, 255, 255, 0.14);
  --g-bubble-b: rgba(255, 255, 255, 0.05);
  --g-bubble-line: rgba(180, 255, 238, 0.22);
  --g-bubble-ink: #eafffb;
  --g-bubble-tail: rgba(24, 66, 58, 0.72);
  --g-key-ink: #f2fffb;
  --g-key-ink-2: rgba(230, 252, 247, 0.94);
  --g-icon-bg: rgba(255, 255, 255, 0.08);
  --g-icon-line: rgba(255, 255, 255, 0.26);
  --g-scrim: rgba(3, 21, 18, 0.82);
}

/* 细网格 + 暗角：给纯色背景一点空间纵深，不抢内容（颜色随主题令牌走） */
.guardian-page::before {
  content: '';
  position: fixed;
  inset: 0;
  z-index: 0;
  pointer-events: none;
  background-image:
    linear-gradient(var(--g-grid) 1px, transparent 1px),
    linear-gradient(90deg, var(--g-grid) 1px, transparent 1px);
  background-size: 56px 56px;
  mask: radial-gradient(circle at 50% 34%, #000 0 34%, transparent 74%);
  -webkit-mask: radial-gradient(circle at 50% 34%, #000 0 34%, transparent 74%);
}

.guardian-page::after {
  content: '';
  position: fixed;
  inset: 0;
  z-index: 0;
  pointer-events: none;
  background: radial-gradient(120% 90% at 50% 40%, transparent 52%, var(--g-vignette) 100%);
}

.guardian-page > * {
  position: relative;
  z-index: 1;
}

.guardian-page.mode-child {
  --g-accent: #b45f18;
  --g-page-bg:
    radial-gradient(90% 46% at 50% -12%, rgba(255, 178, 102, 0.28), transparent 62%),
    linear-gradient(172deg, #fdf2e4 0%, #f9e9d6 62%, #f4dfc6 100%);
}

.guardian-page.mode-child .g-logo {
  color: #4a2409;
  background: linear-gradient(145deg, #ffe0b8 0%, #ffb36b 52%, #ff8f3d 100%);
}

.guardian-page.mode-youth {
  --g-accent: #4453c0;
  --g-page-bg:
    radial-gradient(90% 46% at 50% -12%, rgba(129, 140, 248, 0.24), transparent 62%),
    linear-gradient(172deg, #eff1ff 0%, #e9ecfd 62%, #e3e7fb 100%);
}

.guardian-page.mode-youth .g-logo {
  color: #1a1d47;
  background: linear-gradient(145deg, #d7dcff 0%, #a5b4fc 52%, #818cf8 100%);
}

.guardian-page.mode-support {
  --g-accent: #7a3fbb;
  --g-page-bg:
    radial-gradient(90% 46% at 50% -12%, rgba(196, 155, 255, 0.24), transparent 62%),
    linear-gradient(172deg, #f5eefd 0%, #efe6fb 62%, #e9dff9 100%);
}

.guardian-page.mode-support .g-logo {
  color: #2c1546;
  background: linear-gradient(145deg, #eadcff 0%, #c9a6ff 52%, #a974f0 100%);
}

/* 守护模式在深色外观下的背景：恢复原深色渐变，避免浅色底在深色壳里突兀 */
body.ios-dark .guardian-page.mode-child {
  --g-accent: #d9772f;
  --g-page-bg:
    radial-gradient(90% 46% at 50% -12%, rgba(255, 178, 102, 0.34), transparent 62%),
    linear-gradient(172deg, #3a2414 0%, #2a1a0f 62%, #1d120a 100%);
}

body.ios-dark .guardian-page.mode-youth {
  --g-accent: #5b6bd6;
  --g-page-bg:
    radial-gradient(90% 46% at 50% -12%, rgba(129, 140, 248, 0.32), transparent 62%),
    linear-gradient(172deg, #171a3a 0%, #11132a 62%, #0b0d1d 100%);
}

body.ios-dark .guardian-page.mode-support {
  --g-accent: #9a5cd6;
  --g-page-bg:
    radial-gradient(90% 46% at 50% -12%, rgba(196, 155, 255, 0.3), transparent 62%),
    linear-gradient(172deg, #2a1836 0%, #1f1129 62%, #140b1c 100%);
}

/* 高对比模式：无障碍优先，两种外观都保持纯黑底白字 */
.guardian-page.contrast {
  --g-page-bg: none;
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
  color: var(--g-ink-3);
}

.g-status {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--g-space-2xs) var(--g-space-sm);
  font-size: 15px;
  color: var(--g-ink-2);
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
  color: var(--g-ink-3);
}

.g-summary {
  width: 100%;
  font-size: 17px;
  line-height: 1.5;
  color: var(--g-ink);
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
  gap: 14px;
  margin-top: var(--g-space-xs);
}

/* 3D 舞台：固定宽高比，保证 canvas 不变形 */
.g-stage-3d {
  width: min(340px, 82vw);
  aspect-ratio: 1 / 1;
  min-height: 240px;
}

/* 呼救红色告警环、离线降饱和（不新增动画，遵守 prefers-reduced-motion） */
.g-stage.is-alert :deep(canvas) {
  filter: drop-shadow(0 0 16px rgba(207, 63, 82, 0.8));
}

/* 全息舞台：固定宽高比，保证任何断点下光环不变成椭圆 */
.g-stage-holo {
  width: min(390px, 46vw);
  aspect-ratio: 1 / 1;
  min-height: 240px;
}

/* 形象贴着舞台地面站，给上方光环留出呼吸空间；下缘渐隐，像全息投影 */
.g-stage-avatar {
  width: 100%;
  height: 100%;
  -webkit-mask-image: linear-gradient(180deg, #000 80%, rgba(0, 0, 0, 0.55) 91%, transparent 100%);
  mask-image: linear-gradient(180deg, #000 80%, rgba(0, 0, 0, 0.55) 91%, transparent 100%);
}

/* 图片方案按统一构图出图（人物高 86%、脚底 94%），再叠渐隐会把鞋子吃掉，所以不遮罩 */
.g-stage-avatar.is-image {
  -webkit-mask-image: none;
  mask-image: none;
}

/* 方案切换：浮在状态文字下方，不占舞台高度 */
.g-stage-switch {
  margin-top: -4px;
}

/* 状态映射：呼救红色告警光、离线降饱和（动画本身遵守 prefers-reduced-motion） */
.g-stage.is-alert :deep(svg) {
  filter: drop-shadow(0 0 18px rgba(239, 108, 126, 0.85));
}

.g-stage.is-offline :deep(svg),
.g-stage.is-offline :deep(.dh-figure-img) {
  filter: grayscale(0.72) opacity(0.66);
}

.g-state {
  margin: 0;
  padding: 5px 16px;
  border-radius: 999px;
  font-size: 15px;
  letter-spacing: 0.05em;
  color: var(--g-ink-2);
  background: var(--g-glass);
  border: 1px solid var(--g-line);
  box-shadow: inset 0 1px 0 var(--g-glass-2);
  backdrop-filter: blur(8px);
}

/* 语音气泡：磨砂玻璃 + 上方小尖角，视觉上接住舞台上的人物 */
.g-bubble {
  position: relative;
  width: 100%;
  max-width: var(--g-content-max);
  min-height: 3.2em;
  margin: 0;
  padding: 18px 28px;
  border-radius: 22px;
  border: 1px solid var(--g-bubble-line);
  background: linear-gradient(180deg, var(--g-bubble-a), var(--g-bubble-b));
  backdrop-filter: blur(18px) saturate(1.15);
  color: var(--g-bubble-ink);
  font-size: 26px;
  line-height: 1.55;
  letter-spacing: 0.01em;
  text-align: center;
  text-wrap: pretty;
  box-shadow:
    var(--g-shadow),
    inset 0 1px 0 var(--g-glass-2);
}

.g-bubble::before {
  content: '';
  position: absolute;
  top: -8px;
  left: 50%;
  width: 15px;
  height: 15px;
  transform: translateX(-50%) rotate(45deg);
  border-left: 1px solid var(--g-bubble-line);
  border-top: 1px solid var(--g-bubble-line);
  background: var(--g-bubble-tail);
}

.guardian-page.contrast .g-bubble {
  background: #ffffff;
  color: #000000;
  outline: 3px solid #ffd54a;
  backdrop-filter: none;
}

.guardian-page.contrast .g-bubble::before {
  display: none;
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
  border: 1px solid var(--g-line);
  background: var(--g-glass);
}

.g-twin-card h2 {
  margin: 0 0 var(--g-space-xs);
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--g-ink-3);
}

.g-twin-card p {
  margin: 0;
  font-size: 16px;
  line-height: 1.5;
  color: var(--g-ink);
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
  color: var(--g-ink-3);
}

.g-twin-meta {
  display: block;
  margin-top: var(--g-space-2xs);
  font-size: 12px;
  line-height: 1.5;
  color: var(--g-ink-3);
}

.g-twin-note {
  width: 100%;
  max-width: var(--g-content-max);
  margin: var(--g-space-sm) 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--g-ink-3);
}

.confirm-error {
  margin: 0 0 var(--g-space-sm);
  font-size: 13px;
  line-height: 1.5;
  color: #b3261e;
}

.g-mode-note {
  width: 100%;
  max-width: var(--g-content-max);
  margin: 0;
  padding: var(--g-space-sm) var(--g-space-md);
  border-radius: var(--app-radius-md);
  border: 1px solid rgba(176, 118, 26, 0.36);
  background: rgba(255, 211, 133, 0.3);
  color: #7a4a06;
  font-size: 15px;
  line-height: 1.5;
}

/* 深色外观：警示文案回到深色底上的提亮配色 */
body.ios-dark .confirm-error {
  color: #ffb4a3;
}

body.ios-dark .g-mode-note {
  border-color: rgba(255, 211, 133, 0.4);
  background: rgba(255, 211, 133, 0.14);
  color: #ffe6b8;
}

.g-key {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 168px;
  min-width: 44px;
  padding: 18px 16px;
  border-radius: 26px;
  border: 1px solid var(--k-line, var(--g-line-2));
  background:
    radial-gradient(120% 92% at 16% 0%, var(--k-sheen, rgba(45, 212, 191, 0.16)), transparent 60%),
    linear-gradient(168deg, var(--k-bg-a, var(--g-glass-2)), var(--k-bg-b, var(--g-glass)));
  color: var(--g-key-ink);
  font-family: inherit;
  text-align: center;
  cursor: pointer;
  backdrop-filter: blur(16px) saturate(1.2);
  box-shadow:
    var(--g-shadow-strong),
    inset 0 1px 0 var(--g-glass-2);
  transition: transform 0.24s ease, box-shadow 0.24s ease, border-color 0.24s ease;
}

/* 图二风格：圆角玻璃图标块，图标在上、文字在下 */
.g-key-icon {
  display: grid;
  place-items: center;
  width: 62px;
  height: 62px;
  margin-bottom: 6px;
  border-radius: 20px;
  background:
    radial-gradient(circle at 32% 26%, var(--k-orb, rgba(13, 148, 136, 0.26)), transparent 64%),
    var(--g-icon-bg);
  border: 1px solid var(--g-icon-line);
  box-shadow:
    0 0 24px -4px var(--k-orb, rgba(13, 148, 136, 0.26)),
    inset 0 1px 0 var(--g-glass-2);
}

.g-key-icon svg {
  width: 32px;
  height: 32px;
}

.g-key:active {
  transform: scale(0.985);
}

/* 悬停：轻微上浮 + 主色外发光，鼠标与触屏都能感知可点 */
@media (hover: hover) {
  .g-key:hover {
    border-color: var(--g-line-2);
    box-shadow:
      0 34px 64px -28px rgba(23, 57, 50, 0.45),
      0 0 34px -8px var(--k-orb, rgba(13, 148, 136, 0.26)),
      inset 0 1px 0 var(--g-glass-2);
  }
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
  letter-spacing: 0.01em;
}

.g-key-sub {
  font-size: 16px;
  line-height: 1.5;
  color: var(--g-key-ink-2);
  /* 折行时均衡分配，避免尾字（如「属」）独占一行的孤字 */
  text-wrap: balance;
  overflow-wrap: break-word;
}

/* 三键配色：浅色默认是「浅色主色块」，深色外观再换回玻璃夜光块 */
.g-key-med {
  --k-bg-a: #e6f8f3;
  --k-bg-b: #f7fffd;
  --k-orb: rgba(13, 148, 136, 0.24);
  --k-sheen: rgba(45, 212, 191, 0.2);
  --k-line: rgba(13, 148, 136, 0.28);
}

.g-key-sos {
  --k-bg-a: #fdeef0;
  --k-bg-b: #fff8f9;
  --k-orb: rgba(207, 63, 82, 0.22);
  --k-sheen: rgba(255, 120, 140, 0.16);
  --k-line: rgba(207, 63, 82, 0.32);
}

.g-key-sos.armed {
  animation: g-pulse 1.1s ease-in-out infinite;
}

.g-key-voice {
  --k-bg-a: #eaf4fd;
  --k-bg-b: #f7fbff;
  --k-orb: rgba(37, 120, 190, 0.22);
  --k-sheen: rgba(120, 200, 255, 0.2);
  --k-line: rgba(37, 120, 190, 0.26);
}

.g-key-voice.listening {
  --k-bg-a: #dceeff;
  --k-orb: rgba(37, 120, 190, 0.32);
  --k-line: rgba(37, 120, 190, 0.42);
}

/* 深色外观：恢复夜光玻璃质感（原值），并统一提亮悬停外的默认描边 */
body.ios-dark .g-key {
  --k-bg-a: rgba(255, 255, 255, 0.1);
  --k-bg-b: rgba(255, 255, 255, 0.03);
  --k-orb: rgba(150, 255, 235, 0.5);
  --k-sheen: rgba(150, 255, 235, 0.2);
  --k-line: rgba(190, 255, 240, 0.22);
}

body.ios-dark .g-key-med {
  --k-bg-a: rgba(20, 116, 104, 0.58);
  --k-bg-b: rgba(5, 32, 29, 0.8);
  --k-orb: rgba(88, 255, 224, 0.55);
  --k-sheen: rgba(120, 255, 230, 0.24);
  --k-line: rgba(150, 255, 235, 0.34);
}

body.ios-dark .g-key-sos {
  --k-bg-a: rgba(164, 42, 60, 0.58);
  --k-bg-b: rgba(44, 8, 16, 0.84);
  --k-orb: rgba(255, 120, 140, 0.6);
  --k-sheen: rgba(255, 140, 158, 0.24);
  --k-line: rgba(255, 190, 200, 0.36);
}

body.ios-dark .g-key-voice {
  --k-bg-a: rgba(30, 92, 148, 0.5);
  --k-bg-b: rgba(6, 22, 42, 0.82);
  --k-orb: rgba(120, 200, 255, 0.55);
  --k-sheen: rgba(150, 210, 255, 0.2);
  --k-line: rgba(180, 225, 255, 0.3);
}

body.ios-dark .g-key-voice.listening {
  --k-bg-a: rgba(38, 126, 190, 0.62);
  --k-orb: rgba(150, 225, 255, 0.7);
  --k-line: rgba(200, 240, 255, 0.48);
}

body.ios-dark .g-key:hover {
  border-color: rgba(255, 255, 255, 0.42);
  box-shadow:
    0 34px 64px -28px rgba(0, 0, 0, 0.95),
    0 0 34px -8px var(--k-orb, rgba(150, 255, 235, 0.5)),
    inset 0 1px 0 rgba(255, 255, 255, 0.3);
}

/* 语音条（图二底部条）：左声波频谱、中间提示、右麦克风按钮 */
.g-wave {
  display: flex;
  align-items: center;
  gap: 3px;
  height: 28px;
  flex: 0 0 auto;
}

.g-wave i {
  display: block;
  width: 3px;
  height: 7px;
  border-radius: 2px;
  background: linear-gradient(180deg, #3aa5dd, #1f7fb8);
  box-shadow: 0 0 8px rgba(31, 127, 184, 0.35);
  opacity: 0.9;
}

.listening .g-wave i {
  animation: g-wave 1s ease-in-out infinite;
}

@keyframes g-wave {
  0%,
  100% {
    height: 6px;
  }
  50% {
    height: 24px;
  }
}

.g-voice-hint {
  flex: 1;
  min-width: 0;
  font-size: 16px;
  line-height: 1.4;
  text-align: left;
  color: var(--g-key-ink-2);
  overflow-wrap: break-word;
}

.g-mic {
  display: grid;
  place-items: center;
  width: 48px;
  height: 48px;
  flex: 0 0 auto;
  border-radius: 50%;
  background:
    radial-gradient(circle at 34% 28%, rgba(255, 255, 255, 0.72), transparent 62%),
    linear-gradient(160deg, rgba(120, 200, 255, 0.92), rgba(40, 110, 170, 0.85));
  border: 1px solid rgba(255, 255, 255, 0.66);
  box-shadow:
    0 0 20px -2px rgba(58, 146, 202, 0.5),
    inset 0 1px 0 rgba(255, 255, 255, 0.7);
  transition: box-shadow 0.24s ease, transform 0.24s ease;
}

.listening .g-mic {
  box-shadow:
    0 0 0 6px rgba(58, 146, 202, 0.16),
    0 0 26px 2px rgba(58, 146, 202, 0.55),
    inset 0 1px 0 rgba(255, 255, 255, 0.72);
}

/* 深色外观：声波与麦克风回到冷光提亮版本 */
body.ios-dark .g-wave i {
  background: linear-gradient(180deg, #d8f4ff, #7fd0ff);
  box-shadow: 0 0 8px rgba(140, 215, 255, 0.6);
}

body.ios-dark .g-mic {
  background:
    radial-gradient(circle at 34% 28%, rgba(255, 255, 255, 0.55), transparent 62%),
    linear-gradient(160deg, rgba(150, 225, 255, 0.5), rgba(40, 110, 170, 0.55));
  border-color: rgba(255, 255, 255, 0.38);
  box-shadow:
    0 0 20px -2px rgba(130, 210, 255, 0.55),
    inset 0 1px 0 rgba(255, 255, 255, 0.4);
}

body.ios-dark .listening .g-mic {
  box-shadow:
    0 0 0 6px rgba(130, 210, 255, 0.16),
    0 0 26px 2px rgba(130, 210, 255, 0.7),
    inset 0 1px 0 rgba(255, 255, 255, 0.45);
}

.g-mic svg {
  width: 23px;
  height: 23px;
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
  .g-key-sos.armed,
  .g-hero .g-key,
  .listening .g-wave i {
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
  border: 1px solid var(--g-line-2);
  background: var(--g-glass);
  color: var(--g-ink);
  font-family: inherit;
  font-size: 16px;
  cursor: pointer;
}

.g-tools button:hover {
  background: var(--g-glass-2);
}

.g-tools-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  min-width: 44px;
  padding: var(--g-space-sm) var(--g-space-lg);
  border-radius: var(--app-radius-md);
  border: 1px solid var(--g-line-2);
  background: var(--g-glass);
  color: var(--g-ink);
  font-size: 16px;
  text-decoration: none;
}

.g-tools-link:hover {
  background: var(--g-glass-2);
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
  background: var(--g-scrim);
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

/* 英雄区：数字人居中站在全息台上，三个主键环绕悬浮（参考视频的「环绕数字人」排布） */
.g-hero {
  position: relative;
  width: 100%;
  max-width: 1000px;
  min-height: clamp(560px, 70vh, 740px);
}

/* 舞台绝对居中，腾出四周让三键环绕分布 */
.g-hero .g-stage {
  position: absolute;
  left: 50%;
  top: 47%;
  z-index: 1;
  margin-top: 0;
  transform: translate(-50%, -50%);
}

/* 键位层透明覆盖，按钮各自绝对定位；层本身不拦截舞台 */
.g-hero .g-actions {
  position: absolute;
  inset: 0;
  z-index: 2;
  display: block;
  pointer-events: none;
}

.g-hero .g-key {
  position: absolute;
  width: min(222px, 23%);
  min-height: 176px;
  pointer-events: auto;
  animation: g-float 6.4s ease-in-out infinite;
}

/* 左右两块微微向内转，像围在人物身边，而不是贴在屏幕上 */
.g-hero .g-key-med {
  left: 0;
  top: 20%;
  transform: perspective(1000px) rotateY(9deg);
}

.g-hero .g-key-sos {
  right: 0;
  top: 20%;
  transform: perspective(1000px) rotateY(-9deg);
  animation-delay: 0.9s;
}

.g-hero .g-key-voice {
  left: 0;
  right: 0;
  bottom: 0;
  width: min(520px, 72%);
  min-height: 74px;
  margin: 0 auto;
  flex-direction: row;
  align-items: center;
  justify-content: flex-start;
  gap: var(--g-space-sm);
  padding: 12px 14px 12px var(--g-space-lg);
  animation-delay: 1.7s;
}

@media (hover: hover) {
  .g-hero .g-key-med:hover,
  .g-hero .g-key-sos:hover {
    transform: perspective(1000px) rotateY(0deg) translateY(-8px);
  }
}

/* 上下浮动：用 translate 而非 transform，避免与 :active 的 scale 冲突 */
@keyframes g-float {
  0%,
  100% {
    translate: 0 0;
  }
  50% {
    translate: 0 -12px;
  }
}

/* 响应式断点：桌面（>1024）→ 平板横（≤1024）→ 平板竖（≤900）→ 手机（≤720）→ 小屏（≤480） */
@media (max-width: 1024px) {
  .guardian-page {
    gap: var(--g-space-md);
  }

  .g-stage-holo {
    width: min(380px, 48vw);
  }

  /* 键位收窄，避免挤压居中的数字人 */
  .g-hero .g-key {
    width: min(214px, 25%);
  }

  .g-hero .g-key-voice {
    width: min(470px, 78%);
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

  .g-stage-holo {
    width: min(360px, 58vw);
  }
}

@media (max-width: 720px) {
  /* 窄屏回落为纵向堆叠：悬浮环绕会遮挡 3D 模型且热区过挤 */
  .g-hero {
    min-height: 0;
  }

  .g-hero .g-stage {
    position: static;
    transform: none;
  }

  .g-hero .g-actions {
    position: static;
    display: grid;
    grid-template-columns: 1fr;
    gap: var(--g-space-sm);
    pointer-events: auto;
  }

  .g-hero .g-key {
    position: static;
    width: auto;
    min-height: 124px;
    box-shadow: none;
    animation: none;
    transform: none;
  }

  /* 窄屏语音条保持单行，避免堆叠后过高 */
  .g-hero .g-key-voice {
    min-height: 64px;
    flex-direction: row;
  }

  .g-stage-holo {
    width: min(330px, 82vw);
  }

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

  .g-stage-avatar {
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

  .g-stage-avatar {
    width: min(380px, 82vw);
  }
}
</style>
