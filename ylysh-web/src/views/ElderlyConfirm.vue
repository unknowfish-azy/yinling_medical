<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getPendingRecord, confirmVoice, confirmVoiceText, undoVoiceConfirm } from '../api/record'
import { verifyEvidence } from '../api/evidence'
import { broadcastAvatar } from '../api/avatar'
import { getElderFamily, getTodayPlans, getFamilyReminder, ackFamilyReminder } from '../api/elder'
import {
  getNurseContext,
  nurseChat,
  snoozeNurseReminder,
  skipNurseReminder,
  followUpNurse,
  nurseFeedback,
  getElderMessages
} from '../api/elderNurse'
import { triggerSos } from '../api/emergency'
import { getLatestCheckin, getMyBindCode, submitCheckin } from '../api/care'
import { startRecording } from '../utils/recorder'
import { realignLipSync, simulateLipSync, startLipSync, stopLipSync } from '../composables/useLipSync'
import { splitSentences } from '../composables/useSpeechQueue'
import { playBrowserSpeech } from '../utils/browserSpeech'
import {
  blobToDataUrl,
  dataUrlToBlob,
  getOfflineQueue,
  offlineQueueSize,
  queueOfflineConfirm,
  removeOfflineConfirm
} from '../utils/offlineConfirm'
import {
  buildEmergencyDialTargets,
  cacheFamilyContacts,
  getCachedFamilyContacts,
  getOfflineSosQueue,
  offlineSosSize,
  queueOfflineSos,
  removeOfflineSos,
  toBackendDateTime
} from '../utils/offlineSos'
import { clearElderAuth, getElderUser } from '../utils/auth'
import { isMedicationNegation, isMedicationQuestion } from '../utils/nurseText'
import { loadVoices, pickBestVoice } from '../utils/voicePicker'
import ElderLocationCard from '../components/ElderLocationCard.vue'
// 数字伙伴：全息舞台 + 数字人形象（方案 A/B 可一键切换）
import HoloStage from '../components/HoloStage.vue'
import DigitalHumanFigure from '../components/DigitalHumanFigure.vue'
import DigitalHumanSwitcher from '../components/DigitalHumanSwitcher.vue'

const router = useRouter()
// 当前登录的老人（老人端账号登录后缓存）
const elderUser = getElderUser()
const elderName = elderUser?.name || '老人'
const elderId = elderUser?.id ?? null

// 家属主动提醒：数字健康助手朗读，老人点「我知道了」后家属端收到回执
const familyReminder = ref(null)
const reminderBusy = ref(false)
let reminderTimer = null

async function loadFamilyReminder() {
  try {
    const data = await getFamilyReminder()
    const next = data && data.id ? data : null
    const isNew = next && (!familyReminder.value || familyReminder.value.id !== next.id)
    familyReminder.value = next
    if (isNew) {
      // 只在出现新提醒时播报一次，轮询到同一条不重复打断老人
      broadcast('custom', `家人${next.familyName || ''}提醒您：${next.content}`)
    }
  } catch {
    // 网络波动时保留上一条，等下一轮轮询
  }
}

function speakFamilyReminder() {
  if (!familyReminder.value) return
  broadcast('custom', `家人${familyReminder.value.familyName || ''}提醒您：${familyReminder.value.content}`)
}

async function ackReminder() {
  if (!familyReminder.value || reminderBusy.value) return
  reminderBusy.value = true
  try {
    await ackFamilyReminder(familyReminder.value.id)
    familyReminder.value = null
    ElMessage.success('已经告诉家人您知道了')
  } catch {
    ElMessage.warning('确认失败，请再试一次')
  } finally {
    reminderBusy.value = false
  }
}

// 适老化设置：字号三档 + 高对比，保存在本地，下次进入自动生效
const FONT_STEPS = [
  { key: 'normal', label: '字号 标准' },
  { key: 'large', label: '字号 大' },
  { key: 'xlarge', label: '字号 特大' }
]
const fontStep = ref(Number(localStorage.getItem('elder-font-step') || 0) || 0)
const highContrast = ref(localStorage.getItem('elder-contrast') === '1')
// 语音播报开关：默认开启，关闭后不再自动播报，仍可手动点「播放语音提醒」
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
  if (voiceOn.value) {
    speak('语音播报已开启')
  } else if ('speechSynthesis' in window) {
    window.speechSynthesis.cancel()
  }
}

const medicineName = ref('—')
const medicineDose = ref('')
const remindTime = ref('--:--')
const pendingId = ref(null)

const holding = ref(false)
const processing = ref(false)
const confirmed = ref(false)
// 语音确认失败后的兜底入口：重试录音 / 改用文字确认
const fallbackVisible = ref(false)
const transcript = ref('')
const confirmedAt = ref('')
const evidenceType = ref('')
// 撤销窗口：确认后 2 分钟内可撤销，倒计时结束自动隐藏入口
const undoRemaining = ref(0)
const undoing = ref(false)
let undoTimer = null

// 数字人播报
const avatarText = ref('')
const avatarProvider = ref('本地语音播报')
const avatarBusy = ref(false)
const avatarSpeaking = ref(false)
// 数字人情绪/动作状态：idle 待机 / talking 播报 / listening 聆听 / comfort 安抚
const avatarMood = ref('idle')
// 打字机字幕
const displayText = ref('')
const avatarHistory = ref([])
let avatarAudio = null
let typeTimer = null
let pendingTimer = null

// 守护家属（亲人头像）
const family = ref([])
const familyLoading = ref(true)

// 今日用药时间轴：让老人一眼看清今天还剩几次药
const todayPlans = ref([])
const todaySummary = ref({ total: 0, taken: 0, remaining: 0 })
const todayLoading = ref(true)

// 报平安与家属绑定码：老人一键打卡，子女实时收到
const bindCode = ref('')
const checkinBusy = ref(false)
const todayCheckin = ref(null)

async function loadElderCare() {
  try {
    const [code, latest] = await Promise.all([getMyBindCode(), getLatestCheckin()])
    bindCode.value = code?.bindCode || ''
    const now = new Date()
    const today = `${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
    todayCheckin.value = latest?.createdAt?.startsWith(today) ? latest : null
  } catch {
    // 老人端弱网时不阻塞主流程
  }
}

async function doCheckin(mood) {
  if (checkinBusy.value) return
  checkinBusy.value = true
  try {
    todayCheckin.value = await submitCheckin(mood)
    const text = mood === 'unwell'
      ? '已经告诉家人您不舒服了，他们会尽快联系您'
      : '已经告诉家人您现在的状态了'
    ElMessage.success(text)
    if (voiceOn.value) speak(text)
  } catch {
    ElMessage.warning('暂时没能告诉家人，请稍后再点一次')
  } finally {
    checkinBusy.value = false
  }
}

// 数字健康助手：情境、对话、亲情留言与满意度
const nurseContext = ref(null)
const nurseMessages = ref([])
const chatInput = ref('')
const chatLog = ref([])
// 最新一条护士回复已在顶部气泡展示，列表里不再重复
const visibleChatLog = computed(() => {
  const list = chatLog.value
  if (!list.length) return []
  const last = list[list.length - 1]
  if (last.role === 'nurse' && last.text === avatarText.value) return list.slice(0, -1)
  return list
})
const chatBusy = ref(false)
const lastInteractionId = ref(null)
const rated = ref(false)
const nurseActionBusy = ref(false)
const followUpDone = ref(false)
const followUpText = ref('')
const sessionId = `elder-${elderId || 'unknown'}-${Date.now()}`
let idleTimer = null
let wakeLock = null

// 数字健康助手语音输入：独立于"我吃药了"的语音指令，避免两套识别互相抢占麦克风
let chatRecognition = null
let chatResumeTimer = null
const chatListening = ref(false)
const chatVoiceSupported = computed(() => speechSupported)

const nurseQuick = computed(
  () =>
    nurseContext.value?.suggestions || [
      { label: '我吃药了吗', command: '我吃药了吗' },
      { label: '下一顿什么时候', command: '下一顿什么时候' },
      { label: '我不舒服', command: '我有点不舒服' },
      { label: '帮我叫家人', command: '帮我叫家人' }
    ]
)

// 离线打卡：断网时先存本地，联网后自动补传
const online = ref(typeof navigator === 'undefined' ? true : navigator.onLine)

// navigator.onLine 在部分 WebView / 明文 HTTP 环境会误报离线，改为以后端可达性为准
function setOnline(value) {
  const wasOnline = online.value
  online.value = value
  if (value && !wasOnline) {
    flushOfflineQueue()
    flushOfflineSosQueue()
  }
}

async function probeConnectivity() {
  try {
    await getLatestCheckin()
    setOnline(true)
    return true
  } catch (error) {
    // 服务端有响应（401/500 等）说明网络本身可达，只有无响应才是断网
    if (error?.response) {
      setOnline(true)
      return true
    }
    setOnline(false)
    return false
  }
}

const offlineCount = ref(offlineQueueSize())
let flushing = false
let flushTimer = null

// 到点全屏强提醒：支持「稍后 5 分钟再提醒」
const remindOpen = ref(false)
let snoozeTimer = null
let snoozeUntil = 0
// 「先关掉提醒」后的静默期：轮询不会立刻再把全屏弹窗顶回来
let remindDismissUntil = 0
// 重新演示时先不弹全屏提醒，避免挡住操作
let suppressRemindOnce = false

const moodText = computed(
  () =>
    ({
      idle: '待机中 · 随时为您服务',
      talking: '正在为您播报',
      listening: '正在聆听您说话',
      comfort: '安抚模式 · 已通知家人'
    })[avatarMood.value]
)

const typing = computed(() => displayText.value.length < avatarText.value.length)

// 服药证据链：拍照 + 语音双因子
const photoInput = ref(null)
const photoBlob = ref(null)
const photoPreview = ref('')
const verifyResult = ref(null)
const verifyLoading = ref(false)

// SOS 紧急呼叫
const sosSending = ref(false)

// 表情映射（图一）：把助手情绪/播报状态映射到数字伙伴的表情
const nurseExpression = computed(() => {
  if (sosSending.value) return 'alert'
  if (avatarMood.value === 'comfort') return 'smileTeeth'
  if (avatarSpeaking.value || avatarMood.value === 'talking') return 'smile'
  if (avatarMood.value === 'listening' || chatListening.value) return 'neutral'
  return 'resting'
})

// 快捷指令环绕数字人：左右两列交替、逐行下移（图二环绕面板）
function chipStyle(index) {
  const left = index % 2 === 0
  const row = Math.floor(index / 2)
  return left
    ? { left: '0', top: 16 + row * 30 + '%' }
    : { right: '0', top: 16 + row * 30 + '%' }
}
// SOS 确认框打开期间暂停到点提醒，避免全屏提醒层重新盖住确认框
const sosConfirming = ref(false)
const lastSosAt = ref('')
// 离线兜底：断网时优先引导直接拨号，同时把呼救记录在本机，联网后自动补发
const offlineSosOpen = ref(false)
const offlineSosQueued = ref(false)
const offlineSosContacts = ref([])
const offlineSosCount = ref(offlineSosSize())
const offlineSosFamilyTargets = computed(() =>
  offlineSosContacts.value.filter((item) => item.kind === 'family')
)
let flushingSos = false

// 一键打卡：点一下自动录音，倒计时结束自动提交
const countdown = ref(0)
let countdownTimer = null

let recorder = null

// 浏览器语音指令：持续监听「我吃药了」，命中后直接确认，无需按住按钮
const SpeechRecognition =
  typeof window !== 'undefined' ? window.SpeechRecognition || window.webkitSpeechRecognition : null
const speechSupported = Boolean(SpeechRecognition)
// P0-1：浏览器只在安全上下文（HTTPS/localhost）开放麦克风，HTTP 下需明确告知家属改用 HTTPS
const insecureContext = typeof window !== 'undefined' && !window.isSecureContext
const SPEECH_CONFIRM_PATTERN = /(吃|服)(药|用)?(了|过|完|啦)/
const speechListening = ref(false)
const speechHint = ref('可直接说「我吃药了」，听到后自动打卡')
const speechText = ref('')
let speechRecognition = null
let speechRestartTimer = null
let speechPaused = false

const reminderText = computed(
  () =>
    `${elderName}，现在该吃药了。${medicineName.value}，${medicineDose.value}，请按时服用。`
)

/** 上一顿已经确认过，但来了新一顿提醒：清掉成功态，避免老人端一直停在「已确认」 */
function clearConfirmedState() {
  confirmed.value = false
  confirmedAt.value = ''
  transcript.value = ''
  evidenceType.value = ''
  fallbackVisible.value = false
  holding.value = false
  followUpDone.value = false
  followUpText.value = ''
  rated.value = false
  stopUndoTimer()
}

/** 生成幂等键：同一笔打卡的重复提交/离线补传共用同一个键 */
function newIdempotencyKey() {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `${Date.now()}-${Math.random().toString(16).slice(2, 10)}`
}

function stopUndoTimer() {
  if (undoTimer) {
    window.clearInterval(undoTimer)
    undoTimer = null
  }
  undoRemaining.value = 0
}

function startUndoTimer() {
  stopUndoTimer()
  undoRemaining.value = 120
  undoTimer = window.setInterval(() => {
    undoRemaining.value -= 1
    if (undoRemaining.value <= 0) stopUndoTimer()
  }, 1000)
}

/** 撤销刚才的确认：服务端只接受 2 分钟内且未被核验的记录，重复调用结果一致 */
async function undoConfirm() {
  if (!pendingId.value || undoing.value) return
  undoing.value = true
  try {
    const body = await undoVoiceConfirm(pendingId.value)
    if (body.code === 0) {
      stopUndoTimer()
      confirmed.value = false
      confirmedAt.value = ''
      transcript.value = ''
      evidenceType.value = ''
      followUpDone.value = false
      followUpText.value = ''
      ElMessage.success('已撤销，可以重新打卡')
      await loadPending(true)
      resumeSpeech()
      return
    }
    ElMessage.warning(body.message || '撤销失败，请联系家属协助处理')
  } catch (error) {
    ElMessage.warning(error?.friendlyMessage || '撤销失败，请检查网络后重试')
  } finally {
    undoing.value = false
  }
}

/**
 * 加载该老人最近一条"待确认"的语音记录，没有则不展示具体药品。
 * 老人端通常整日不关，因此定时轮询时若发现新一顿提醒，需要重置上一顿的成功态。
 */
async function loadPending(silent = false) {
  try {
    const pending = await getPendingRecord(silent)
    if (!pending) {
      // 已确认的记录仍要保留 id，供服药后随访使用；只有从未加载到提醒时才清空
      if (!confirmed.value) pendingId.value = null
      return
    }
    const isNew = pending.id !== pendingId.value
    pendingId.value = pending.id
    medicineName.value = pending.medicineName || '—'
    medicineDose.value = pending.dosage ? `${pending.dosage} · 口服` : '按医嘱服用'
    remindTime.value = pending.remindTime ? pending.remindTime.slice(0, 5) : '--:--'
    if (confirmed.value && isNew) {
      clearConfirmedState()
    }
    // 新一顿提醒到达时重新挂上无操作提醒，并清掉上一顿的稍后/关闭静默
    if (isNew) {
      snoozeUntil = 0
      remindDismissUntil = 0
      resetIdleTimer()
    }
    maybeOpenReminder()
    if (!remindOpen.value) maybeAutoStartSpeech()
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  }
}

/** 加载今日用药时间轴，确认服药后刷新状态 */
async function loadTodayPlans() {
  todayLoading.value = true
  try {
    const data = await getTodayPlans()
    todayPlans.value = Array.isArray(data.items) ? data.items : []
    todaySummary.value = {
      total: Number(data.total) || 0,
      taken: Number(data.taken) || 0,
      remaining: Number(data.remaining) || 0
    }
  } catch {
    todayPlans.value = []
  } finally {
    todayLoading.value = false
  }
}

/** 加载数字健康助手情境与亲情留言；首屏不主动发声，避免打扰老人 */
async function loadNurse() {
  try {
    const [contextData, messageData] = await Promise.all([
      getNurseContext(),
      getElderMessages().catch(() => ({ items: [] }))
    ])
    nurseContext.value = contextData || null
    nurseMessages.value = messageData?.items || []
    if (!avatarText.value && contextData?.greeting) {
      avatarText.value = contextData.greeting
      displayText.value = contextData.greeting
    }
  } catch {
    nurseContext.value = null
  }
}

/** 对话后只刷新情境，不重复拉取留言（避免反复标记已读） */
async function refreshNurseContext() {
  try {
    nurseContext.value = await getNurseContext()
  } catch {
    // 静默失败，保留上一屏内容
  }
}

/** 和数字健康助手对话：先显示原话，再显示回复并朗读 */
async function sendNurseChat(text) {
  const content = (typeof text === 'string' ? text : chatInput.value).trim()
  if (!content || chatBusy.value) return
  // 「我吃药了」优先按打卡处理；明确说「没吃药 / 忘记吃 / 漏服」走确认接口，
  // 由后端否定词分支生成家属预警；带“吗/么”的疑问句才去查询，避免把反馈当查询。
  const negation = isMedicationNegation(content)
  if (negation && pendingId.value) {
    chatInput.value = ''
    await confirmByText(content)
    return
  }
  const isQuestion = isMedicationQuestion(content)
  if (!isQuestion && !negation && SPEECH_CONFIRM_PATTERN.test(content) && pendingId.value) {
    chatInput.value = ''
    await confirmByText(content)
    return
  }
  chatInput.value = ''
  chatBusy.value = true
  rated.value = false
  chatLog.value = [...chatLog.value, { role: 'user', text: content }].slice(-6)
  try {
    const data = await nurseChat(content, sessionId)
    const reply = data.reply || '我在听，您慢慢说。'
    chatLog.value = [...chatLog.value, { role: 'nurse', text: reply }].slice(-6)
    lastInteractionId.value = data.interactionId || null
    await broadcast('custom', reply)
    if (data.escalateLevel && data.escalateLevel !== 'none') {
      avatarMood.value = 'comfort'
      ElMessage({ type: 'warning', duration: 5000, message: '已经帮您通知家属，请先坐下休息' })
    }
    await Promise.all([refreshNurseContext(), loadTodayPlans(), loadPending()])
  } catch {
    chatLog.value = [...chatLog.value, { role: 'nurse', text: '我没听清，您再说一次好吗？' }].slice(-6)
    ElMessage.warning('数字健康助手暂时没听清，请再说一次')
  } finally {
    chatBusy.value = false
  }
}

/** 语音输入：说一句话自动转成文字并发送给数字健康助手 */
function startChatVoice() {
  if (!speechSupported || chatListening.value || chatBusy.value) return
  if (holding.value) {
    ElMessage.info('正在录音打卡，请稍候再说话')
    return
  }
  // 暂停"我吃药了"的常驻识别，避免同一句话被提交两次
  stopSpeechRecognition()
  stopSpeech()
  stopAvatarAudio()

  if (!chatRecognition) {
    chatRecognition = new SpeechRecognition()
    chatRecognition.lang = 'zh-CN'
    chatRecognition.continuous = false
    chatRecognition.interimResults = true
    chatRecognition.onresult = (event) => {
      let finalText = ''
      let interimText = ''
      for (let i = event.resultIndex; i < event.results.length; i += 1) {
        const transcript = event.results[i][0]?.transcript || ''
        if (event.results[i].isFinal) {
          finalText += transcript
        } else {
          interimText += transcript
        }
      }
      if (finalText.trim()) {
        chatInput.value = finalText.trim()
        chatListening.value = false
        sendNurseChat(chatInput.value)
        return
      }
      if (interimText.trim()) {
        chatInput.value = interimText.trim()
      }
    }
    chatRecognition.onerror = (event) => {
      chatListening.value = false
      if (event.error === 'not-allowed' || event.error === 'service-not-allowed') {
        ElMessage.warning('浏览器未授权麦克风，请允许后重试')
      }
    }
    chatRecognition.onend = () => {
      chatListening.value = false
      // 说完后恢复原来的确认语音监听，保证"我吃药了"仍可直接说
      if (chatResumeTimer) window.clearTimeout(chatResumeTimer)
      chatResumeTimer = window.setTimeout(() => {
        chatResumeTimer = null
        if (!confirmed.value && pendingId.value && !speechListening.value) {
          speechPaused = false
          startSpeechRecognition()
        }
      }, 2500)
    }
  }

  try {
    chatRecognition.start()
    chatListening.value = true
  } catch {
    chatListening.value = false
    ElMessage.warning('麦克风暂时不可用，请稍后再试')
  }
}

function stopChatVoice() {
  if (chatRecognition) {
    try {
      chatRecognition.stop()
    } catch {
      // 已停止
    }
  }
  chatListening.value = false
}

function toggleChatVoice() {
  if (chatListening.value) {
    stopChatVoice()
    return
  }
  startChatVoice()
}

/** 朗读家人留言 */
function listenMessage(item) {
  if (!item) return
  const text = `家人${item.familyName || ''}给您留言：${item.content}`
  broadcast('custom', text)
}

/** 延后提醒：同步后端，超时规则从延后截止时间重新计算 */
async function nurseSnooze(minutes = 10) {
  if (!pendingId.value || nurseActionBusy.value) {
    ElMessage.info('现在没有待确认的提醒')
    return
  }
  nurseActionBusy.value = true
  try {
    const data = await snoozeNurseReminder(pendingId.value, minutes)
    remindOpen.value = false
    stopSpeech()
    ElMessage.success(data.message || `好的，${minutes} 分钟后再提醒您`)
    await Promise.all([refreshNurseContext(), loadTodayPlans()])
  } catch {
    ElMessage.warning('延后失败，请稍后再试')
  } finally {
    nurseActionBusy.value = false
  }
}

/** 主动跳过：记录原因并告知家属，不按漏服升级 */
async function nurseSkip() {
  if (!pendingId.value || nurseActionBusy.value) {
    ElMessage.info('现在没有待确认的提醒')
    return
  }
  try {
    await ElMessageBox.confirm('这顿先不吃吗？家人会看到这条记录。', '跳过本次用药', {
      confirmButtonText: '确认跳过',
      cancelButtonText: '再想想',
      type: 'warning'
    })
  } catch {
    return
  }
  nurseActionBusy.value = true
  try {
    await skipNurseReminder(pendingId.value, '老人主动跳过', newIdempotencyKey())
    remindOpen.value = false
    stopSpeech()
    ElMessage.success('已记录，家属会看到')
    await Promise.all([refreshNurseContext(), loadPending(), loadTodayPlans()])
  } catch {
    ElMessage.warning('操作失败，请稍后再试')
  } finally {
    nurseActionBusy.value = false
  }
}

/** 对话满意度：1 不满意 / 2 一般 / 3 满意 */
async function rateNurse(rating) {
  if (!lastInteractionId.value) return
  try {
    await nurseFeedback(lastInteractionId.value, rating)
    rated.value = true
    ElMessage.success('谢谢您的反馈')
  } catch {
    ElMessage.warning('反馈没有提交成功')
  }
}

/** 用药后随访：不舒服时后端会通知家属 */
async function submitFollowUp(uncomfortable) {
  followUpDone.value = true
  try {
    const data = await followUpNurse(pendingId.value, uncomfortable, uncomfortable ? '服药后不舒服' : '')
    followUpText.value = data.reply || '已记录'
    await broadcast('custom', followUpText.value)
    if (data.escalated) {
      ElMessage({ type: 'warning', duration: 5000, message: '已通知家属，请先休息' })
    }
  } catch {
    followUpText.value = '已记录，家属会看到'
  }
}

/** 90 秒无操作且仍有待确认提醒时，主动念一次；念完重新计时，老人一直没操作就会周期性提醒 */
function resetIdleTimer() {
  if (idleTimer) window.clearTimeout(idleTimer)
  idleTimer = window.setTimeout(() => {
    idleTimer = null
    if (!voiceOn.value || confirmed.value || remindOpen.value || !pendingId.value) return
    broadcast('remind')
    resetIdleTimer()
  }, 90000)
}

/** 老人端长时间停留时保持屏幕常亮（浏览器支持时生效） */
async function keepScreenAwake() {
  try {
    if ('wakeLock' in navigator) {
      wakeLock = await navigator.wakeLock.request('screen')
    }
  } catch {
    // 不支持或被拒绝时不影响主流程
  }
}

/** 打卡内容先落本地，联网后由 flushOfflineQueue 补传 */
function saveOffline(entry, tip = '网络不可用，已先保存在手机里，联网后自动补传') {
  const size = queueOfflineConfirm(entry)
  offlineCount.value = size
  ElMessage({ type: 'warning', duration: 5000, message: tip })
  clearCountdown()
  fallbackVisible.value = false
  if (!confirmed.value) resumeSpeech()
}

/** 把离线队列逐条补传；业务判定失败（如没听清）不再重试，避免死循环 */
async function flushOfflineQueue() {
  if (flushing) return
  const queue = getOfflineQueue()
  if (!queue.length) {
    offlineCount.value = 0
    return
  }
  flushing = true
  let success = 0
  try {
    for (const item of queue) {
      let body
      try {
        if (item.audioDataUrl) {
          const photo = item.photoDataUrl ? dataUrlToBlob(item.photoDataUrl) : null
          body = await confirmVoice(item.voiceRecordId, dataUrlToBlob(item.audioDataUrl), photo, true, item.idempotencyKey || '')
        } else {
          body = await confirmVoiceText(item.voiceRecordId, item.text, true, item.idempotencyKey || '')
        }
      } catch {
        // 仍然连不上服务器，保留队列下次再试
        break
      }
      if (body?.code === 0 || /已经确认/.test(body?.message || '')) {
        removeOfflineConfirm(item.id)
        success += 1
      } else {
        removeOfflineConfirm(item.id)
      }
    }
  } finally {
    flushing = false
    offlineCount.value = offlineQueueSize()
  }
  if (success) {
    ElMessage.success(`已自动补传 ${success} 条离线打卡`)
    await Promise.all([loadPending(), loadTodayPlans()])
  }
}

/** 在线状态变化：恢复联网立即补传；offline 事件只作参考，再用一次请求确认 */
function handleOnline() {
  setOnline(true)
}

async function handleOffline() {
  const reachable = await probeConnectivity()
  if (!reachable) {
    ElMessage({ type: 'warning', duration: 4000, message: '网络已断开，打卡和呼救会先保存在手机里' })
  }
}

/** 到点全屏强提醒：有未确认提醒且不在稍后提醒窗口内时自动弹出 */
function maybeOpenReminder() {
  // 全屏提醒层级高于页面内容，不能在 SOS 确认框打开时重新弹出，否则会遮住确认按钮
  if (!pendingId.value || confirmed.value || remindOpen.value || sosConfirming.value) return
  if (suppressRemindOnce) {
    suppressRemindOnce = false
    return
  }
  if (Date.now() < snoozeUntil) return
  // 老人主动关掉提醒后给他一段安静时间；90 秒无操作语音提醒仍会兜底
  if (Date.now() < remindDismissUntil) return
  stopSpeechRecognition()
  remindOpen.value = true
  speakReminder()
}

/** 稍后 5 分钟再提醒 */
function snoozeReminder() {
  remindOpen.value = false
  stopSpeech()
  snoozeUntil = Date.now() + 5 * 60 * 1000
  ElMessage.info('好的，5 分钟后再提醒您')
  resumeSpeech()
  if (snoozeTimer) window.clearTimeout(snoozeTimer)
  snoozeTimer = window.setTimeout(() => {
    snoozeTimer = null
    if (pendingId.value && !confirmed.value) {
      stopSpeechRecognition()
      remindOpen.value = true
      speakReminder()
    }
  }, 5 * 60 * 1000)
}

/** 弹窗里直接说「我吃了」：关闭弹窗并开始一键录音 */
function confirmFromReminder() {
  remindOpen.value = false
  stopSpeech()
  if (!holding.value && !processing.value) toggleRecord()
}

/** 关闭全屏提醒但页面保持可用；10 分钟内轮询不再自动弹回 */
function closeReminder() {
  remindOpen.value = false
  remindDismissUntil = Date.now() + 10 * 60 * 1000
  stopSpeech()
  resumeSpeech()
}

/** 关系字段兜底：历史数据中可能出现 ?? 或空值，统一显示为「家属」 */
function relationLabel(value) {
  const text = String(value || '').trim()
  if (!text || /^[?？]+$/.test(text)) return '家属'
  return text
}

/** 点家属头像一键拨号，比分 SOS 更轻量 */
async function callFamily(item) {
  const phone = String(item?.phone || '').trim()
  if (!phone) {
    ElMessage.warning('还没有登记家属电话，可点下方 SOS 紧急呼叫')
    return
  }
  try {
    await ElMessageBox.confirm(
      `拨打 ${item.nickname || '家人'}（${relationLabel(item.relation)}）的电话：${phone}`,
      '联系家人',
      { confirmButtonText: '拨打电话', cancelButtonText: '取消', type: 'info' }
    )
  } catch {
    return
  }
  window.location.href = `tel:${phone}`
}

/** 加载守护该老人的家属，用于亲人头像展示 */
async function loadFamily() {
  familyLoading.value = true
  try {
    family.value = await getElderFamily()
    cacheFamilyContacts(elderId, family.value)
  } catch (error) {
    // 断网时用上次缓存的电话兜底，离线 SOS 仍能直接拨号
    const cached = getCachedFamilyContacts(elderId)
    family.value = cached.length ? cached : []
  } finally {
    familyLoading.value = false
  }
}

/** 打字机字幕：逐字显示数字人播报内容 */
function typeText(text) {
  if (typeTimer) window.clearInterval(typeTimer)
  const full = text || ''
  let index = 0
  displayText.value = ''
  typeTimer = window.setInterval(() => {
    index += 1
    displayText.value = full.slice(0, index)
    if (index >= full.length) {
      window.clearInterval(typeTimer)
      typeTimer = null
    }
  }, 45)
}

/** 记录播报历史，仅保留最近 5 条 */
function pushHistory(type, text, provider) {
  avatarHistory.value.unshift({
    id: `${Date.now()}-${avatarHistory.value.length}`,
    type,
    text,
    provider,
    time: new Date().toLocaleTimeString('zh-CN', {
      hour: '2-digit',
      minute: '2-digit',
      hour12: false
    })
  })
  if (avatarHistory.value.length > 5) avatarHistory.value.length = 5
}

/** 每次朗读递增：cancel() 之后旧句子的 onend 仍会晚到，靠它认出旧句子 */
let speechToken = 0
/** 当前朗读的句子链：逐句接力，stop 时连下一句的定时器一起清掉 */
let speechChain = null

function speak(text) {
  if (!('speechSynthesis' in window)) {
    ElMessage.warning('当前浏览器不支持语音播放')
    return
  }
  window.speechSynthesis.cancel()
  speechChain?.stop()
  speechChain = null
  const token = ++speechToken
  // 老人端语速慢（0.85），一段提醒很容易超过 Chrome 单条语音 15 秒的截断线，
  // 按句拆开接力，才不会读到一半突然没声
  const sentences = splitSentences(text)
  if (!sentences.length) return
  const voice = pickBestVoice(loadVoices(), { lang: 'zh-CN' })
  // 老人端固定慢速 0.85：包络必须按同一语速排，否则声音越慢、嘴越跑在前面
  const speechRate = 0.85
  let chain
  chain = playBrowserSpeech(sentences, {
    gap: 160,
    // onend 偶发丢失时按语速估算上限兜底，避免嘴一直张着
    timeoutFor(sentence) {
      return Math.max(4000, (sentence.length * 210) / speechRate + 2500)
    },
    build(sentence) {
      const utterance = new SpeechSynthesisUtterance(sentence)
      utterance.lang = 'zh-CN'
      utterance.rate = speechRate
      utterance.pitch = 1
      if (voice) utterance.voice = voice
      // 字符级对时：把包络按「正在读第几个字」实时拉回，修掉累积漂移
      utterance.onboundary = (event) => {
        const index = Number(event?.charIndex)
        if (Number.isFinite(index)) realignLipSync(sentence, index)
      }
      return utterance
    },
    // 真正出声了才动嘴，同时把「说话」态打开：
    // 嘴的椭圆只在 avatarSpeaking 为真时渲染，少了这一步浏览器朗读是「有声无口型」
    onStart(sentence) {
      if (token !== speechToken) return
      avatarSpeaking.value = true
      simulateLipSync(sentence, { rate: speechRate })
    },
    onAllDone() {
      if (token !== speechToken) return
      speechChain = null
      avatarSpeaking.value = false
      stopLipSync()
      if (avatarMood.value === 'talking') avatarMood.value = 'idle'
    }
  })
  speechChain = chain
}

function speakReminder(force = false) {
  if (!force && !voiceOn.value) return
  speak(reminderText.value)
}

function stopSpeech() {
  speechToken += 1
  speechChain?.stop()
  speechChain = null
  if ('speechSynthesis' in window) window.speechSynthesis.cancel()
  avatarSpeaking.value = false
  stopLipSync()
}

/** 停止数字人音频并复位口型动画 */
function stopAvatarAudio() {
  if (avatarAudio) {
    avatarAudio.onended = null
    avatarAudio.onerror = null
    avatarAudio.pause()
    avatarAudio = null
  }
  avatarSpeaking.value = false
  stopLipSync()
  if (avatarMood.value === 'talking') avatarMood.value = 'idle'
}

/** 数字人播报：优先播放华为云 TTS 音频，失败时降级为浏览器语音 */
async function broadcast(type = 'remind', customText = '') {
  if (avatarBusy.value) return
  avatarBusy.value = true
  stopSpeech()
  stopAvatarAudio()
  avatarMood.value = type === 'comfort' ? 'comfort' : 'talking'
  try {
    const data = await broadcastAvatar(type, customText)
    avatarText.value = data.text || reminderText.value
    typeText(avatarText.value)
    if (data.audioBase64) {
      avatarAudio = new Audio(`data:${data.mime || 'audio/mpeg'};base64,${data.audioBase64}`)
      avatarSpeaking.value = true
      // 口型由这段音频的真实音量驱动：老人端最需要「看着像在跟她说话」
      startLipSync(avatarAudio, avatarText.value)
      // 音频放不出来（解码失败 / 被浏览器拦下）时，说的还是服务端那一句，
      // 不能因为播放失败就把话换成一句通用安慰
      const fallbackToLocal = () => {
        // 先把这段音频彻底摘掉：它还挂着的 onended 会把接下来浏览器朗读的口型一起抹掉
        if (avatarAudio) {
          avatarAudio.onended = null
          avatarAudio.onerror = null
          avatarAudio.pause?.()
          avatarAudio = null
        }
        avatarSpeaking.value = false
        stopLipSync()
        avatarProvider.value = '本地语音播报'
        speak(avatarText.value)
      }
      avatarAudio.onended = () => {
        avatarSpeaking.value = false
        stopLipSync()
        avatarMood.value = 'idle'
      }
      avatarAudio.onerror = fallbackToLocal
      try {
        await avatarAudio.play()
        avatarProvider.value = data.voice || '华为云 SIS 实时合成'
      } catch {
        // 自动播放被拒走的是 Promise rejection，不触发 onerror
        fallbackToLocal()
      }
    } else {
      speak(avatarText.value)
      avatarProvider.value = '本地语音播报'
      window.setTimeout(() => {
        avatarMood.value = 'idle'
      }, 2600)
    }
    pushHistory(type, avatarText.value, avatarProvider.value)
  } catch (error) {
    const text =
      type === 'comfort'
        ? '别着急，家属已经收到消息了。您先慢慢坐下，深呼吸。'
        : customText || reminderText.value
    avatarText.value = text
    typeText(text)
    speak(text)
    avatarProvider.value = '本地语音播报'
    pushHistory(type, text, avatarProvider.value)
    ElMessage.warning('数字人接口暂不可用，已切换本地语音')
  } finally {
    avatarBusy.value = false
  }
}

/** 图片压缩：最长边 1080px、JPEG 0.72，避免上传原图 */
function compressPhoto(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      const img = new Image()
      img.onload = () => {
        const scale = Math.min(1, 1080 / Math.max(img.width, img.height))
        const canvas = document.createElement('canvas')
        canvas.width = Math.round(img.width * scale)
        canvas.height = Math.round(img.height * scale)
        canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height)
        canvas.toBlob(
          (blob) =>
            blob
              ? resolve({ blob, preview: canvas.toDataURL('image/jpeg', 0.72) })
              : reject(new Error('图片处理失败')),
          'image/jpeg',
          0.72
        )
      }
      img.onerror = () => reject(new Error('图片读取失败'))
      img.src = reader.result
    }
    reader.onerror = () => reject(new Error('文件读取失败'))
    reader.readAsDataURL(file)
  })
}

async function onPhotoChange(event) {
  const file = event.target.files?.[0]
  // 清空 value，允许重新选择同一张照片
  event.target.value = ''
  if (!file) return
  try {
    const { blob, preview } = await compressPhoto(file)
    photoBlob.value = blob
    photoPreview.value = preview
    ElMessage.success('照片已留存，正在核对药品')
    runVerify(blob)
  } catch (error) {
    ElMessage.error(error?.message || '照片处理失败')
  }
}

/** 拍照后立即做 OCR 药品核验，把证据链从"吃没吃"升级为"吃对没有" */
async function runVerify(blob) {
  verifyResult.value = null
  if (!blob) return
  if (!pendingId.value) {
    verifyResult.value = {
      status: 'unverified',
      statusText: '未关联提醒',
      detail: '当前没有待确认的用药提醒，照片将在确认时一并提交给家属复核。',
      confidence: 0
    }
    return
  }
  verifyLoading.value = true
  try {
    const result = await verifyEvidence(pendingId.value, blob, true)
    verifyResult.value = result
    if (result.status === 'matched') {
      ElMessage.success('药品核对一致，可以语音确认了')
    } else if (result.status === 'mismatch') {
      ElMessage.warning('照片中的药名与计划不一致，请核对是否吃错药')
    } else if (result.status === 'uncertain') {
      ElMessage.warning('药名只识别到一部分，家属会再帮你复核')
    } else if (result.status === 'degraded') {
      ElMessage.info('云端识别暂不可用，照片已留存，家属可人工复核')
    }
  } catch (error) {
    verifyResult.value = {
      status: 'degraded',
      statusText: '核验未完成',
      detail: '照片已留存，但本次未能完成药品核对，家属可查看照片复核。',
      confidence: 0
    }
  } finally {
    verifyLoading.value = false
  }
}

function clearPhoto() {
  photoBlob.value = null
  photoPreview.value = ''
  verifyResult.value = null
  verifyLoading.value = false
}

function clearCountdown() {
  if (countdownTimer) {
    window.clearInterval(countdownTimer)
    countdownTimer = null
  }
  countdown.value = 0
}

/** 确认成功后的统一收尾：写入识别文本、停止监听、语音回执 */
function applyConfirmed(data) {
  transcript.value = data?.asrText || ''
  evidenceType.value = data?.evidenceType || 'voice'
  confirmed.value = true
  fallbackVisible.value = false
  remindOpen.value = false
  if (snoozeTimer) {
    window.clearTimeout(snoozeTimer)
    snoozeTimer = null
  }
  confirmedAt.value = new Date().toLocaleTimeString('zh-CN', {
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  })
  stopSpeechRecognition()
  startUndoTimer()
  speak('好的，已经帮您记录。今天的药记得按时吃，有不舒服再叫家里人。')
  loadTodayPlans()
}

/** 语音指令命中后直接提交识别文本，与录音确认共用后端判定逻辑 */
async function confirmByText(text) {
  if (!pendingId.value || processing.value || confirmed.value || holding.value) return
  processing.value = true
  speechHint.value = `听到「${text}」，正在确认…`
  const idempotencyKey = newIdempotencyKey()
  try {
    const body = await confirmVoiceText(pendingId.value, text, false, idempotencyKey)
    if (body.code === 0) {
      setOnline(true)
      applyConfirmed(body.data)
      return
    }
    speechHint.value = body.message || '没有听清，请再说一次「我吃药了」'
    fallbackVisible.value = true
    ElMessage({ type: 'warning', duration: 4000, message: speechHint.value })
  } catch (error) {
    if (!error?.response) {
      setOnline(false)
      saveOffline({ voiceRecordId: pendingId.value, text, idempotencyKey })
      speechHint.value = '网络异常，已保存在手机里，联网后自动补传'
    } else {
      speechHint.value = '网络异常，请稍后再说一次'
      fallbackVisible.value = true
    }
  } finally {
    processing.value = false
  }
}

/** 纯点击兜底：不依赖麦克风，直接按「我吃药了」提交，适配 HTTP/无麦克风场景 */
async function directConfirm() {
  if (processing.value || confirmed.value || holding.value) return
  if (!pendingId.value) {
    ElMessage.warning('当前没有待确认的用药提醒')
    return
  }
  fallbackVisible.value = false
  await confirmByText('我吃药了')
}

/** 重试录音：清空兜底提示，重新走一键打卡流程 */
function retryRecord() {
  if (processing.value) return
  fallbackVisible.value = false
  toggleRecord()
}

/** 改用文字确认：没听清时直接输入「我吃药了」，复用后端同一套判定逻辑 */
async function switchToTextConfirm() {
  if (processing.value) return
  let text = ''
  try {
    const { value } = await ElMessageBox.prompt(
      '没听清也没关系，直接输入「我吃药了」也能完成打卡',
      '改用文字确认',
      {
        confirmButtonText: '确认打卡',
        cancelButtonText: '取消',
        inputValue: '我吃药了',
        inputPlaceholder: '例如：我吃药了'
      }
    )
    text = (value || '').trim()
  } catch {
    return
  }
  if (!text) return
  fallbackVisible.value = false
  await confirmByText(text)
}

function scheduleSpeechRestart() {
  if (speechRestartTimer) return
  speechRestartTimer = window.setTimeout(() => {
    speechRestartTimer = null
    if (!speechPaused && !confirmed.value && pendingId.value) startSpeechRecognition()
  }, 600)
}

function startSpeechRecognition() {
  if (!speechSupported || speechListening.value || confirmed.value) return
  if (!pendingId.value) return

  if (!speechRecognition) {
    speechRecognition = new SpeechRecognition()
    speechRecognition.lang = 'zh-CN'
    speechRecognition.continuous = true
    speechRecognition.interimResults = false
    speechRecognition.onresult = (event) => {
      const result = event.results?.[event.results.length - 1]
      const text = (result?.[0]?.transcript || '').trim()
      if (!text) return
      speechText.value = text
      // 否定反馈也要走确认接口：后端会生成家属预警，而不是提示老人重说
      if (isMedicationNegation(text) || SPEECH_CONFIRM_PATTERN.test(text)) {
        confirmByText(text)
      } else {
        speechHint.value = `听到「${text}」，请说「我吃药了」`
      }
    }
    speechRecognition.onend = () => {
      speechListening.value = false
      if (!speechPaused && !confirmed.value && pendingId.value) scheduleSpeechRestart()
    }
    speechRecognition.onerror = (event) => {
      speechListening.value = false
      if (event.error === 'not-allowed' || event.error === 'service-not-allowed') {
        speechPaused = true
        speechHint.value = '浏览器未授权麦克风，点上方按钮可重新开启语音指令'
      }
    }
  }

  try {
    speechRecognition.start()
    speechListening.value = true
    speechPaused = false
    speechHint.value = '正在聆听，请直接说「我吃药了」'
  } catch {
    speechListening.value = false
  }
}

function stopSpeechRecognition() {
  speechPaused = true
  if (speechRestartTimer) {
    window.clearTimeout(speechRestartTimer)
    speechRestartTimer = null
  }
  if (speechRecognition) {
    try {
      speechRecognition.stop()
    } catch {
      // 已停止
    }
  }
  speechListening.value = false
}

function toggleSpeech() {
  if (!speechSupported) {
    ElMessage.warning('当前浏览器不支持语音指令，请使用「我已吃药」直接确认')
    return
  }
  if (speechListening.value) {
    stopSpeechRecognition()
    speechHint.value = '语音指令已关闭，可点按钮重新开启'
    return
  }
  if (!pendingId.value) {
    ElMessage.info('当前没有待确认的用药提醒')
    return
  }
  if (typeof window !== 'undefined' && window.isSecureContext === false) {
    ElMessage.warning('当前为 HTTP 访问，浏览器会禁用麦克风，请使用「我已吃药」直接确认')
  }
  speechPaused = false
  speechHint.value = '正在请求麦克风权限…'
  startSpeechRecognition()
}

/** 麦克风已授权时自动开启监听（首次仍需用户主动点击授权） */
async function maybeAutoStartSpeech() {
  // speechPaused 表示用户已拒绝麦克风或主动暂停，轮询时不要反复重新申请
  if (!speechSupported || !pendingId.value || confirmed.value || speechListening.value || speechPaused) return
  try {
    const permission = await navigator.permissions?.query({ name: 'microphone' })
    if (permission?.state === 'granted') startSpeechRecognition()
  } catch {
    // 浏览器不支持权限查询时保持手动开启
  }
}

function resumeSpeech() {
  if (!speechSupported || confirmed.value) return
  speechPaused = false
  startSpeechRecognition()
}

/** 一键打卡：点一下开始录音，6 秒倒计时结束后自动提交；再次点击可提前结束 */
async function toggleRecord() {
  if (processing.value || confirmed.value) return
  if (holding.value) {
    await finishRecord()
    return
  }
  stopSpeech()
  stopAvatarAudio()
  fallbackVisible.value = false
  // 手动录音期间暂停语音指令，避免同一条语音被提交两次
  stopSpeechRecognition()
  try {
    recorder = await startRecording()
    holding.value = true
    avatarMood.value = 'listening'
    clearCountdown()
    countdown.value = 6
    countdownTimer = window.setInterval(() => {
      countdown.value -= 1
      if (countdown.value <= 0) finishRecord()
    }, 1000)
  } catch (error) {
    recorder = null
    if (typeof window !== 'undefined' && window.isSecureContext === false) {
      ElMessage.warning('当前为 HTTP 访问，浏览器禁用了麦克风，请点下方「我已吃药（直接确认）」')
    } else {
      ElMessage.error(error?.message || '无法启动麦克风，请允许浏览器录音权限')
    }
  }
}

async function finishRecord() {
  if (!holding.value) return
  holding.value = false
  clearCountdown()
  if (avatarMood.value === 'listening') avatarMood.value = 'idle'

  const current = recorder
  recorder = null
  if (!current) return

  processing.value = true
  let blob = null
  let idempotencyKey = ''
  try {
    blob = await current.stop()
    // 16k/16bit/单声道 ≈ 32KB/s，少于 0.5 秒基本不可能包含有效语句
    if (blob.size < 16000) {
      ElMessage.warning('录音太短了，请点一下按钮把话说完整')
      fallbackVisible.value = true
      return
    }
    if (!pendingId.value) {
      ElMessage.warning('当前没有待确认的用药提醒，暂时无需打卡')
      return
    }
    idempotencyKey = newIdempotencyKey()

    const body = await confirmVoice(pendingId.value, blob, photoBlob.value, false, idempotencyKey)
    if (body.code === 0) {
      setOnline(true)
      applyConfirmed(body.data)
      return
    }

    // 未识别出"吃了/吃过了"等关键词，或命中需关注词，均不打卡
    fallbackVisible.value = true
    ElMessage({
      type: 'warning',
      duration: 5000,
      message: body.message || '没有听清，请再说一次“我吃药了”'
    })
    speak('没有听清，请再说一次，我吃药了。')
  } catch (error) {
    // 无响应说明网络断了：录音先落本地，等联网自动补传
    if (!error?.response && blob && blob.size >= 16000 && pendingId.value) {
      setOnline(false)
      try {
        const audioDataUrl = await blobToDataUrl(blob)
        saveOffline({
          voiceRecordId: pendingId.value,
          audioDataUrl,
          photoDataUrl: photoPreview.value || '',
          idempotencyKey
        })
      } catch {
        // 本地存储失败时保持兜底入口，由老人重试
        fallbackVisible.value = true
      }
    } else {
      fallbackVisible.value = true
    }
  } finally {
    processing.value = false
    // 手动录音结束后恢复语音指令监听
    if (!confirmed.value) resumeSpeech()
  }
}

/** SOS 触发后的老人端语音安慰：先告知已通知家属，再引导深呼吸、坐下休息 */
function speakComfort() {
  if (!('speechSynthesis' in window)) return
  window.speechSynthesis.cancel()
  const lines = [
    '已经帮您呼叫家属了，请别着急，家人马上就来。',
    '您先慢慢坐下，深呼吸，有不舒服就再按一次呼救。'
  ]
  lines.forEach((text) => {
    const utterance = new SpeechSynthesisUtterance(text)
    utterance.lang = 'zh-CN'
    utterance.rate = 0.8
    utterance.pitch = 1
    const voice = pickBestVoice(loadVoices(), { lang: 'zh-CN' })
    if (voice) utterance.voice = voice
    window.speechSynthesis.speak(utterance)
  })
}

/** SOS 离线/失败兜底：把可拨打的电话直接摆在老人面前，不依赖网络 */
function openOfflineSosFallback({ queued = false } = {}) {
  // 先关闭上一步的确认框，避免两个弹窗重叠
  try {
    ElMessageBox.close()
  } catch {
    // 没有打开的确认框时忽略
  }
  const cached = getCachedFamilyContacts(elderId)
  offlineSosContacts.value = buildEmergencyDialTargets(cached.length ? cached : family.value)
  offlineSosQueued.value = queued
  offlineSosOpen.value = true
  offlineSosCount.value = offlineSosSize()
  if (voiceOn.value) {
    speak(queued ? '网络不可用，呼救已记录在手机里。请直接拨打 120 或家人电话。' : '呼救没有发出去，请直接拨打 120 或家人电话。')
  }
}

/** 离线呼救入队；10 秒内重复点击只记一次 */
function enqueueOfflineSos() {
  const { item } = queueOfflineSos({ elderId, elderlyName: elderName })
  offlineSosCount.value = offlineSosSize()
  return Boolean(item)
}

/** 联网后逐条补发离线呼救；用 clientEventId 让后端幂等去重 */
async function flushOfflineSosQueue() {
  if (flushingSos || !navigator.onLine) return
  const queue = getOfflineSosQueue()
  if (!queue.length) {
    offlineSosCount.value = 0
    return
  }
  flushingSos = true
  let success = 0
  try {
    for (const item of queue) {
      try {
        const body = await triggerSos(item.elderlyName || elderName, item.elderId ?? elderId, {
          clientEventId: item.id,
          occurredAt: toBackendDateTime(item.occurredAt)
        })
        if (body?.code === 0 || /已经|重复/.test(body?.message || '')) {
          removeOfflineSos(item.id)
          success += 1
        } else {
          // 业务失败（如老人档案不存在）不再重试，避免死循环
          removeOfflineSos(item.id)
        }
      } catch {
        // 仍然连不上服务器，保留队列下次再试
        break
      }
    }
  } finally {
    flushingSos = false
    offlineSosCount.value = offlineSosSize()
  }
  if (success) {
    ElMessage.success(`已自动补发 ${success} 条离线呼救`)
  }
}

/** SOS 紧急呼叫：二次确认后调用后端 /api/emergency/sos；断网时直接给出拨号兜底 */
async function sendSos() {
  if (sosSending.value || sosConfirming.value) return
  // 全屏提醒层会盖住确认框，呼救前先收起，并暂停轮询重新弹出
  remindOpen.value = false
  sosConfirming.value = true
  // P0-2：弹窗期间给 body 打标记，把底部打卡区隐藏并把确认框提到最顶层，
  // 避免黄色「一键打卡」圆钮与底部栏盖住弹窗正文和「取消」按钮
  document.body.classList.add('sos-confirm-open')
  try {
    await ElMessageBox.confirm('确认要呼叫家属吗？确认后会立即通知家人。', '紧急呼救', {
      confirmButtonText: '立即呼救',
      cancelButtonText: '取消',
      type: 'warning',
      customClass: 'sos-confirm-box',
      closeOnClickModal: false,
      distinguishCancelAndClose: true
    })
  } catch (error) {
    return
  } finally {
    sosConfirming.value = false
    document.body.classList.remove('sos-confirm-open')
  }

  sosSending.value = true
  try {
    // 不再用 navigator.onLine 预判：误报离线会让线上呼救完全失效，
    // 统一先尝试发送，只有请求确实失败才走拨号兜底
    const body = await triggerSos(elderName, elderId)
    if (body.code === 0) {
      setOnline(true)
      lastSosAt.value = new Date().toLocaleTimeString('zh-CN', {
        hour: '2-digit',
        minute: '2-digit',
        hour12: false
      })
      ElMessage.success('呼救已发出，家属会马上收到通知')
      speakComfort()
      return
    }
    ElMessage.warning(body.message || '呼救发送失败，请直接拨打 120')
    openOfflineSosFallback({ queued: false })
  } catch (error) {
    // 没有 response 说明网络断了：先记录呼救，再引导直接拨号
    if (!error?.response) {
      const queued = enqueueOfflineSos()
      openOfflineSosFallback({ queued })
    } else {
      openOfflineSosFallback({ queued: false })
    }
  } finally {
    sosSending.value = false
  }
}

function reset() {
  confirmed.value = false
  fallbackVisible.value = false
  transcript.value = ''
  confirmedAt.value = ''
  evidenceType.value = ''
  holding.value = false
  processing.value = false
  avatarMood.value = 'idle'
  remindOpen.value = false
  stopUndoTimer()
  snoozeUntil = 0
  if (snoozeTimer) {
    window.clearTimeout(snoozeTimer)
    snoozeTimer = null
  }
  clearCountdown()
  clearPhoto()
  followUpDone.value = false
  followUpText.value = ''
  rated.value = false
  suppressRemindOnce = true
  loadPending()
  loadTodayPlans()
  refreshNurseContext()
  resumeSpeech()
}

function logout() {
  clearElderAuth()
  ElMessage.success('已退出登录')
  router.replace('/elder-login')
}

onMounted(() => {
  loadPending()
  loadFamily()
  loadTodayPlans()
  loadNurse()
  loadElderCare()
  loadFamilyReminder()
  keepScreenAwake()
  resetIdleTimer()
  flushOfflineQueue()
  offlineSosCount.value = offlineSosSize()
  flushOfflineSosQueue()
  // navigator.onLine 可能误报离线，进页面先做一次后端可达性探测纠正
  probeConnectivity()
  window.addEventListener('online', handleOnline)
  window.addEventListener('offline', handleOffline)
  window.addEventListener('pointerdown', resetIdleTimer)
  // 队列未清空时定时重试，网络恢复后无需老人手动操作
  flushTimer = window.setInterval(() => {
    if (offlineCount.value > 0) flushOfflineQueue()
    if (offlineSosCount.value > 0) flushOfflineSosQueue()
  }, 30000)
  // 家属提醒用 20 秒轮询：老人端通常常开，轮询比长连接更抗弱网
  reminderTimer = window.setInterval(loadFamilyReminder, 20000)
  // 待确认提醒也要轮询：老人端整日不关，否则确认完上一顿后收不到下一顿提醒
  pendingTimer = window.setInterval(() => {
    if (document.hidden || processing.value || remindOpen.value) return
    loadPending(true)
  }, 30000)
})

onBeforeUnmount(() => {
  clearCountdown()
  if (typeTimer) window.clearInterval(typeTimer)
  if (snoozeTimer) window.clearTimeout(snoozeTimer)
  if (flushTimer) window.clearInterval(flushTimer)
  if (reminderTimer) window.clearInterval(reminderTimer)
  if (pendingTimer) window.clearInterval(pendingTimer)
  if (idleTimer) window.clearTimeout(idleTimer)
  if (chatResumeTimer) window.clearTimeout(chatResumeTimer)
  stopUndoTimer()
  stopChatVoice()
  window.removeEventListener('online', handleOnline)
  window.removeEventListener('offline', handleOffline)
  window.removeEventListener('pointerdown', resetIdleTimer)
  if (wakeLock) {
    try {
      wakeLock.release()
    } catch {
      // 已自动释放
    }
    wakeLock = null
  }
  if (recorder) recorder.cancel()
  stopSpeechRecognition()
  stopAvatarAudio()
  if ('speechSynthesis' in window) window.speechSynthesis.cancel()
})
</script>

<template>
  <div class="elder-page" :class="[fontScaleClass, { contrast: highContrast }]">
    <div class="elder-shell">
      <header class="elder-header">
        <div class="elder-brand">
          <div class="elder-title">灵犀守护</div>
          <div class="elder-sub">{{ elderName }} · 今日用药</div>
        </div>
        <div class="a11y-tools">
          <button type="button" class="elder-tool" @click="cycleFont">{{ fontLabel }}</button>
          <button
            type="button"
            class="elder-tool"
            :class="{ active: voiceOn }"
            @click="toggleVoice"
          >
            {{ voiceOn ? '语音提醒 开' : '语音提醒 关' }}
          </button>
          <button
            type="button"
            class="elder-tool"
            :class="{ active: highContrast }"
            @click="toggleContrast"
          >
            高对比
          </button>
          <button type="button" class="elder-logout" @click="logout">退出登录</button>
        </div>
      </header>

      <section v-if="!online || offlineCount || offlineSosCount" class="offline-banner" :class="{ offline: !online }">
        <span class="offline-dot"></span>
        <span v-if="!online">当前离线，打卡会先保存在手机里；紧急呼救请直接拨号</span>
        <span v-else-if="offlineCount && offlineSosCount">有 {{ offlineCount }} 条离线打卡、{{ offlineSosCount }} 条离线呼救待补传，正在自动重试</span>
        <span v-else-if="offlineSosCount">有 {{ offlineSosCount }} 条离线呼救待补传，正在自动重试</span>
        <span v-else>有 {{ offlineCount }} 条离线打卡待补传，正在自动重试</span>
      </section>

      <section v-if="familyReminder" class="family-reminder">
        <div class="fr-head">
          <span class="fr-badge">家人提醒</span>
          <span class="fr-meta">{{ familyReminder.familyName }} · {{ familyReminder.createdAt }}</span>
        </div>
        <p class="fr-text">{{ familyReminder.content }}</p>
        <div class="fr-actions">
          <button type="button" class="fr-ack" :disabled="reminderBusy" @click="ackReminder">
            {{ reminderBusy ? '正在告诉家人…' : '我知道了' }}
          </button>
          <button type="button" class="fr-listen" @click="speakFamilyReminder">再听一遍</button>
        </div>
      </section>

      <section class="today-card">
        <div class="today-head">
          <span class="today-title">今天的药</span>
          <span class="today-count">
            {{
              todayLoading
                ? '加载中…'
                : todaySummary.total
                  ? `已吃 ${todaySummary.taken} / 共 ${todaySummary.total}`
                  : '暂无计划'
            }}
          </span>
        </div>
        <div v-if="todayLoading" class="today-list">
          <span v-for="n in 3" :key="n" class="today-skeleton app-skeleton"></span>
        </div>
        <div v-else-if="todayPlans.length" class="today-list">
          <div v-for="plan in todayPlans" :key="plan.planId" class="today-item" :class="plan.state">
            <span class="today-time">{{ plan.remindTime || '--:--' }}</span>
            <span class="today-name">{{ plan.medicineName }}</span>
            <span class="today-dose">{{ plan.dosage || '按医嘱' }}</span>
            <span class="today-state">{{ plan.stateText }}</span>
          </div>
        </div>
        <div v-else class="today-empty">今天还没有用药计划</div>
        <p v-if="!todayLoading && todaySummary.total" class="today-tip">
          {{
            todaySummary.remaining
              ? `今天还剩 ${todaySummary.remaining} 次药，吃完记得点下方大按钮`
              : '今天的药都吃完啦，真棒'
          }}
        </p>
      </section>

      <section class="checkin-card">
        <div class="checkin-head">给家人报个平安</div>
        <div class="checkin-btns">
          <button type="button" class="checkin-btn good" :disabled="checkinBusy" @click="doCheckin('good')">
            我很好
          </button>
          <button type="button" class="checkin-btn normal" :disabled="checkinBusy" @click="doCheckin('normal')">
            还行
          </button>
          <button type="button" class="checkin-btn unwell" :disabled="checkinBusy" @click="doCheckin('unwell')">
            不舒服
          </button>
        </div>
        <p v-if="todayCheckin" class="checkin-done">
          今天已报平安：{{ todayCheckin.moodText }}（{{ todayCheckin.createdAt }}）
        </p>
        <p v-else class="checkin-tip">点一下按钮，家人马上知道您现在好不好</p>
        <p v-if="bindCode" class="checkin-code">
          给家人的绑定码：<b>{{ bindCode }}</b>
        </p>
      </section>

      <section class="nurse-card">
        <div class="nurse-hero">
          <div class="nurse-stage">
            <HoloStage class="nurse-holo" :status="avatarMood" tone="light">
              <DigitalHumanFigure
                class="nurse-twin"
                :expression="nurseExpression"
                :status="avatarMood"
                :speaking="avatarSpeaking"
                label="数字健康助手"
              />
            </HoloStage>
            <p class="nurse-stage-state">{{ moodText }}</p>
          </div>
          <div class="nurse-quick">
            <button
              v-for="(item, index) in nurseQuick"
              :key="item.command"
              type="button"
              class="quick-chip"
              :style="chipStyle(index)"
              @click="sendNurseChat(item.command)"
            >
              {{ item.label }}
            </button>
          </div>
        </div>

        <div class="nurse-switch-row">
          <DigitalHumanSwitcher />
        </div>

        <div class="nurse-top">
          <div class="nurse-head">
            <div class="nurse-title">数字健康助手 · 灵犀</div>
            <div class="nurse-mood">{{ moodText }} · {{ avatarProvider }}</div>
          </div>
          <span v-if="nurseContext" class="nurse-streak">{{ nurseContext.streakText }}</span>
        </div>

        <p class="avatar-bubble nurse-bubble">
          <span>{{ displayText || avatarText || nurseContext?.greeting || '您好，我在。有事直接跟我说。' }}</span>
          <span v-if="typing" class="avatar-caret"></span>
        </p>

        <div v-if="nurseMessages.length" class="nurse-msg">
          <div class="nurse-msg-head">
            <span>家人的留言</span>
            <button type="button" class="nurse-msg-listen" @click="listenMessage(nurseMessages[0])">
              听留言
            </button>
          </div>
          <p class="nurse-msg-text">
            {{ nurseMessages[0].familyName }}：{{ nurseMessages[0].content }}
          </p>
        </div>

        <div v-if="visibleChatLog.length" class="nurse-chat">
          <div v-for="(item, index) in visibleChatLog.slice(-4)" :key="index" class="chat-line" :class="item.role">
            <span class="chat-role">{{ item.role === 'user' ? '我' : '灵犀' }}</span>
            <span class="chat-text">{{ item.text }}</span>
          </div>
        </div>

        <div class="nurse-input-row">
          <button
            v-if="chatVoiceSupported"
            type="button"
            class="nurse-mic"
            :class="{ listening: chatListening }"
            :disabled="chatBusy"
            @click="toggleChatVoice"
          >
            <span class="mic-dot"></span>
            {{ chatListening ? '聆听中' : '语音' }}
          </button>
          <input
            v-model="chatInput"
            class="nurse-input"
            type="text"
            maxlength="100"
            placeholder="我不舒服…"
            @keyup.enter="sendNurseChat()"
          />
          <button type="button" class="nurse-send" :disabled="chatBusy" @click="sendNurseChat()">
            {{ chatBusy ? '思考中' : '发送' }}
          </button>
        </div>
        <p v-if="chatListening" class="nurse-voice-hint">请说话，说完会自动发送给数字健康助手</p>

        <div class="nurse-secondary">
          <button type="button" class="nurse-link" :disabled="avatarBusy" @click="broadcast('remind')">
            播报提醒
          </button>
          <button type="button" class="nurse-link" :disabled="avatarBusy" @click="broadcast('comfort')">
            安抚一下
          </button>
        </div>

        <div v-if="pendingId" class="nurse-actions">
          <button type="button" class="nurse-action" :disabled="nurseActionBusy" @click="nurseSnooze(10)">
            稍后 10 分钟
          </button>
          <button type="button" class="nurse-action danger" :disabled="nurseActionBusy" @click="nurseSkip">
            这顿先不吃
          </button>
        </div>

        <div v-if="lastInteractionId && !rated" class="nurse-rate">
          <span>刚才帮到您了吗？</span>
          <button type="button" @click="rateNurse(3)">😊 满意</button>
          <button type="button" @click="rateNurse(2)">😐 一般</button>
          <button type="button" @click="rateNurse(1)">🙁 不满意</button>
        </div>
      </section>

      <section class="family-card">
        <div class="family-head">
          <span class="family-title">守护您的家人</span>
          <span class="family-count">
            {{ familyLoading ? '加载中…' : family.length ? `${family.length} 位家属` : '暂未绑定' }}
          </span>
        </div>
        <div v-if="familyLoading" class="family-list">
          <span v-for="n in 3" :key="n" class="family-skeleton app-skeleton"></span>
        </div>
        <div v-else-if="family.length" class="family-list">
          <button
            v-for="item in family"
            :key="item.id"
            type="button"
            class="family-item"
            @click="callFamily(item)"
          >
            <span class="family-avatar">{{ item.avatarText }}</span>
            <span class="family-name">{{ item.nickname }}</span>
            <span class="family-relation">{{ relationLabel(item.relation) }}</span>
            <span class="family-call">打电话</span>
          </button>
        </div>
        <div v-else class="family-empty">还没有绑定家属，请联系社区工作人员</div>
        <p v-if="!familyLoading && family.length" class="family-tip">
          点一下家人头像，就能直接打电话
        </p>
      </section>

      <ElderLocationCard />

      <template v-if="!confirmed">
        <section class="evidence-card">
          <div class="evidence-head">
            <span>服药双因子取证</span>
            <span class="evidence-count">{{ (photoBlob ? 1 : 0) + (confirmed ? 1 : 0) }}/2</span>
          </div>
          <div class="evidence-steps">
            <div class="evidence-step" :class="{ done: !!photoBlob }">
              <span class="step-dot">{{ photoBlob ? '✓' : '1' }}</span>
              拍照留存
            </div>
            <div class="evidence-step" :class="{ done: confirmed }">
              <span class="step-dot">{{ confirmed ? '✓' : '2' }}</span>
              语音确认
            </div>
          </div>
          <input
            ref="photoInput"
            class="photo-input"
            type="file"
            accept="image/*"
            capture="environment"
            @change="onPhotoChange"
          />
          <div class="photo-area">
            <img v-if="photoPreview" :src="photoPreview" class="photo-thumb" alt="服药照片预览" />
            <div class="photo-actions">
              <el-button class="photo-btn" @click="photoInput?.click()">
                {{ photoBlob ? '重新拍照' : '拍照留存' }}
              </el-button>
              <el-button v-if="photoBlob" link type="danger" @click="clearPhoto">删除</el-button>
            </div>
          </div>
          <div v-if="verifyLoading || verifyResult" class="verify-box" :class="verifyResult?.status">
            <div class="verify-head">
              <span class="verify-tag">{{ verifyLoading ? '识别中' : verifyResult?.statusText }}</span>
              <span v-if="!verifyLoading && verifyResult?.confidence" class="verify-score">
                置信度 {{ verifyResult.confidence }}%
              </span>
            </div>
            <p class="verify-detail">
              {{ verifyLoading ? '正在识别照片中的药名，并与用药计划比对…' : verifyResult?.detail }}
            </p>
            <p v-if="!verifyLoading && verifyResult?.recognizedMedicine" class="verify-ocr">
              识别文字：{{ verifyResult.recognizedMedicine }}
            </p>
          </div>
          <p class="photo-tip">照片会同步给家属，并自动核对是否与用药计划一致</p>
        </section>

        <section class="talk-zone">
          <div v-if="speechSupported && !confirmed" class="speech-row">
            <button
              type="button"
              class="speech-btn"
              :class="{ listening: speechListening }"
              @click="toggleSpeech"
            >
              <span class="speech-dot"></span>
              {{ speechListening ? '语音指令已开启 · 正在聆听' : '开启语音指令（免按键）' }}
            </button>
            <p class="speech-tip">{{ speechHint }}</p>
          </div>

          <p v-if="insecureContext && !confirmed" class="speech-tip insecure-tip">
            当前页面不是 HTTPS 安全连接，浏览器会禁用麦克风录音。请让家属用 HTTPS 域名打开，或直接点下方「我已吃药（直接确认）」。
          </p>

          <p class="talk-hint">
            {{ holding ? '正在听您说话，请说“我吃药了”' : '点一下下面的大按钮，说“我吃药了”' }}
          </p>

          <button
            type="button"
            class="talk-btn"
            :class="{ holding, processing }"
            @click="toggleRecord"
            @contextmenu.prevent
          >
            <span v-if="holding" class="ring"></span>
            <span v-if="holding" class="ring ring-2"></span>
            <span class="talk-title">{{ holding ? `${countdown} 秒` : '一键打卡' }}</span>
            <span class="talk-sub">{{ holding ? '再说一次 · 点按可结束' : '点一下 · 确认吃药' }}</span>
          </button>

          <button
            v-if="!confirmed"
            type="button"
            class="direct-confirm"
            :disabled="processing || holding"
            @click="directConfirm"
          >
            我已吃药（直接确认）
          </button>

          <p v-if="processing" class="talk-status">正在识别语音…</p>

          <div v-if="fallbackVisible && !processing" class="fallback-zone">
            <p class="fallback-tip">没听清？可以重试录音，或改用文字确认</p>
            <div class="fallback-actions">
              <el-button class="fallback-btn" @click="retryRecord">重试录音</el-button>
              <el-button class="fallback-btn primary" @click="switchToTextConfirm">改用文字确认</el-button>
            </div>
          </div>
        </section>
      </template>

      <section v-else class="success-card">
        <div class="check">✓</div>
        <h2>已确认服药</h2>
        <p class="success-time">{{ confirmedAt }} · {{ medicineName }}</p>
        <div class="quote">“{{ transcript }}”</div>
        <div class="evidence-done" :class="{ both: evidenceType === 'both' }">
          {{ evidenceType === 'both' ? '双因子取证完成：照片 + 语音' : '语音取证完成' }}
        </div>
        <p class="success-tip">已同步给家属，今天的用药记录已更新</p>

        <button
          v-if="undoRemaining > 0"
          type="button"
          class="undo-btn"
          :disabled="undoing"
          aria-label="撤销刚才的服药确认"
          @click="undoConfirm"
        >
          {{ undoing ? '正在撤销…' : `点错了？撤销刚才的确认（${undoRemaining} 秒内）` }}
        </button>
        <p v-else class="undo-tip">超过 2 分钟如需更正，请联系家属协助处理</p>

        <div v-if="!followUpDone" class="followup">
          <p class="followup-title">吃完药，有没有哪里不舒服？</p>
          <div class="followup-actions">
            <button type="button" class="followup-btn good" @click="submitFollowUp(false)">挺好的</button>
            <button type="button" class="followup-btn warn" @click="submitFollowUp(true)">有点不舒服</button>
          </div>
        </div>
        <p v-else class="followup-done">{{ followUpText }}</p>

        <el-button class="reset-btn" size="large" @click="reset">重新演示</el-button>
      </section>

      <section class="sos-zone">
        <button type="button" class="sos-btn" :disabled="sosSending" @click="sendSos">
          <span class="sos-main">SOS 紧急呼叫</span>
          <span class="sos-sub">{{ sosSending ? '正在发出呼救…' : '点击后立即通知家属' }}</span>
        </button>
        <p v-if="lastSosAt" class="sos-last">
          最近一次呼救：{{ lastSosAt }} · 家属已收到，请坐下休息
        </p>
      </section>

      <!-- 离线/发送失败的 SOS 兜底：不依赖网络，直接给出可拨打的电话 -->
      <div v-if="offlineSosOpen" class="sos-fallback-mask" role="dialog" aria-modal="true" aria-label="离线紧急呼救">
        <div class="sos-fallback-panel">
          <div class="sos-fallback-badge">网络不可用</div>
          <h2 class="sos-fallback-title">请直接拨打电话</h2>
          <p class="sos-fallback-tip">
            <template v-if="offlineSosQueued">呼救已记录在手机里，联网后会自动补发。现在请先拨打电话。</template>
            <template v-else>呼救没有发出去。现在请先拨打电话。</template>
          </p>
          <a class="sos-call-primary" href="tel:120">拨打 120 急救</a>
          <a
            v-for="item in offlineSosFamilyTargets"
            :key="item.phone"
            class="sos-call-family"
            :href="`tel:${item.phone}`"
          >
            拨打 {{ item.label }} {{ item.phone }}
          </a>
          <p v-if="!offlineSosFamilyTargets.length" class="sos-no-contact">
            还没有缓存家人电话，请先拨打 120。
          </p>
          <button type="button" class="sos-fallback-close" @click="offlineSosOpen = false">
            我已联系上家人，关闭
          </button>
        </div>
      </div>

      <!-- 到点全屏强提醒：字号更大、按钮更少，避免老人错过吃药时间 -->
      <div v-if="remindOpen && !confirmed" class="remind-mask" role="dialog" aria-modal="true">
        <div class="remind-panel">
          <div class="remind-label">该吃药了</div>
          <div class="remind-time">{{ remindTime }}</div>
          <div class="remind-name">{{ medicineName }}</div>
          <div class="remind-dose">{{ medicineDose || '按医嘱服用' }}</div>
          <p class="remind-tip">吃完点下面的大按钮，说一句「我吃药了」</p>
          <button type="button" class="remind-primary" @click="confirmFromReminder">
            我吃了 · 现在打卡
          </button>
          <button type="button" class="remind-secondary" @click="snoozeReminder">
            稍后 5 分钟再提醒
          </button>
          <button type="button" class="remind-close" @click="closeReminder">先关掉提醒</button>
        </div>
      </div>

      <footer class="elder-footer">点一下即真实录音，经华为云 ASR 识别后由后端判定是否打卡</footer>
    </div>
  </div>
</template>

<style scoped>
.checkin-card {
  margin-bottom: 18px;
  padding: 20px 22px;
  background: linear-gradient(150deg, #f2fffb 0%, #fffdf8 62%);
  border: 1px solid rgba(233, 255, 249, 0.4);
  border-radius: 22px;
  box-shadow: 0 18px 40px -28px rgba(4, 24, 21, 0.7);
}

.checkin-head {
  font-size: 20px;
  font-weight: 700;
  color: #0f766e;
}

.checkin-btns {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin: 16px 0 10px;
}

.checkin-btn {
  min-height: 72px;
  font-size: 22px;
  font-weight: 700;
  border-radius: 18px;
  border: 2px solid transparent;
  cursor: pointer;
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}

.checkin-btn:active {
  transform: scale(0.97);
}

.checkin-btn:disabled {
  opacity: 0.6;
  cursor: default;
}

.checkin-btn.good {
  color: #065f46;
  background: #d1fae5;
  border-color: #6ee7b7;
}

.checkin-btn.normal {
  color: #92400e;
  background: #fef3c7;
  border-color: #fcd34d;
}

.checkin-btn.unwell {
  color: #991b1b;
  background: #fee2e2;
  border-color: #fca5a5;
}

.checkin-done {
  margin: 0;
  font-size: 15px;
  color: #0f766e;
  font-weight: 600;
}

.checkin-tip {
  margin: 0;
  font-size: 14px;
  color: #5f6f69;
}

.checkin-code {
  margin: 10px 0 0;
  padding-top: 10px;
  border-top: 1px dashed #cdeee8;
  font-size: 14px;
  color: #6b7a80;
}

.checkin-code b {
  font-size: 20px;
  letter-spacing: 3px;
  color: #0f766e;
  font-variant-numeric: tabular-nums;
}

.elder-page {
  min-height: 100vh;
  padding: 26px 16px 36px;
  display: flex;
  justify-content: center;
  /* 深墨青底 + 薄荷/暖金柔光：比纯青绿渐变更沉静，卡片浮在夜色上更清楚 */
  background:
    radial-gradient(120% 70% at 12% -12%, rgba(61, 214, 191, 0.24), transparent 62%),
    radial-gradient(100% 62% at 100% 104%, rgba(217, 154, 78, 0.16), transparent 64%),
    linear-gradient(168deg, #0b3a34 0%, #08251f 55%, #051a16 100%);
  background-attachment: fixed;
}

.elder-shell {
  width: 100%;
  max-width: 480px;
  display: flex;
  flex-direction: column;
  gap: 20px;
  color: #ffffff;
}

.elder-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.elder-brand {
  flex-shrink: 0;
}

.elder-title {
  font-size: 29px;
  font-weight: 750;
  letter-spacing: 0.04em;
  color: #f2fffb;
}

.elder-sub {
  margin-top: 6px;
  font-size: 17px;
  color: rgba(233, 255, 249, 0.72);
  white-space: nowrap;
}

.elder-logout {
  font-size: 16px;
  color: #eafffb;
  background: rgba(255, 255, 255, 0.08);
  padding: 9px 16px;
  border: 1px solid rgba(233, 255, 249, 0.34);
  border-radius: 999px;
  cursor: pointer;
  transition: background 0.2s ease, border-color 0.2s ease;
}

.elder-logout:hover {
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(233, 255, 249, 0.5);
}

/* 适老化工具条 */
.a11y-tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.elder-tool {
  font-size: 14px;
  color: #eafffb;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(233, 255, 249, 0.3);
  border-radius: 999px;
  padding: 8px 12px;
  cursor: pointer;
  transition: background 0.2s ease, border-color 0.2s ease;
}

.elder-tool.active {
  background: linear-gradient(145deg, #b8ffee, #6ee7d4);
  color: #05332d;
  font-weight: 700;
  border-color: transparent;
}

/* 窄屏：标题与适老工具分两行，避免「灵犀守护」被工具条挤成两行 */
@media (max-width: 560px) {
  /* 窄屏回落：快捷指令改为普通换行，避免遮挡数字人 */
  .nurse-stage {
    width: min(180px, 60%);
  }

  .nurse-hero .nurse-quick {
    position: static;
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    pointer-events: auto;
  }

  .nurse-hero .quick-chip {
    position: static;
    width: auto;
    min-height: 40px;
    box-shadow: none;
  }

  .elder-header {
    flex-direction: column;
    align-items: flex-start;
    gap: 10px;
  }

  .elder-title,
  .elder-sub {
    white-space: nowrap;
  }

  .a11y-tools {
    justify-content: flex-start;
    gap: 6px;
  }

  .elder-tool {
    font-size: 13.5px;
    padding: 7px 10px;
  }

  .elder-logout {
    font-size: 14px;
    padding: 7px 12px;
  }
}

/* 字号三档：整体等比放大，避免逐个元素调字号 */
.elder-page.large .elder-shell {
  zoom: 1.12;
}

.elder-page.xlarge .elder-shell {
  zoom: 1.25;
}

/* 高对比：纯黑正文 + 2px 描边 + 更深背景 */
.elder-page.contrast {
  background: #03302b;
}

.elder-page.contrast .elder-sub,
.elder-page.contrast .family-count,
.elder-page.contrast .family-relation,
.elder-page.contrast .avatar-provider {
  color: #ffffff;
}

.elder-page.contrast .family-card,
.elder-page.contrast .avatar-card,
.elder-page.contrast .card,
.elder-page.contrast .evidence-card,
.elder-page.contrast .success-card {
  color: #000000;
  border: 2px solid #000000;
}

/* 高对比下亲人卡改成纯白底，否则黑字落在深色玻璃上反而看不清 */
.elder-page.contrast .family-card {
  color: #000000;
  background: #ffffff;
  border: 2px solid #000000;
  backdrop-filter: none;
}

.elder-page.contrast .family-name,
.elder-page.contrast .family-relation,
.elder-page.contrast .family-count,
.elder-page.contrast .family-empty {
  color: #000000;
}

/* 亲人守护卡 */
.family-card {
  background: rgba(255, 255, 255, 0.06);
  border: 1px solid rgba(233, 255, 249, 0.16);
  border-radius: 22px;
  padding: 16px 20px;
  backdrop-filter: blur(10px);
}

.family-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 16px;
}

.family-title {
  font-weight: 600;
  letter-spacing: 1px;
}

.family-count {
  font-size: 14px;
  color: rgba(255, 255, 255, 0.8);
}

.family-list {
  display: flex;
  gap: 14px;
  margin-top: 12px;
  overflow-x: auto;
  padding-bottom: 2px;
}

.family-skeleton {
  flex: 0 0 62px;
  width: 62px;
  height: 62px;
  border-radius: 50%;
  opacity: 0.5;
}

.family-item {
  flex: 0 0 auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  min-width: 66px;
}

.family-avatar {
  width: 58px;
  height: 58px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 24px;
  font-weight: 700;
  color: #0b5751;
  background: linear-gradient(150deg, #f2fffb, #c9f5ec);
  border: 2px solid rgba(233, 255, 249, 0.5);
  border-radius: 50%;
  box-shadow: 0 8px 20px -10px rgba(4, 30, 27, 0.7);
}

.family-name {
  font-size: 15px;
  font-weight: 600;
  color: #ffffff;
}

.family-relation {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.75);
}

.family-empty {
  margin-top: 10px;
  font-size: 15px;
  color: rgba(255, 255, 255, 0.8);
}

.avatar-card {
  background: #fffdf8;
  border-radius: 22px;
  padding: 18px 18px 16px;
  color: #102724;
  border: 1px solid rgba(233, 255, 249, 0.34);
  box-shadow: 0 20px 44px -30px rgba(4, 24, 21, 0.75);
}

.avatar-stage {
  display: flex;
  align-items: center;
  gap: 14px;
}

.avatar-info {
  flex: 1;
  min-width: 0;
}

.avatar-name {
  font-size: 19px;
  font-weight: 700;
}

.avatar-mood {
  display: inline-block;
  margin-top: 5px;
  padding: 2px 10px;
  font-size: 12px;
  color: #0a776e;
  background: #e6f4f2;
  border-radius: 999px;
}

.avatar-mood.talking {
  color: #0e7490;
  background: #e0f2fe;
}

.avatar-mood.listening {
  color: #92400e;
  background: #fef3c7;
}

.avatar-mood.comfort {
  color: #9f1239;
  background: #ffe4e6;
}

.avatar-provider {
  margin-top: 5px;
  font-size: 12px;
  color: #0f766e;
}

.avatar-bubble {
  margin: 8px 0 0;
  padding: 10px 12px;
  min-height: 62px;
  font-size: 18px;
  line-height: 1.6;
  color: #1f2d2a;
  background: #f4faf9;
  border-radius: 12px;
}

.avatar-caret {
  display: inline-block;
  width: 3px;
  height: 18px;
  margin-left: 2px;
  vertical-align: -3px;
  background: #0f766e;
  animation: caretBlink 0.8s step-end infinite;
}

@keyframes caretBlink {
  50% {
    opacity: 0;
  }
}

.avatar-history {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed #d8e6e3;
}

.history-title {
  font-size: 13px;
  font-weight: 600;
  color: #6b7b83;
  margin-bottom: 8px;
}

.history-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 6px 0;
  font-size: 14px;
  color: #3f4b52;
}

.history-time {
  flex: 0 0 auto;
  color: #5f6b76;
  font-variant-numeric: tabular-nums;
}

.history-type {
  flex: 0 0 auto;
  padding: 0 8px;
  font-size: 12px;
  line-height: 20px;
  color: #0f766e;
  background: #e6f4f2;
  border-radius: 999px;
}

.history-type.comfort {
  color: #9f1239;
  background: #ffe4e6;
}

.history-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 1;
  -webkit-box-orient: vertical;
}

.avatar-actions {
  display: flex;
  gap: 10px;
  margin-top: 14px;
}

.avatar-btn {
  flex: 1;
  height: 54px;
  font-size: 17px;
  border-radius: 14px;
}

.avatar-btn.primary {
  color: #ffffff;
  background: #0f766e;
  border-color: #0f766e;
}

.avatar-btn.primary:hover {
  background: #0a776e;
  border-color: #0a776e;
  color: #ffffff;
}

.evidence-card {
  background: #fffdf8;
  border-radius: 22px;
  padding: 16px 18px;
  color: #102724;
  border: 1px solid rgba(233, 255, 249, 0.34);
  box-shadow: 0 20px 44px -30px rgba(4, 24, 21, 0.75);
}

.evidence-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 18px;
  font-weight: 600;
}

.evidence-count {
  color: #0f766e;
  font-variant-numeric: tabular-nums;
}

.evidence-steps {
  display: flex;
  gap: 10px;
  margin-top: 12px;
}

.evidence-step {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #f5f7f9;
  font-size: 16px;
  color: #5b6b73;
}

.evidence-step.done {
  background: #e6f4f2;
  color: #0f766e;
  font-weight: 600;
}

.step-dot {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 15px;
  color: #ffffff;
  background: #dfe5ea;
}

.evidence-step.done .step-dot {
  background: #0f766e;
}

.photo-input {
  display: none;
}

.photo-area {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
}

.photo-thumb {
  width: 72px;
  height: 72px;
  object-fit: cover;
  border-radius: 10px;
  border: 2px solid #b3e0db;
}

.photo-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.photo-btn {
  height: 52px;
  font-size: 17px;
  border-radius: 12px;
}

.photo-tip {
  margin: 10px 0 0;
  font-size: 14px;
  color: #5b6b73;
}

.verify-box {
  margin-top: 12px;
  padding: 12px 14px;
  border-radius: 14px;
  border: 1px solid #cbd5e1;
  background: #f8fafc;
}

.verify-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.verify-tag {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 14px;
  font-weight: 600;
  background: #e2e8f0;
  color: #475569;
}

.verify-score {
  font-size: 13px;
  color: #64748b;
}

.verify-detail {
  margin: 8px 0 0;
  font-size: 14px;
  line-height: 1.6;
  color: #334155;
}

.verify-ocr {
  margin: 6px 0 0;
  font-size: 13px;
  color: #64748b;
  word-break: break-all;
}

.verify-box.matched {
  border-color: #99f6e4;
  background: #f0fdfa;
}

.verify-box.matched .verify-tag {
  background: #ccfbf1;
  color: #0f766e;
}

.verify-box.mismatch {
  border-color: #fecaca;
  background: #fef2f2;
}

.verify-box.mismatch .verify-tag {
  background: #fee2e2;
  color: #b91c1c;
}

.verify-box.uncertain {
  border-color: #fde68a;
  background: #fffbeb;
}

.verify-box.uncertain .verify-tag {
  background: #fef3c7;
  color: #b45309;
}

.verify-box.unreadable,
.verify-box.degraded,
.verify-box.unverified {
  border-color: #cbd5e1;
  background: #f8fafc;
}

.evidence-done {
  display: inline-block;
  margin-top: 14px;
  padding: 7px 16px;
  border-radius: 999px;
  font-size: 16px;
  color: #5b6b73;
  background: #eef2f6;
}

.evidence-done.both {
  color: #0f766e;
  background: #e6f4f2;
  font-weight: 600;
}

.card {
  background: #ffffff;
  border-radius: 20px;
  padding: 22px 20px;
  color: #10302c;
  box-shadow: 0 12px 30px rgba(6, 40, 36, 0.18);
}

.talk-zone {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 8px 0 4px;
}

.speech-row {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  margin-bottom: 10px;
}

.speech-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 9px 20px;
  font-size: 16px;
  font-weight: 600;
  color: #0f766e;
  background: rgba(13, 148, 136, 0.1);
  border: 1px solid rgba(13, 148, 136, 0.35);
  border-radius: 999px;
  cursor: pointer;
  transition: background 0.2s ease, color 0.2s ease;
}

.speech-btn.listening {
  color: #ffffff;
  background: #0f766e;
  border-color: #0f766e;
}

.speech-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: currentColor;
}

.speech-btn.listening .speech-dot {
  animation: speech-pulse 1.2s ease-in-out infinite;
}

@keyframes speech-pulse {
  0%, 100% { opacity: 1; transform: scale(1); }
  50% { opacity: 0.35; transform: scale(1.4); }
}

.speech-tip {
  margin: 0;
  font-size: 15px;
  color: #5b6b73;
  text-align: center;
}

/* P0-1：HTTP 下麦克风被浏览器禁用时的醒目提示（字号按老人端放大） */
.insecure-tip {
  max-width: 420px;
  margin: 0 0 14px;
  padding: 12px 14px;
  font-size: 17px;
  line-height: 1.65;
  color: #7c2d12;
  background: #fff7ed;
  border: 1px solid #fdba74;
  border-radius: 14px;
}

.talk-hint {
  margin: 0 0 18px;
  font-size: 20px;
  font-weight: 600;
  color: #ffffff;
  text-align: center;
  text-shadow: 0 2px 8px rgba(4, 30, 27, 0.4);
}

.talk-btn {
  position: relative;
  width: 236px;
  height: 236px;
  border: none;
  border-radius: 50%;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: #ffffff;
  background: linear-gradient(150deg, #fbbf24, #f59e0b 55%, #d97706);
  box-shadow: 0 18px 44px rgba(120, 70, 5, 0.5), inset 0 -6px 18px rgba(120, 70, 5, 0.25);
  transition: transform 0.12s ease, background 0.2s ease, color 0.2s ease;
  -webkit-tap-highlight-color: transparent;
  touch-action: none;
  user-select: none;
}

.talk-btn::after {
  content: '';
  position: absolute;
  inset: 10px;
  border: 2px dashed rgba(255, 255, 255, 0.55);
  border-radius: 50%;
  pointer-events: none;
}

.talk-btn.talk-btn:active {
  transform: scale(0.97);
}

.talk-btn.holding {
  background: linear-gradient(150deg, #34d399, #0f766e 60%, #0f766e);
  box-shadow: 0 18px 44px rgba(6, 78, 59, 0.55), inset 0 -6px 18px rgba(6, 78, 59, 0.25);
}

.talk-btn.processing {
  opacity: 0.7;
}

.talk-title {
  font-size: 30px;
  font-weight: 700;
  letter-spacing: 2px;
  font-variant-numeric: tabular-nums;
}

.talk-sub {
  font-size: 16px;
  opacity: 0.92;
}

.ring {
  position: absolute;
  inset: -10px;
  border-radius: 50%;
  border: 3px solid rgba(251, 191, 36, 0.75);
  animation: pulse 1.4s ease-out infinite;
}

.ring-2 {
  inset: -22px;
  border-color: rgba(251, 191, 36, 0.35);
  animation-delay: 0.35s;
}

@keyframes pulse {
  0% {
    transform: scale(0.94);
    opacity: 0.9;
  }
  70% {
    transform: scale(1.06);
    opacity: 0;
  }
  100% {
    opacity: 0;
  }
}

.talk-status {
  margin-top: 18px;
  font-size: 16px;
  color: rgba(255, 255, 255, 0.9);
}

/* 明文 HTTP 无法录音时的纯点击兜底：不依赖麦克风，直接确认服药 */
.direct-confirm {
  margin-top: 16px;
  width: 100%;
  max-width: 320px;
  min-height: 56px;
  padding: 14px 18px;
  font-size: 19px;
  font-weight: 700;
  color: #0f766e;
  background: #ffffff;
  border: 2px solid #34d399;
  border-radius: 14px;
  cursor: pointer;
  transition: background 0.2s ease, transform 0.12s ease;
  -webkit-tap-highlight-color: transparent;
}

.direct-confirm:active {
  transform: scale(0.98);
  background: #e6f4f2;
}

.direct-confirm:disabled {
  opacity: 0.6;
  cursor: default;
}

.elder-page.contrast .direct-confirm {
  color: #000000;
  background: #ffffff;
  border: 2px solid #000000;
}

/* 矮屏 / 窄屏：缩小打卡按钮，避免「直接确认」与 SOS 区域被挤出首屏 */
@media (max-height: 720px), (max-width: 380px) {
  .talk-btn {
    width: 200px;
    height: 200px;
  }

  .talk-title {
    font-size: 26px;
  }
}

.fallback-zone {
  margin-top: 16px;
  padding: 14px 16px;
  width: 100%;
  background: rgba(255, 255, 255, 0.14);
  border: 1px solid rgba(255, 255, 255, 0.35);
  border-radius: 16px;
  text-align: center;
}

.fallback-tip {
  margin: 0 0 10px;
  font-size: 17px;
  color: #ffffff;
}

.fallback-actions {
  display: flex;
  gap: 10px;
}

.fallback-btn {
  flex: 1;
  height: 56px;
  font-size: 18px;
  border-radius: 12px;
}

.fallback-btn.primary {
  color: #0f766e;
  background: #ffffff;
  border-color: #ffffff;
  font-weight: 600;
}

.fallback-btn.primary:hover {
  color: #0a776e;
  background: #e6f4f2;
  border-color: #e6f4f2;
}

.success-card {
  background: #fffdf8;
  border-radius: 22px;
  padding: 34px 24px 30px;
  text-align: center;
  color: #102724;
  border: 1px solid rgba(233, 255, 249, 0.34);
  box-shadow: 0 20px 44px -30px rgba(4, 24, 21, 0.75);
}

.check {
  width: 96px;
  height: 96px;
  margin: 0 auto 18px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 52px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
}

.success-card h2 {
  margin: 0 0 10px;
  font-size: 32px;
}

.success-time {
  margin: 0;
  font-size: 19px;
  color: #45565e;
}

.quote {
  margin: 20px 0 0;
  padding: 14px 16px;
  font-size: 21px;
  color: #0f766e;
  background: #e6f4f2;
  border-radius: 12px;
}

.success-tip {
  margin: 16px 0 0;
  font-size: 16px;
  color: #5b6b73;
}

.reset-btn {
  margin-top: 22px;
  width: 100%;
  height: 58px;
  font-size: 19px;
  border-radius: 14px;
}

/* 撤销入口：触控高度 ≥48px，避免老人误触或点不中 */
.undo-btn {
  margin-top: 14px;
  width: 100%;
  min-height: 48px;
  padding: 10px 16px;
  border: 1px solid rgba(255, 255, 255, 0.45);
  border-radius: 14px;
  background: transparent;
  color: #ffffff;
  font-size: 17px;
  cursor: pointer;
}

.undo-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.undo-tip {
  margin-top: 12px;
  font-size: 14px;
  color: rgba(255, 255, 255, 0.7);
}

.elder-footer {
  text-align: center;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.6);
}

.sos-zone {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.sos-btn {
  width: 100%;
  min-height: 88px;
  border: none;
  border-radius: 18px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  color: #ffffff;
  background: linear-gradient(135deg, #ef4444, #b91c1c);
  box-shadow: 0 12px 28px rgba(120, 20, 20, 0.45);
  transition: transform 0.12s ease, opacity 0.2s ease;
  -webkit-tap-highlight-color: transparent;
}

.sos-btn:active {
  transform: scale(0.98);
}

.sos-btn:disabled {
  opacity: 0.72;
  cursor: default;
}

.sos-main {
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 2px;
}

.sos-sub {
  font-size: 15px;
  opacity: 0.9;
}

.sos-last {
  margin: 0;
  font-size: 15px;
  color: rgba(255, 255, 255, 0.85);
}

/* 离线 SOS 兜底：字号和按钮都按老人端放大，保证断网时仍能直接拨号 */
.sos-fallback-mask {
  position: fixed;
  inset: 0;
  z-index: 4000;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 18px;
  background: rgba(40, 8, 8, 0.82);
}

.sos-fallback-panel {
  width: 100%;
  max-width: 460px;
  max-height: 90vh;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 26px 22px;
  border-radius: 22px;
  background: #fff7f7;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.4);
}

.sos-fallback-badge {
  align-self: flex-start;
  padding: 4px 12px;
  border-radius: 999px;
  font-size: 15px;
  font-weight: 700;
  color: #991b1b;
  background: #fee2e2;
}

.sos-fallback-title {
  margin: 0;
  font-size: 28px;
  line-height: 1.25;
  color: #7f1d1d;
}

.sos-fallback-tip {
  margin: 0;
  font-size: 18px;
  line-height: 1.6;
  color: #7f1d1d;
}

.sos-call-primary,
.sos-call-family {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 78px;
  border-radius: 16px;
  font-weight: 700;
  text-align: center;
  text-decoration: none;
  -webkit-tap-highlight-color: transparent;
}

.sos-call-primary {
  min-height: 92px;
  font-size: 30px;
  letter-spacing: 1px;
  color: #ffffff;
  background: linear-gradient(135deg, #ef4444, #b91c1c);
  box-shadow: 0 12px 26px rgba(120, 20, 20, 0.35);
}

.sos-call-family {
  font-size: 22px;
  color: #7f1d1d;
  background: #ffffff;
  border: 2px solid #fca5a5;
}

.sos-no-contact {
  margin: 0;
  font-size: 17px;
  line-height: 1.5;
  color: #b91c1c;
}

.sos-fallback-close {
  min-height: 56px;
  margin-top: 4px;
  border: none;
  border-radius: 14px;
  font-size: 18px;
  color: #ffffff;
  background: #7f1d1d;
  cursor: pointer;
}

/* 离线打卡提示 */
.offline-banner {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  font-size: 16px;
  line-height: 1.5;
  color: #78350f;
  background: #fef3c7;
  border: 1px solid #fcd34d;
  border-radius: 14px;
}

.offline-banner.offline {
  color: #7f1d1d;
  background: #fee2e2;
  border-color: #fca5a5;
}

.offline-dot {
  flex: none;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: currentColor;
  animation: offlineBlink 1.2s ease-in-out infinite;
}

@keyframes offlineBlink {
  50% {
    opacity: 0.3;
  }
}

/* 家属主动提醒：置顶、可朗读、一次点击回执 */
.family-reminder {
  padding: 16px 18px;
  border-radius: 20px;
  border: 2px solid #f5b942;
  background: linear-gradient(160deg, #fff8e6, #fffdf8 68%);
  box-shadow: 0 18px 38px -28px rgba(120, 53, 15, 0.65);
}

.fr-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.fr-badge {
  padding: 4px 12px;
  border-radius: 999px;
  background: #b45309;
  color: #fff;
  font-size: 15px;
  font-weight: 700;
  letter-spacing: 1px;
}

.fr-meta {
  font-size: 14px;
  color: #8a6a3b;
}

.fr-text {
  margin: 10px 0 14px;
  font-size: 22px;
  line-height: 1.6;
  font-weight: 600;
  color: #3f2a14;
}

.fr-actions {
  display: flex;
  gap: 10px;
}

.fr-ack,
.fr-listen {
  flex: 1;
  min-height: 56px;
  border-radius: 14px;
  font-size: 19px;
  font-weight: 700;
  cursor: pointer;
}

.fr-ack {
  border: none;
  background: #b45309;
  color: #fff;
}

.fr-ack:disabled {
  opacity: 0.6;
}

.fr-listen {
  border: 2px solid #d9a441;
  background: #fffdf8;
  color: #8a5a15;
}

/* 今日用药时间轴 */
.today-card {
  background: #fffdf8;
  border-radius: 22px;
  padding: 16px 18px 14px;
  color: #102724;
  border: 1px solid rgba(233, 255, 249, 0.34);
  box-shadow: 0 20px 44px -30px rgba(4, 24, 21, 0.75);
}

.today-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.today-title {
  font-size: 21px;
  font-weight: 700;
}

.today-count {
  font-size: 15px;
  color: #0f766e;
  font-weight: 600;
}

.today-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
}

.today-skeleton {
  height: 54px;
  border-radius: 12px;
  opacity: 0.6;
}

.today-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 12px;
  background: #f5f8f8;
  border: 1px solid #e4eceb;
}

.today-time {
  flex: none;
  font-size: 18px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  color: #10302c;
}

.today-name {
  flex: 1;
  min-width: 0;
  font-size: 18px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.today-dose {
  flex: none;
  font-size: 14px;
  color: #5b6b73;
}

.today-state {
  flex: none;
  padding: 4px 10px;
  font-size: 14px;
  font-weight: 600;
  border-radius: 999px;
  color: #45565e;
  background: #e6ebee;
}

.today-item.taken {
  background: #e6f4f2;
  border-color: #b3e0db;
}

.today-item.taken .today-state {
  color: #ffffff;
  background: #0f766e;
}

.today-item.pending {
  background: #fff7e6;
  border-color: #fcd34d;
}

.today-item.pending .today-state,
.today-item.attention .today-state {
  color: #ffffff;
  background: #d97706;
}

.today-item.missed {
  background: #fee2e2;
  border-color: #fca5a5;
}

.today-item.missed .today-state {
  color: #ffffff;
  background: #dc2626;
}

.today-empty {
  margin-top: 10px;
  font-size: 16px;
  color: #5b6b73;
}

.today-tip {
  margin: 10px 0 0;
  font-size: 16px;
  color: #0f766e;
  font-weight: 600;
}

/* 亲人一键拨号 */
.family-item {
  border: none;
  background: transparent;
  padding: 0;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}

.family-item:active {
  transform: scale(0.96);
}

.family-call {
  padding: 2px 10px;
  font-size: 13px;
  font-weight: 600;
  color: #0f766e;
  background: #ffffff;
  border-radius: 999px;
}

.family-tip {
  margin: 12px 0 0;
  font-size: 14px;
  color: rgba(255, 255, 255, 0.8);
  text-align: center;
}

/* 到点全屏强提醒：高于数字人(1900)，但必须低于 Element Plus 弹窗(2000+)，
   否则 SOS 确认框会被提醒面板上的「现在打卡」按钮遮住 */
.remind-mask {
  position: fixed;
  inset: 0;
  z-index: 1950;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(3, 32, 28, 0.92);
}

.remind-panel {
  width: 100%;
  max-width: 420px;
  max-height: calc(100vh - 40px);
  overflow-y: auto;
  padding: 30px 24px 24px;
  text-align: center;
  color: #102724;
  background: #fffdf8;
  border: 4px solid #f0b56a;
  border-radius: 24px;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.45);
  animation: remindPop 0.28s ease-out;
}

@keyframes remindPop {
  from {
    transform: scale(0.9);
    opacity: 0;
  }
  to {
    transform: scale(1);
    opacity: 1;
  }
}

.remind-label {
  font-size: 26px;
  font-weight: 700;
  color: #b45309;
  letter-spacing: 2px;
}

.remind-time {
  margin-top: 8px;
  font-size: 62px;
  font-weight: 800;
  line-height: 1.1;
  color: #102724;
  font-variant-numeric: tabular-nums;
}

.remind-name {
  margin-top: 12px;
  font-size: 34px;
  font-weight: 700;
  line-height: 1.3;
  word-break: break-all;
}

.remind-dose {
  margin-top: 6px;
  font-size: 21px;
  color: #45565e;
}

.remind-tip {
  margin: 16px 0 0;
  font-size: 18px;
  line-height: 1.6;
  color: #5b6b73;
}

.remind-primary {
  width: 100%;
  min-height: 82px;
  margin-top: 20px;
  border: none;
  border-radius: 16px;
  font-size: 25px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  box-shadow: 0 12px 26px rgba(6, 120, 105, 0.35);
  cursor: pointer;
}

.remind-secondary {
  width: 100%;
  min-height: 62px;
  margin-top: 12px;
  border: 2px solid #0f766e;
  border-radius: 14px;
  font-size: 20px;
  font-weight: 600;
  color: #0f766e;
  background: #ffffff;
  cursor: pointer;
}

.remind-close {
  margin-top: 12px;
  padding: 8px 16px;
  font-size: 16px;
  color: #5f6b76;
  background: transparent;
  border: none;
  text-decoration: underline;
  cursor: pointer;
}

.remind-primary:active,
.remind-secondary:active {
  transform: scale(0.98);
}

/* 数字健康助手对话卡 */
.nurse-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 18px;
  color: #102724;
  background: #fffdf8;
  border-radius: 22px;
  border: 1px solid rgba(233, 255, 249, 0.34);
  box-shadow: 0 20px 44px -30px rgba(4, 24, 21, 0.75);
}

.nurse-top {
  display: flex;
  align-items: center;
  gap: 12px;
}

.nurse-head {
  display: block;
  flex: 1;
  min-width: 0;
}

.nurse-title {
  font-size: 19px;
  font-weight: 700;
}

.nurse-mood {
  margin-top: 5px;
  font-size: 12px;
  line-height: 1.4;
  color: #0f766e;
}

.nurse-bubble {
  margin: 0;
}

.nurse-secondary {
  display: flex;
  gap: 8px;
}

.nurse-link {
  flex: 1;
  height: 44px;
  font-size: 15px;
  color: #0f766e;
  background: #f4faf9;
  border: 1px dashed #99d8d0;
  border-radius: 10px;
  cursor: pointer;
}

.nurse-link:disabled {
  opacity: 0.5;
}

.nurse-streak {
  flex: none;
  padding: 4px 10px;
  font-size: 13px;
  font-weight: 600;
  color: #0f766e;
  background: #e6f4f2;
  border-radius: 999px;
}

.nurse-chat {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 200px;
  overflow: auto;
}

.chat-line {
  display: flex;
  gap: 8px;
  padding: 8px 10px;
  font-size: 15px;
  line-height: 1.55;
  background: #f5f8f8;
  border-radius: 12px;
}

.chat-line.user {
  background: #e6f4f2;
}

.chat-role {
  flex: none;
  font-weight: 700;
  color: #0f766e;
}

.chat-line.user .chat-role {
  color: #b45309;
}

.chat-text {
  word-break: break-word;
}

/* 图二布局：数字人居中，快捷指令环绕悬浮 */
.nurse-hero {
  position: relative;
  display: flex;
  justify-content: center;
  padding: 6px 0 2px;
}

.nurse-stage {
  position: relative;
  width: min(240px, 56%);
  aspect-ratio: 1 / 1;
  border-radius: 22px;
  overflow: hidden;
  background:
    radial-gradient(circle at 50% 42%, #ffffff 0%, #eefaf7 52%, #dcf1ec 100%);
  border: 1px solid rgba(15, 118, 110, 0.14);
  box-shadow:
    inset 0 1px 0 rgba(255, 255, 255, 0.9),
    0 18px 34px -24px rgba(4, 24, 21, 0.55);
}

.nurse-holo {
  position: absolute;
  inset: 0;
}

/* 底部留出状态文字的位置，人物不要贴着边缘被裁掉 */
.nurse-holo :deep(.holo-slot) {
  inset: 7% 6% 17%;
}

.nurse-twin {
  width: 100%;
  height: 100%;
  -webkit-mask-image: linear-gradient(180deg, #000 86%, transparent 100%);
  mask-image: linear-gradient(180deg, #000 86%, transparent 100%);
}

/* 图片方案自带统一构图（脚底在 94%），再叠渐隐会切掉鞋，取消遮罩 */
.nurse-twin.is-image {
  -webkit-mask-image: none;
  mask-image: none;
}

/* 形象方案切换：卡片内居中的胶囊控件 */
.nurse-switch-row {
  display: flex;
  justify-content: center;
  margin: 2px 0 10px;
}

.nurse-stage-state {
  position: absolute;
  left: 50%;
  bottom: 8px;
  transform: translateX(-50%);
  margin: 0;
  padding: 3px 10px;
  border-radius: 999px;
  white-space: nowrap;
  font-size: 12px;
  color: #0f766e;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(15, 118, 110, 0.14);
  pointer-events: none;
}

.nurse-hero .nurse-quick {
  position: absolute;
  inset: 0;
  display: block;
  pointer-events: none;
}

.nurse-hero .quick-chip {
  position: absolute;
  width: min(128px, 36%);
  min-height: 44px;
  pointer-events: auto;
  box-shadow: 0 10px 22px -14px rgba(4, 24, 21, 0.8);
}

.nurse-quick {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.quick-chip {
  padding: 9px 14px;
  font-size: 15px;
  color: #0f766e;
  background: #e6f4f2;
  border: 1px solid #b3e0db;
  border-radius: 999px;
  cursor: pointer;
}

.nurse-input-row {
  display: flex;
  gap: 8px;
}

.nurse-input {
  flex: 1;
  min-width: 0;
  height: 52px;
  padding: 0 14px;
  font-size: 16px;
  color: #10302c;
  border: 1px solid #cbd5e1;
  border-radius: 12px;
}

.nurse-mic {
  display: inline-flex;
  flex: none;
  gap: 6px;
  align-items: center;
  justify-content: center;
  width: 92px;
  height: 52px;
  font-size: 15px;
  font-weight: 600;
  color: #0f766e;
  background: #e6f4f2;
  border: 1px solid #0f766e;
  border-radius: 12px;
  cursor: pointer;
}

.nurse-mic .mic-dot {
  width: 8px;
  height: 8px;
  background: #0f766e;
  border-radius: 50%;
}

.nurse-mic.listening {
  color: #ffffff;
  background: #dc2626;
  border-color: #dc2626;
}

.nurse-mic.listening .mic-dot {
  background: #ffffff;
  animation: mic-pulse 1s ease-in-out infinite;
}

@keyframes mic-pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.25;
  }
}

.nurse-voice-hint {
  margin: 0;
  font-size: 14px;
  color: #0f766e;
}

.nurse-send {
  width: 92px;
  height: 52px;
  font-size: 17px;
  font-weight: 600;
  color: #ffffff;
  background: #0f766e;
  border: none;
  border-radius: 12px;
  cursor: pointer;
}

.nurse-send:disabled {
  opacity: 0.6;
}

.nurse-actions {
  display: flex;
  gap: 8px;
}

.nurse-action {
  flex: 1;
  height: 52px;
  font-size: 16px;
  font-weight: 600;
  color: #0f766e;
  background: #ffffff;
  border: 1px solid #0f766e;
  border-radius: 12px;
  cursor: pointer;
}

.nurse-action.danger {
  color: #dc2626;
  border-color: #dc2626;
}

.nurse-rate {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  font-size: 14px;
  color: #5b6b73;
}

.nurse-rate button {
  padding: 5px 10px;
  font-size: 14px;
  color: #334155;
  background: #ffffff;
  border: 1px solid #cbd5e1;
  border-radius: 999px;
  cursor: pointer;
}

/* 亲情留言 */
.nurse-msg {
  padding: 10px 12px;
  background: #fff7e6;
  border: 1px solid #fcd34d;
  border-radius: 12px;
}

.nurse-msg-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 15px;
  font-weight: 600;
  color: #92400e;
}

.nurse-msg-listen {
  padding: 3px 10px;
  font-size: 14px;
  color: #ffffff;
  background: #f59e0b;
  border: none;
  border-radius: 999px;
  cursor: pointer;
}

.nurse-msg-text {
  margin: 6px 0 0;
  font-size: 16px;
  line-height: 1.55;
  color: #78350f;
}

/* 用药后随访 */
.followup {
  margin-top: 18px;
  padding: 14px;
  background: #f0fdfa;
  border: 1px solid #99f6e4;
  border-radius: 14px;
}

.followup-title {
  margin: 0 0 10px;
  font-size: 17px;
  font-weight: 600;
  color: #0f766e;
}

.followup-actions {
  display: flex;
  gap: 10px;
}

.followup-btn {
  flex: 1;
  height: 54px;
  font-size: 17px;
  font-weight: 600;
  color: #0f766e;
  background: #ffffff;
  border: 1px solid #0f766e;
  border-radius: 12px;
  cursor: pointer;
}

.followup-btn.warn {
  color: #b45309;
  background: #fffbeb;
  border-color: #d97706;
}

.followup-done {
  margin-top: 16px;
  font-size: 16px;
  color: #0f766e;
}

.elder-page.contrast .nurse-card {
  color: #000000;
  border: 2px solid #000000;
}
</style>

<style>
/* SOS 确认框 append-to-body：层级沿用 Element Plus 的 2000+ 基线，
   这里只处理窄屏 / 矮屏适配，保证底部「取消 / 立即呼救」始终可点 */
/* P0-2：SOS 确认框必须是全页最高层级，且弹窗期间隐藏底部打卡区 */
body.sos-confirm-open .el-overlay-message-box {
  z-index: 6000 !important;
}

body.sos-confirm-open .talk-zone,
body.sos-confirm-open .sos-zone {
  visibility: hidden;
}

.sos-confirm-box {
  width: min(440px, calc(100vw - 32px)) !important;
  max-height: calc(100vh - 40px);
  display: flex;
  flex-direction: column;
}

.sos-confirm-box .el-message-box__content {
  overflow-y: auto;
  max-height: calc(100vh - 200px);
}

.sos-confirm-box .el-message-box__btns {
  flex-shrink: 0;
}

@media (max-width: 380px) {
  .sos-confirm-box .el-message-box__btns {
    flex-direction: column-reverse;
    align-items: stretch;
    gap: 8px;
  }
}
</style>
